package main

// keeper على الموبايل: hev ⇄ SOCKS محلي ⇄ جلسة ⇄ حامل (عبر SOCKS بتاع محرّك) ⇄ keeper الخادم.

import (
	"bufio"
	"crypto/rand"
	"net"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

type clientConfig struct {
	listen     string
	server     string   // عنوان keeper الخادم زي ما المحرّك بيشوفه (مثلاً 127.0.0.1:7443 على الخادم)
	vias       []string // SOCKS المحرّكات بالترتيب. "direct" = من غير محرّك (للاختبار بس)
	lim        sessionLimits
	pingEach   time.Duration // PING كل قد إيه
	deadIn     time.Duration // مفيش أي حاجة من الخادم المدة دي ← الحامل ميت
	wakeWait   time.Duration // بعد النوم: مستنيين رد قد إيه قبل ما نعتبر الحامل ميت (احتياطي لو التبديل ماقدرش يفتح حامل)
	wakeRace   time.Duration // بعد النوم: حامل جديد بيتجهّز فوراً، ولو القديم مارَدّش في المدة دي نبدّل عليه
	sliceEvery time.Duration // لو مش صفر: افتح حامل جديد قبل ما الحالي يكمّل المدة دي، وبعدين اقفل القديم. صفر = مقفول
	logf       func(string, ...any)

	// المرحلة ج (التطبيق)
	routeFile string        // كل سطر: "SOCKS المحرّك  عنوان keeper الخادم" — بيتقرا قبل كل حامل (المحرّك بيتغيّر)
	giveUp    time.Duration // مفيش حامل المدة دي ← الاتصالات المستنية تتقفل (الخادم نسيها أصلاً)
	noQuic    bool          // UDP 443 (QUIC) من التطبيقات يترمي ← بيرجعوا لـ TCP المحمي
	dnsPort   int           // UDP للمنفذ ده (DNS) بيعدّي جوه الجلسة كـ DNS على TCP
	event     func(string)  // سطور حالة للتطبيق: CARRIER up/down
}

type route struct{ socks, target string }

func defaultClientConfig() clientConfig {
	return clientConfig{
		lim:      sessionLimits{window: 1 << 20, sessCap: 4 << 20},
		pingEach: 10 * time.Second,
		deadIn:   25 * time.Second,
		wakeWait: 4 * time.Second,
		wakeRace: 1500 * time.Millisecond,
		giveUp:   15 * time.Minute,
		dnsPort:  53,
	}
}

func (c *client) emit(e string) {
	if c.cfg.event != nil {
		c.cfg.event(e)
	}
}

// routes: من الملف لو موجود (التطبيق بيكتبه مع كل محرّك)، وإلا من -via و-server
func (c *client) routes() []route {
	if c.cfg.routeFile != "" {
		b, err := os.ReadFile(c.cfg.routeFile)
		if err == nil {
			var rs []route
			for _, ln := range strings.Split(string(b), "\n") {
				f := strings.Fields(ln)
				if len(f) == 2 {
					rs = append(rs, route{f[0], f[1]})
				}
			}
			if len(rs) > 0 {
				return rs
			}
		}
	}
	rs := make([]route, 0, len(c.cfg.vias))
	for _, v := range c.cfg.vias {
		rs = append(rs, route{v, c.cfg.server})
	}
	return rs
}

type client struct {
	cfg      clientConfig
	mu       sync.Mutex
	sess     *session
	sid      [16]byte
	token    [32]byte
	nextID   uint32
	hsMu     sync.Mutex // مصافحة واحدة في المرة (manage والتبديل بعد النوم)
	racing   atomic.Bool
	slicing  atomic.Bool
	fakeWake chan struct{} // للاختبار: كأن الهاتف صحي من نوم
	kick     chan struct{}
	stop     chan struct{}
	ln       net.Listener

	// إحصاء للاختبار والسجل
	statMu   sync.Mutex
	carriers int // كام حامل اتفتح
	resumes  int // كام مرة الجلسة كمّلت على حامل جديد
	rejects  int // كام مرة الخادم قال الجلسة مش موجودة
	swaps    int // كام مرة بدّلنا لحامل جديد بعد النوم
	slices   int // كام مرة بدّلنا الحامل قبل ما يطول، وهو لسه سليم
	wakeOK   int // كام مرة الحامل القديم رد بعد النوم فكمّلنا عليه
}

func newClient(cfg clientConfig) *client {
	c := &client{cfg: cfg, kick: make(chan struct{}, 1), stop: make(chan struct{}), fakeWake: make(chan struct{}, 1)}
	c.sess = c.makeSession()
	return c
}

func (c *client) makeSession() *session {
	s := newSession(c.cfg.lim, c.cfg.logf)
	s.onCarrierLost = func(int) { c.emit("CARRIER down"); c.poke() }
	return s
}

func (c *client) poke() {
	select {
	case c.kick <- struct{}{}:
	default:
	}
}

func (c *client) current() *session {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.sess
}

func (c *client) start() error {
	ln, err := smallBufListen(c.cfg.listen)
	if err != nil {
		return err
	}
	c.ln = ln
	go c.manage()
	go c.watch()
	go func() {
		for {
			lc, err := ln.Accept()
			if err != nil {
				return
			}
			go c.local(lc)
		}
	}()
	return nil
}

func (c *client) close() {
	close(c.stop)
	if c.ln != nil {
		c.ln.Close()
	}
	c.current().kill()
}

// bufConn: اللي bufio قراه قبل كده مايضيعش
type bufConn struct {
	net.Conn
	r *bufio.Reader
}

func (b *bufConn) Read(p []byte) (int, error) { return b.r.Read(p) }
func (b *bufConn) CloseWrite() error {
	if cw, ok := b.Conn.(interface{ CloseWrite() error }); ok {
		return cw.CloseWrite()
	}
	return b.Conn.Close()
}
func (b *bufConn) unwrap() net.Conn { return b.Conn }

func (c *client) local(lc net.Conn) {
	target, br, cmd, err := socksAcceptCmd(lc, true)
	if err != nil {
		lc.Close()
		return
	}
	if cmd == cmdUDPAssociate {
		c.udpAssociate(lc, br)
		return
	}
	c.openStream(&bufConn{Conn: lc, r: br}, target)
}

// openStream: اتصال محلي جديد جوه الجلسة (من hev، أو pipe بتاع DNS)
func (c *client) openStream(conn net.Conn, target string) {
	lc := conn
	c.mu.Lock()
	s := c.sess
	c.nextID++
	id := c.nextID
	c.mu.Unlock()

	s.mu.Lock()
	if s.dead {
		s.mu.Unlock()
		lc.Close()
		return
	}
	st := s.newStream(id, conn)
	st.canSend = true
	st.target = target
	if s.carrier != nil {
		s.queue(frame{typ: fOpen, id: id, payload: []byte(target)})
	}
	s.mu.Unlock()
	go s.pumpIn(st)
	go s.pumpOut(st)
}

// manage: يفتح حامل كل ما مايبقاش فيه
func (c *client) manage() {
	backoff := 500 * time.Millisecond
	var downSince time.Time
	for {
		select {
		case <-c.stop:
			return
		default:
		}
		if c.current().hasCarrier() {
			downSince = time.Time{}
			select {
			case <-c.kick:
			case <-c.stop:
				return
			}
			continue
		}
		if downSince.IsZero() {
			downSince = time.Now()
		} else if c.cfg.giveUp > 0 && time.Since(downSince) > c.cfg.giveUp && c.current().count() > 0 {
			// الخادم نسي الجلسة أصلاً (مدتها خلصت) — مانسيبش التطبيقات مستنية للأبد
			c.mu.Lock()
			old := c.sess
			c.sess = c.makeSession()
			c.sid, c.token = [16]byte{}, [32]byte{}
			c.mu.Unlock()
			c.cfg.logf("لا حامل منذ %s — أُغلق %d اتصال", c.cfg.giveUp, old.count())
			old.kill()
			downSince = time.Now()
		}
		ok := false
		for _, r := range c.routes() {
			if c.connect(r) {
				ok = true
				break
			}
		}
		if ok {
			backoff = 500 * time.Millisecond
			continue
		}
		select {
		case <-time.After(backoff):
		case <-c.stop:
			return
		}
		backoff = min(backoff*2, 5*time.Second)
	}
}

func (c *client) dialRoute(r route) (net.Conn, error) {
	var conn net.Conn
	var err error
	if r.socks == "direct" {
		conn, err = net.DialTimeout("tcp", r.target, 10*time.Second)
	} else {
		conn, err = socksDial(r.socks, r.target, 10*time.Second)
	}
	if err != nil {
		c.cfg.logf("فشل الحامل عبر %s: %v", r.socks, err)
		return nil, err
	}
	if tc, ok := conn.(*net.TCPConn); ok {
		tc.SetNoDelay(true)
	}
	return conn, nil
}

func (c *client) connect(r route) bool {
	conn, err := c.dialRoute(r)
	if err != nil {
		return false
	}
	c.hsMu.Lock()
	defer c.hsMu.Unlock()
	return c.handshake(conn, r)
}

// handshake: HELLO على اتصال مفتوح؛ لو نجح الحامل الجديد بيحل محل القديم (لو موجود)
func (c *client) handshake(conn net.Conn, r route) bool {
	via := r.socks
	var err error
	c.mu.Lock()
	sid, token := c.sid, c.token
	c.mu.Unlock()
	hello := make([]byte, 0, 49)
	hello = append(hello, protoVersion)
	hello = append(hello, sid[:]...)
	hello = append(hello, token[:]...)
	conn.SetDeadline(time.Now().Add(10 * time.Second))
	br := bufio.NewReaderSize(conn, 64<<10)
	if err = writeFrame(conn, frame{typ: fHello, payload: hello}); err == nil {
		var f frame
		f, err = readFrame(br)
		if err == nil {
			switch {
			case f.typ == fWelcome && len(f.payload) == 48:
				conn.SetDeadline(time.Time{})
				c.mu.Lock()
				copy(c.sid[:], f.payload[:16])
				copy(c.token[:], f.payload[16:])
				s := c.sess
				c.mu.Unlock()
				n := s.count()
				c.statMu.Lock()
				c.carriers++
				if f.seq == 1 {
					c.resumes++
				}
				c.statMu.Unlock()
				if f.seq == 1 {
					c.cfg.logf("حامل جديد عبر %s — استُؤنفت الجلسة (%d اتصال مستمر)", via, n)
				} else {
					c.cfg.logf("حامل جديد عبر %s — جلسة جديدة", via)
				}
				s.attach(conn, br)
				c.emit("CARRIER up " + via)
				return true
			case f.typ == fReject:
				// الخادم نسي الجلسة (مدتها خلصت أو اتعمله restart): الاتصالات القديمة تتقفل، ونبدأ جلسة جديدة
				c.statMu.Lock()
				c.rejects++
				c.statMu.Unlock()
				c.mu.Lock()
				old := c.sess
				c.sess = c.makeSession()
				c.sid, c.token = [16]byte{}, [32]byte{}
				c.mu.Unlock()
				c.cfg.logf("الخادم لا يعرف الجلسة — أُغلق %d اتصال، وتبدأ جلسة جديدة", old.count())
				old.kill()
				conn.Close()
				conn, err = c.dialRoute(r)
				if err != nil {
					return false
				}
				return c.handshake(conn, r)
			default:
				err = errBadFrame
			}
		}
	}
	conn.Close()
	c.cfg.logf("الحامل عبر %s: فشلت المصافحة: %v", via, err)
	return false
}

// watch: PING دوري + كشف موت الحامل + كشف نوم الهاتف (الساعة العادية بتتحرك، ساعة Go بتقف وهو نايم)
func (c *client) watch() {
	tick := time.NewTicker(1 * time.Second)
	defer tick.Stop()
	lastPing := time.Now()
	wallPrev := time.Now().Round(0)
	var wakeCheck time.Time // لو مش صفر: صحينا من نوم ومستنيين أي رد من الخادم بعد اللحظة دي
	for {
		select {
		case <-c.stop:
			return
		case <-tick.C:
		}
		now := time.Now()
		wall := now.Round(0)
		slept := wall.Sub(wallPrev) > 8*time.Second
		select {
		case <-c.fakeWake:
			slept = true
		default:
		}
		wallPrev = wall

		s := c.current()
		s.mu.Lock()
		if s.carrier == nil {
			s.mu.Unlock()
			wakeCheck = time.Time{}
			continue
		}
		gen := s.gen
		if slept {
			c.cfg.logf("كان الهاتف نائماً — التحقق من أن الحامل ما زال يعمل")
			wakeCheck = now
			s.queue(frame{typ: fPing})
			lastPing = now
			if c.racing.CompareAndSwap(false, true) {
				go c.wakeSwap(s, gen, now)
			}
		} else if now.Sub(lastPing) >= c.cfg.pingEach {
			s.queue(frame{typ: fPing})
			lastPing = now
		}
		why := ""
		if now.Sub(s.lastRx) > c.cfg.deadIn {
			why = "لا رد من الخادم"
		} else if !wakeCheck.IsZero() {
			if s.lastRx.After(wakeCheck) {
				wakeCheck = time.Time{}
			} else if now.Sub(wakeCheck) > c.cfg.wakeWait {
				why = "لا رد بعد النوم"
				wakeCheck = time.Time{}
			}
		}
		sliceDue := why == "" && c.cfg.sliceEvery > 0 && !s.upSince.IsZero() && now.Sub(s.upSince) >= c.cfg.sliceEvery
		s.mu.Unlock()
		if sliceDue && c.slicing.CompareAndSwap(false, true) {
			go c.sliceSwap(s, gen)
		}
		if why != "" {
			s.dropCarrier(gen, why)
		}
	}
}

// wakeSwap: «افتح الجديد قبل ما تقفل القديم». بعد النوم بنجهّز اتصال جديد عبر المحرّك في نفس لحظة الـ PING،
// ولو الحامل القديم رد خلال wakeRace نرمي الجديد من غير ما نبعت عليه حاجة (الخادم مايعرفش عنه)،
// وإلا نعمل المصافحة عليه والجلسة تنتقل له — من غير ما نستنى wakeWait ولا نوقف الاتصالات.
func (c *client) wakeSwap(s *session, gen int, wake time.Time) {
	defer c.racing.Store(false)
	var conn net.Conn
	var r route
	for _, rt := range c.routes() {
		if cn, err := c.dialRoute(rt); err == nil {
			conn, r = cn, rt
			break
		}
	}
	// state: 0 لسه، 1 القديم رد، 2 الحامل اتغيّر أو وقع (manage هيتصرف)
	state := func() int {
		s.mu.Lock()
		defer s.mu.Unlock()
		if s.dead || s.gen != gen || s.carrier == nil {
			return 2
		}
		if s.lastRx.After(wake) {
			return 1
		}
		return 0
	}
	deadline := wake.Add(c.cfg.wakeRace)
	st := state()
	for st == 0 && time.Now().Before(deadline) {
		select {
		case <-c.stop:
			if conn != nil {
				conn.Close()
			}
			return
		case <-time.After(50 * time.Millisecond):
		}
		st = state()
	}
	if st != 0 || conn == nil {
		if conn != nil {
			conn.Close()
		}
		if st == 1 {
			c.statMu.Lock()
			c.wakeOK++
			c.statMu.Unlock()
			c.cfg.logf("الحامل سليم بعد النوم ✓ (رد خلال %d ms)", time.Since(wake).Milliseconds())
		}
		return
	}
	if !c.hsMu.TryLock() { // manage بيعمل مصافحة دلوقتي أصلاً
		conn.Close()
		return
	}
	defer c.hsMu.Unlock()
	if state() != 0 {
		conn.Close()
		return
	}
	c.cfg.logf("لا رد بعد النوم خلال %d ms — التبديل إلى حامل جديد قبل إغلاق القديم", c.cfg.wakeRace.Milliseconds())
	if c.handshake(conn, r) {
		c.statMu.Lock()
		c.swaps++
		c.statMu.Unlock()
	}
}

// sliceSwap: الحامل لسه سليم، بس عاش قد ميزانيته. نفتح واحد جديد ونسلّم الجلسة، وبعدين القديم يتقفل.
// التطبيقات ماتشوفش القطع. لو المصافحة فشلت، القديم يفضل زي ما هو.
func (c *client) sliceSwap(s *session, gen int) {
	defer c.slicing.Store(false)
	var conn net.Conn
	var r route
	for _, rt := range c.routes() {
		if cn, err := c.dialRoute(rt); err == nil {
			conn, r = cn, rt
			break
		}
	}
	if conn == nil {
		return
	}
	alive := func() bool {
		s.mu.Lock()
		defer s.mu.Unlock()
		return !s.dead && s.gen == gen && s.carrier != nil
	}
	if !alive() {
		conn.Close()
		return
	}
	if !c.hsMu.TryLock() {
		conn.Close()
		return
	}
	defer c.hsMu.Unlock()
	if !alive() {
		conn.Close()
		return
	}
	c.cfg.logf("الحامل عاش %d ms — فتح حامل جديد قبل إغلاق القديم", c.cfg.sliceEvery.Milliseconds())
	if c.handshake(conn, r) {
		c.statMu.Lock()
		c.slices++
		c.statMu.Unlock()
	}
}

func randBytes(b []byte) {
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
}
