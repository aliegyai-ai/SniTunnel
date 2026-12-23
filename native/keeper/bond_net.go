package main

// «التنزيل المتوازي»: الموبايل (SOCKS لـ hev + طريق لكل محرّك) والخادم (على نفس منفذ keeper).

import (
	"bufio"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// ── الموبايل ──

type bondConfig struct {
	listen   string
	fallback string          // SOCKS بيوزّع الاتصالات زي 2.99.57: للاتصالات الجديدة لما مفيش ولا طريق متوازي (خادم قديم مثلاً)
	block    map[string]bool // نطاقات إعلانات (وأي نطاق تحتها): الاتصال بيتقفل في الموبايل من غير ما يطلع
	noQuic   bool            // والمتوازي شغّال: UDP 443 يترمي فالتطبيقات ترجع لـ TCP وتستفيد
	dnsPort  int
	giveUp   time.Duration // مفيش طريق المدة دي ← الاتصالات المستنية تتقفل
	grace    time.Duration // كان فيه طريق من أقل من كده ← الاتصال الجديد يستنى الجلسة ترجع بدل ما يطلع من الاحتياطي
	lim      bondLimits
	logf     func(string, ...any)
	event    func(string)
}

func defaultBondConfig() bondConfig {
	return bondConfig{dnsPort: 53, giveUp: 10 * time.Minute, grace: 12 * time.Second,
		lim: bondLimits{winMax: 6 << 20, winAll: 24 << 20, hold: 12 << 20}}
}

type blane struct {
	id, socks, target string
	paid              bool
	stop, kick        chan struct{}
	mu                sync.Mutex
	conn              net.Conn
	gone              bool
}

type bondClient struct {
	cfg    bondConfig
	mu     sync.Mutex
	sess   *bondSession
	sid    [32]byte
	had    bool // الجلسة دي كان ليها طريق (الخادم يعرفها)
	nextID uint32
	lanes  map[string]*blane
	floor  uint64 // بايت/ث
	budget uint64 // الباقي من باقة اليوم دلوقتي
	ln     net.Listener
	stop   chan struct{}
}

func newBondClient(cfg bondConfig) *bondClient {
	c := &bondClient{cfg: cfg, lanes: map[string]*blane{}, stop: make(chan struct{})}
	c.sess = c.fresh()
	randBytes(c.sid[:])
	return c
}

func (c *bondClient) fresh() *bondSession {
	s := newBondSession(true, c.cfg.lim, c.cfg.logf)
	s.floor, s.budget = float64(c.floor), c.budget
	s.onDown = func(w *bway, why string) {
		c.emit(fmt.Sprintf("DOWN %s %s", w.name, strings.ReplaceAll(why, "\n", " ")))
	}
	go s.loop()
	return s
}

func (c *bondClient) emit(e string) {
	if c.cfg.event != nil {
		c.cfg.event(e)
	}
}

func (c *bondClient) current() *bondSession {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.sess
}

// renew: الخادم نسي الجلسة [old] — الاتصالات القديمة تتقفل ونبدأ جديدة
func (c *bondClient) renew(old *bondSession, why string) {
	c.mu.Lock()
	if c.sess != old {
		c.mu.Unlock()
		return
	}
	old.mu.Lock() // اللي اتصرف من باقة الداتا في الجلسة القديمة مايرجعش
	c.budget = 0
	if old.budget > old.paidUsed {
		c.budget = old.budget - old.paidUsed
	}
	old.mu.Unlock()
	c.sess = c.fresh()
	randBytes(c.sid[:])
	c.had = false
	c.mu.Unlock()
	c.cfg.logf("%s — تبدأ جلسة جديدة", why)
	old.kill()
}

func (c *bondClient) start() error {
	ln, err := net.Listen("tcp", c.cfg.listen)
	if err != nil {
		return err
	}
	c.ln = ln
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

func (c *bondClient) close() {
	close(c.stop)
	c.ln.Close()
	c.mu.Lock()
	for _, l := range c.lanes {
		l.quit()
	}
	c.mu.Unlock()
	c.current().kill()
}

func (l *blane) quit() {
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.gone {
		l.gone = true
		close(l.stop)
		if l.conn != nil {
			l.conn.Close()
		}
	}
}

// command: سطر من التطبيق (stdin)
//
//	WAY <اسم> <SOCKS> <عنوان keeper الخادم> free|paid
//	DEL <اسم>
//	PAID <حد بايت/ث> <الباقي من باقة اليوم بايت>     (قبل WAY … paid، ولما الباقي يتغيّر من برّه)
//	NET                                              الشبكة اتغيّرت: جرّب كل الطرق دلوقتي
func (c *bondClient) command(line string) error {
	f := strings.Fields(line)
	if len(f) == 0 {
		return nil
	}
	switch {
	case f[0] == "WAY" && len(f) == 5:
		l := &blane{id: f[1], socks: f[2], target: f[3], paid: f[4] == "paid", stop: make(chan struct{}), kick: make(chan struct{}, 1)}
		c.mu.Lock()
		if o := c.lanes[l.id]; o != nil {
			o.quit()
		}
		c.lanes[l.id] = l
		c.mu.Unlock()
		go c.run(l)
	case f[0] == "DEL" && len(f) == 2:
		c.mu.Lock()
		if o := c.lanes[f[1]]; o != nil {
			o.quit()
			delete(c.lanes, f[1])
		}
		c.mu.Unlock()
	case f[0] == "PAID" && len(f) == 3:
		a, e1 := strconv.ParseUint(f[1], 10, 64)
		b, e2 := strconv.ParseUint(f[2], 10, 64)
		if e1 != nil || e2 != nil {
			return errBadFrame
		}
		c.mu.Lock()
		c.floor, c.budget = a, b
		s := c.sess
		c.mu.Unlock()
		s.mu.Lock()
		s.floor, s.budget = float64(a), s.paidUsed+b
		s.mu.Unlock()
	case f[0] == "NET":
		c.mu.Lock()
		for _, l := range c.lanes {
			poke(l.kick)
		}
		c.mu.Unlock()
	default:
		return errBadFrame
	}
	return nil
}

func (c *bondClient) commands(r io.Reader) {
	sc := bufio.NewScanner(r)
	for sc.Scan() {
		if err := c.command(sc.Text()); err != nil {
			c.cfg.logf("أمر غير مفهوم")
		}
	}
}

// run: يفضل فاتح الطريق ده طول ما هو في القايمة
func (c *bondClient) run(l *blane) {
	back := 300 * time.Millisecond
	for {
		t := time.Now()
		if err := c.lane(l); err != nil {
			c.emit(fmt.Sprintf("FAIL %s %s", l.id, strings.ReplaceAll(err.Error(), "\n", " ")))
		}
		if time.Since(t) > 15*time.Second {
			back = 300 * time.Millisecond
		}
		select {
		case <-l.stop:
			return
		case <-c.stop:
			return
		case <-l.kick:
			back = 300 * time.Millisecond
		case <-time.After(back):
			back = min(back*2, 20*time.Second)
		}
	}
}

var errOldServer = errors.New("OLD الخادم لا يعرف التنزيل المتوازي")

func (c *bondClient) lane(l *blane) error {
	var conn net.Conn
	var err error
	if l.socks == "direct" { // للاختبار
		conn, err = net.DialTimeout("tcp", l.target, 8*time.Second)
	} else {
		conn, err = socksDial(l.socks, l.target, 8*time.Second)
	}
	if err != nil {
		return err
	}
	if tc, ok := conn.(*net.TCPConn); ok {
		tc.SetNoDelay(true)
	}
	l.mu.Lock()
	if l.gone {
		l.mu.Unlock()
		conn.Close()
		return nil
	}
	l.conn = conn
	l.mu.Unlock()
	defer conn.Close()

	c.mu.Lock()
	s, sid := c.sess, c.sid
	h := bframe{t: bHello, off: c.floor, data: append([]byte{bondVersion}, sid[:]...)}
	if c.had {
		h.id |= flagResume
	}
	if l.paid {
		h.id |= flagPaid
	}
	c.mu.Unlock()
	if l.paid {
		s.mu.Lock()
		h.aux = 0
		if s.budget > s.paidUsed {
			h.aux = s.budget - s.paidUsed
		}
		s.mu.Unlock()
	}
	conn.SetDeadline(time.Now().Add(10 * time.Second))
	br := bufio.NewReaderSize(conn, 64<<10)
	if err := writeBond(conn, h); err != nil {
		return err
	}
	f, err := readBond(br)
	if err != nil {
		if errors.Is(err, io.EOF) {
			return errOldServer // قفل من غير كلمة: keeper قديم، أو مش متركّب
		}
		return err
	}
	if f.t == bReject {
		c.renew(s, "الخادم لا يعرف الجلسة")
		poke(l.kick)
		return nil
	}
	if f.t != bWelcome {
		return errBadFrame
	}
	// أول رد فيه وقت فتح الطريق نفسه، فبنقيس الرحلة لوحدها
	t := time.Now()
	if err := writeBond(conn, bframe{t: bPing}); err != nil {
		return err
	}
	if f, err = readBond(br); err != nil || f.t != bPong {
		return errBadFrame
	}
	rtt := time.Since(t)
	conn.SetDeadline(time.Time{})
	c.mu.Lock()
	if c.sess != s {
		c.mu.Unlock()
		poke(l.kick)
		return nil
	}
	c.had = true
	c.mu.Unlock()
	c.emit(fmt.Sprintf("UP %s %d", l.id, rtt.Milliseconds()))
	s.attach(l.id, conn, br, rtt, l.paid)
	return nil
}

func (c *bondClient) local(lc net.Conn) {
	target, br, cmd, err := socksAcceptCmd(lc, true)
	if err != nil {
		lc.Close()
		return
	}
	if cmd == cmdUDPAssociate {
		h := &udpHost{logf: c.cfg.logf, dnsPort: c.cfg.dnsPort, open: c.open, proxy: func() string { return c.cfg.fallback },
			noQuic: func() bool { return c.cfg.noQuic && c.current().up() > 0 }}
		h.associate(lc, br)
		return
	}
	if c.cfg.block != nil && c.blocked(target) {
		if tc, ok := lc.(*net.TCPConn); ok {
			tc.SetLinger(0)
		}
		lc.Close()
		return
	}
	c.open(&bufConn{Conn: lc, r: br}, target)
}

// blocked: الموقع أو أي نطاق فوقه في القايمة؟ (hev بيبعت الاسم مش العنوان)
func (c *bondClient) blocked(target string) bool {
	host, _, err := net.SplitHostPort(target)
	if err != nil || net.ParseIP(host) != nil {
		return false
	}
	for h := strings.ToLower(strings.TrimSuffix(host, ".")); h != ""; {
		if c.cfg.block[h] {
			c.emit("BLOCK " + target)
			return true
		}
		_, h, _ = strings.Cut(h, ".")
	}
	return false
}

func readBlock(path string) map[string]bool {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	m := map[string]bool{}
	for _, l := range strings.Fields(string(b)) {
		m[strings.ToLower(l)] = true
	}
	return m
}

func (c *bondClient) open(conn net.Conn, target string) {
	c.mu.Lock()
	s, had := c.sess, c.had
	c.nextID++
	id := c.nextID
	c.mu.Unlock()
	s.mu.Lock()
	if s.dead {
		s.mu.Unlock()
		conn.Close()
		return
	}
	if c.cfg.fallback != "" && len(s.ways) == 0 && !(had && time.Since(s.noWay) < c.cfg.grace) {
		s.mu.Unlock()
		go c.direct(conn, target)
		return
	}
	st := s.newStream(id, conn)
	st.outDone = false
	s.send(st, bframe{t: bOpen, id: id, data: []byte(target)})
	s.mu.Unlock()
	go s.in(st)
	go s.out(st)
}

// direct: من غير جلسة، عبر التوزيع العادي
func (c *bondClient) direct(conn net.Conn, target string) {
	defer conn.Close()
	u, err := socksDial(c.cfg.fallback, target, 10*time.Second)
	if err != nil {
		if b, ok := conn.(*bufConn); ok {
			if tc, ok := b.Conn.(*net.TCPConn); ok {
				tc.SetLinger(0)
			}
		}
		return
	}
	defer u.Close()
	done := make(chan struct{}, 2)
	cp := func(a, b net.Conn) { io.Copy(a, b); closeWrite(a); done <- struct{}{} }
	go cp(u, conn)
	go cp(conn, u)
	<-done
	select {
	case <-done:
	case <-time.After(2 * time.Minute):
	}
}

// watch: إحصاء للشاشة كل ثانية، وجلسة من غير طريق لفترة طويلة تتقفل
func (c *bondClient) watch() {
	last, same := "", 0
	for {
		each := time.Second
		if same > 30 { // ساكت: مانصحّيش المعالج كل ثانية
			each = 5 * time.Second
		}
		select {
		case <-c.stop:
			return
		case <-time.After(each):
		}
		s := c.current()
		s.mu.Lock()
		o := make([]string, 0, len(s.ways))
		for _, w := range s.ways {
			o = append(o, fmt.Sprintf("%s:%d:%d:%d:%d", w.name, w.rx, w.tx, w.srtt.Milliseconds(), w.dup))
		}
		n := len(s.streams)
		stuck := len(s.ways) == 0 && n > 0 && time.Since(s.noWay) > c.cfg.giveUp
		s.mu.Unlock()
		if stuck {
			c.renew(s, "لا طريق منذ "+c.cfg.giveUp.String())
			continue
		}
		sort.Strings(o)
		if e := fmt.Sprintf("STAT %d %s", n, strings.Join(o, " ")); e != last {
			last, same = e, 0
			c.emit(e)
		} else {
			same++
		}
	}
}

// ── الخادم ──

const bondTTL = 10 * time.Minute

type bondHost struct {
	sess *bondSession
	born time.Time
}

func (sv *server) bond(c net.Conn, br *bufio.Reader) {
	f, err := readBond(br)
	if err != nil || f.t != bHello || len(f.data) != 33 || f.data[0] != bondVersion {
		c.Close()
		return
	}
	var sid [32]byte
	copy(sid[:], f.data[1:])
	paid := f.id&flagPaid != 0
	sv.mu.Lock()
	if sv.stopped {
		sv.mu.Unlock()
		c.Close()
		return
	}
	b := sv.bonds[sid]
	old := b != nil
	if b == nil {
		if f.id&flagResume != 0 {
			sv.mu.Unlock()
			writeBond(c, bframe{t: bReject})
			c.Close()
			return
		}
		if len(sv.bonds) >= sv.cfg.maxSessions {
			sv.evictBondLocked()
		}
		b = &bondHost{sess: newBondSession(false, bondLimits{winMax: 4 << 20, winAll: 32 << 20, hold: 48 << 20}, sv.logf), born: time.Now()}
		s := b.sess
		s.onOpen = func(st *bstream) { sv.bondOpen(s, st) }
		go s.loop()
		sv.bonds[sid] = b
	}
	sv.mu.Unlock()
	s := b.sess
	if paid {
		s.mu.Lock()
		s.floor, s.budget = float64(f.off), s.paidUsed+f.aux
		s.mu.Unlock()
	}
	w := bframe{t: bWelcome}
	if old {
		w.aux = 1
	}
	t := time.Now()
	if err = writeBond(c, w); err == nil {
		if f, err = readBond(br); err == nil && f.t == bPing {
			err = writeBond(c, bframe{t: bPong})
		}
	}
	rtt := time.Since(t)
	if err != nil {
		c.Close()
		return
	}
	c.SetDeadline(time.Time{})
	if !old {
		sv.logf("تنزيل متوازٍ: جلسة جديدة %x", sid[:4])
	}
	s.attach("w", c, br, rtt, paid)
}

func (sv *server) evictBondLocked() {
	var old [32]byte
	var b *bondHost
	idle := false
	for id, x := range sv.bonds {
		free := x.sess.up() == 0
		if b == nil || free && !idle || free == idle && x.born.Before(b.born) {
			old, b, idle = id, x, free
		}
	}
	if b != nil {
		delete(sv.bonds, old)
		go b.sess.kill()
	}
}

// bondSweep: جلسات مفيش عليها طريق من [bondTTL] (كل 5 ثواني من watch)
func (sv *server) bondSweep() {
	sv.mu.Lock()
	defer sv.mu.Unlock()
	for id, b := range sv.bonds {
		b.sess.mu.Lock()
		gone := len(b.sess.ways) == 0 && time.Since(b.sess.noWay) > sv.bondTTL
		b.sess.mu.Unlock()
		if gone {
			delete(sv.bonds, id)
			go b.sess.kill()
		}
	}
}

// bondOpen: ماسكين s.mu
func (sv *server) bondOpen(s *bondSession, st *bstream) {
	target := st.target
	go func() {
		conn, err := sv.dial(target)
		s.mu.Lock()
		defer s.mu.Unlock()
		if st.shutdown || s.dead {
			if conn != nil {
				conn.Close()
			}
			return
		}
		if err != nil {
			s.abort(st, true)
			return
		}
		st.conn = conn
		go s.in(st)
		go s.out(st)
	}()
}
