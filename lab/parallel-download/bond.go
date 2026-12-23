// نموذج «التنزيل المتوازي»: اتصال التطبيق الواحد بيتقسّم قطع على كذا طريق، والناحية التانية بترتّبها.
//   bond server <listen>            bond client <listen> <target> <socks1,socks2,…>
package main

import (
	"bufio"; "crypto/rand"; "encoding/binary"; "fmt"; "io"; "log"; "net"; "os"; "sort"; "strings"; "sync"; "time"
	"net/http"; _ "net/http/pprof"
)

const (
	tData = iota; tFin; tAck; tCack; tPing; tPong; tRst
	hdr = 21; chunk = 16 << 10; window = 6 << 20; minCwnd = 64 << 10; maxCwnd = 8 << 20
)
var noSched = os.Getenv("NOSCHED") != "" // للمقارنة: كل طريق فاضي ياخد اللي عليه الدور من غير حساب مين هيوصّل الأول
var noDup = os.Getenv("NODUP") != ""
var floor = func() float64 { var f float64; fmt.Sscan(os.Getenv("FLOOR"), &f); return f * 1e6 / 8 }() // الطريق المدفوع (اسمه فيه $) يكمّل لحد الرقم ده بس. 0 = يجمع على طول

type seg struct{ st *stream; off uint64; n int; fin, lost bool; c *carrier; at, due time.Time; tries int }
type stream struct {
	id uint32; conn net.Conn; s *session
	sbuf []byte; sbase, sent, peerWin uint64; eof, finSent bool; segs []*seg   // إرسال
	rnext, consumed, lastAck uint64; ooo map[uint64][]byte; oooFin map[uint64]bool; rq [][]byte; rfin, dead bool
	hdr []byte; opened bool
}
type mark struct{ upto, ackedAt uint64; at, ackT time.Time; limited bool }
type rs struct{ t time.Time; r float64 }
type carrier struct {
	s *session; name string; c net.Conn; ctl []frame; dead bool
	sent, acked, rcvd, rcvdAck uint64; marks []mark; ackT, lastRecv time.Time
	minrtt, srtt time.Duration; rates []rs; rate, peak float64; flat int; full bool; roundEnd uint64
	tx, dup, seen uint64; seenT time.Time; slow, paid bool
}
type frame struct{ t byte; id uint32; off, aux uint64; data []byte }
type session struct {
	mu sync.Mutex; cond *sync.Cond; cs []*carrier; sts map[uint32]*stream; order []uint32; rr int; closed map[uint32]bool
	next uint32; client bool; kill bool; freeRate, tok float64; tokT, busyT, freeSeen time.Time; freeAck uint64
}

func newSession(client bool) *session {
	s := &session{sts: map[uint32]*stream{}, closed: map[uint32]bool{}, client: client}; s.cond = sync.NewCond(&s.mu)
	go func() { for { time.Sleep(15 * time.Millisecond); s.mu.Lock(); if s.kill { s.mu.Unlock(); return }; s.tick(); s.cond.Broadcast(); s.mu.Unlock() } }()
	return s
}
func (s *session) tick() {
	now := time.Now(); var latest time.Time
	// سرعة الطرق المجانية فعلاً في آخر ثلت ثانية، ورصيد الطريق المدفوع = الناقص عن الحد
	var ack uint64; alive := false; for _, c := range s.cs { if !c.paid { ack += c.acked; if now.Sub(c.lastRecv) < 700*time.Millisecond { alive = true } } }
	if d := now.Sub(s.freeSeen); d > 300*time.Millisecond { if ack >= s.freeAck { s.freeRate = float64(ack-s.freeAck) / d.Seconds() }; s.freeAck, s.freeSeen = ack, now }
	if s.backlog() == 0 { s.busyT = now }
	if d := now.Sub(s.tokT).Seconds(); d > 0 { need := floor - s.freeRate; if !alive { need = 1e9 }; if need > 0 && now.Sub(s.busyT) > 400*time.Millisecond { s.tok += need * min(d, .1); if m := need*.25 + 32<<10; s.tok > m { s.tok = m } } else { s.tok = 0 }; s.tokT = now }
	for _, c := range s.cs { if c.lastRecv.After(latest) { latest = c.lastRecv } }
	for _, c := range append([]*carrier(nil), s.cs...) {
		if d := now.Sub(c.seenT); d > 500*time.Millisecond { got := float64(c.acked-c.seen) / d.Seconds()
			if c.seen > 0 && c.rate > 0 && got < c.rate/4 && float64(c.sent-c.acked) > c.rate*c.minrtt.Seconds()/2 && now.Sub(c.ackT) < 5*time.Second { c.rates = []rs{{now, got + 2000}}; c.rate = got + 2000; c.full = true; c.slow = true }
			c.seen, c.seenT = c.acked, now }
		q := now.Sub(c.lastRecv); lim := 4 * c.srtt; if lim < time.Second { lim = time.Second }
		if q > lim/2 && (len(c.marks) == 0 || q > lim) && len(c.ctl) == 0 { c.ctl = append(c.ctl, frame{t: tPing}) }
		if q > 2*lim && latest.After(c.lastRecv.Add(lim)) || c.sent > c.acked && q > lim && latest.After(c.lastRecv.Add(lim/2)) { s.drop(c, "ساكت") }
	}
}
func (s *session) drop(c *carrier, why string) {
	if c.dead { return }
	c.dead = true; c.c.Close(); log.Printf("- %s: %s", c.name, why)
	for i, x := range s.cs { if x == c { s.cs = append(s.cs[:i:i], s.cs[i+1:]...); break } }
	for _, st := range s.sts { for _, g := range st.segs { if g.c == c { g.lost = true } }; s.ctlBest(frame{t: tAck, id: st.id, off: st.rnext, aux: st.consumed + window}) }
	s.cond.Broadcast()
}
func (c *carrier) estRate() float64 { if c.rate > 0 { return c.rate }; r := c.minrtt.Seconds(); if r <= 0 { r = .2 }; return minCwnd / r }
func (c *carrier) cwnd() uint64 {
	g := 2.0; if c.full { g = 1.5 }
	w := uint64(g*c.rate*c.minrtt.Seconds()) + 32<<10; if w < minCwnd && !c.full { w = minCwnd }; if w > maxCwnd { w = maxCwnd }; return w
}
func (c *carrier) eta(extra int) float64 { return c.minrtt.Seconds()/2 + (float64(c.sent-c.acked)+float64(extra))/c.estRate() }
func (s *session) ctlBest(f frame) {
	var b *carrier; for _, c := range s.cs { if b == nil || c.eta(0) < b.eta(0) { b = c } }
	if b != nil { b.ctl = append(b.ctl, f) }
}
func (s *session) backlog() (n int) { for _, st := range s.sts { n += int(st.sbase + uint64(len(st.sbuf)) - st.sent) }; return }

// اللي الطريق ده يبعته دلوقتي. nil = يستنى
func (s *session) pick(c *carrier) (g *seg, data []byte) {
	if c.sent-c.acked >= c.cwnd() { return }
	if c.paid && floor > 0 { if s.tok <= 0 { return }; defer func() { if g != nil { s.tok -= float64(g.n) } }() }
	mk := func(st *stream, g *seg) (*seg, []byte) { g.c = c; g.at = time.Now(); g.lost = false; e := c.eta(g.n) + c.minrtt.Seconds()/2; g.due = g.at.Add(time.Duration((1.5*e + .1) * 1e9)); return g, append([]byte(nil), st.sbuf[g.off-st.sbase:g.off-st.sbase+uint64(g.n)]...) }
	for _, st := range s.sts { for _, g := range st.segs { if g.lost { g.tries++; c.dup += uint64(g.n); return mk(st, g) } } }
	B := s.backlog(); ok := true
	if !noSched && B > 0 { me := c.eta(min(chunk, B)); for _, o := range s.cs { if o != c && (!o.paid || floor == 0) && !c.paid && me > o.eta(B)+.005 && o.eta(0) < me { ok = false; break } } }
	if ok { for i := range s.order {
		st := s.sts[s.order[(s.rr+i)%len(s.order)]]; av := st.sbase + uint64(len(st.sbuf)) - st.sent
		if st.sent >= st.peerWin { av = 0 } else if w := st.peerWin - st.sent; av > w { av = w }
		if av > chunk { av = chunk }
		fin := st.eof && st.sent+av == st.sbase+uint64(len(st.sbuf)) && !st.finSent
		if av == 0 && !fin { continue }
		s.rr = (s.rr + i + 1) % len(s.order)
		g := &seg{st: st, off: st.sent, n: int(av), fin: fin}; st.sent += av; if fin { st.finSent = true }
		st.segs = append(st.segs, g); return mk(st, g)
	} }
	// مفيش جديد ليه: القطعة اللي واقف عليها الترتيب لو اتأخرت على طريق تاني
	if !noDup { now := time.Now(); for _, st := range s.sts { for k, g := range st.segs { if k > 256 { break }
		if g.c != c && g.tries < 4 && now.After(g.due) && !c.slow { g.tries++; c.dup += uint64(g.n); return mk(st, g) } } } }
	return nil, nil
}
func put(w io.Writer, f frame) error {
	var h [hdr + 4]byte; h[0] = f.t; binary.BigEndian.PutUint32(h[1:], f.id); binary.BigEndian.PutUint64(h[5:], f.off); binary.BigEndian.PutUint64(h[13:], f.aux); binary.BigEndian.PutUint32(h[21:], uint32(len(f.data)))
	if _, e := w.Write(h[:]); e != nil { return e }; _, e := w.Write(f.data); return e
}
func get(r io.Reader) (f frame, e error) {
	var h [hdr + 4]byte; if _, e = io.ReadFull(r, h[:]); e != nil { return }
	f = frame{t: h[0], id: binary.BigEndian.Uint32(h[1:]), off: binary.BigEndian.Uint64(h[5:]), aux: binary.BigEndian.Uint64(h[13:])}
	n := binary.BigEndian.Uint32(h[21:]); if n > 1<<17 { return f, fmt.Errorf("big") }; if n > 0 { f.data = make([]byte, n); _, e = io.ReadFull(r, f.data) }; return
}
func (s *session) attach(name string, conn net.Conn, br *bufio.Reader, rtt time.Duration) {
	c := &carrier{s: s, paid: strings.Contains(name, "$"), name: name, c: conn, lastRecv: time.Now(), ackT: time.Now(), minrtt: rtt, srtt: rtt}
	s.mu.Lock(); s.cs = append(s.cs, c); for _, st := range s.sts { c.ctl = append(c.ctl, frame{t: tAck, id: st.id, off: st.rnext, aux: st.consumed + window}) }; s.cond.Broadcast(); s.mu.Unlock(); log.Printf("+ %s (%v)", name, rtt.Round(time.Millisecond))
	go func() { // كاتب
		w := bufio.NewWriterSize(conn, 64<<10)
		for {
			s.mu.Lock(); var fs []frame
			for {
				if c.dead { s.mu.Unlock(); return }
				fs, c.ctl = c.ctl, nil
				if c.rcvd > c.rcvdAck { c.rcvdAck = c.rcvd; fs = append(fs, frame{t: tCack, off: c.rcvd}) }
				if g, d := s.pick(c); g != nil {
					t := byte(tData); if g.fin { t = tFin }
					fs = append(fs, frame{t: t, id: g.st.id, off: g.off, data: d}); c.sent += uint64(len(d)) + hdr; c.tx += uint64(len(d))
					c.marks = append(c.marks, mark{c.sent, c.acked, time.Now(), c.ackT, false})
				} else if len(c.marks) > 0 && c.sent-c.acked < c.cwnd() { c.marks[len(c.marks)-1].limited = true }
				if len(fs) > 0 { break }
				if w.Buffered() > 0 { break }
				s.cond.Wait()
			}
			s.mu.Unlock()
			var e error; for _, f := range fs { if e = put(w, f); e != nil { break } }
			if e == nil && (len(fs) == 0 || w.Buffered() > 32<<10 || fs[len(fs)-1].t > tFin) { e = w.Flush() }
			if e != nil { s.mu.Lock(); s.drop(c, e.Error()); s.mu.Unlock(); return }
		}
	}()
	for { // قارئ
		f, e := get(br); s.mu.Lock()
		if e != nil { s.drop(c, "اتقفل"); s.mu.Unlock(); return }
		c.lastRecv = time.Now(); s.handle(c, f); s.cond.Broadcast(); s.mu.Unlock()
	}
}
func (s *session) handle(c *carrier, f frame) {
	switch f.t {
	case tPing: c.ctl = append(c.ctl, frame{t: tPong})
	case tCack:
		now := time.Now(); if f.off <= c.acked { return }
		c.acked = f.off; var m *mark
		for len(c.marks) > 0 && c.marks[0].upto <= c.acked { x := c.marks[0]; m = &x; c.marks = c.marks[1:] }
		if m != nil {
			r := now.Sub(m.at); if r < c.minrtt || c.minrtt == 0 { c.minrtt = r }; c.srtt = (7*c.srtt + r) / 8
			if d := now.Sub(m.ackT).Seconds(); d > 0 && m.upto > m.ackedAt {
				v := float64(c.acked-m.ackedAt) / d
				if !m.limited || v > c.rate { c.rates = append(c.rates, rs{now, v}); keep := 10 * c.minrtt; if keep < 1500*time.Millisecond { keep = 1500 * time.Millisecond }; c.slow = false
					for len(c.rates) > 1 && now.Sub(c.rates[0].t) > keep { c.rates = c.rates[1:] }
					c.rate = 0; for _, x := range c.rates { if x.r > c.rate { c.rate = x.r } } }
			}
			if c.acked >= c.roundEnd { c.roundEnd = c.sent; if !m.limited { if c.rate > 1.2*c.peak { c.peak = c.rate; c.flat = 0 } else if c.flat++; c.flat >= 3 { c.full = true } } }
		}
		c.ackT = now
	case tData, tFin:
		c.rcvd += uint64(len(f.data)) + hdr
		st := s.sts[f.id]
		if st == nil { if s.client || s.closed[f.id] { return }; st = s.newStream(f.id, nil) }
		if f.off+uint64(len(f.data)) < st.rnext || f.off < st.rnext || st.rfin { return }
		if _, dup := st.ooo[f.off]; !dup { st.ooo[f.off] = f.data; if f.t == tFin { st.oooFin[f.off] = true } }
		for { d, ok := st.ooo[st.rnext]; if !ok { break }; o := st.rnext; delete(st.ooo, o); st.rnext += uint64(len(d)); if len(d) > 0 { st.rq = append(st.rq, d) }; if st.oooFin[o] { st.rfin = true; st.rnext++; break } }
		if st.rnext-st.lastAck >= 64<<10 || st.rfin { st.lastAck = st.rnext; s.ctlBest(frame{t: tAck, id: st.id, off: st.rnext, aux: st.consumed + window}) }
		if !st.opened && !s.client { s.open(st) }
	case tAck:
		st := s.sts[f.id]; if st == nil { return }
		if f.aux > st.peerWin { st.peerWin = f.aux }
		for len(st.segs) > 0 { g := st.segs[0]; end := g.off + uint64(g.n); if g.fin { end++ }; if f.off < end { break }
			if g.n > 0 { st.sbuf = st.sbuf[g.n:]; st.sbase += uint64(g.n) }; st.segs = st.segs[1:] }
		s.finish(st)
	case tRst: if st := s.sts[f.id]; st != nil { s.forget(st) }
	}
}
func (s *session) finish(st *stream) { if st.finSent && len(st.segs) == 0 && st.rfin && len(st.rq) == 0 { s.forget(st) } }
func (s *session) forget(st *stream) {
	st.dead = true; s.closed[st.id] = true; delete(s.sts, st.id); for i, x := range s.order { if x == st.id { s.order = append(s.order[:i:i], s.order[i+1:]...); break } }
	if s.rr >= len(s.order) { s.rr = 0 }; if st.conn != nil { st.conn.Close() }; s.cond.Broadcast()
}
func (s *session) reset(st *stream) { if !st.dead { for _, c := range s.cs { c.ctl = append(c.ctl, frame{t: tRst, id: st.id}) }; s.forget(st) } }
func (s *session) newStream(id uint32, conn net.Conn) *stream {
	st := &stream{id: id, conn: conn, s: s, ooo: map[uint64][]byte{}, oooFin: map[uint64]bool{}, peerWin: window}; s.sts[id] = st; s.order = append(s.order, id); return st
}
func (s *session) open(st *stream) { // أول بايتات = العنوان
	for len(st.rq) > 0 && (len(st.hdr) == 0 || len(st.hdr) < 1+int(st.hdr[0])) { st.hdr = append(st.hdr, st.rq[0]...); st.rq = st.rq[1:] }
	if len(st.hdr) == 0 || len(st.hdr) < 1+int(st.hdr[0]) { return }
	n := 1 + int(st.hdr[0]); target := string(st.hdr[1:n]); if len(st.hdr) > n { st.rq = append([][]byte{st.hdr[n:]}, st.rq...) }; st.opened = true; st.consumed = uint64(n)
	go func() { conn, e := net.DialTimeout("tcp", target, 10*time.Second); s.mu.Lock(); if e != nil || st.dead { if e == nil { conn.Close() }; s.reset(st); s.mu.Unlock(); return }; st.conn = conn; s.mu.Unlock(); go s.in(st); s.out(st) }()
}
func (s *session) in(st *stream) { // من التطبيق/الموقع ← للطرق
	b := make([]byte, 64<<10)
	for {
		s.mu.Lock(); for len(st.sbuf) >= window && !st.dead { s.cond.Wait() }; if st.dead { s.mu.Unlock(); return }; s.mu.Unlock()
		n, e := st.conn.Read(b); s.mu.Lock(); st.sbuf = append(st.sbuf, b[:n]...)
		if e != nil { st.eof = true; if e != io.EOF { s.reset(st) } }
		s.cond.Broadcast(); s.mu.Unlock(); if e != nil { return }
	}
}
func (s *session) out(st *stream) {
	for {
		s.mu.Lock(); for len(st.rq) == 0 && !st.rfin && !st.dead { s.cond.Wait() }
		if len(st.rq) == 0 { if !st.dead { if t, ok := st.conn.(*net.TCPConn); ok { t.CloseWrite() }; s.finish(st) }; s.mu.Unlock(); return }
		q := st.rq; st.rq = nil; s.mu.Unlock()
		for _, d := range q { if _, e := st.conn.Write(d); e != nil { s.mu.Lock(); s.reset(st); s.mu.Unlock(); return }
			s.mu.Lock(); old := st.consumed; st.consumed += uint64(len(d)); if old/(256<<10) != st.consumed/(256<<10) { s.ctlBest(frame{t: tAck, id: st.id, off: st.rnext, aux: st.consumed + window}); s.cond.Broadcast() }; s.mu.Unlock() }
	}
}
func socks(c net.Conn) (string, error) {
	b := make([]byte, 262); if _, e := io.ReadFull(c, b[:2]); e != nil { return "", e }; io.ReadFull(c, b[:b[1]]); c.Write([]byte{5, 0})
	if _, e := io.ReadFull(c, b[:4]); e != nil { return "", e }; var h string
	switch b[3] { case 1: io.ReadFull(c, b[:4]); h = net.IP(b[:4]).String(); case 3: io.ReadFull(c, b[:1]); n := b[0]; io.ReadFull(c, b[:n]); h = string(b[:n]); default: return "", io.EOF }
	io.ReadFull(c, b[:2]); c.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0}); return fmt.Sprintf("%s:%d", h, binary.BigEndian.Uint16(b)), nil
}
func via(p, target string) (net.Conn, error) {
	c, e := net.DialTimeout("tcp", p, 3*time.Second); if e != nil { return nil, e }
	h, ps, _ := net.SplitHostPort(target); var port int; fmt.Sscan(ps, &port); m := append([]byte{5, 1, 0, 5, 1, 0, 3, byte(len(h))}, h...); m = append(m, byte(port>>8), byte(port))
	c.SetDeadline(time.Now().Add(8 * time.Second)); c.Write(m); b := make([]byte, 12); if _, e = io.ReadFull(c, b); e != nil || b[3] != 0 { c.Close(); return nil, fmt.Errorf("socks %v %v", e, b[:4]) }; return c, nil
}
func (s *session) stats() string {
	s.mu.Lock(); defer s.mu.Unlock(); o := []string{}
	for _, c := range s.cs { o = append(o, fmt.Sprintf("%s: tx=%.1fMB dup=%.1fMB rate=%.1fMbps minrtt=%dms srtt=%dms infl=%dK", c.name, float64(c.tx)/1e6, float64(c.dup)/1e6, c.rate*8/1e6, c.minrtt.Milliseconds(), c.srtt.Milliseconds(), (c.sent-c.acked)>>10)) }
	sort.Strings(o); return strings.Join(o, "\n") + "\n"
}
func main() {
	log.SetFlags(log.Lmicroseconds); ln, e := net.Listen("tcp", os.Args[2]); if e != nil { log.Fatal(e) }
	if os.Args[1] == "server" {
		var mu sync.Mutex; all := map[string]*session{}
		http.HandleFunc("/stats", func(w http.ResponseWriter, _ *http.Request) { mu.Lock(); defer mu.Unlock(); for _, s := range all { io.WriteString(w, s.stats()+"\n") } }); go http.ListenAndServe("127.0.0.1:7099", nil)
		for { c, e := ln.Accept(); if e != nil { return }; go func() {
			br := bufio.NewReaderSize(c, 64<<10); f, e := get(br); if e != nil || len(f.data) < 17 { c.Close(); return }
			t0 := time.Now(); put(c, frame{t: tPong}); if _, e = get(br); e != nil { c.Close(); return }; rtt := time.Since(t0)
			id := string(f.data[:16]); mu.Lock(); s := all[id]; if s == nil { s = newSession(false); all[id] = s }; mu.Unlock(); s.attach(string(f.data[16:]), c, br, rtt)
		}() }
	}
	s := newSession(true); id := make([]byte, 16); rand.Read(id)
	for i, p := range strings.Split(os.Args[4], ",") { go func() { for { c, e := via(strings.TrimSuffix(p, "$"), os.Args[3]); if e != nil { time.Sleep(time.Second); continue }
		br := bufio.NewReaderSize(c, 64<<10); c.SetDeadline(time.Now().Add(8 * time.Second)); name := fmt.Sprint("w", i+1); if strings.HasSuffix(p, "$") { name += "$" }; put(c, frame{t: tPing, data: append(id[:16:16], name...)}); t0 := time.Now()
		if _, e = get(br); e != nil { c.Close(); time.Sleep(time.Second); continue }; rtt := time.Since(t0); put(c, frame{t: tPong}); c.SetDeadline(time.Time{}); s.attach(name, c, br, rtt); time.Sleep(500 * time.Millisecond) } }() }
	go func() { http.HandleFunc("/stats", func(w http.ResponseWriter, _ *http.Request) { io.WriteString(w, s.stats()) }); http.ListenAndServe("127.0.0.1:7098", nil) }()
	for { c, e := ln.Accept(); if e != nil { return }; go func() { t, e := socks(c); if e != nil { c.Close(); return }
		s.mu.Lock(); s.next++; st := s.newStream(s.next, c); st.opened = true; st.sbuf = append([]byte{byte(len(t))}, t...); s.cond.Broadcast(); s.mu.Unlock(); go s.in(st); s.out(st) }() }
}
