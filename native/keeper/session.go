package main

// الجلسة: القلب المشترك بين الموبايل والخادم.
// كل اتصال (stream) بيحتفظ باللي بعته ولسه ماجالوش ACK. لما الحامل يقع ويرجع، كل ناحية
// بتبعت تاني من آخر ACK، والناحية التانية بترمي اللي وصلها قبل كده (seq).
// فالاتصال المحلي (التطبيق ⇄ keeper) عمره ما بيتقفل بسبب وقوع الحامل.

import (
	"bufio"
	"net"
	"sync"
	"time"
)

type sessionLimits struct {
	window  int // أقصى بيانات مستنية ACK لكل اتصال
	sessCap int // أقصى بيانات مستنية ACK للجلسة كلها
}

type stream struct {
	id   uint32
	conn net.Conn // في الخادم: nil لحد ما الاتصال بالموقع ينجح
	cond *sync.Cond

	// اللي بنبعته
	sbuf     []byte // من sbase لحد آخر اللي قريناه من conn
	sbase    uint64 // seq أول بايت في sbuf (كل اللي قبله وصل)
	sent     uint64 // لحد فين بعتنا على الحامل الحالي
	canSend  bool   // الموبايل: على طول. الخادم: بعد الاتصال بالموقع
	opened   bool   // الموبايل: الخادم أكّد OPEN (لو لأ بنعيد OPEN على أي حامل جديد)
	target   string // الموبايل: عشان نعيد OPEN
	eof      bool   // التطبيق/الموقع خلص بعت
	finSent  bool
	finAcked bool

	// اللي بيوصلنا
	rnext        uint64 // أول seq لسه ماوصلش
	rq           [][]byte
	delivered    uint64 // اللي اتكتب في conn فعلاً
	peerFin      bool
	finDelivered bool
	ackDue       bool

	aborted bool
}

func (st *stream) sendEnd() uint64 { return st.sbase + uint64(len(st.sbuf)) }

func (st *stream) ackValue() uint64 {
	if st.finDelivered {
		return st.delivered + 1
	}
	return st.delivered
}

type session struct {
	mu      sync.Mutex
	sched   *sync.Cond
	streams map[uint32]*stream
	closed  map[uint32]uint64 // اتصالات خلصت: آخر ACK (عشان لو وصلتنا إعادة إرسال نرد عليها صح)
	order   []uint32          // ترتيب closed عشان نشيل القديم
	ctrl    []frame
	carrier net.Conn
	gen     int
	upSince time.Time // لحظة الحامل الحالي. التبديل المبكر بيتحسب منها، مش من آخر رد
	budget  int
	lim     sessionLimits
	lastRx  time.Time
	dead    bool
	logf    func(string, ...any)

	// بيتنادوا وهما ماسكين mu
	onOpen        func(f frame)    // الخادم بس
	onOpened      func(st *stream) // الموبايل بس
	onCarrierLost func(gen int)    // الموبايل: يعيد الاتصال، الخادم: يبدأ عدّاد انتهاء الجلسة
	onStreamGone  func(id uint32)  // للإحصاء
}

func newSession(lim sessionLimits, logf func(string, ...any)) *session {
	s := &session{
		streams: map[uint32]*stream{},
		closed:  map[uint32]uint64{},
		lim:     lim,
		logf:    logf,
	}
	s.sched = sync.NewCond(&s.mu)
	go s.writer()
	return s
}

// ── الحامل ──

// attach: حامل جديد. أي حامل قديم بيتقفل، وكل اتصال بيرجع يبعت من آخر ACK.
func (s *session) attach(c net.Conn, br *bufio.Reader) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.carrier != nil {
		s.carrier.Close()
	}
	s.gen++
	s.carrier = c
	s.upSince = time.Now()
	s.ctrl = nil
	s.lastRx = time.Now()
	for _, st := range s.streams {
		s.rewind(st)
		st.ackDue = true
		if !st.opened && st.target != "" {
			s.ctrl = append(s.ctrl, frame{typ: fOpen, id: st.id, payload: []byte(st.target)})
		}
	}
	gen := s.gen
	go s.reader(c, br, gen)
	s.sched.Broadcast()
	return gen
}

func (s *session) rewind(st *stream) {
	st.sent = st.sbase
	if !st.finAcked {
		st.finSent = false
	}
}

func (s *session) dropCarrier(gen int, why string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.gen != gen || s.carrier == nil {
		return
	}
	s.carrier.Close()
	s.carrier = nil
	s.ctrl = nil
	for _, st := range s.streams {
		s.rewind(st)
	}
	s.logf("انقطع الحامل (%s) — %d اتصال ينتظر", why, len(s.streams))
	if s.onCarrierLost != nil {
		s.onCarrierLost(gen)
	}
	s.sched.Broadcast()
}

func (s *session) hasCarrier() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.carrier != nil
}

// ── الكتابة على الحامل (goroutine واحدة للجلسة) ──

func (s *session) hasWork() bool {
	if len(s.ctrl) > 0 {
		return true
	}
	for _, st := range s.streams {
		if st.ackDue || (st.canSend && (st.sent < st.sendEnd() || (st.eof && !st.finSent && st.sent == st.sendEnd()))) {
			return true
		}
	}
	return false
}

const batchData = 128 << 10

func (s *session) writer() {
	var bw *bufio.Writer
	var bwFor net.Conn
	for {
		s.mu.Lock()
		for !s.dead && (s.carrier == nil || !s.hasWork()) {
			s.sched.Wait()
		}
		if s.dead {
			s.mu.Unlock()
			return
		}
		c, gen := s.carrier, s.gen
		batch := s.ctrl
		s.ctrl = nil
		data := 0
		for _, st := range s.streams {
			if st.ackDue {
				batch = append(batch, frame{typ: fAck, id: st.id, seq: st.ackValue()})
				st.ackDue = false
			}
			if !st.canSend {
				continue
			}
			for st.sent < st.sendEnd() && data < batchData {
				off := int(st.sent - st.sbase)
				n := min(len(st.sbuf)-off, maxPayload)
				batch = append(batch, frame{typ: fData, id: st.id, seq: st.sent, payload: st.sbuf[off : off+n]})
				st.sent += uint64(n)
				data += n
			}
			if st.eof && !st.finSent && st.sent == st.sendEnd() {
				batch = append(batch, frame{typ: fFin, id: st.id, seq: st.sendEnd()})
				st.finSent = true
			}
		}
		s.mu.Unlock()

		if bwFor != c {
			bw, bwFor = bufio.NewWriterSize(c, 64<<10), c
		}
		c.SetWriteDeadline(time.Now().Add(30 * time.Second)) // حامل «بلّاعة» (بياخد ومابيوصّلش) مايعلّقناش
		var err error
		for _, f := range batch {
			if err = writeFrame(bw, f); err != nil {
				break
			}
		}
		if err == nil {
			err = bw.Flush()
		}
		if err != nil {
			s.dropCarrier(gen, "كتابة: "+err.Error())
		}
	}
}

// ── القراءة من الحامل ──

func (s *session) reader(c net.Conn, br *bufio.Reader, gen int) {
	for {
		f, err := readFrame(br)
		if err != nil {
			s.dropCarrier(gen, "قراءة: "+err.Error())
			return
		}
		s.mu.Lock()
		if s.gen != gen {
			s.mu.Unlock()
			return
		}
		s.lastRx = time.Now()
		s.handle(f)
		s.mu.Unlock()
	}
}

func (s *session) queue(f frame) {
	s.ctrl = append(s.ctrl, f)
	s.sched.Signal()
}

// handle: ماسكين mu
func (s *session) handle(f frame) {
	switch f.typ {
	case fPing:
		s.queue(frame{typ: fPong})
		return
	case fPong:
		return
	case fOpen:
		if s.onOpen != nil {
			s.onOpen(f)
		}
		return
	}
	st := s.streams[f.id]
	if st == nil {
		// اتصال خلص عندنا: إعادة إرسال قديمة ← نأكد آخر ACK بدل ما نقفله غلط عند الناحية التانية
		if v, ok := s.closed[f.id]; ok && v > 0 && (f.typ == fData || f.typ == fFin) {
			s.queue(frame{typ: fAck, id: f.id, seq: v})
		} else if !ok && (f.typ == fData || f.typ == fFin) {
			s.queue(frame{typ: fReset, id: f.id})
		}
		return
	}
	switch f.typ {
	case fOpened:
		st.opened = true
		if s.onOpened != nil {
			s.onOpened(st)
		}
	case fData:
		end := f.seq + uint64(len(f.payload))
		if f.seq > st.rnext || end <= st.rnext {
			if end <= st.rnext {
				st.ackDue = true // وصلنا قبل كده — نأكد تاني
				s.sched.Signal()
			}
			return
		}
		b := f.payload[st.rnext-f.seq:]
		st.rq = append(st.rq, b)
		st.rnext = end
		st.cond.Broadcast()
	case fFin:
		if f.seq == st.rnext && !st.peerFin {
			st.peerFin = true
			st.cond.Broadcast()
		}
	case fAck:
		s.acked(st, f.seq)
	case fReset:
		s.abort(st, false)
	}
}

func (s *session) acked(st *stream, v uint64) {
	end := st.sendEnd()
	if st.eof && v == end+1 {
		st.finAcked = true
		v = end
	}
	if v <= st.sbase || v > end {
		s.maybeFinish(st)
		return
	}
	k := int(v - st.sbase)
	wasFull := s.budget >= s.lim.sessCap
	st.sbuf = st.sbuf[k:]
	if len(st.sbuf) == 0 {
		st.sbuf = nil
	}
	st.sbase = v
	if st.sent < v {
		st.sent = v
	}
	s.budget -= k
	st.cond.Broadcast()
	if wasFull && s.budget < s.lim.sessCap {
		for _, o := range s.streams {
			o.cond.Broadcast()
		}
	}
	s.maybeFinish(st)
}

func (s *session) maybeFinish(st *stream) {
	if !(st.finAcked && st.finDelivered) || st.aborted {
		return
	}
	st.aborted = true // خلاص — goroutines الاتصال تخرج
	if st.ackDue {
		s.ctrl = append(s.ctrl, frame{typ: fAck, id: st.id, seq: st.ackValue()})
		s.sched.Signal()
	}
	s.forget(st, st.ackValue())
	if st.conn != nil {
		st.conn.Close()
	}
}

func (s *session) forget(st *stream, final uint64) {
	delete(s.streams, st.id)
	s.budget -= len(st.sbuf)
	st.sbuf = nil
	s.closed[st.id] = final
	s.order = append(s.order, st.id)
	if len(s.order) > 8192 {
		delete(s.closed, s.order[0])
		s.order = s.order[1:]
	}
	st.cond.Broadcast()
	if s.onStreamGone != nil {
		s.onStreamGone(st.id)
	}
}

// abort: قفل غصب. لو sendReset نقول للناحية التانية.
func (s *session) abort(st *stream, sendReset bool) {
	if st.aborted {
		return
	}
	st.aborted = true
	if sendReset {
		s.queue(frame{typ: fReset, id: st.id})
	}
	s.forget(st, 0)
	if st.conn != nil {
		c := st.conn
		if u, ok := c.(interface{ unwrap() net.Conn }); ok {
			c = u.unwrap()
		}
		if tc, ok := c.(*net.TCPConn); ok {
			tc.SetLinger(0) // RST للتطبيق، زي ما كان بيحصل من غير keeper
		}
		st.conn.Close()
	}
}

// ── الاتصال المحلي (التطبيق في الموبايل، الموقع في الخادم) ──

func (s *session) newStream(id uint32, conn net.Conn) *stream {
	st := &stream{id: id, conn: conn}
	st.cond = sync.NewCond(&s.mu)
	s.streams[id] = st
	return st
}

// pumpIn: من conn للجلسة
func (s *session) pumpIn(st *stream) {
	buf := make([]byte, maxPayload)
	for {
		n, err := st.conn.Read(buf)
		s.mu.Lock()
		if n > 0 {
			for !st.aborted && !s.dead && (len(st.sbuf) >= s.lim.window || s.budget >= s.lim.sessCap) {
				st.cond.Wait()
			}
			if st.aborted || s.dead {
				s.mu.Unlock()
				return
			}
			st.sbuf = append(st.sbuf, buf[:n]...)
			s.budget += n
			s.sched.Signal()
		}
		if err != nil {
			if !st.aborted {
				if isEOF(err) {
					st.eof = true
					s.sched.Signal()
				} else {
					s.abort(st, true)
				}
			}
			s.mu.Unlock()
			return
		}
		s.mu.Unlock()
	}
}

// pumpOut: من الجلسة لـ conn
func (s *session) pumpOut(st *stream) {
	for {
		s.mu.Lock()
		for len(st.rq) == 0 && !(st.peerFin && !st.finDelivered) && !st.aborted && !s.dead {
			st.cond.Wait()
		}
		if st.aborted || s.dead {
			s.mu.Unlock()
			return
		}
		if len(st.rq) > 0 {
			b := st.rq[0]
			st.rq = st.rq[1:]
			s.mu.Unlock()
			_, err := st.conn.Write(b)
			s.mu.Lock()
			if err != nil {
				s.abort(st, true)
				s.mu.Unlock()
				return
			}
			st.delivered += uint64(len(b))
			st.ackDue = true
			s.sched.Signal()
			s.mu.Unlock()
			continue
		}
		st.finDelivered = true
		s.mu.Unlock()
		closeWrite(st.conn)
		s.mu.Lock()
		st.ackDue = true
		s.sched.Signal()
		s.maybeFinish(st)
		s.mu.Unlock()
		return
	}
}

// kill: الجلسة خلصت (انتهت مدتها أو الخادم رفضها) — كل الاتصالات تتقفل
func (s *session) kill() {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.dead {
		return
	}
	for _, st := range s.streams {
		s.abort(st, false)
	}
	s.dead = true
	if s.carrier != nil {
		s.carrier.Close()
		s.carrier = nil
	}
	s.sched.Broadcast()
}

func (s *session) count() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.streams)
}
