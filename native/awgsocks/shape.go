package main

// «الترزي» (2.99.52، problems.md #102): شكل حزم AmneziaWG على قد الحجب — من غير أي تغيير على الخادم.
//
// التطبيق بيكتب الشكل كتعليق في أول ملف الإعداد، فأي تطبيق AmneziaWG تاني بيتجاهله:
//
//	#shape cut=1
//
// cut  = أقصى عدد حزم من كل منفذ مصدر. لشبكة بتعدّي أول حزمة (أو أول كام حزمة) بس من كل اتصال UDP (فودافون
// 2026-12-20، problems.md #79). الخادم بيرد على آخر منفذ وصلته منه حزمة سليمة، فمش محتاج تغيير.
// لو فيه مكان (cut أكبر من عدد حزم I)، كل منفذ جديد بيبدأ بحزمة I1، فالشبكة تصنّفه زي أول اتصال بالظبط.
// burst = رصيد منافذ بتتفتح من غير انتظار (صفحة كاملة)، وrate = كام منفذ جديد في الثانية بعد ما الرصيد يخلص (300 و10 ← مش أكتر من 900 في أي دقيقة). المشغّل بيدّي كل خط عدد محدود من المنافذ، ولو خلصوا
// باقي تطبيقات الموبايل بتقف. عشان كده الحزم بتستنى دورها في fairTun قبل التشفير: دور لكل اتصال، والتأكيدات بتتجمّع.

import (
	"encoding/binary"
	"fmt"
	"math/rand/v2"
	"net"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
)

type shape struct {
	cut, rate int
	burst     int
	decoys    int // عدد حزم I اللي بتبدأ كل منفذ (fit)
	idleLen   int // طول إشارة «أنا لسه هنا» — الخادم مابيردّش عليها، فالسكوت بعدها عادي
}

const (
	portBurst = 200                    // رصيد المنافذ: صفحة كاملة أو صورة من غير انتظار
	maxOpen   = 400                    // أقصى منافذ مفتوحة مع بعض (حد الملفات لكل عملية على أندرويد غالباً 1024)
	linger    = 3 * time.Second        // المنفذ القديم بيستنى الردود المدة دي من بعد آخر حزمة وصلته
	silence   = 3 * time.Second        // بعتنا ومفيش أي رد المدة دي ← الشبكة قفلت المنفذ، فنفتح غيره من غير ما الاتصال يقع
	stall     = 800 * time.Millisecond // TCP جوه النفق بيعيد نفس الحزمة بعد سكوت المدة دي ← نفس الكلام
	ackMerge  = 5 * time.Millisecond   // التأكيد بيستنى لحظة: غالباً فيه بيانات طالعة وراه بتشيله معاها
	ackHold   = 40 * time.Millisecond  // تأكيد واحد بالكتير لكل اتصال كل المدة دي — وبتزيد لحد ackSlow كل ما رصيد المنافذ يقل
	ackSlow   = 100 * time.Millisecond
)

func parseShape(line string) (shape, error) {
	s := shape{rate: 10, burst: 300}
	for _, f := range strings.Fields(line) {
		k, v, _ := strings.Cut(f, "=")
		n, err := strconv.Atoi(v)
		if err != nil || n < 0 || n > 1000 {
			return s, fmt.Errorf("shape غلط: %s", f)
		}
		switch k {
		case "cut":
			s.cut = n
		case "rate":
			s.rate = max(n, 1)
		case "burst":
			s.burst = max(n, 1)
		}
	}
	return s, nil
}

// fit بيشيل من إعداد المحرّك حزم التمويه اللي مالهاش مكان قبل رسالة المصافحة في نفس المنفذ. الخادم مابيستناش أي حزمة منهم.
func (s *shape) fit(iface string) string {
	if s.cut == 0 {
		return iface
	}
	jc, lines := 0, strings.SplitAfter(iface, "\n")
	s.idleLen = device.MessageKeepaliveSize
	for _, l := range lines {
		k, v, _ := strings.Cut(strings.TrimSpace(l), "=")
		n, _ := strconv.Atoi(v)
		switch {
		case isDecoy(l):
			s.decoys++
		case k == "jc":
			jc = n
		case k == "s4":
			s.idleLen += n
		}
	}
	if s.decoys >= s.cut {
		s.decoys = 0
	}
	var out strings.Builder
	for _, l := range lines {
		if s.decoys == 0 && isDecoy(l) || (s.decoys == 0 || s.decoys+jc >= s.cut) && strings.HasPrefix(l, "jc=") {
			continue
		}
		out.WriteString(l)
	}
	return out.String()
}

func isDecoy(l string) bool {
	return len(l) > 2 && l[0] == 'i' && l[1] >= '1' && l[1] <= '5' && l[2] == '='
}

// perPort = كام حزمة بيانات في كل منفذ
func (s shape) perPort() int { return s.cut - s.decoys }

func (s shape) wrap(d tun.Device) (tun.Device, conn.Bind) {
	if s.cut == 0 {
		return d, conn.NewDefaultBind()
	}
	b := newCutBind(s)
	return newFairTun(d, s, b.stuck), b
}

// ───────────────────────── منفذ مصدر جديد كل cut حزمة ─────────────────────────

type packet struct {
	b  *[2048]byte
	n  int
	ep conn.Endpoint
}

var packets = sync.Pool{New: func() any { return new([2048]byte) }}

type outgoing struct {
	p *net.UDPConn
	b []byte
}

type cutBind struct {
	conn.Bind // ParseEndpoint بس
	shape

	tx     sync.Mutex // حد واحد بيبعت في نفس اللحظة. الترتيب: tx ثم mu
	out    []outgoing
	mu     sync.Mutex
	in     chan packet
	done   chan struct{}
	ports  []*net.UDPConn // آخر واحد هو الحالي
	sent   int            // حزم خرجت من المنفذ الحالي
	opened int            // عدد المنافذ من الأول
	born   time.Time      // امتى اتفتح المنفذ الحالي
	asked  time.Time      // أول حزمة طلعت من بعد آخر رد
	decoy  [][]byte
	heard  func(*net.UDPConn) // -shapes: وصل رد على المنفذ ده
	next   int                // المنفذ المحلي الجاي: بنلف على المدى كله من غير تكرار، عشان الشبكة ماتفتكرش المنفذ من مرة فاتت
	step   int
}

const portBase, portSpan = 10007, 49999 // عدد أولي، فأي خطوة بتلف على المدى كله

func newCutBind(s shape) *cutBind {
	return &cutBind{Bind: conn.NewDefaultBind(), shape: s, next: rand.IntN(portSpan), step: 1 + rand.IntN(portSpan-1)}
}

func (c *cutBind) Open(uint16) ([]conn.ReceiveFunc, uint16, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.done != nil {
		return nil, 0, conn.ErrBindAlreadyOpen
	}
	in, done := make(chan packet, 1024), make(chan struct{})
	c.in, c.done = in, done
	return []conn.ReceiveFunc{func(bufs [][]byte, sizes []int, eps []conn.Endpoint) (int, error) {
		var p packet
		select {
		case <-done:
			return 0, net.ErrClosed
		case p = <-in:
		}
		for n := 0; ; {
			sizes[n], eps[n] = copy(bufs[n], p.b[:p.n]), p.ep
			packets.Put(p.b)
			if n++; n == len(bufs) {
				return n, nil
			}
			select {
			case p = <-in:
			default:
				return n, nil
			}
		}
	}}, 1, nil
}

func (c *cutBind) Close() error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.done == nil {
		return nil
	}
	close(c.done)
	for _, p := range c.ports {
		p.Close()
	}
	c.done, c.ports = nil, nil
	return nil
}

func (c *cutBind) SetMark(uint32) error { return nil }
func (c *cutBind) BatchSize() int       { return conn.IdealBatchSize }

// Send بيختار المنفذ لكل حزمة والقفل ممسوك، وبيكتب من غيره: Write بيستنى لو مخزن الإرسال مليان، وread محتاج القفل لكل حزمة
// داخلة — فكان رفع مالي الخط بيوقّف التنزيل. tx بيخلّي الترتيب جوه المنفذ زي ما هو (I1 الأول).
func (c *cutBind) Send(bufs [][]byte, ep conn.Endpoint) error {
	c.tx.Lock()
	defer c.tx.Unlock()
	c.out = c.out[:0]
	err := c.plan(bufs, ep)
	for _, o := range c.out {
		o.p.Write(o.b) // ICMP refused أو شبكة واقعة مش سبب نوقف: TCP والمصافحة بيعيدوا لوحدهم
	}
	clear(c.out)
	return err
}

func (c *cutBind) plan(bufs [][]byte, ep conn.Endpoint) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.done == nil {
		return net.ErrClosed
	}
	put := func(b []byte) {
		c.out = append(c.out, outgoing{c.ports[len(c.ports)-1], b})
		c.sent++
	}
	now := time.Now()
	hello := len(bufs) > 1 // مصافحة: I ثم junk ثم الرسالة نفسها — دايماً في منفذ جديد
	if hello && c.decoys > 0 && len(bufs) > c.decoys {
		c.decoy = bufs[:c.decoys] // المحرّك بيعمل نسخة جديدة كل مصافحة، فمش محتاجين ننسخ
	}
	for i, b := range bufs {
		quiet := !c.asked.IsZero() && now.Sub(c.asked) > silence
		if len(c.ports) == 0 || c.sent >= c.cut || quiet || hello && i == 0 {
			if err := c.open(ep); err != nil && len(c.ports) == 0 {
				return err // لو فيه منفذ قديم (مثلاً حد الملفات خلص) بنكمّل عليه
			}
			c.asked = time.Time{}
			if !hello {
				for _, d := range c.decoy {
					put(d)
				}
			}
		}
		put(b)
		if c.asked.IsZero() && len(b) > c.idleLen {
			c.asked = now
		}
	}
	return nil
}

// stuck: المنفذ الحالي غالباً اتقفل — الحزمة الجاية من منفذ جديد (مرة في الثانية بالكتير)
func (c *cutBind) stuck() {
	c.mu.Lock()
	if time.Since(c.born) > time.Second {
		c.sent = c.cut
	}
	c.mu.Unlock()
}

// write للقياس (-shapes) بس: كام حزمة صغيرة، والقفل ممسوك
func (c *cutBind) write(bufs ...[]byte) {
	for _, b := range bufs {
		c.ports[len(c.ports)-1].Write(b) // ICMP refused أو شبكة واقعة مش سبب نوقف: TCP والمصافحة بيعيدوا لوحدهم
		c.sent++
	}
}

// open بيفتح منفذ جديد والقديم بيستنى ردوده وبعدين يتقفل — والقفل ممسوك
func (c *cutBind) open(ep conn.Endpoint) error {
	to, err := net.ResolveUDPAddr("udp", ep.DstToString())
	if err != nil {
		return err
	}
	var p *net.UDPConn
	for range 8 { // منفذ مستخدم من تطبيق تاني ← اللي بعده
		c.next = (c.next + c.step) % portSpan
		if p, err = net.DialUDP("udp", &net.UDPAddr{Port: portBase + c.next}, to); err == nil {
			break
		}
	}
	if err != nil {
		return err
	}
	p.SetReadBuffer(1 << 20)
	if n := len(c.ports); n > 0 {
		c.ports[n-1].SetReadDeadline(time.Now().Add(linger))
	}
	c.ports, c.sent = append(c.ports, p), 0
	if len(c.ports) > maxOpen {
		c.ports[0].Close()
		c.ports = c.ports[1:]
	}
	c.born = time.Now()
	c.opened++
	go c.read(p, ep, c.in, c.done)
	return nil
}

func (c *cutBind) read(p *net.UDPConn, ep conn.Endpoint, in chan packet, done chan struct{}) {
	defer p.Close()
	for errs := 0; ; {
		b := packets.Get().(*[2048]byte)
		n, err := p.Read(b[:])
		c.mu.Lock()
		current := len(c.ports) > 0 && c.ports[len(c.ports)-1] == p
		if err != nil {
			packets.Put(b)
			ne, ok := err.(net.Error)
			if errs++; current && errs < 100 && !(ok && ne.Timeout()) && c.done == done { // ICMP refused مثلاً — المنفذ الحالي بيفضل
				c.mu.Unlock()
				continue
			}
			for i, x := range c.ports {
				if x == p {
					c.ports = append(c.ports[:i:i], c.ports[i+1:]...)
					break
				}
			}
			if current {
				c.sent = c.cut
			}
			c.mu.Unlock()
			return
		}
		c.asked = time.Time{}
		if c.heard != nil {
			c.heard(p)
		}
		if !current { // الخادم لسه بيرد هنا
			p.SetReadDeadline(time.Now().Add(linger))
		}
		c.mu.Unlock()
		select {
		case in <- packet{b, n, ep}:
		case <-done:
			return
		}
	}
}

// ───────────────────────── دور لكل اتصال، على قد المنافذ المسموحة ─────────────────────────

type flow [13]byte // العناوين والمنافذ والبروتوكول

type line struct {
	q       [][]byte
	ack     bool      // آخر حزمة في الطابور تأكيد من غير بيانات — اللي بعدها بتاخد مكانها
	due     time.Time // امتى التأكيد يطلع
	lastAck time.Time
	next    uint32    // رقم البايت الجاي في TCP
	sentAt  time.Time // آخر مرة طلعت بيانات
}

type fairTun struct {
	tun.Device
	rate, burst float64 // بالحزم
	room        int     // أقصى طابور لكل اتصال
	stuck       func()

	mu     sync.Mutex
	flows  map[flow]*line
	ring   []*line // اللي عندهم حزم، بالدور
	tokens float64
	last   time.Time
	closed bool
	wake   chan struct{}
	once   sync.Once
}

func newFairTun(d tun.Device, s shape, stuck func()) *fairTun {
	n := s.perPort()
	return &fairTun{Device: d, stuck: stuck, rate: float64(s.rate * n), burst: float64(s.burst * n), tokens: float64(s.burst * n), last: time.Now(),
		room: min(max(s.rate*n/2, 16), 512), flows: map[flow]*line{}, wake: make(chan struct{}, 1)}
}

// flowOf: مين الاتصال، ولو TCP: رقم أول بايت (seq) وكام بايت بعده. size = 0 ← تأكيد من غير بيانات (والـ SACK جواه: آخر واحد فيه أحدث صورة)
func flowOf(p []byte) (k flow, seq, size uint32, tcp bool) {
	if len(p) < 28 || p[0]>>4 != 4 {
		return
	}
	copy(k[:8], p[12:20])
	k[12] = p[9]
	ihl := int(p[0]&15) * 4
	if p[9] != 6 && p[9] != 17 || len(p) < ihl+8 {
		return
	}
	copy(k[8:12], p[ihl:])
	if t := p[ihl:]; p[9] == 6 && len(t) >= 20 {
		size = uint32(max(int(binary.BigEndian.Uint16(p[2:]))-ihl-int(t[12]>>4)*4, 0))
		if t[13]&0x07 != 0 { // SYN أو FIN أو RST
			size++
		}
		return k, binary.BigEndian.Uint32(t[4:]), size, true
	}
	return
}

func (d *fairTun) pump() {
	bufs, sizes := make([][]byte, d.Device.BatchSize()), make([]int, d.Device.BatchSize())
	for i := range bufs {
		bufs[i] = make([]byte, 2048)
	}
	for {
		n, err := d.Device.Read(bufs, sizes, 0)
		d.mu.Lock()
		if err != nil {
			d.closed = true
		} else {
			for i := range n {
				d.add(append([]byte(nil), bufs[i][:sizes[i]]...), time.Now())
			}
		}
		d.mu.Unlock()
		select {
		case d.wake <- struct{}{}:
		default:
		}
		if err != nil {
			return
		}
	}
}

func (d *fairTun) hold() time.Duration {
	return ackSlow - time.Duration(float64(ackSlow-ackHold)*max(d.tokens, 0)/d.burst)
}

func (d *fairTun) add(p []byte, now time.Time) {
	k, seq, size, tcp := flowOf(p)
	ack := tcp && size == 0
	l := d.flows[k]
	if l == nil {
		if len(d.flows) > 256 {
			for x, o := range d.flows {
				if len(o.q) == 0 {
					delete(d.flows, x)
				}
			}
		}
		l = &line{}
		d.flows[k] = l
	}
	if size > 0 {
		if !l.sentAt.IsZero() && int32(seq-l.next) < 0 && now.Sub(l.sentAt) > stall {
			d.stuck()
		}
		l.next, l.sentAt = seq+size, now
	}
	n, room := len(l.q), max(d.room, int(d.tokens)) // طول ما فيه رصيد الطابور بيفضى على طول، فمفيش داعي نرمي
	switch {
	case l.ack && n > 0: // الأحدث بيغطّي التأكيد المستني
		l.q[n-1] = p
	case n >= room && k[12] == 17: // صوت أو لعبة: القديم مالوش لازمة
		l.q = append(l.q[1:], p)
	case n >= room: // TCP جوه النفق بيهدّي لوحده
		return
	default:
		if l.q = append(l.q, p); n == 0 {
			d.ring = append(d.ring, l)
		}
		if ack {
			if l.due = now.Add(ackMerge); l.due.Before(l.lastAck.Add(d.hold())) {
				l.due = l.lastAck.Add(d.hold())
			}
		}
	}
	l.ack = ack
}

// take بيختار الحزمة اللي عليها الدور، أو بيقول نستنى قد إيه (0 = لحد ما ييجي جديد)
func (d *fairTun) take(now time.Time) (p []byte, wait time.Duration) {
	d.tokens = min(d.burst, d.tokens+now.Sub(d.last).Seconds()*d.rate)
	d.last = now
	if len(d.ring) == 0 {
		return nil, 0
	}
	if d.tokens < 1 {
		return nil, time.Duration((1-d.tokens)/d.rate*float64(time.Second)) + time.Millisecond
	}
	for i, l := range d.ring {
		if l.ack && len(l.q) == 1 {
			if left := l.due.Sub(now); left > 0 {
				if wait == 0 || left < wait {
					wait = left
				}
				continue
			}
			l.lastAck = now
		}
		p, l.q = l.q[0], l.q[1:]
		d.ring = append(d.ring[:i:i], d.ring[i+1:]...)
		if len(l.q) > 0 {
			d.ring = append(d.ring, l)
		} else {
			l.ack = false
		}
		d.tokens--
		return p, 0
	}
	return nil, wait
}

func (d *fairTun) Read(bufs [][]byte, sizes []int, off int) (int, error) {
	d.once.Do(func() { go d.pump() })
	for {
		d.mu.Lock()
		if d.closed {
			d.mu.Unlock()
			return 0, os.ErrClosed
		}
		p, wait := d.take(time.Now())
		d.mu.Unlock()
		if p != nil {
			sizes[0] = copy(bufs[0][off:], p)
			return 1, nil
		}
		if wait == 0 {
			<-d.wake
			continue
		}
		t := time.NewTimer(wait)
		select {
		case <-d.wake:
		case <-t.C:
		}
		t.Stop()
	}
}
