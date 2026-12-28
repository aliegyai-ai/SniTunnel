package witness

// عقل المحقّق: من اللي اتبعت واللي وصل واللي رجع ← نوع الحجب، أو «غير معروف» لو مفيش نوع بيفسّر اللي حصل.
// حسابات صافية من غير شبكة. نفس المنطق اتجرّب الأول في معمل الحزم (.github/scripts/witness_lab.py).

import (
	"math"
	"os"
)

// ---------- التجارب ----------

type probeKind struct {
	id    string
	tcp   bool
	alt   bool   // منفذ تاني غير 443
	look  string // tls / raw / quic / small / big
	other bool   // TLS باسم موقع تاني
	n     int    // عدد حزم UDP في نفس الاتصال
	cost  float64
}

var probes = []probeKind{
	{id: "T1", tcp: true, look: "tls", cost: 2},
	{id: "T2", tcp: true, look: "tls", other: true, cost: 2},
	{id: "T3", tcp: true, look: "raw", cost: 1.2},
	{id: "T4", tcp: true, look: "tls", alt: true, cost: 2},
	{id: "U1", look: "quic", n: 1, cost: 1.4},
	{id: "U2", look: "quic", n: 6, cost: 7.5},
	{id: "U3", look: "small", n: 1, cost: .5},
	{id: "U4", look: "small", alt: true, n: 1, cost: .5},
	{id: "U5", look: "big", n: 1, cost: 1.4},
}

func kind(id string) *probeKind {
	for i := range probes {
		if probes[i].id == id {
			return &probes[i]
		}
	}
	return nil
}

// ---------- أنواع الحجب ----------

type rule uint32

const (
	tcpUp       rule = 1 << iota // TCP مابيوصلش للخادم
	tcpDown                      // بيوصل والرد بيتحجب
	sniReset                     // الاسم المستخدم بيتقطع بـ RST
	sniDrop                      // الاسم المستخدم بيسقط بصمت
	sniOther                     // أسماء تانية بتتحجب واسمنا بيعدّي
	tlsOnly                      // TCP مش TLS بيتحجب
	tcp443                       // TCP 443 بس
	udpUp                        // UDP مابيوصلش
	udpDown                      // بيوصل والرد بيتحجب
	udpFirst                     // أول حزمة بس من كل اتصال، ومن غير رد (#79)
	udpFirstOK                   // أول حزمة بس، والرد عليها بيرجع
	udpQuicOnly                  // UDP مش QUIC بيتحجب
	udpNoQuic                    // QUIC بيتحجب
	udpBig                       // الحزم الكبيرة بتتحجب
	udp443                       // UDP 443 بس
	ruleEnd
)

var ruleNames = map[rule]string{tcpUp: "tcp_up", tcpDown: "tcp_down", sniReset: "sni_reset", sniDrop: "sni_drop", sniOther: "sni_other",
	tlsOnly: "tls_only", tcp443: "tcp_443", udpUp: "udp_up", udpDown: "udp_down", udpFirst: "udp_first", udpFirstOK: "udp_first_ok",
	udpQuicOnly: "quic_only", udpNoQuic: "no_quic", udpBig: "udp_big", udp443: "udp_443"}

func (r rule) names() (out []string) {
	for b := rule(1); b < ruleEnd; b <<= 1 {
		if r&b != 0 {
			out = append(out, ruleNames[b])
		}
	}
	if out == nil {
		return []string{"none"}
	}
	return
}
func (r rule) count() (n int) {
	for ; r != 0; r &= r - 1 {
		n++
	}
	return
}

// كل نوع لوحده، وكل نوعين مع بعض، ومفيش حجب
var hyps = func() (h []rule) {
	h = append(h, 0)
	for a := rule(1); a < ruleEnd; a <<= 1 {
		h = append(h, a)
	}
	for a := rule(1); a < ruleEnd; a <<= 1 {
		for b := a << 1; b < ruleEnd; b <<= 1 {
			h = append(h, a|b)
		}
	}
	return
}()

func prior(r rule) float64 { return []float64{.25, .05, .003}[r.count()] }

// ---------- المتوقّع ----------

// خطوات التجربة بالترتيب. TCP: وصول الـ SYN، رده، وصول البيانات، ردها، قطع. UDP: وصول ورد لكل حزمة
const (
	fSynUp = iota
	fSynDn
	fDatUp
	fDatDn
	fRst
	nTCP
)

type fact int8 // 0 = مش معروف، 1 = حصل، -1 = ماحصلش
func is(b bool) fact {
	if b {
		return 1
	}
	return -1
}

func expect(r rule, p *probeKind) []fact {
	has := func(x rule) bool { return r&x != 0 }
	if p.tcp {
		syn := !has(tcpUp) && !(has(tcp443) && !p.alt)
		con := syn && !has(tcpDown)
		ours := p.look == "tls" && !p.other
		bad := ours && has(sniReset|sniDrop) || p.other && has(sniOther) || p.look == "raw" && has(tlsOnly)
		return []fact{is(syn), is(con), is(con && !bad), is(con && !bad), is(con && ours && has(sniReset))}
	}
	out := make([]fact, 0, 2*p.n)
	for i := 0; i < p.n; i++ {
		up := !has(udpUp) && !(has(udp443) && !p.alt) && !(has(udpQuicOnly) && p.look != "quic") &&
			!(has(udpNoQuic) && p.look == "quic") && !(has(udpBig) && p.look != "small") && !(has(udpFirst|udpFirstOK) && i > 0)
		out = append(out, is(up), is(up && !has(udpDown|udpFirst)))
	}
	return out
}

// passes = التجربة بتوصل وترجع كاملة تحت النوع ده
func passes(r rule, p *probeKind) bool {
	for i, e := range expect(r, p) {
		if (p.tcp && i == fRst) == (e > 0) {
			return false
		}
	}
	return true
}

type seen struct { // تجربة واحدة ونتيجتها
	p *probeKind
	f []fact
}

func logLik(r rule, o seen) (l float64) {
	ok := .985
	if !o.p.tcp {
		ok = .93 // UDP بيضيع عادي
	}
	for i, e := range expect(r, o.p) {
		switch {
		case o.f[i] == 0:
		case e > 0 && o.f[i] > 0:
			l += math.Log(ok)
		case e > 0:
			l += math.Log(1 - ok)
		case o.f[i] > 0:
			l += math.Log(.004) // حاجة محجوبة عدّت: شبه مستحيل
		default:
			l += math.Log(.996)
		}
	}
	return
}

func posterior(obs []seen) []float64 {
	l := make([]float64, len(hyps))
	top := math.Inf(-1)
	for i, h := range hyps {
		l[i] = math.Log(prior(h))
		for _, o := range obs {
			l[i] += logLik(h, o)
		}
		top = max(top, l[i])
	}
	t := 0.0
	for i := range l {
		l[i] = math.Exp(l[i] - top)
		t += l[i]
	}
	for i := range l {
		l[i] /= t
	}
	return l
}

func same(a, b rule, p *probeKind, mask []fact) bool {
	x, y := expect(a, p), expect(b, p)
	for i := range x {
		if x[i] != y[i] && (mask == nil || mask[i] != 0) {
			return false
		}
	}
	return true
}

// أحسن تفسير + كل اللي مايتفرقش عنه. mask = الخطوات اللي اتشافت بس (وإلا: بأي تجربة ممكنة)
func best(post []float64, obs []seen, observedOnly bool) (group []rule, p float64) {
	b := 0
	for i := range post {
		if post[i] > post[b] {
			b = i
		}
	}
next:
	for i, h := range hyps {
		if observedOnly {
			for _, o := range obs {
				if !same(hyps[b], h, o.p, o.f) {
					continue next
				}
			}
		} else {
			for j := range probes {
				if !same(hyps[b], h, &probes[j], nil) {
					continue next
				}
			}
		}
		group = append(group, h)
		p += post[i]
	}
	return
}

// التجربة الجاية: أكتر معلومة لكل كيلو
func next(post []float64, count map[string]int) *probeKind {
	var pick *probeKind
	top := -1.0
	for j := range probes {
		p := &probes[j]
		g := map[string]float64{}
		for i, h := range hyps {
			k := make([]byte, 0, 12)
			for _, e := range expect(h, p) {
				k = append(k, byte(e+1))
			}
			g[string(k)] += post[i]
		}
		gain := 0.0
		for _, v := range g {
			if v > 0 {
				gain -= v * math.Log(v)
			}
		}
		gain = gain / (p.cost + .6) * math.Pow(.6, float64(count[p.id]))
		if gain > top {
			top, pick = gain, p
		}
	}
	return pick
}

// ---------- الشك ----------

// 2 = حاجة الحكم بيقول إنها مستحيلة حصلت · 1 = ضاع أكتر من اللي الحظ بيفسّره · 0 = عادي
func odd(r rule, o seen) int {
	miss, want := 0, 0
	for i, e := range expect(r, o.p) {
		if o.f[i] == 0 {
			continue
		}
		if o.f[i] > 0 && e < 0 {
			return 2
		}
		if e > 0 {
			want++
			if o.f[i] < 0 {
				miss++
			}
		}
	}
	if miss > 0 && miss*2 >= want {
		return 1
	}
	return 0
}

// broken = الحكم مابيفسّرش اللي حصل. recheck = تجربة طلعت غريبة ولسه مااتعادتش كفاية
func doubts(r rule, obs []seen) (broken bool, recheck *probeKind) {
	type c struct{ odd, n int }
	m := map[*probeKind]*c{}
	for _, o := range obs {
		x := m[o.p]
		if x == nil {
			x = &c{}
			m[o.p] = x
		}
		x.n++
		switch odd(r, o) {
		case 2:
			broken = true
		case 1:
			x.odd++
		}
	}
	for j := range probes {
		if x := m[&probes[j]]; x != nil {
			if x.odd >= 2 && x.odd*2 > x.n {
				broken = true
			}
			if x.odd > 0 && x.n < 3 && recheck == nil {
				recheck = &probes[j]
			}
		}
	}
	return
}

// ---------- الحكم ----------

type verdict struct {
	Status string          `json:"status"` // ok | unknown | nonet
	Rules  []string        `json:"rules,omitempty"`
	Alts   [][]string      `json:"alts,omitempty"` // مايتفرقوش عن بعض باللي اتشاف
	P      float64         `json:"p,omitempty"`
	Group  [][]string      `json:"group,omitempty"` // المعمل بس: كل اللي نفس التفسير، حتى الأعقد
	Pass   map[string]bool `json:"pass,omitempty"`  // التجارب اللي بتعدّي رايح جاي — ده اللي مستكشف المسارات بيرتّب بيه
}

func judge(obs []seen) (v verdict) {
	group, p := best(posterior(obs), obs, true)
	if br, _ := doubts(group[0], obs); br || p < .9 {
		return verdict{Status: "unknown", P: math.Round(p*1000) / 1000}
	}
	// الأبسط الأول: لو نوع واحد بيفسّر، مانعرضش «هو + نوع تاني» كأنه احتمال زيه
	simple := group[0].count()
	for _, h := range group {
		simple = min(simple, h.count())
	}
	v = verdict{Status: "ok", P: math.Round(p*1000) / 1000, Pass: map[string]bool{}}
	for _, h := range group {
		if os.Getenv("WITNESS_LAB") != "" {
			v.Group = append(v.Group, h.names())
		}
		if h.count() == simple {
			v.Alts = append(v.Alts, h.names())
		}
	}
	v.Rules, v.Alts = v.Alts[0], v.Alts[1:]
	for j := range probes {
		a := passes(group[0], &probes[j])
		agree := true
		for _, h := range group {
			agree = agree && passes(h, &probes[j]) == a
		}
		if agree {
			v.Pass[probes[j].id] = a
		}
	}
	return
}
