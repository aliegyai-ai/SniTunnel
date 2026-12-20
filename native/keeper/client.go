package main

// keeper على الموبايل: hev ⇄ SOCKS محلي ⇄ جلسة ⇄ حامل (عبر SOCKS بتاع محرّك) ⇄ keeper الخادم.

import (
	"bufio"
	"crypto/rand"
	"net"
	"sync"
	"time"
)

type clientConfig struct {
	listen   string
	server   string   // عنوان keeper الخادم زي ما المحرّك بيشوفه (مثلاً 127.0.0.1:7443 على الخادم)
	vias     []string // SOCKS المحرّكات بالترتيب. "direct" = من غير محرّك (للاختبار بس)
	lim      sessionLimits
	pingEach time.Duration // PING كل قد إيه
	deadIn   time.Duration // مفيش أي حاجة من الخادم المدة دي ← الحامل ميت
	wakeWait time.Duration // بعد النوم: مستنيين رد قد إيه قبل ما نعتبر الحامل ميت
	logf     func(string, ...any)
}

func defaultClientConfig() clientConfig {
	return clientConfig{
		lim:      sessionLimits{window: 1 << 20, sessCap: 4 << 20},
		pingEach: 10 * time.Second,
		deadIn:   25 * time.Second,
		wakeWait: 4 * time.Second,
	}
}

type client struct {
	cfg    clientConfig
	mu     sync.Mutex
	sess   *session
	sid    [16]byte
	token  [32]byte
	nextID uint32
	kick   chan struct{}
	stop   chan struct{}
	ln     net.Listener

	// إحصاء للاختبار والسجل
	statMu   sync.Mutex
	carriers int // كام حامل اتفتح
	resumes  int // كام مرة الجلسة كمّلت على حامل جديد
	rejects  int // كام مرة الخادم قال الجلسة مش موجودة
}

func newClient(cfg clientConfig) *client {
	c := &client{cfg: cfg, kick: make(chan struct{}, 1), stop: make(chan struct{})}
	c.sess = c.makeSession()
	return c
}

func (c *client) makeSession() *session {
	s := newSession(c.cfg.lim, c.cfg.logf)
	s.onCarrierLost = func(int) { c.poke() }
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
	ln, err := net.Listen("tcp", c.cfg.listen)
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
	target, br, err := socksAccept(lc)
	if err != nil {
		lc.Close()
		return
	}
	conn := &bufConn{Conn: lc, r: br}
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
	for {
		select {
		case <-c.stop:
			return
		default:
		}
		if c.current().hasCarrier() {
			select {
			case <-c.kick:
			case <-c.stop:
				return
			}
			continue
		}
		ok := false
		for _, via := range c.cfg.vias {
			if c.connect(via) {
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

func (c *client) connect(via string) bool {
	var conn net.Conn
	var err error
	if via == "direct" {
		conn, err = net.DialTimeout("tcp", c.cfg.server, 10*time.Second)
	} else {
		conn, err = socksDial(via, c.cfg.server, 10*time.Second)
	}
	if err != nil {
		c.cfg.logf("حامل عبر %s فشل: %v", via, err)
		return false
	}
	if tc, ok := conn.(*net.TCPConn); ok {
		tc.SetNoDelay(true)
	}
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
					c.cfg.logf("حامل جديد عبر %s — الجلسة كمّلت (%d اتصال مكمّل)", via, n)
				} else {
					c.cfg.logf("حامل جديد عبر %s — جلسة جديدة", via)
				}
				s.attach(conn, br)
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
				c.cfg.logf("الخادم مالقاش الجلسة — %d اتصال اتقفل، وبنبدأ جلسة جديدة", old.count())
				old.kill()
				conn.Close()
				return c.connect(via)
			default:
				err = errBadFrame
			}
		}
	}
	conn.Close()
	c.cfg.logf("حامل عبر %s: المصافحة فشلت: %v", via, err)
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
			c.cfg.logf("الهاتف كان نايم — بنتأكد إن الحامل لسه عايش")
			wakeCheck = now
			s.queue(frame{typ: fPing})
			lastPing = now
		} else if now.Sub(lastPing) >= c.cfg.pingEach {
			s.queue(frame{typ: fPing})
			lastPing = now
		}
		why := ""
		if now.Sub(s.lastRx) > c.cfg.deadIn {
			why = "مفيش رد من الخادم"
		} else if !wakeCheck.IsZero() {
			if s.lastRx.After(wakeCheck) {
				wakeCheck = time.Time{}
			} else if now.Sub(wakeCheck) > c.cfg.wakeWait {
				why = "مفيش رد بعد النوم"
				wakeCheck = time.Time{}
			}
		}
		s.mu.Unlock()
		if why != "" {
			s.dropCarrier(gen, why)
		}
	}
}

func randBytes(b []byte) {
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
}
