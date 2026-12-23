package main

// «التنزيل المتوازي» (2.99.58، problems.md #118): جلسة واحدة على كذا طريق في نفس الوقت.
// كل اتصال بيتقطّع قطع مترقّمة، وكل قطعة بتمشي على الطريق اللي هيوصّلها الأول، والناحية التانية بترتّبهم.
//
// كل طريق = اتصال TCP عبر محرّك (سليم ومترتّب لوحده)، فـ CACK «وصلني كام بايت على الطريق ده» كفاية عشان نعرف
// أنهي قطع وصلت. طريق مات ← القطع اللي مااتأكدتش بتتبعت على غيره. قطعة اتأخرت عن ميعادها ← نسخة على طريق تاني.
// نفس الكود للموبايل والخادم. الرسايل على منفذ keeper نفسه (أول بايت بيفرّق — bHello مش من أنواع proto.go).

import (
	"bufio"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"sync"
	"time"
)

const (
	bHello   byte = 0xB1 // موبايل ← خادم: [نسخة 1][جلسة 32]، id = أعلام، off = حد الداتا (بايت/ث)، aux = الباقي من باقة اليوم
	bWelcome byte = 0xB2 // aux=1: الجلسة كمّلت
	bReject  byte = 0xB3 // الموبايل بيكمّل جلسة الخادم مايعرفهاش (اتعمله restart)
	bOpen    byte = 0xB4 // payload = "host:port"
	bData    byte = 0xB5 // off = مكان أول بايت في الاتصال
	bFin     byte = 0xB6 // off = آخر الاتصال من الناحية دي
	bWin     byte = 0xB7 // aux = مسموح تبعت لحد هنا
	bRst     byte = 0xB8
	bCack    byte = 0xB9 // off = كام بايت وصل على الطريق ده
	bPing    byte = 0xBA
	bPong    byte = 0xBB

	bondVersion = 1
	bondHdr     = 25
	bondChunk   = 16 << 10
	bondMaxLen  = 64 << 10
	bondWin0    = 512 << 10 // أول نافذة لكل اتصال (الناحيتين عارفينها)
	bondCwndMin = 64 << 10
	bondCwndMax = 8 << 20

	flagPaid   = 1 // داتا الموبايل: بتشتغل لما الواي فاي يقلّ عن الحد بس
	flagResume = 2 // الجلسة كان ليها طريق قبل كده
)

type bframe struct {
	t        byte
	id       uint32
	off, aux uint64
	data     []byte
}

func writeBond(w io.Writer, f bframe) error {
	var h [bondHdr]byte
	h[0] = f.t
	binary.BigEndian.PutUint32(h[1:], f.id)
	binary.BigEndian.PutUint64(h[5:], f.off)
	binary.BigEndian.PutUint64(h[13:], f.aux)
	binary.BigEndian.PutUint32(h[21:], uint32(len(f.data)))
	if _, err := w.Write(h[:]); err != nil || len(f.data) == 0 {
		return err
	}
	_, err := w.Write(f.data)
	return err
}

func readBond(r io.Reader) (bframe, error) {
	var h [bondHdr]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return bframe{}, err
	}
	f := bframe{t: h[0], id: binary.BigEndian.Uint32(h[1:]), off: binary.BigEndian.Uint64(h[5:]), aux: binary.BigEndian.Uint64(h[13:])}
	n := binary.BigEndian.Uint32(h[21:])
	if n > bondMaxLen || f.t < bHello || f.t > bPong {
		return bframe{}, errBadFrame
	}
	if n > 0 {
		f.data = make([]byte, n)
		if _, err := io.ReadFull(r, f.data); err != nil {
			return bframe{}, err
		}
	}
	return f, nil
}

// ── الأنواع ──

// bseg: رسالة لازم توصل (بيانات، فتح، قفل، نافذة) — بتفضل في الذاكرة لحد ما طريق يأكّدها
type bseg struct {
	f       bframe
	st      *bstream // nil لو الاتصال خلص (RST)
	way     *bway    // آخر طريق اتبعتت عليه
	due     time.Time
	tries   int
	done    bool
	waiting bool // في طابور late أو lost
}

type mark struct {
	g       *bseg
	from    uint64
	upto    uint64 // sent بعدها
	acked   uint64 // acked ساعة الإرسال
	at      time.Time
	ackT    time.Time
	limited bool // مفيش كفاية بيانات تملا الطريق ← السرعة المقاسة مش سرعته
}

type rateAt struct {
	t time.Time
	r float64
}

type bway struct {
	s     *bondSession
	name  string
	c     net.Conn
	paid  bool
	kick  chan struct{}
	ctl   []bframe // CACK/PING/PONG: من غير تأكيد
	dead  bool
	since time.Time

	sent, acked   uint64
	rcvd, rcvdAck uint64
	waste         uint64 // من acked: نسخ وصلت بعد أختها
	marks         []mark
	ackT          time.Time // آخر تأكيد وصل
	lastRecv      time.Time
	lastSend      time.Time
	pingAt        time.Time // مستنيين PONG من إمتى (صفر = لأ)

	minrtt, srtt time.Duration
	rates        []rateAt
	rate, peak   float64 // بايت/ث
	flat         int
	full         bool // وصلنا لسرعته (خلصت البداية)
	roundEnd     uint64
	slow         bool // نزل فجأة: مايتبعتش عليه نسخ إنقاذ
	seen         uint64
	seenT        time.Time

	rx, tx, dup uint64 // للعرض
}

type bstream struct {
	id     uint32
	s      *bondSession
	conn   net.Conn // في الخادم: nil لحد ما الموقع يرد
	cond   *sync.Cond
	target string

	// اللي بنبعته
	pend     [][]byte
	pendN    int
	counted  int // نصيبه من readyN
	flyN     int // بايتات اتبعتت ولسه مااتأكدتش
	segs     int // رسايل لسه مااتأكدتش
	off      uint64
	peerWin  uint64
	eof      bool
	finSent  bool
	queued   bool
	shutdown bool // الاتصال خلص

	// اللي بيوصلنا
	rnext    uint64
	ooo      map[uint64][]byte
	finAt    uint64
	hasFin   bool
	rq       [][]byte
	consumed uint64
	rwin     uint64
	winSent  uint64
	winT     time.Time
	actT     time.Time
	outDone  bool
	dialing  bool
}

type bondLimits struct {
	winMax uint64 // أكبر نافذة استقبال لاتصال واحد
	winAll uint64 // مجموع اللي زاد عن النافذة الأولى في الجلسة كلها
	hold   int    // أكبر بيانات ماسكينها للإرسال في الجلسة كلها
}

type bondSession struct {
	mu      sync.Mutex
	client  bool
	lim     bondLimits
	logf    func(string, ...any)
	ways    []*bway
	streams map[uint32]*bstream
	closed  map[uint32]struct{}
	order   []uint32

	hot, bulk  []*bstream // جاهزين يبعتوا: أول 128 كيلو من أي اتصال بتسبق التنزيلات الكبيرة
	lost, late []*bseg
	readyN     int // بايتات الاتصالات اللي في الطابور (جاهزة تتبعت دلوقتي)
	held       int // pend + fly
	winExtra   uint64
	dead       bool
	wake       chan struct{}
	noWay      time.Time // من إمتى مفيش طريق (صفر = فيه)
	wall       time.Time
	dataAt     time.Time
	wokeAt     time.Time
	swept      time.Time

	// الداتا
	floor    float64 // بايت/ث: الداتا بتكمّل لحد كده بس. صفر = بتجمع على طول
	budget   uint64  // باقي باقة اليوم (رفع + تنزيل على الطريق المدفوع)
	paidUsed uint64
	freeRate float64
	freeAck  uint64
	freeSeen time.Time
	tok      float64
	tokT     time.Time
	calmT    time.Time // آخر مرة ماكانش فيه حاجة مستنية

	onWake func()            // الموبايل كان نايم
	onOpen func(st *bstream) // الخادم: ماسكين mu
	onDown func(w *bway, why string)
}

func newBondSession(client bool, lim bondLimits, logf func(string, ...any)) *bondSession {
	now := time.Now()
	s := &bondSession{client: client, lim: lim, logf: logf, streams: map[uint32]*bstream{}, closed: map[uint32]struct{}{},
		wake: make(chan struct{}, 1), noWay: now, wall: now.Round(0), calmT: now, tokT: now, freeSeen: now, dataAt: now}
	return s // اللي بينده بيظبطها وبعدين go s.loop()
}

func poke(c chan struct{}) {
	select {
	case c <- struct{}{}:
	default:
	}
}

// ── الساعة: كل 15 ملي وفيه شغل، وكل 5 ثواني وهو ساكت (البطارية) ──

func (s *bondSession) loop() {
	for {
		s.mu.Lock()
		if s.dead {
			s.mu.Unlock()
			return
		}
		busy := s.tick(time.Now())
		s.mu.Unlock()
		if busy {
			time.Sleep(15 * time.Millisecond)
			continue
		}
		t := time.NewTimer(5 * time.Second)
		select {
		case <-s.wake:
		case <-t.C:
		}
		t.Stop()
	}
}

func (s *bondSession) tick(now time.Time) bool {
	s.sleepCheck(now)
	var latest time.Time
	var ack uint64
	busy := len(s.lost) > 0 || len(s.late) > 0 || len(s.hot)+len(s.bulk) > 0
	alive := false
	for _, w := range s.ways {
		if w.lastRecv.After(latest) {
			latest = w.lastRecv
		}
		if !w.paid {
			ack += w.acked - w.waste
			alive = alive || now.Sub(w.lastRecv) < 700*time.Millisecond
		}
	}
	// سرعة الواي فاي الفعلية، ورصيد الداتا = الناقص عن الحد
	if d := now.Sub(s.freeSeen); d > 300*time.Millisecond {
		if ack >= s.freeAck {
			s.freeRate = float64(ack-s.freeAck) / d.Seconds()
		}
		s.freeAck, s.freeSeen = ack, now
	}
	if len(s.hot)+len(s.bulk)+len(s.lost)+len(s.late) == 0 {
		s.calmT = now
	}
	need := s.floor - s.freeRate
	if !alive {
		need = 1e9
	}
	wait := 400 * time.Millisecond
	if alive { // الواي فاي بيرد: نديله فرصة يبدأ قبل ما نصرف من الداتا
		wait = 700 * time.Millisecond
	}
	if need > 0 && now.Sub(s.calmT) > wait {
		s.tok = min(s.tok+need*min(now.Sub(s.tokT).Seconds(), .1), min(need*.25, 1<<20)+32<<10)
	} else {
		s.tok = 0
	}
	s.tokT = now

	for _, w := range append([]*bway(nil), s.ways...) {
		if d := now.Sub(w.seenT); d > 500*time.Millisecond {
			got := float64(w.acked-w.seen) / d.Seconds()
			// هبوط مفاجئ (اتخنق ومااتقفلش): نصدّق السرعة الجديدة فوراً بدل ما نفضل نبعت على القديمة
			if w.seen > 0 && w.rate > 0 && got < w.rate/4 && float64(w.sent-w.acked) > w.rate*w.minrtt.Seconds()/2 && now.Sub(w.ackT) < 5*time.Second {
				w.rate = got + 2000
				w.rates = []rateAt{{now, w.rate}}
				w.full, w.slow = true, true
			}
			w.seen, w.seenT = w.acked, now
		}
		// مستنيين منه رد من إمتى؟
		var exp time.Time
		if len(w.marks) > 0 {
			exp = w.marks[0].at
		}
		if !w.pingAt.IsZero() && (exp.IsZero() || w.pingAt.Before(exp)) {
			exp = w.pingAt
		}
		if !exp.IsZero() {
			busy = true
			if w.lastRecv.After(exp) {
				exp = w.lastRecv
			}
			q, lim := now.Sub(exp), min(max(4*w.srtt, time.Second), 3*time.Second)
			hard := max(4*time.Second, 2*lim)
			if !s.wokeAt.IsZero() && now.Sub(s.wokeAt) < 10*time.Second {
				hard = 2 * time.Second // لسه صاحي من النوم: غالباً كلهم ماتوا، مانستناش
			}
			if q > lim/2 { // نسأل الكل: هو بس اللي ساكت ولا الشبكة كلها؟
				for _, o := range s.ways {
					o.ping(now)
				}
			}
			if q > lim && latest.After(w.lastRecv.Add(lim/2)) && now.Sub(latest) < lim || q > hard {
				s.drop(w, "لا رد")
				continue
			}
			for i := range w.marks {
				if i > 256 {
					break
				}
				if g := w.marks[i].g; !g.done && !g.waiting && g.way == w && g.tries < 4 && now.After(g.due) {
					g.waiting = true
					s.late = append(s.late, g)
				}
			}
		}
		idle := 25 * time.Second
		if len(s.streams) == 0 {
			idle = 45 * time.Second // أقل من مهلة Cloudflare (100 ث)
		}
		if s.client && now.Sub(w.lastSend) > idle && now.Sub(w.lastRecv) > idle {
			w.ping(now)
		}
		if w.rcvd > w.rcvdAck {
			busy = true
		}
	}
	if now.Sub(s.swept) > 10*time.Second {
		s.swept = now
		for _, st := range s.streams {
			if st.finSent && now.Sub(st.actT) > 2*time.Minute { // التطبيق قفل من زمان والموقع ساكت
				s.abort(st, true)
			}
		}
	}
	if busy {
		for _, w := range s.ways {
			poke(w.kick)
		}
	}
	return busy
}

// sleepCheck: الموبايل كان نايم (الساعة العادية اتحركت وساعة Go وقفت) ← نتأكد إن الطرق لسه عايشة
func (s *bondSession) sleepCheck(now time.Time) {
	wall := now.Round(0)
	if s.client && wall.Sub(s.wall) > 8*time.Second {
		s.woke(now)
		if s.onWake != nil {
			go s.onWake()
		}
	}
	s.wall = wall
}

// woke: صحينا أو الشبكة رجعت — نسأل كل الطرق دلوقتي، واللي مايردّش بسرعة يتفتح من جديد. ماسكين mu
func (s *bondSession) woke(now time.Time) {
	s.wokeAt = now
	for _, w := range s.ways {
		w.pingAt = time.Time{}
		w.ping(now)
	}
}

func (w *bway) ping(now time.Time) {
	if w.dead || !w.pingAt.IsZero() {
		return
	}
	w.pingAt = now
	w.ctl = append(w.ctl, bframe{t: bPing})
	poke(w.kick)
	poke(w.s.wake)
}

// ── الطرق ──

func (w *bway) est() float64 {
	if w.rate > 0 {
		return w.rate
	}
	return bondCwndMin / max(w.minrtt.Seconds(), .02)
}

func (w *bway) cwnd() uint64 {
	g := 2.0
	if w.full {
		g = 1.5
	}
	c := uint64(g*w.rate*w.minrtt.Seconds()) + 32<<10
	if c < bondCwndMin && !w.full {
		c = bondCwndMin
	}
	return min(c, bondCwndMax)
}

// eta: لو الطريق ده أخد extra بايت كمان، آخرهم يوصل بعد كام ثانية
func (w *bway) eta(extra int, now time.Time) float64 {
	e := w.minrtt.Seconds()/2 + (float64(w.sent-w.acked)+float64(extra))/w.est()
	if len(w.marks) > 0 { // مستنيين تأكيد أكتر من المعتاد: غالباً بيموت، مانستناهوش
		t := w.marks[0].at
		if w.ackT.After(t) {
			t = w.ackT
		}
		if q := now.Sub(t); q > w.srtt*3/2+60*time.Millisecond {
			e += q.Seconds()
		}
	}
	return e
}

// attach: طريق جديد دخل الجلسة. بيرجع لما الطريق يموت
func (s *bondSession) attach(name string, conn net.Conn, br *bufio.Reader, rtt time.Duration, paid bool) {
	now := time.Now()
	w := &bway{s: s, name: name, c: conn, paid: paid, kick: make(chan struct{}, 1), since: now, ackT: now, lastRecv: now, lastSend: now, seenT: now,
		minrtt: max(rtt, time.Millisecond), srtt: max(rtt, time.Millisecond)}
	s.mu.Lock()
	if s.dead {
		s.mu.Unlock()
		conn.Close()
		return
	}
	s.ways = append(s.ways, w)
	s.noWay = time.Time{}
	s.mu.Unlock()
	poke(s.wake)
	go w.writer()
	for {
		f, err := readBond(br)
		s.mu.Lock()
		if err != nil {
			why := "أُغلق"
			if !errors.Is(err, io.EOF) && !w.dead {
				why = err.Error()
			}
			s.drop(w, why)
			s.mu.Unlock()
			return
		}
		if w.dead {
			s.mu.Unlock()
			return
		}
		s.handle(w, f)
		s.mu.Unlock()
	}
}

func (s *bondSession) drop(w *bway, why string) {
	if w.dead {
		return
	}
	w.dead = true
	w.c.Close()
	poke(w.kick)
	for i, x := range s.ways {
		if x == w {
			s.ways = append(s.ways[:i:i], s.ways[i+1:]...)
			break
		}
	}
	keep := s.late[:0]
	for _, g := range s.late {
		if g.way != w {
			keep = append(keep, g)
		}
	}
	s.late = keep
	for _, m := range w.marks {
		if g := m.g; !g.done && g.way == w {
			g.waiting = true
			s.lost = append(s.lost, g)
		}
	}
	w.marks = nil
	if len(s.ways) == 0 {
		s.noWay = time.Now()
	}
	for _, o := range s.ways {
		poke(o.kick)
	}
	poke(s.wake)
	if s.onDown != nil {
		s.onDown(w, why)
	}
}

func (s *bondSession) up() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.ways)
}

func (w *bway) writer() {
	s := w.s
	bw := bufio.NewWriterSize(w.c, 64<<10)
	for {
		s.mu.Lock()
		if w.dead {
			s.mu.Unlock()
			return
		}
		now := time.Now()
		out := w.ctl
		w.ctl = nil
		if w.rcvd > w.rcvdAck && (w.rcvd-w.rcvdAck >= 32<<10 || len(out) > 0 || now.Sub(w.lastSend) >= 10*time.Millisecond) {
			w.rcvdAck = w.rcvd
			out = append(out, bframe{t: bCack, off: w.rcvd})
		}
		if g := s.pick(w, now); g != nil {
			n := uint64(len(g.f.data)) + bondHdr
			from := w.sent
			w.sent += n
			w.tx += n
			w.marks = append(w.marks, mark{g: g, from: from, upto: w.sent, acked: w.acked, at: now, ackT: w.ackT})
			out = append(out, g.f)
		} else if len(w.marks) > 0 && w.sent-w.acked < w.cwnd() {
			w.marks[len(w.marks)-1].limited = true
		}
		if len(out) > 0 {
			w.lastSend = now
		}
		s.mu.Unlock()
		var err error
		for _, f := range out {
			if err = writeBond(bw, f); err != nil {
				break
			}
		}
		if err == nil && len(out) == 0 && bw.Buffered() > 0 {
			err = bw.Flush()
			if err == nil {
				continue
			}
		}
		if err != nil {
			s.mu.Lock()
			s.drop(w, "كتابة: "+err.Error())
			s.mu.Unlock()
			return
		}
		if len(out) == 0 {
			<-w.kick
		}
	}
}

// pick: اللي الطريق ده يبعته دلوقتي. nil = يستنى (ماسكين mu)
func (s *bondSession) pick(w *bway, now time.Time) *bseg {
	if w.sent-w.acked >= w.cwnd() {
		return nil
	}
	if w.paid && (s.floor > 0 && s.tok <= 0 || s.paidUsed >= s.budget) {
		return nil
	}
	if w.slow {
		for _, o := range s.ways {
			if o != w && !o.slow && !o.paid { // فيه أسلم منه: ياخد الجديد بس، والضايع والمتأخر لغيره
				if g := s.fresh(w, now); g != nil {
					return s.take(w, g, now)
				}
				return nil
			}
		}
	}
	for len(s.lost) > 0 {
		g := s.lost[0]
		s.lost = s.lost[1:]
		if g.done || g.st != nil && g.st.shutdown && g.f.t != bRst {
			g.waiting = false
			continue
		}
		g.tries++
		w.dup += uint64(len(g.f.data))
		return s.take(w, g, now)
	}
	if w.paid { // الداتا رصيدها محدود: القطعة المتأخرة على الواي فاي هي اللي موقّفة الاتصال، فقبل الجديد
		if g := s.rescue(w); g != nil {
			return s.take(w, g, now)
		}
	}
	if g := s.fresh(w, now); g != nil {
		return s.take(w, g, now)
	}
	if g := s.rescue(w); g != nil {
		return s.take(w, g, now)
	}
	return nil
}

// rescue: قطعة اتأخرت على طريق تاني ← نسخة منها على ده
func (s *bondSession) rescue(w *bway) *bseg {
	for i := 0; i < len(s.late); i++ {
		g := s.late[i]
		if g.done {
			g.waiting = false
			s.late = append(s.late[:i], s.late[i+1:]...)
			i--
			continue
		}
		if g.way == w {
			continue
		}
		s.late = append(s.late[:i], s.late[i+1:]...)
		g.tries++
		w.dup += uint64(len(g.f.data))
		return g
	}
	return nil
}

func (s *bondSession) take(w *bway, g *bseg, now time.Time) *bseg {
	g.way = w
	g.waiting = false
	n := len(g.f.data) + bondHdr
	e := w.eta(n, now) + w.minrtt.Seconds()/2
	g.due = now.Add(time.Duration((1.5*e + .1) * 1e9))
	if w.paid {
		s.tok -= float64(n)
		s.paidUsed += uint64(n)
	}
	return g
}

// fresh: قطعة جديدة — إلا لو طريق تاني هيوصّل كل اللي مستني قبل ما الطريق ده يوصّلها
func (s *bondSession) fresh(w *bway, now time.Time) *bseg {
	if len(s.hot)+len(s.bulk) == 0 {
		return nil
	}
	if b := s.readyN; b > 0 && !w.paid {
		me := w.eta(min(bondChunk, b), now)
		for _, o := range s.ways {
			if o != w && (!o.paid || s.floor == 0) && o.eta(0, now) < me && me > o.eta(b, now)+.005 {
				return nil
			}
		}
	}
	return s.next(now)
}

// next: القطعة الجديدة اللي عليها الدور
func (s *bondSession) next(now time.Time) *bseg {
	for {
		var st *bstream
		if len(s.hot) > 0 {
			st, s.hot = s.hot[0], s.hot[1:]
		} else if len(s.bulk) > 0 {
			st, s.bulk = s.bulk[0], s.bulk[1:]
		} else {
			return nil
		}
		s.unqueue(st)
		if !st.ready() {
			continue
		}
		var g *bseg
		if len(st.pend) > 0 {
			b := st.pend[0]
			if room := st.peerWin - st.off; uint64(len(b)) > room {
				st.pend[0] = b[room:]
				b = b[:room:room]
			} else {
				st.pend[0] = nil
				st.pend = st.pend[1:]
			}
			g = &bseg{st: st, f: bframe{t: bData, id: st.id, off: st.off, data: b}}
			st.off += uint64(len(b))
			st.pendN -= len(b)
			st.flyN += len(b)
			st.cond.Broadcast()
		} else {
			st.finSent, st.actT = true, now
			g = &bseg{st: st, f: bframe{t: bFin, id: st.id, off: st.off}}
		}
		st.segs++
		s.enqueue(st)
		return g
	}
}

func (st *bstream) ready() bool {
	return !st.shutdown && (len(st.pend) > 0 && st.off < st.peerWin || len(st.pend) == 0 && st.eof && !st.finSent)
}

func (s *bondSession) enqueue(st *bstream) {
	if st.queued || !st.ready() {
		return
	}
	st.queued = true
	st.counted = st.pendN
	s.readyN += st.counted
	if st.off < 128<<10 || len(st.pend) == 0 {
		s.hot = append(s.hot, st)
	} else {
		s.bulk = append(s.bulk, st)
	}
}

func (s *bondSession) unqueue(st *bstream) {
	st.queued = false
	s.readyN -= st.counted
	st.counted = 0
}

// send: رسالة صغيرة لازم توصل (فتح، نافذة، RST) — قبل أي بيانات
func (s *bondSession) send(st *bstream, f bframe) {
	g := &bseg{st: st, f: f, waiting: true}
	if st != nil {
		st.segs++
	}
	s.lost = append(s.lost, g)
	g.tries = -1
	s.stir()
}

// stir: فيه حاجة جديدة تتبعت
func (s *bondSession) stir() {
	now := time.Now()
	if s.client && now.Sub(s.dataAt) > 15*time.Second { // كانت ساكتة: طريق ممكن يكون مات من غير ما نعرف
		for _, w := range s.ways {
			w.ping(now)
		}
	}
	s.dataAt = now
	for _, w := range s.ways {
		poke(w.kick)
	}
	poke(s.wake)
}

func (s *bondSession) segDone(g *bseg) {
	if g.done {
		return
	}
	g.done = true
	st := g.st
	if st == nil || st.shutdown {
		return
	}
	st.segs--
	if g.f.t == bData {
		st.flyN -= len(g.f.data)
		s.held -= len(g.f.data)
		st.cond.Broadcast()
	}
	g.f.data = nil
	s.finish(st)
}

func (s *bondSession) handle(w *bway, f bframe) {
	now := time.Now()
	w.lastRecv = now
	w.pingAt = time.Time{}
	switch f.t {
	case bPing:
		w.ctl = append(w.ctl, bframe{t: bPong})
		poke(w.kick)
		return
	case bPong:
		return
	case bCack:
		s.cack(w, f.off, now)
		return
	case bOpen, bData, bFin, bWin, bRst:
	default:
		return
	}
	n := uint64(len(f.data)) + bondHdr
	w.rcvd += n
	w.rx += n
	if w.paid {
		s.paidUsed += n
	}
	if w.rcvd-w.rcvdAck >= 32<<10 {
		poke(w.kick)
	}
	poke(s.wake) // الساعة بتبعت التأكيد لو مفيش حاجة تانية رايحة
	st := s.streams[f.id]
	if st == nil {
		if _, old := s.closed[f.id]; old || s.client || f.t == bWin || f.t == bRst {
			if !old && s.client && f.t != bRst { // الخادم فاكر اتصال إحنا نسيناه
				s.forgetID(f.id)
				s.send(nil, bframe{t: bRst, id: f.id})
			}
			return
		}
		if len(s.streams) >= 4096 {
			s.send(nil, bframe{t: bRst, id: f.id})
			return
		}
		st = s.newStream(f.id, nil)
	}
	switch f.t {
	case bOpen:
		if !st.dialing {
			st.dialing = true
			st.target = string(f.data)
			if s.onOpen != nil {
				s.onOpen(st)
			}
		}
	case bWin:
		if f.aux > st.peerWin {
			st.peerWin = f.aux
			s.enqueue(st)
			s.stir()
		}
	case bRst:
		s.abort(st, false)
	case bData, bFin:
		s.dataAt, st.actT = now, now
		if f.t == bFin {
			st.hasFin, st.finAt = true, f.off
		} else if end := f.off + uint64(len(f.data)); end > st.rnext && len(f.data) > 0 {
			if f.off > st.rnext {
				if old, ok := st.ooo[f.off]; !ok || len(old) < len(f.data) {
					st.ooo[f.off] = f.data
				}
			} else {
				st.push(f.data[st.rnext-f.off:])
			}
			for len(st.ooo) > 0 {
				d, ok := st.ooo[st.rnext]
				if !ok {
					break
				}
				delete(st.ooo, st.rnext)
				st.push(d)
			}
		}
		st.cond.Broadcast()
	}
}

func (st *bstream) push(b []byte) {
	st.rq = append(st.rq, b)
	st.rnext += uint64(len(b))
}

// cack: تأكيد بعدد البايتات اللي وصلت على الطريق + قياس سرعته (بطريقة BBR)
func (s *bondSession) cack(w *bway, off uint64, now time.Time) {
	if off <= w.acked || off > w.sent {
		return
	}
	w.acked = off
	i := 0
	for i < len(w.marks) && w.marks[i].upto <= off {
		if g := w.marks[i].g; g.done { // وصلت قبل كده من طريق تاني: مش سرعة مفيدة
			w.waste += w.marks[i].upto - w.marks[i].from
		}
		s.segDone(w.marks[i].g)
		i++
	}
	if i > 0 {
		m := w.marks[i-1]
		w.marks = w.marks[i:]
		r := max(now.Sub(m.at), time.Millisecond)
		w.minrtt = min(w.minrtt, r)
		w.srtt = (7*w.srtt + r) / 8
		if d := now.Sub(m.ackT).Seconds(); d > 0 && m.upto > m.acked {
			v := float64(w.acked-m.acked) / d
			if !m.limited || v > w.rate {
				w.slow = false
				w.rates = append(w.rates, rateAt{now, v})
				keep := max(10*w.minrtt, 1500*time.Millisecond)
				for len(w.rates) > 1 && now.Sub(w.rates[0].t) > keep {
					w.rates = w.rates[1:]
				}
				w.rate = 0
				for _, x := range w.rates {
					w.rate = max(w.rate, x.r)
				}
			}
		}
		if w.acked >= w.roundEnd {
			w.roundEnd = w.sent
			if !m.limited {
				if w.rate > 1.2*w.peak {
					w.peak, w.flat = w.rate, 0
				} else if w.flat++; w.flat >= 3 {
					w.full = true
				}
			}
		}
	}
	w.ackT = now
	poke(w.kick)
}

// ── الاتصالات ──

func (s *bondSession) newStream(id uint32, conn net.Conn) *bstream {
	st := &bstream{id: id, s: s, conn: conn, peerWin: bondWin0, rwin: bondWin0, winSent: bondWin0, ooo: map[uint64][]byte{}, winT: time.Now(), actT: time.Now()}
	st.cond = sync.NewCond(&s.mu)
	s.streams[id] = st
	return st
}

func (s *bondSession) forgetID(id uint32) {
	s.closed[id] = struct{}{}
	s.order = append(s.order, id)
	if len(s.order) > 8192 {
		delete(s.closed, s.order[0])
		s.order = s.order[1:]
	}
}

// finish: الناحيتين خلصوا بعت واستلام ← الاتصال يتقفل عادي
func (s *bondSession) finish(st *bstream) {
	if st.finSent && st.segs == 0 && st.outDone && !st.shutdown {
		s.forget(st)
	}
}

func (s *bondSession) forget(st *bstream) {
	st.shutdown = true
	s.unqueue(st)
	s.held -= st.pendN + st.flyN
	s.winExtra -= st.rwin - bondWin0
	st.pend, st.rq, st.ooo, st.pendN, st.flyN = nil, nil, nil, 0, 0
	delete(s.streams, st.id)
	s.forgetID(st.id)
	if st.conn != nil {
		st.conn.Close()
	}
	st.cond.Broadcast()
}

func (s *bondSession) abort(st *bstream, tell bool) {
	if st.shutdown {
		return
	}
	if st.conn != nil {
		c := st.conn
		if u, ok := c.(interface{ unwrap() net.Conn }); ok {
			c = u.unwrap()
		}
		if tc, ok := c.(*net.TCPConn); ok {
			tc.SetLinger(0)
		}
	}
	s.forget(st)
	if tell {
		s.send(nil, bframe{t: bRst, id: st.id})
	}
}

// in: من التطبيق (أو الموقع) للجلسة
func (s *bondSession) in(st *bstream) {
	for {
		b := make([]byte, bondChunk)
		n, err := st.conn.Read(b)
		s.mu.Lock()
		if st.shutdown || s.dead {
			s.mu.Unlock()
			return
		}
		if n > 0 {
			if n < bondChunk/4 { // رسالة صغيرة مانمسكش لها 16 كيلو
				b = append([]byte(nil), b[:n]...)
			}
			st.pend = append(st.pend, b[:n:n])
			st.pendN += n
			s.held += n
			if st.queued {
				st.counted += n
				s.readyN += n
			}
			s.enqueue(st)
			s.stir()
		}
		if err != nil {
			if isEOF(err) {
				st.eof = true
				s.enqueue(st)
				s.stir()
			} else {
				s.abort(st, true)
			}
			s.mu.Unlock()
			return
		}
		for !st.shutdown && !s.dead && (st.pendN >= 256<<10 || s.held >= s.lim.hold && st.pendN > 0) {
			st.cond.Wait()
		}
		s.mu.Unlock()
	}
}

// out: من الجلسة للتطبيق (أو الموقع)
func (s *bondSession) out(st *bstream) {
	for {
		s.mu.Lock()
		for len(st.rq) == 0 && !(st.hasFin && st.rnext >= st.finAt) && !st.shutdown && !s.dead {
			st.cond.Wait()
		}
		if st.shutdown || s.dead {
			s.mu.Unlock()
			return
		}
		if len(st.rq) == 0 {
			s.mu.Unlock()
			closeWrite(st.conn)
			s.mu.Lock()
			st.outDone = true
			s.finish(st)
			s.mu.Unlock()
			return
		}
		q := st.rq
		st.rq = nil
		s.mu.Unlock()
		bufs := net.Buffers(q)
		n, err := bufs.WriteTo(st.conn)
		s.mu.Lock()
		if err != nil {
			s.abort(st, true)
			s.mu.Unlock()
			return
		}
		st.consumed += uint64(n)
		s.window(st)
		s.mu.Unlock()
	}
}

// window: نسمح بالمزيد، والنافذة بتكبر لوحدها لو التطبيق بياكلها أسرع من رحلتين
func (s *bondSession) window(st *bstream) {
	if st.shutdown || st.hasFin || st.winSent-st.consumed > st.rwin*3/4 {
		return
	}
	now := time.Now()
	rtt := 50 * time.Millisecond
	for _, w := range s.ways {
		rtt = max(rtt, w.srtt)
	}
	if now.Sub(st.winT) < 3*rtt && st.rwin < s.lim.winMax && s.winExtra+st.rwin <= s.lim.winAll {
		s.winExtra += st.rwin
		st.rwin *= 2
	}
	st.winT = now
	st.winSent = st.consumed + st.rwin
	s.send(st, bframe{t: bWin, id: st.id, aux: st.winSent})
}

func (s *bondSession) kill() {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.dead {
		return
	}
	s.dead = true
	for _, w := range append([]*bway(nil), s.ways...) {
		w.dead = true
		w.c.Close()
		poke(w.kick)
	}
	s.ways, s.lost, s.late, s.hot, s.bulk = nil, nil, nil, nil, nil
	for _, st := range s.streams {
		s.abort(st, false)
	}
	poke(s.wake)
}
