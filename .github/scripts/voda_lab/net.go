package main

// الشبكة: TUN عند الموبايل وTUN عند الإنترنت المزيّف، وبينهم NAT المشغّل وقواعد الحجب والسرعة والتأخير والفقد.
// كل بايت بيعدّي (أو بيترمي) هنا بيتعدّ، وده مصدر أرقام الاستهلاك الحقيقية.

import (
	"bufio"
	"container/heap"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"math"
	"math/rand/v2"
	"net"
	"net/http"
	"net/netip"
	"os"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"

	"golang.org/x/sys/unix"
)

type link struct {
	Down   float64 `json:"down"` // ميجابت
	Up     float64 `json:"up"`
	Buf    float64 `json:"buf"`    // أقصى طابور بالملي ثانية (bufferbloat)
	Jitter float64 `json:"jitter"` // متوسط تذبذب الراديو بالملي
	Loss   float64 `json:"loss"`
	Swing  float64 `json:"swing"` // تذبذب السرعة نفسها (0..1)
	Gap    float64 `json:"gap"`   // كل كام ثانية في المتوسط الراديو بيسكت لحظة (تبديل برج)
	Idle   float64 `json:"idle"`  // تأخير أول حزمة بعد سكوت 10 ثواني (الراديو بيصحى)
	Busy   []busy  `json:"busy"`  // استخدام تاني على نفس الخط (ناس تانية في البيت)
}
type busy struct {
	From float64 `json:"from"`
	To   float64 `json:"to"`
	Mbps float64 `json:"mbps"`
}

// path: مسار أبطأ/أسوأ لجزء من الترافيك (الواي فاي أساساً)
type path struct {
	On    string   `json:"on"`
	Names []string `json:"names"`
	Proto string   `json:"proto"` // tcp | udp | quic | ""
	Port  []int    `json:"port"`
	Mbps  float64  `json:"mbps"` // مشترك لكل اللي بيطابق
	Flow  float64  `json:"flow"` // لكل اتصال لوحده
	Loss  float64  `json:"loss"`
	Extra float64  `json:"extra"` // ملي ثانية زيادة رايح جاي
	Buf   float64  `json:"buf"`
	Cut   bool     `json:"cut"`  // الزيادة بتترمي (policing) بدل ما تستنى
	Part  float64  `json:"part"` // نسبة العناوين اللي المسار ده بينطبق عليها (0 = كلها)
	From  float64  `json:"from"`
	To    float64  `json:"to"`
	id    int
	b     [2]bucket
}

type cfConf struct {
	Ranges []string  `json:"ranges"`
	Good24 float64   `json:"good24"` // نسبة المدايات (/24) الكويسة
	InGood float64   `json:"in_good"`
	InBad  float64   `json:"in_bad"`
	Ports  []int     `json:"ports"` // المنافذ اللي بتعدّي
	Quic   float64   `json:"quic"`  // نسبة العناوين المفتوحة اللي بترد على QUIC
	Life   float64   `json:"life"`  // متوسط ثواني الاستخدام الفعلي قبل ما العنوان يتقفل (0 = مابيتقفلش)
	Lock   []float64 `json:"lock"`  // مدة القفل بالثواني [من، إلى]
	Chain  float64   `json:"chain"` // احتمال إن العناوين التانية المستخدمة تتقفل وراه في ثواني
	Site   float64   `json:"site"`  // نسبة المواقع اللي عنوانها (من DNS) مفتوح — أعلى من العناوين العشوائية
	Burst  int       `json:"burst"` // افتراض اختياري: أكتر من كذا اتصال جديد لـ CF في 10 ثواني ← قفل دقيقتين (0 = مفيش)
}

type netConf struct {
	Seed    uint64             `json:"seed"`
	PhoneNS string             `json:"phone_ns"`
	WorldNS string             `json:"world_ns"`
	PhoneIP string             `json:"phone_ip"`
	Server  []string           `json:"server"`
	Nat     string             `json:"nat"`
	Link    link               `json:"link"`
	Rtt     map[string]float64 `json:"rtt"`
	Redir   [][4]uint16        `json:"redir"` // تحويلات الخادم: [6 أو 17، من منفذ، لمنفذ، المنفذ الحقيقي]
	Zones   map[string]string  `json:"zones"` // مدى ← نوع (google, web, dns)
	Cf      cfConf             `json:"cf"`
	Rules   []*rule            `json:"rules"`
	Paths   []*path            `json:"paths"`
	NatIdle float64            `json:"nat_idle"` // ثواني سكوت قبل ما NAT ينسى UDP
	NatMove float64            `json:"nat_move"` // متوسط ثواني قبل ما اتصال UDP شغّال ياخد عنوان/منفذ جديد
	Log     string             `json:"log"`
	Sock    string             `json:"sock"`
}

type pkt struct {
	b    []byte
	pl   []byte
	seq  uint32
	up   bool
	f    *flow
	hop  int
	at   time.Duration
	ord  uint64
	from time.Duration // وقت دخول الطابور
}

type fkey struct {
	tcp   bool
	sport uint16
	dst   netip.AddrPort
}

type flow struct {
	fkey
	dport   uint16
	to      uint16 // المنفذ الحقيقي لو الخادم بيحوّل
	cat     string
	up, dn  int
	bytes   [2]int64
	born    time.Duration
	last    time.Duration
	why     string // أول سبب رمي
	dropped int
	name    string
	tn      [3]tcpName
	qn      quicName
	qname   string
	qstate  int
	lname   tcpName // للسجل والمسارات: بيجمّع كل حاجة
	lstate  int
	rs      map[int]*rstate
	pub     netip.AddrPort
	moveAt  time.Duration
	pb      map[int]*[2]bucket
	paths   []*path
	pathsOK bool
	lastDn  time.Duration
}

type bucket struct{ until time.Duration }

// pass: وقت خروج الحزمة من مكان سرعته mbps وطابوره buf ملي ثانية. false = الطابور اتملى
func (b *bucket) pass(now time.Duration, n int, mbps, buf float64) (time.Duration, bool) {
	if mbps <= 0 {
		return now, true
	}
	b.until = max(b.until, now)
	if float64(b.until-now) > buf*1e6 {
		return 0, false
	}
	b.until += time.Duration(float64(n*8) / mbps * 1000)
	return b.until, true
}

type pq []*pkt

func (h pq) Len() int { return len(h) }
func (h pq) Less(i, j int) bool {
	return h[i].at < h[j].at || h[i].at == h[j].at && h[i].ord < h[j].ord
}
func (h pq) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *pq) Push(x any)   { *h = append(*h, x.(*pkt)) }
func (h *pq) Pop() any {
	o := *h
	x := o[len(o)-1]
	o[len(o)-1] = nil
	*h = o[:len(o)-1]
	return x
}

type zone struct {
	p   netip.Prefix
	cat string
}

type network struct {
	mu     sync.Mutex
	c      netConf
	rnd    *rand.Rand
	t0     time.Time
	tun    [2]*os.File // 0 = موبايل · 1 = إنترنت
	q      pq
	ord    uint64
	flows  map[fkey]*flow
	back   map[bool]map[netip.AddrPort]*flow // tcp? ← العنوان العام
	old    []*flow
	zones  []zone
	nat    netip.Prefix
	radio  [2]bucket
	last   [2]time.Duration // آخر تسليم في كل اتجاه (الراديو مابيقلبش الترتيب)
	jslot  [2]int64
	jval   [2]float64
	rate   float64
	rateAt time.Duration
	gapAt  time.Duration
	gap    time.Duration // الراديو ساكت لحد (الحزم بتستنى، مابتترميش)
	seen   time.Duration
	cf     cfModel
	stat   stats
	log    *bufio.Writer
	phone  netip.Addr
}

type stats struct {
	T        float64             `json:"t"`
	Bytes    map[string][2]int64 `json:"bytes"` // نوع/بروتوكول ← [طالع، نازل]
	Dropped  map[string]int64    `json:"dropped"`
	Flows    map[string]int      `json:"flows"`
	CfIPs    int                 `json:"cf_ips"`
	LateMax  float64             `json:"late_max_ms"`
	Late5    int                 `json:"late5"` // حزم اتأخرت أكتر من 5 ملي بسبب المعالج مش بسبب الشبكة
	Pkts     int                 `json:"pkts"`
	CfClosed []string            `json:"cf_closed"`
	cf       map[netip.Addr]bool
}

// ---------- Cloudflare ----------

type cfModel struct {
	c      cfConf
	seed   uint64
	closed map[netip.Addr]time.Duration // مقفول لحد
	life   map[netip.Addr]float64       // ثواني الاستخدام اللي فاضلة
	tick   map[netip.Addr]int64
	burst  []time.Duration
	all    time.Duration
}

func mix(seed uint64, parts ...uint64) float64 {
	h := seed*0x9E3779B97F4A7C15 + 0x632BE59BD9B4E019
	for _, p := range parts {
		h ^= p + 0x9E3779B97F4A7C15 + h<<6 + h>>2
		h ^= h >> 30
		h *= 0xBF58476D1CE4E5B9
		h ^= h >> 27
		h *= 0x94D049BB133111EB
		h ^= h >> 31
	}
	return float64(h>>11) / (1 << 53)
}

func u32(a netip.Addr) uint64 { b := a.As4(); return uint64(binary.BigEndian.Uint32(b[:])) }

// base: العنوان مفتوح من أول اليوم؟
func (m *cfModel) base(a netip.Addr) bool {
	in := m.c.InBad
	if mix(m.seed, 24, u32(a)>>8) < m.c.Good24 {
		in = m.c.InGood
	}
	return mix(m.seed, 32, u32(a)) < in
}

func (m *cfModel) open(a netip.Addr, tcp bool, port uint16, now time.Duration) bool {
	if now < m.all || now < m.closed[a] {
		return false
	}
	if !m.base(a) {
		return false
	}
	if !tcp {
		return port == 443 && mix(m.seed, 17, u32(a)) < m.c.Quic
	}
	for _, p := range m.c.Ports {
		if p == int(port) {
			return true
		}
	}
	return false
}

// use: كل ثانية فيها ترافيك حقيقي على العنوان بتقرّب قفله
func (m *cfModel) use(a netip.Addr, now time.Duration, rnd *rand.Rand, live func() []netip.Addr) []netip.Addr {
	s := int64(now / time.Second)
	if m.c.Life <= 0 || m.tick[a] == s {
		return nil
	}
	m.tick[a] = s
	if _, ok := m.life[a]; !ok {
		m.life[a] = rnd.ExpFloat64() * m.c.Life
	}
	if m.life[a]--; m.life[a] > 0 {
		return nil
	}
	lock := func(x netip.Addr, d time.Duration) {
		m.closed[x] = now + d + time.Duration((m.c.Lock[0]+rnd.Float64()*(m.c.Lock[1]-m.c.Lock[0]))*1e9)
		delete(m.life, x)
	}
	out := []netip.Addr{a}
	lock(a, 0)
	if rnd.Float64() < m.c.Chain {
		for _, x := range live() {
			if x != a && now >= m.closed[x] {
				lock(x, 0)
				out = append(out, x)
			}
		}
	}
	return out
}

// ---------- TUN ----------

func openTun(ns, name string) *os.File {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	me, err := os.Open("/proc/thread-self/ns/net")
	must(err)
	defer me.Close()
	f, err := os.Open("/var/run/netns/" + ns)
	must(err)
	defer f.Close()
	must(unix.Setns(int(f.Fd()), unix.CLONE_NEWNET))
	fd, err := unix.Open("/dev/net/tun", unix.O_RDWR|unix.O_NONBLOCK, 0)
	must(err)
	r, err := unix.NewIfreq(name)
	must(err)
	r.SetUint16(unix.IFF_TUN | unix.IFF_NO_PI)
	must(unix.IoctlIfreq(fd, unix.TUNSETIFF, r))
	must(unix.Setns(int(me.Fd()), unix.CLONE_NEWNET))
	return os.NewFile(uintptr(fd), name)
}

func must(err error) {
	if err != nil {
		fmt.Fprintln(os.Stderr, "المعمل وقف:", err)
		os.Exit(2)
	}
}

func fold(s uint32) uint16 {
	for s > 0xffff {
		s = s>>16 + s&0xffff
	}
	return uint16(s)
}

// setAddr بتغيّر عنوان ومنفذ (المصدر أو الوجهة) وبتصلّح الـ checksum بالفرق
func setAddr(b []byte, src bool, a netip.AddrPort) {
	ihl := int(b[0]&15) * 4
	io, po := 16, ihl+2
	if src {
		io, po = 12, ihl
	}
	co := ihl + 16
	if b[9] == 17 {
		co = ihl + 6
	}
	na := a.Addr().As4()
	var d uint32
	for i := 0; i < 4; i += 2 {
		d += uint32(^binary.BigEndian.Uint16(b[io+i:])) + uint32(binary.BigEndian.Uint16(na[i:]))
	}
	copy(b[io:], na[:])
	c := func(o int, d uint32) {
		binary.BigEndian.PutUint16(b[o:], ^fold(uint32(^binary.BigEndian.Uint16(b[o:]))+uint32(fold(d))))
	}
	c(10, d)
	d += uint32(^binary.BigEndian.Uint16(b[po:])) + uint32(a.Port())
	binary.BigEndian.PutUint16(b[po:], a.Port())
	if b[9] == 6 || binary.BigEndian.Uint16(b[co:]) != 0 {
		c(co, d)
	}
}

// ---------- الحلقة الأساسية ----------

func (n *network) now() time.Duration { return time.Since(n.t0) }

func (n *network) push(p *pkt, at time.Duration) {
	n.ord++
	p.at, p.ord = at, n.ord
	heap.Push(&n.q, p)
}

func (n *network) catOf(a netip.Addr) string {
	for _, z := range n.zones {
		if z.p.Contains(a) {
			return z.cat
		}
	}
	return "web"
}

func match(on string, f *flow) bool {
	switch on {
	case "all", "":
		return true
	case f.cat:
		return true
	}
	if p, err := netip.ParsePrefix(on); err == nil {
		return p.Contains(f.dst.Addr())
	}
	return false
}

func (n *network) drop(p *pkt, why string) {
	n.stat.Dropped[why]++
	if p.f != nil {
		p.f.dropped++
		if p.f.why == "" {
			p.f.why = why
		}
	}
}

func (n *network) count(p *pkt) {
	d, l := 1, "/udp"
	if p.up {
		d = 0
	}
	if p.f.tcp {
		l = "/tcp"
	}
	x := n.stat.Bytes[p.f.cat+l]
	x[d] += int64(len(p.b))
	n.stat.Bytes[p.f.cat+l] = x
	p.f.bytes[d] += int64(len(p.b))
}

func (n *network) newPub(f *flow) {
	base := u32(n.nat.Addr())
	for {
		// TCP وUDP من عنوانين مختلفين، وUDP بيتنقل بين كذا عنوان
		ip := base + 7
		if !f.tcp {
			ip = base + 16 + uint64(n.rnd.IntN(200))
		}
		var b [4]byte
		binary.BigEndian.PutUint32(b[:], uint32(ip))
		a := netip.AddrPortFrom(netip.AddrFrom4(b), uint16(10000+n.rnd.IntN(50000)))
		if n.back[f.tcp][a] == nil {
			if f.pub.IsValid() {
				delete(n.back[f.tcp], f.pub)
			}
			f.pub = a
			n.back[f.tcp][a] = f
			return
		}
	}
}

func (n *network) moveIn() time.Duration {
	if n.c.NatMove <= 0 {
		return 1 << 60
	}
	return time.Duration(n.rnd.ExpFloat64() * n.c.NatMove * 1e9)
}

func (n *network) in(b []byte, up bool, now time.Duration) {
	if len(b) < 28 || b[0]>>4 != 4 || (b[9] != 6 && b[9] != 17) {
		return
	}
	if binary.BigEndian.Uint16(b[6:])&0x3fff != 0 {
		n.stat.Dropped["fragment"]++
		return
	}
	ihl := int(b[0]&15) * 4
	l4 := b[ihl:]
	p := &pkt{b: b, up: up}
	tcp := b[9] == 6
	off := 8
	if tcp {
		if len(l4) < 20 {
			return
		}
		off = int(l4[12]>>4) * 4
		p.seq = binary.BigEndian.Uint32(l4[4:])
	}
	if len(l4) < off {
		return
	}
	p.pl = l4[off:]
	sip, dip := netip.AddrFrom4([4]byte(b[12:16])), netip.AddrFrom4([4]byte(b[16:20]))
	sp, dp := binary.BigEndian.Uint16(l4), binary.BigEndian.Uint16(l4[2:])
	n.stat.Pkts++
	if !up {
		f := n.back[tcp][netip.AddrPortFrom(dip, dp)]
		if f == nil || f.dst.Addr() != sip || f.dport != sp && sp != f.to {
			n.stat.Dropped["nat"]++
			return
		}
		if f.to != 0 {
			setAddr(b, true, f.dst)
		}
		p.f = f
		f.dn++
		p.hop = 1
		n.wireDown(p, now)
		return
	}
	k := fkey{tcp, sp, netip.AddrPortFrom(dip, dp)}
	f := n.flows[k]
	syn := tcp && l4[13]&0x12 == 2
	if f != nil && (syn && f.dn > 0 || !tcp && now-f.last > 120*time.Second) {
		n.end(f) // اتصال جديد على نفس المنفذ
		f = nil
	}
	if f == nil {
		f = &flow{fkey: k, dport: dp, cat: n.catOf(dip), born: now, rs: map[int]*rstate{}, last: now}
		f.moveAt = now + n.moveIn()
		for _, r := range n.c.Redir {
			if f.cat == "server" && r[0] == uint16(b[9]) && dp >= r[1] && dp <= r[2] {
				f.to = r[3]
			}
		}
		n.flows[k] = f
		n.newPub(f)
		n.stat.Flows[f.cat]++
		if f.cat == "cf" {
			n.stat.cf[dip] = true
			n.cfBurst(now)
		}
	}
	if syn {
		for i := range f.tn {
			f.tn[i] = tcpName{next: p.seq + 1, started: true}
		}
		f.lname = tcpName{next: p.seq + 1, started: true}
		f.rs = map[int]*rstate{}
	}
	f.up++
	if !tcp && (now-f.last > time.Duration(n.c.NatIdle*1e9) || now > f.moveAt) {
		n.newPub(f)
		f.moveAt = now + n.moveIn()
	}
	f.last = now
	p.f = f
	if len(p.pl) > 0 && f.lstate == pending {
		if tcp {
			f.name, f.lstate = f.lname.feed(p.seq, p.pl, 3)
		} else if f.dport != 53 {
			f.name, f.lstate = f.qn.feed(p.pl)
			if f.up > 6 && f.lstate == pending {
				f.lstate = unreadable
			}
		}
		f.qname, f.qstate = f.name, f.lstate
		if f.lstate == named {
			f.pathsOK = false
		}
	}
	// الموبايل ← الراديو ← السلك ← الإنترنت
	n.count(p)
	at, ok := n.radioPass(p, now)
	if !ok {
		n.drop(p, "queue")
		return
	}
	p.hop = 2
	n.push(p, at)
}

func (n *network) cfBurst(now time.Duration) {
	if n.c.Cf.Burst <= 0 {
		return
	}
	m := &n.cf
	m.burst = append(m.burst, now)
	for len(m.burst) > 0 && now-m.burst[0] > 10*time.Second {
		m.burst = m.burst[1:]
	}
	if len(m.burst) > n.c.Cf.Burst && now > m.all {
		m.all = now + 120*time.Second
		n.event("cf_burst", fmt.Sprint(len(m.burst)))
	}
}

// radioPass: طابور الراديو المشترك + التذبذب، من غير ما الترتيب يتقلب
func (n *network) radioPass(p *pkt, now time.Duration) (time.Duration, bool) {
	l, d := &n.c.Link, 1
	mbps := l.Down
	if p.up {
		d, mbps = 0, l.Up
	}
	if now >= n.rateAt {
		n.rateAt = now + time.Second
		n.rate = 0.85*n.rate + 0.15*1 + n.rnd.NormFloat64()*l.Swing*0.5
		n.rate = min(1.35, max(0.25, n.rate))
	}
	if l.Gap > 0 && now >= n.gapAt {
		if n.gapAt > 0 {
			g := now + time.Duration((200+n.rnd.Float64()*600)*1e6)
			n.gap = g
		}
		n.gapAt = now + time.Duration(n.rnd.ExpFloat64()*l.Gap*1e9)
	}
	var wake time.Duration
	if now-n.seen > 10*time.Second {
		wake = time.Duration(l.Idle * 1e6)
	}
	n.seen = now
	mbps *= n.rate
	for _, b := range l.Busy {
		if t := now.Seconds(); d == 1 && t >= b.From && (b.To == 0 || t < b.To) {
			mbps = max(mbps-b.Mbps, mbps*0.15)
		}
	}
	at, ok := n.radio[d].pass(max(now+wake, n.gap), len(p.b), mbps, l.Buf)
	if !ok {
		return 0, false
	}
	if s := int64(now / (20 * time.Millisecond)); s != n.jslot[d] {
		n.jslot[d] = s
		n.jval[d] = n.rnd.ExpFloat64() * l.Jitter
		if n.rnd.Float64() < 0.01 {
			n.jval[d] *= 6
		}
	}
	at = max(n.last[d], at+time.Duration(n.jval[d]*1e6))
	n.last[d] = at
	return at, true
}

func (n *network) pathsFor(f *flow) []*path {
	if f.pathsOK {
		return f.paths
	}
	f.pathsOK, f.paths = true, nil
	for _, x := range n.c.Paths {
		if !match(x.On, f) || x.Proto == "tcp" && !f.tcp || (x.Proto == "udp" || x.Proto == "quic") && f.tcp || x.Proto == "quic" && f.lstate != named {
			continue
		}
		if len(x.Names) > 0 && (f.lstate != named || !nameIn(f.name, x.Names)) {
			continue
		}
		if len(x.Port) > 0 {
			ok := false
			for _, y := range x.Port {
				ok = ok || y == int(f.dport)
			}
			if !ok {
				continue
			}
		}
		if x.Part > 0 && mix(n.c.Seed, 99+uint64(x.id), u32(f.dst.Addr())) >= x.Part {
			continue
		}
		f.paths = append(f.paths, x)
	}
	return f.paths
}

// wire: الجزء اللي بعد الراديو: مسارات بطيئة، فقد، ومسافة. بترجّع وقت الوصول
func (n *network) wire(p *pkt, now time.Duration) (time.Duration, bool) {
	f, d := p.f, 1
	if p.up {
		d = 0
	}
	at, half := now, n.c.Rtt[f.cat]/2
	if half == 0 {
		half = n.c.Rtt["web"] / 2
	}
	t := now.Seconds()
	for _, x := range n.pathsFor(f) {
		if t < x.From || x.To > 0 && t >= x.To {
			continue
		}
		half += x.Extra / 2
		if n.rnd.Float64() < x.Loss {
			n.drop(p, "path_loss")
			return 0, false
		}
		buf := x.Buf
		if x.Cut {
			buf = 30
		} else if buf == 0 {
			buf = 300
		}
		var ok bool
		if x.Mbps > 0 {
			if at, ok = x.b[d].pass(at, len(p.b), x.Mbps, buf); !ok {
				n.drop(p, "path_queue")
				return 0, false
			}
		}
		if x.Flow > 0 {
			if f.pb == nil {
				f.pb = map[int]*[2]bucket{}
			}
			if f.pb[x.id] == nil {
				f.pb[x.id] = &[2]bucket{}
			}
			if at, ok = f.pb[x.id][d].pass(at, len(p.b), x.Flow, buf); !ok {
				n.drop(p, "path_queue")
				return 0, false
			}
		}
		if x.Cut {
			at = now // الزيادة بتترمي بس اللي بيعدّي مابيستناش
		}
	}
	if n.rnd.Float64() < n.c.Link.Loss {
		n.drop(p, "loss")
		return 0, false
	}
	return at + time.Duration(half*1e6), true
}

func (n *network) wireDown(p *pkt, now time.Duration) {
	if !n.judge(p, now) {
		return
	}
	if at, ok := n.wire(p, now); ok {
		n.push(p, max(at, p.f.lastDn))
		p.f.lastDn = p.at
	}
}

// judge: جهاز الحجب. مكانه بعد الراديو وقبل الـ NAT، فالبايتات اتصرفت من الباقة حتى لو الحزمة اترمت
func (n *network) judge(p *pkt, now time.Duration) bool {
	f, t := p.f, now.Seconds()
	if f.cat == "cf" {
		a := f.dst.Addr()
		if !n.cf.open(a, f.tcp, f.dport, now) {
			n.drop(p, "cf_closed")
			return false
		}
		if len(p.pl) > 200 {
			if c := n.cf.use(a, now, n.rnd, func() []netip.Addr { return n.liveCF(now) }); c != nil {
				for _, x := range c {
					n.stat.CfClosed = append(n.stat.CfClosed, fmt.Sprintf("%.0f %s", t, x))
				}
				n.event("cf_lock", fmt.Sprint(c))
			}
		}
	}
	for _, r := range n.c.Rules {
		if !r.on(t) || !match(r.On, f) {
			continue
		}
		switch r.hit(p.up, p, f, n.rnd) {
		case "drop":
			n.drop(p, r.R)
			return false
		case "reset":
			n.drop(p, r.R)
			n.reset(p, now)
			return false
		}
	}
	return true
}

func (n *network) liveCF(now time.Duration) (out []netip.Addr) {
	for _, f := range n.flows {
		if f.cat == "cf" && now-f.last < 60*time.Second && f.dn > 0 {
			out = append(out, f.dst.Addr())
		}
	}
	return
}

// reset: RST مزوّر للطرفين
func (n *network) reset(p *pkt, now time.Duration) {
	ihl := int(p.b[0]&15) * 4
	mk := func(src, dst netip.AddrPort, seq, ack uint32) []byte {
		b := make([]byte, 40)
		b[0], b[8], b[9] = 0x45, 60, 6
		binary.BigEndian.PutUint16(b[2:], 40)
		s, d := src.Addr().As4(), dst.Addr().As4()
		copy(b[12:], s[:])
		copy(b[16:], d[:])
		binary.BigEndian.PutUint16(b[20:], src.Port())
		binary.BigEndian.PutUint16(b[22:], dst.Port())
		binary.BigEndian.PutUint32(b[24:], seq)
		binary.BigEndian.PutUint32(b[28:], ack)
		b[32], b[33] = 0x50, 0x14
		sum := func(b []byte, s uint32) uint16 {
			for i := 0; i < len(b); i += 2 {
				s += uint32(binary.BigEndian.Uint16(b[i:]))
			}
			return ^fold(s)
		}
		binary.BigEndian.PutUint16(b[36:], sum(b[12:], 6+20))
		binary.BigEndian.PutUint16(b[10:], sum(b[:20], 0))
		return b
	}
	seq, ack := binary.BigEndian.Uint32(p.b[ihl+4:]), binary.BigEndian.Uint32(p.b[ihl+8:])
	f := p.f
	me := netip.AddrPortFrom(n.phone, f.sport)
	n.push(&pkt{b: mk(f.dst, me, ack, seq+uint32(len(p.pl))), f: f, hop: 3}, now+15*time.Millisecond)
	n.push(&pkt{b: mk(f.pub, f.dst, seq, ack), f: f, up: true, hop: 4}, now+15*time.Millisecond)
}

// step: الحزمة خلصت مرحلة
func (n *network) step(p *pkt, now time.Duration) {
	switch p.hop {
	case 1: // نازل: وصلت من السلك لبرج الراديو
		at, ok := n.radioPass(p, now)
		if !ok {
			n.drop(p, "queue")
			return
		}
		n.count(p)
		p.hop = 3
		if p.f != nil {
			setAddr(p.b, false, netip.AddrPortFrom(n.phone, p.f.sport))
		}
		n.push(p, at)
	case 2: // طالع: خلصت الراديو
		if !n.judge(p, now) {
			return
		}
		if at, ok := n.wire(p, now); ok {
			setAddr(p.b, true, p.f.pub)
			if p.f.to != 0 { // التحويل هنا مش بـ iptables: الكيرنل بيطلّع checksum غلط لما NAT يقابل حزم UDP المجمّعة (GSO)
				setAddr(p.b, false, netip.AddrPortFrom(p.f.dst.Addr(), p.f.to))
			}
			p.hop = 4
			n.push(p, at)
		}
	case 3:
		n.tun[0].Write(p.b)
	case 4:
		n.tun[1].Write(p.b)
	}
}

func (n *network) event(kind, what string) {
	b, _ := json.Marshal(map[string]any{"t": math.Round(n.now().Seconds()*100) / 100, "e": kind, "x": what})
	n.log.Write(append(b, '\n'))
	n.log.Flush()
}

func (n *network) end(f *flow) {
	delete(n.flows, f.fkey)
	delete(n.back[f.tcp], f.pub)
	n.writeFlow(f)
}

func (n *network) writeFlow(f *flow) {
	p := "udp"
	if f.tcp {
		p = "tcp"
	}
	b, _ := json.Marshal(map[string]any{"t": math.Round(f.born.Seconds()*100) / 100, "end": math.Round(f.last.Seconds()*100) / 100, "e": "flow",
		"p": p, "cat": f.cat, "dst": f.dst.String(), "name": f.name, "up": f.up, "dn": f.dn, "bytes": f.bytes, "drop": f.dropped, "why": f.why})
	n.log.Write(append(b, '\n'))
}

// tally: كل ثانية مجموع البايتات اللي عدّت على السلك (عشان «كام ميجا لحد أول طريقة»)
func (n *network) tally() {
	last := int64(-1)
	for {
		n.mu.Lock()
		var sum int64
		for _, v := range n.stat.Bytes {
			sum += v[0] + v[1]
		}
		if sum != last {
			fmt.Fprintf(n.log, "{\"e\":\"sum\",\"u\":%.2f,\"b\":%d}\n", float64(time.Now().UnixMilli())/1000, sum)
			last = sum
		}
		n.mu.Unlock()
		time.Sleep(time.Second)
	}
}

func (n *network) snapshot() []byte {
	n.stat.T = n.now().Seconds()
	n.stat.CfIPs = len(n.stat.cf)
	b, _ := json.Marshal(n.stat)
	return b
}

func runNet(cfg string) {
	n := &network{flows: map[fkey]*flow{}, back: map[bool]map[netip.AddrPort]*flow{true: {}, false: {}}, rate: 1}
	raw, err := os.ReadFile(cfg)
	must(err)
	must(json.Unmarshal(raw, &n.c))
	c := &n.c
	n.rnd = rand.New(rand.NewPCG(c.Seed, 77))
	n.stat = stats{Bytes: map[string][2]int64{}, Dropped: map[string]int64{}, Flows: map[string]int{}, cf: map[netip.Addr]bool{}}
	n.cf = cfModel{c: c.Cf, seed: c.Seed, closed: map[netip.Addr]time.Duration{}, life: map[netip.Addr]float64{}, tick: map[netip.Addr]int64{}}
	n.phone, n.nat = netip.MustParseAddr(c.PhoneIP), netip.MustParsePrefix(c.Nat)
	for _, s := range c.Server {
		n.zones = append(n.zones, zone{netip.MustParsePrefix(s + "/32"), "server"})
	}
	for _, s := range c.Cf.Ranges {
		n.zones = append(n.zones, zone{netip.MustParsePrefix(s), "cf"})
	}
	for k, v := range c.Zones {
		n.zones = append(n.zones, zone{netip.MustParsePrefix(k), v})
	}
	sort.SliceStable(n.zones, func(i, j int) bool { return n.zones[i].p.Bits() > n.zones[j].p.Bits() })
	for i, r := range c.Rules {
		r.init(i)
	}
	for i, p := range c.Paths {
		p.id = i
	}
	f, err := os.Create(c.Log)
	must(err)
	n.log = bufio.NewWriter(f)
	n.tun = [2]*os.File{openTun(c.PhoneNS, "rmnet0"), openTun(c.WorldNS, "wan0")}
	n.t0 = time.Now()
	go n.tally()

	in := make(chan struct {
		b  []byte
		up bool
	}, 4096)
	for i, t := range n.tun {
		go func() {
			buf := make([]byte, 65536)
			for {
				k, err := t.Read(buf)
				if err != nil {
					must(err)
				}
				in <- struct {
					b  []byte
					up bool
				}{append([]byte(nil), buf[:k]...), i == 0}
			}
		}()
	}
	go n.serve()
	tm := time.NewTimer(time.Hour)
	for {
		n.mu.Lock()
		now := n.now()
		for len(n.q) > 0 && n.q[0].at <= now {
			p := heap.Pop(&n.q).(*pkt)
			if l := float64(now-p.at) / 1e6; l > 5 {
				n.stat.Late5++
				n.stat.LateMax = max(n.stat.LateMax, l)
			}
			n.step(p, max(p.at, now-2*time.Millisecond))
			now = n.now()
		}
		w := time.Hour
		if len(n.q) > 0 {
			w = n.q[0].at - now
		}
		n.mu.Unlock()
		tm.Reset(w)
		select {
		case x := <-in:
			n.mu.Lock()
			n.in(x.b, x.up, n.now())
			for len(in) > 0 {
				x = <-in
				n.in(x.b, x.up, n.now())
			}
			n.mu.Unlock()
		case <-tm.C:
		}
	}
}

// serve: تحكّم وقت التجربة على unix socket: /stats · /rules (POST بيبدّل القواعد) · /end (بيكتب كل الاتصالات ويقفل)
func (n *network) serve() {
	os.Remove(n.c.Sock)
	l, err := net.Listen("unix", n.c.Sock)
	must(err)
	fmt.Println("ready")
	m := http.NewServeMux()
	m.HandleFunc("/stats", func(w http.ResponseWriter, r *http.Request) {
		n.mu.Lock()
		defer n.mu.Unlock()
		w.Write(n.snapshot())
	})
	m.HandleFunc("/rules", func(w http.ResponseWriter, r *http.Request) {
		var rs []*rule
		if err := json.NewDecoder(r.Body).Decode(&rs); err != nil {
			http.Error(w, err.Error(), 400)
			return
		}
		for i, x := range rs {
			x.init(1000*len(n.c.Rules) + i)
		}
		n.mu.Lock()
		n.c.Rules = rs
		n.mu.Unlock()
	})
	m.HandleFunc("/flows", func(w http.ResponseWriter, r *http.Request) {
		n.mu.Lock()
		defer n.mu.Unlock()
		for _, f := range n.flows {
			fmt.Fprintf(w, "%v %v %s %q up=%d dn=%d bytes=%v drop=%d %s\n", f.tcp, f.dst, f.cat, f.name, f.up, f.dn, f.bytes, f.dropped, f.why)
		}
	})
	m.HandleFunc("/end", func(w http.ResponseWriter, r *http.Request) {
		n.mu.Lock()
		for _, f := range n.flows {
			n.writeFlow(f)
		}
		n.log.Flush()
		w.Write(n.snapshot())
		w.(http.Flusher).Flush()
		go func() { time.Sleep(100 * time.Millisecond); os.Exit(0) }()
	})
	must(http.Serve(l, m))
}

// asXray: بيشتغل مكان libxray.so. نفس argv[0] عشان NativeReaper بتاع التطبيق يعرف العملية
func asXray(real string) {
	for i, a := range os.Args {
		if a != "-c" && a != "-config" || i+1 >= len(os.Args) {
			continue
		}
		var c map[string]any
		raw, err := os.ReadFile(os.Args[i+1])
		if err != nil || json.Unmarshal(raw, &c) != nil {
			break
		}
		outs, _ := c["outbounds"].([]any)
		for _, o := range outs {
			st, _ := o.(map[string]any)["streamSettings"].(map[string]any)
			if t, _ := st["tlsSettings"].(map[string]any); t != nil && t["pinnedPeerCertSha256"] == nil {
				t["certificates"] = []any{map[string]any{"usage": "verify", "certificateFile": os.Getenv("SSL_CERT_FILE")}}
			}
		}
		raw, _ = json.Marshal(c)
		os.WriteFile(os.Args[i+1], raw, 0600)
	}
	must(unix.Exec(real, os.Args, os.Environ()))
}

func main() {
	if x := os.Getenv("LAB_XRAY"); x != "" && strings.HasSuffix(os.Args[0], "libxray.so") {
		asXray(x)
	}
	if x := os.Getenv("LAB_SNSCAN"); x != "" && strings.HasSuffix(os.Args[0], "libsnscan.so") {
		if len(os.Args) > 1 && os.Args[1] == "cfdeep" { // البحث العميق بيتأكد من الشهادة بجذور أندرويد
			os.Args = append(os.Args, "--ca", os.Getenv("SSL_CERT_FILE"))
		}
		must(unix.Exec(x, os.Args, os.Environ()))
	}
	if len(os.Args) < 3 {
		fmt.Println("lab net|world|awg <ملف الإعداد>")
		os.Exit(1)
	}
	switch strings.ToLower(os.Args[1]) {
	case "net":
		runNet(os.Args[2])
	case "world":
		runWorld(os.Args[2])
	case "awg":
		runAwg(os.Args[2])
	}
}
