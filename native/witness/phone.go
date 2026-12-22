package witness

// «المحقّق» على الموبايل: بيبعت التجارب، وبيسأل الشاهد عن اللي وصله. كله من غير root.

import (
	"crypto/rand"
	"errors"
	"io"
	"math"
	"net"
	"strconv"
	"sync"
	"syscall"
	"time"
)

type target struct {
	IP                         string
	TLS, AltTLS, UDP, AltUDP   int
	Ours, Other, Quic, Control string // أسماء المواقع، وعنوان خارجي نتأكد بيه إن النت نفسه شغّال
}

// اللي الموبايل شافه من تجربة واحدة (بيتحفظ لو تقرير الخادم هييجي بعدين)
type raw struct {
	P       string `json:"p"`
	Slot    int    `json:"slot,omitempty"`
	Conn    bool   `json:"conn,omitempty"`
	Refused bool   `json:"refused,omitempty"`
	Reply   bool   `json:"reply,omitempty"` // بيانات أو قفل من الخادم
	Rst     bool   `json:"rst,omitempty"`
	Ctr     []int  `json:"ctr,omitempty"`
	Got     []bool `json:"got,omitempty"`
}

type phone struct {
	t       target
	k       Key
	sid     SID
	codes   [tcpSlots]uint16
	slot    int // تجربة TCP الجاية
	ctr     int // حزمة UDP الجاية
	obs     []raw
	rep     *Report
	repObs  int // التقرير شامل أول كام تجربة
	live    *probeKind
	seen    bool // الشاهد رد ولو مرة
	lost    int  // أسئلة ورا بعض من غير رد
	calDone bool
	bytes   int
}

func newPhone(t target, k Key) *phone {
	p := &phone{t: t, k: k, ctr: tcpSlots}
	rand.Read(p.sid[:])
	p.codes = k.synCodes(p.sid)
	return p
}

// علامة الـ SYN = قيمة MSS. ونافذة استقبال صغيرة: الخادم مايبعتش شهادته كلها (كيلوهات) عشان تجربة
func (p *phone) dialer(mss int, wait time.Duration) *net.Dialer {
	return &net.Dialer{Timeout: wait, KeepAlive: -1, Control: func(_, _ string, c syscall.RawConn) error {
		return c.Control(func(fd uintptr) {
			syscall.SetsockoptInt(int(fd), syscall.IPPROTO_TCP, syscall.TCP_MAXSEG, mss)
			syscall.SetsockoptInt(int(fd), syscall.SOL_SOCKET, syscall.SO_RCVBUF, 2048)
		})
	}}
}

// نتيجة تجربة قبل ما تتسجّل — فالتجارب ينفع تطلع مع بعض
type shot struct {
	o     raw
	bytes int
	heard []Report
}

func (p *phone) tcp(k *probeKind, slot int) (s shot) {
	s.o = raw{P: k.id, Slot: slot}
	o := &s.o
	port, name := p.t.TLS, p.t.Ours
	if k.alt {
		port = p.t.AltTLS
	}
	if k.other {
		name = p.t.Other
	}
	c, err := p.dialer(int(p.codes[slot]), 3200*time.Millisecond).Dial("tcp4", net.JoinHostPort(p.t.IP, strconv.Itoa(port)))
	s.bytes += 3 * 56
	if err != nil {
		o.Refused = errors.Is(err, syscall.ECONNREFUSED)
		return
	}
	defer c.Close()
	c.(*net.TCPConn).SetLinger(0)
	o.Conn = true
	tag := p.k.tag(p.sid, byte(slot), epoch(time.Now()))
	msg := rawData(tag)
	if k.look == "tls" {
		msg = clientHello(name, tag)
	}
	c.SetDeadline(time.Now().Add(2500 * time.Millisecond))
	c.Write(msg)
	b := make([]byte, 1024)
	n, err := c.Read(b)
	o.Rst = errors.Is(err, syscall.ECONNRESET)
	o.Reply = n > 0 || errors.Is(err, io.EOF)
	s.bytes += len(msg) + n + 4*52
	if n > 0 {
		s.bytes += 1500 // تقدير: اللي وصل ولسه مااتقراش
	}
	return
}

func (p *phone) udp(k *probeKind, ctr int) (s shot) {
	s.o = raw{P: k.id, Got: make([]bool, k.n)}
	o := &s.o
	port := p.t.UDP
	if k.alt {
		port = p.t.AltUDP
	}
	c, err := net.Dial("udp4", net.JoinHostPort(p.t.IP, strconv.Itoa(port)))
	if err != nil {
		return
	}
	defer c.Close()
	for i := 0; i < k.n && ctr < 256; i++ {
		tag := p.k.tag(p.sid, byte(ctr), epoch(time.Now()))
		var b []byte
		// الأطوال بتزيد حزمة ورا حزمة: النواة عند الخادم بتلزق الحزم المتساوية في بعض (GRO)
		switch {
		case k.look == "quic" && i == 0:
			b = quicInitial(p.t.Quic, tag, bigMin+i)
		case k.look == "quic":
			b = quicNext(tag, bigMin+i)
		case k.look == "big":
			b = randomUDP(tag, bigMax)
		default:
			b = randomUDP(tag, smallMin+ctr%(smallMax-smallMin+1))
		}
		o.Ctr = append(o.Ctr, ctr)
		ctr++
		c.Write(b) // «المنفذ مقفول» من الخادم مايهمّش: الشاهد بيشوف الحزمة قبل كده
		s.bytes += len(b) + 28
		if i < k.n-1 {
			time.Sleep(30 * time.Millisecond)
		}
	}
	b := make([]byte, 512)
	for end, left := time.Now().Add(1500*time.Millisecond), k.n; left > 0; {
		c.SetReadDeadline(end)
		n, err := c.Read(b)
		if err != nil {
			if errors.Is(err, syscall.ECONNREFUSED) && time.Now().Before(end) {
				continue
			}
			break
		}
		s.bytes += n + 28
		for i, ctr := range o.Ctr {
			if r, ok := p.k.openReply(b[:n], p.sid, byte(ctr)); ok && !o.Got[i] {
				o.Got[i] = true
				left--
				s.heard = append(s.heard, r)
			}
		}
	}
	return
}

// بيحجز أرقام التجربة (لازم بالترتيب)، وبيرجّع دالة تنفيذها
func (p *phone) prepare(k *probeKind) func() shot {
	if k.tcp {
		slot := p.slot
		p.slot++
		return func() shot { return p.tcp(k, slot) }
	}
	ctr := p.ctr
	p.ctr += k.n
	return func() shot { return p.udp(k, ctr) }
}
func (p *phone) record(k *probeKind, s shot) {
	for _, r := range s.heard {
		p.heard(k, r)
	}
	p.obs = append(p.obs, s.o)
	p.bytes += s.bytes
}

func (p *phone) heard(k *probeKind, r Report) {
	if p.rep == nil {
		p.rep = &Report{}
	}
	p.rep.merge(&r)
	p.repObs = len(p.obs) // اللي خلص قبل السؤال ده بس
	p.seen, p.lost = true, 0
	if p.live == nil || p.live.look == "big" {
		p.live = k
	}
}

// سؤال الشاهد: رسالة على أول شكل اتأكدنا إنه بيعدّي. مش بتتحسب تجربة
func (p *phone) query() bool {
	if p.live == nil {
		return false
	}
	q := *p.live
	q.n = 1
	for i := 0; i < 3 && p.ctr < 250; i++ {
		s := p.prepare(&q)()
		p.bytes += s.bytes
		if len(s.heard) > 0 {
			p.heard(p.live, s.heard[0])
			return true
		}
	}
	p.lost++
	return false
}

// SYN بالعلامة على منفذ متفق عليه: لو وصل والـ MSS متغيّر، يبقى «الـ SYN ماوصلش» مش دليل على حاجة
func (p *phone) calibrate() {
	p.calDone = true
	c, err := p.dialer(int(p.codes[calSlot]), 1500*time.Millisecond).Dial("tcp4", net.JoinHostPort(p.t.IP, strconv.Itoa(p.k.calPort(p.sid))))
	p.bytes += 2 * 56
	if err == nil {
		c.Close()
	}
}

func (p *phone) run(k *probeKind) {
	p.record(k, p.prepare(k)())
	if p.live == nil {
		return
	}
	last := facts(p.obs[len(p.obs)-1], nil, false)
	for i, f := range last {
		if f != 1 && !(k.tcp && i == fRst && f == -1) { // نجحت كاملة = مفيش داعي نسأل
			p.query()
			break
		}
	}
	if !p.calDone && p.rep != nil && p.repObs == len(p.obs) && k.tcp && !p.obs[len(p.obs)-1].Conn && p.rep.TCP[p.obs[len(p.obs)-1].Slot]&bSynIn == 0 {
		p.calibrate()
		p.query()
	}
}

// facts = خطوات التجربة من اللي الموبايل شافه + تقرير الخادم (لو موجود)
func facts(o raw, rep *Report, cal bool) []fact {
	k := kind(o.P)
	if !k.tcp {
		f := make([]fact, 2*k.n)
		for i := range o.Ctr {
			f[2*i+1] = is(o.Got[i])
			if o.Got[i] {
				f[2*i] = 1
			} else if rep != nil {
				f[2*i] = is(rep.got(byte(o.Ctr[i])))
			}
		}
		return f
	}
	f := make([]fact, nTCP)
	var b byte
	if rep != nil {
		b = rep.TCP[o.Slot]
	}
	switch {
	case o.Refused: // رد «مقفول» من الخادم نفسه: السكة سليمة والخدمة مش موجودة على المنفذ ده
		if rep != nil && b&(bSynIn|bRstOut) == bSynIn|bRstOut {
			f[fSynUp], f[fSynDn] = 1, 1
		}
		return f
	case !o.Conn && rep == nil:
		f[fSynDn] = -1
		return f
	case !o.Conn && b&bSynIn == 0:
		if !cal || rep.TCP[calSlot] != bDatIn { // العلامة بتوصل سليمة (أو مفيش SYN بيوصل خالص)
			f[fSynUp], f[fSynDn] = -1, -1
		} else {
			f[fSynDn] = -1
		}
		return f
	case !o.Conn:
		f[fSynUp] = 1
		if b&(bSynOut|bRstOut) != 0 { // الخادم رد فعلاً. غير كده ممكن يكون جدار الخادم نفسه
			f[fSynDn] = -1
		}
		return f
	}
	f[fSynUp], f[fSynDn] = 1, 1
	f[fDatDn] = is(o.Reply)
	if o.Reply {
		f[fDatUp] = 1
	} else if rep != nil {
		f[fDatUp] = is(b&bDatIn != 0)
		if b&bDatIn != 0 && b&(bDatOut|bRstOut) == 0 {
			f[fDatDn] = 0 // الخادم مابعتش رد أصلاً
		}
	}
	f[fRst] = is(o.Rst)
	if o.Rst && (rep != nil && b&bRstOut != 0 || k.look == "raw") { // الخادم هو اللي قطع
		f[fRst] = 0
		if rep == nil {
			f[fDatDn] = 0
		} else {
			f[fDatDn] = 1
		}
	}
	return f
}

func evidence(obs []raw, rep *Report, upTo int, cal bool) (out []seen) {
	for i, o := range obs {
		r := rep
		if i >= upTo {
			r = nil
		}
		out = append(out, seen{kind(o.P), facts(o, r, cal)})
	}
	return
}
func (p *phone) evidence() []seen { return evidence(p.obs, p.rep, p.repObs, p.calDone) }

func (p *phone) netUp() bool {
	if p.t.Control == "" {
		return true
	}
	c, err := net.DialTimeout("tcp4", p.t.Control, 3*time.Second)
	p.bytes += 3 * 52
	if err != nil {
		return false
	}
	c.Close()
	return true
}

const maxProbes = 20

// التحقيق كله. pending = الحكم من اللي الموبايل شافه بس، وتقرير الخادم هيوضّحه لو اتجاب بعدين
func (p *phone) investigate() (v verdict, pending bool) {
	for _, id := range []string{"U3", "U4", "U1"} {
		p.run(kind(id))
		if p.live != nil {
			break
		}
	}
	for p.live != nil && p.lost < 2 && len(p.obs) < maxProbes && p.slot < calSlot {
		ev := p.evidence()
		count := map[string]int{}
		for _, o := range p.obs {
			count[o.P]++
		}
		post := posterior(ev)
		group, sure := best(post, ev, false)
		k := next(post, count)
		if count[k.id] >= 2 && sure <= .97 { // أفيد تجربة اتعملت مرتين وماحسمتش: الاحتمالات تتعرض مع بعض
			group, sure = best(post, ev, true)
		}
		if sure > .97 && len(count) >= 4 {
			broken, again := doubts(group[0], ev)
			if broken {
				return judge(ev), false
			}
			k = again
			for i := range probes { // قبل الحكم: كل نوع تجربة يتشاف مرة، الأرخص الأول
				if q := &probes[i]; k == nil && count[q.id] == 0 || k != nil && again == nil && count[q.id] == 0 && q.cost < k.cost {
					k = q
				}
			}
			if k == nil {
				return judge(ev), false
			}
		}
		p.run(k)
	}
	if p.live != nil && p.lost < 2 {
		return judge(p.evidence()), false
	}
	// الشاهد مش سامعنا أو صوته مش واصل: كل التجارب مرتين (مع بعض، عشان الوقت)، والحكم من اللي عندنا
	count := map[string]int{}
	for _, o := range p.obs {
		count[o.P]++
	}
	for round := 1; round <= 2; round++ {
		var wg sync.WaitGroup
		shots := make([]*shot, len(probes))
		for i := range probes {
			if k := &probes[i]; count[k.id] < round && p.slot < calSlot && p.ctr < 240 {
				do := p.prepare(k)
				count[k.id]++
				wg.Add(1)
				go func() { defer wg.Done(); s := do(); shots[i] = &s }()
			}
		}
		wg.Wait()
		for i, s := range shots {
			if s != nil {
				p.record(&probes[i], *s)
			}
		}
	}
	any := false
	for _, o := range p.obs {
		any = any || o.Conn || o.Refused
	}
	if !p.calDone {
		p.calibrate()
	}
	if !any && !p.seen && !p.netUp() {
		return verdict{Status: "nonet"}, false
	}
	return judge(p.evidence()), true
}

func kb(n int) float64 { return math.Round(float64(n)/100) / 10 }
