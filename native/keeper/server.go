package main

// keeper على الخادم: بيستقبل الحوامل (من جوه الأنفاق بس — بيسمع على 127.0.0.1)، وبيمسك
// اتصالات المواقع مفتوحة لحد ttl بعد ما الحامل يقع، عشان الموبايل يكمّل من نفس النقطة.

import (
	"bufio"
	"crypto/subtle"
	"errors"
	"net"
	"strings"
	"sync"
	"time"
)

type serverConfig struct {
	listen       string
	out          string // "direct" أو عنوان SOCKS محلي (Xray على الخادم — عشان WARP والتوجيه)
	ttl          time.Duration
	idle         time.Duration // مفيش أي حاجة من الموبايل المدة دي ← الحامل ميت
	maxSessions  int
	allowPrivate bool          // للاختبار بس: يسمح بالاتصال بـ 127.0.0.1 والشبكات الداخلية
	retryEvery   time.Duration // عنوان مش متاح وقت التشغيل ← يتجرّب كل المدة دي (0 = 10 ثواني)
	lim          sessionLimits
	logf         func(string, ...any)
	v1           bool // للاختبار: يرد زي 2.99.62
}

func defaultServerConfig() serverConfig {
	return serverConfig{
		out:         "direct",
		ttl:         15 * time.Minute,
		idle:        60 * time.Second,
		maxSessions: 64,
		lim:         sessionLimits{window: 1 << 20, sessCap: 16 << 20},
	}
}

type srvSession struct {
	sess  *session
	sid   [16]byte
	token [32]byte
	born  time.Time
	timer *time.Timer
}

type server struct {
	cfg         serverConfig
	mu          sync.Mutex
	sessions    map[[16]byte]*srvSession
	bonds       map[[32]byte]*bondHost // «التنزيل المتوازي» (bond_net.go)
	bondTTL     time.Duration
	bondOrphans int
	ln          net.Listener   // أول عنوان (للاختبار)
	lns         []net.Listener // كل العناوين: 127.0.0.1 (Xray وHysteria2) + عنوان AmneziaWG الداخلي
	stop        chan struct{}
	stopped     bool // ماسكين mu
}

func newServer(cfg serverConfig) *server {
	return &server{cfg: cfg, sessions: map[[16]byte]*srvSession{}, bonds: map[[32]byte]*bondHost{}, bondTTL: bondTTL, bondOrphans: bondOrphans, stop: make(chan struct{})}
}

func (sv *server) start() error {
	addrs := []string{}
	for _, a := range strings.Split(sv.cfg.listen, ",") {
		if a = strings.TrimSpace(a); a != "" {
			addrs = append(addrs, a)
		}
	}
	if len(addrs) == 0 {
		return errors.New("مفيش عنوان يسمع عليه")
	}
	// أول عنوان (127.0.0.1 — Xray وHysteria2) لازم يشتغل. الباقي (عنوان AmneziaWG الداخلي) ممكن يكون لسه مش موجود
	// (الخادم لسه عامل إعادة تشغيل و awg0 ماقامش، أو awg-setup.sh بيعيد الواجهة): بدل ما keeper كله يقع،
	// بيكمّل على الأول ويحاول على الباقي كل retryEvery (2.99.42 — problems.md #92)
	ln, err := net.Listen("tcp", addrs[0])
	if err != nil {
		return err
	}
	sv.addListener(ln)
	for _, a := range addrs[1:] {
		if ln, err := net.Listen("tcp", a); err == nil {
			sv.addListener(ln)
		} else {
			sv.logf("مش قادر أسمع على %s (%v) — هحاول كل %s", a, err, sv.retryEvery())
			go sv.retryListen(a)
		}
	}
	go sv.watch()
	return nil
}

func (sv *server) retryEvery() time.Duration {
	if sv.cfg.retryEvery > 0 {
		return sv.cfg.retryEvery
	}
	return 10 * time.Second
}

func (sv *server) logf(f string, a ...any) {
	if sv.cfg.logf != nil {
		sv.cfg.logf(f, a...)
	}
}

func (sv *server) retryListen(a string) {
	t := time.NewTicker(sv.retryEvery())
	defer t.Stop()
	for {
		select {
		case <-sv.stop:
			return
		case <-t.C:
		}
		ln, err := net.Listen("tcp", a)
		if err != nil {
			continue
		}
		if !sv.addListener(ln) {
			return
		}
		sv.logf("بقيت أسمع على %s", a)
		return
	}
}

// addListener بيضيف العنوان ويبدأ يستقبل عليه — false لو الخادم اتقفل خلاص
func (sv *server) addListener(ln net.Listener) bool {
	sv.mu.Lock()
	if sv.stopped {
		sv.mu.Unlock()
		ln.Close()
		return false
	}
	if sv.ln == nil {
		sv.ln = ln
	}
	sv.lns = append(sv.lns, ln)
	sv.mu.Unlock()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go sv.carrier(c)
		}
	}()
	return true
}

func (sv *server) close() {
	close(sv.stop)
	sv.mu.Lock()
	sv.stopped = true
	for _, l := range sv.lns {
		l.Close()
	}
	all := sv.sessions
	sv.sessions = map[[16]byte]*srvSession{}
	bonds := sv.bonds
	sv.bonds = map[[32]byte]*bondHost{}
	for _, ss := range all {
		if ss.timer != nil {
			ss.timer.Stop()
		}
	}
	sv.mu.Unlock()
	for _, ss := range all {
		ss.sess.kill()
	}
	for _, b := range bonds {
		b.sess.kill()
	}
}

func (sv *server) carrier(c net.Conn) {
	if tc, ok := c.(*net.TCPConn); ok {
		tc.SetNoDelay(true)
	}
	c.SetDeadline(time.Now().Add(15 * time.Second))
	br := bufio.NewReaderSize(c, 64<<10)
	if b, err := br.Peek(1); err == nil && b[0] == bHello { // 2.99.58: جلسة على كذا طريق
		sv.bond(c, br)
		return
	}
	f, err := readFrame(br)
	if err != nil || f.typ != fHello || len(f.payload) != 49 || f.payload[0] != protoVersion {
		c.Close()
		return
	}
	var sid [16]byte
	var token [32]byte
	copy(sid[:], f.payload[1:17])
	copy(token[:], f.payload[17:49])

	sv.mu.Lock()
	var ss *srvSession
	resumed := uint64(0)
	if sid != ([16]byte{}) {
		ss = sv.sessions[sid]
		if ss == nil || subtle.ConstantTimeCompare(ss.token[:], token[:]) != 1 {
			sv.mu.Unlock()
			writeFrame(c, frame{typ: fReject})
			c.Close()
			return
		}
		resumed = 1
	} else {
		if len(sv.sessions) >= sv.cfg.maxSessions {
			sv.evictOldestLocked()
		}
		ss = sv.newSessionLocked()
	}
	if ss.timer != nil {
		ss.timer.Stop()
		ss.timer = nil
	}
	sv.mu.Unlock()

	w := make([]byte, 0, 48)
	w = append(w, ss.sid[:]...)
	w = append(w, ss.token[:]...)
	if err := writeFrame(c, frame{typ: fWelcome, seq: resumed, payload: w}); err != nil {
		c.Close()
		return
	}
	c.SetDeadline(time.Time{})
	if resumed == 1 {
		sv.cfg.logf("استُؤنفت الجلسة %x على حامل جديد (%d اتصال)", ss.sid[:4], ss.sess.count())
	} else {
		sv.cfg.logf("جلسة جديدة %x", ss.sid[:4])
	}
	ss.sess.attach(c, br)
}

func (sv *server) newSessionLocked() *srvSession {
	ss := &srvSession{born: time.Now()}
	randBytes(ss.sid[:])
	randBytes(ss.token[:])
	s := newSession(sv.cfg.lim, sv.cfg.logf)
	ss.sess = s
	s.onOpen = func(f frame) { sv.open(s, f) }
	s.onCarrierLost = func(gen int) {
		// ماسكين s.mu هنا، وsv.mu لازم يتمسك قبل s.mu (evictOldestLocked) ← في goroutine تانية.
		// لو حامل جديد وصل قبلها، expire بيتأكد إن مفيش حامل قبل ما يقفل حاجة.
		go func() {
			sv.mu.Lock()
			defer sv.mu.Unlock()
			if sv.stopped {
				return
			}
			if ss.timer != nil {
				ss.timer.Stop()
			}
			ss.timer = time.AfterFunc(sv.cfg.ttl, func() { sv.expire(ss) })
		}()
	}
	sv.sessions[ss.sid] = ss
	return ss
}

func (sv *server) expire(ss *srvSession) {
	if ss.sess.hasCarrier() {
		return
	}
	sv.mu.Lock()
	if sv.stopped || sv.sessions[ss.sid] != ss {
		sv.mu.Unlock()
		return
	}
	delete(sv.sessions, ss.sid)
	sv.mu.Unlock()
	sv.cfg.logf("انتهت الجلسة %x (لا حامل منذ %s) — أُغلق %d اتصال", ss.sid[:4], sv.cfg.ttl, ss.sess.count())
	ss.sess.kill()
}

func (sv *server) evictOldestLocked() {
	var old *srvSession
	for _, ss := range sv.sessions {
		if !ss.sess.hasCarrier() && (old == nil || ss.born.Before(old.born)) {
			old = ss
		}
	}
	if old == nil {
		for _, ss := range sv.sessions {
			if old == nil || ss.born.Before(old.born) {
				old = ss
			}
		}
	}
	if old != nil {
		delete(sv.sessions, old.sid)
		go old.sess.kill()
	}
}

// watch: حامل ساكت أكتر من idle يتقفل (الموبايل بيبعت PING كل 10 ثواني)
func (sv *server) watch() {
	t := time.NewTicker(5 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-sv.stop:
			return
		case <-t.C:
		}
		sv.bondSweep()
		sv.mu.Lock()
		list := make([]*session, 0, len(sv.sessions))
		for _, ss := range sv.sessions {
			list = append(list, ss.sess)
		}
		sv.mu.Unlock()
		for _, s := range list {
			s.mu.Lock()
			quiet := s.carrier != nil && time.Since(s.lastRx) > sv.cfg.idle
			gen := s.gen
			s.mu.Unlock()
			if quiet {
				s.dropCarrier(gen, "لا شيء من الهاتف")
			}
		}
	}
}

// open: ماسكين s.mu
func (sv *server) open(s *session, f frame) {
	if st := s.streams[f.id]; st != nil {
		if st.canSend {
			s.queue(frame{typ: fOpened, id: f.id}) // الموبايل ماوصلوش التأكيد قبل كده
		}
		return
	}
	if _, done := s.closed[f.id]; done {
		s.queue(frame{typ: fReset, id: f.id})
		return
	}
	target := string(f.payload)
	st := s.newStream(f.id, nil)
	go func() {
		conn, err := sv.dial(target)
		s.mu.Lock()
		defer s.mu.Unlock()
		if st.aborted || s.dead {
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
		st.canSend = true
		s.queue(frame{typ: fOpened, id: f.id})
		go s.pumpIn(st)
		go s.pumpOut(st)
		st.cond.Broadcast()
	}()
}

var errPrivate = errors.New("عنوان داخلي ممنوع")

func (sv *server) dial(target string) (net.Conn, error) {
	host, _, err := net.SplitHostPort(target)
	if err != nil {
		return nil, err
	}
	if !sv.cfg.allowPrivate {
		h := strings.ToLower(strings.TrimSuffix(host, "."))
		if h == "localhost" || strings.HasSuffix(h, ".localhost") {
			return nil, errPrivate
		}
		if ip := net.ParseIP(host); ip != nil && (ip.IsLoopback() || ip.IsPrivate() || ip.IsUnspecified() || ip.IsLinkLocalUnicast()) {
			return nil, errPrivate
		}
	}
	if sv.cfg.out == "direct" {
		c, err := net.DialTimeout("tcp", target, 10*time.Second)
		if err == nil {
			if tc, ok := c.(*net.TCPConn); ok {
				tc.SetKeepAlive(true)
			}
		}
		return c, err
	}
	return socksDial(sv.cfg.out, target, 10*time.Second)
}
