package main

// قراية الاسم من أول الاتصال (TLS ClientHello أو QUIC Initial) زي ما جهاز فحص عند المشغّل بيعمل، والقواعد اللي بتتبني عليها.
// نفس أسماء القواعد اللي في twin_lab.py/witness_lab.py ومعناها.

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/hkdf"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/binary"
	"math/rand/v2"
	"sort"
	"strings"
)

const (
	pending    = iota // لسه ناقص
	named             // الاسم اتقرا
	unreadable        // مايتقريش
)

// helloName: whole = فيه تجميع، فالناقص لسه ممكن يكمل
func helloName(hs []byte, whole bool) (string, int) {
	short := unreadable
	if whole {
		short = pending
	}
	if len(hs) < 4 {
		return "", short
	}
	if hs[0] != 1 {
		return "", unreadable
	}
	if whole && len(hs) < 4+(int(hs[1])<<16|int(hs[2])<<8|int(hs[3])) {
		return "", pending
	}
	p := 38
	skip := func(w int) bool {
		if p+w > len(hs) {
			return false
		}
		n := 0
		for i := 0; i < w; i++ {
			n = n<<8 | int(hs[p+i])
		}
		p += w + n
		return p <= len(hs)
	}
	if !skip(1) || !skip(2) || !skip(1) {
		return "", unreadable
	}
	for p += 2; p+4 <= len(hs); {
		t, n := binary.BigEndian.Uint16(hs[p:]), int(binary.BigEndian.Uint16(hs[p+2:]))
		if t == 0 {
			if len(hs) >= p+4+n && n > 5 {
				return strings.ToLower(string(hs[p+9 : p+4+n])), named
			}
			return "", unreadable
		}
		p += 4 + n
	}
	return "", unreadable
}

// tcpName: مستوى 1 = أول حزمة بس · 2 = بيجمّع حزم TCP وبيقرا أول سجل TLS · 3 = بيجمّع سجلات TLS كمان
type tcpName struct {
	next    uint32
	started bool
	seg     map[uint32][]byte
	buf, hs []byte
}

func (t *tcpName) feed(seq uint32, data []byte, level int) (string, int) {
	if level == 1 {
		if len(data) > 5 && data[0] == 22 {
			return helloName(data[5:], false)
		}
		return "", unreadable
	}
	if !t.started {
		return "", pending // بقايا اتصال من قبل القاعدة
	}
	if t.seg == nil {
		t.seg = map[uint32][]byte{}
	}
	if len(data) > len(t.seg[seq]) {
		t.seg[seq] = append([]byte(nil), data...)
	}
	for again := true; again; {
		again = false
		for q, x := range t.seg {
			if d := t.next - q; d < uint32(len(x)) {
				delete(t.seg, q)
				t.buf = append(t.buf, x[d:]...)
				t.next += uint32(len(x)) - d
				again = true
				break
			}
		}
	}
	for len(t.buf) >= 5 {
		if t.buf[0] != 22 {
			return "", unreadable
		}
		n := 5 + int(binary.BigEndian.Uint16(t.buf[3:]))
		if len(t.buf) < n {
			break
		}
		if level == 2 {
			return helloName(t.buf[5:n], false)
		}
		t.hs = append(t.hs, t.buf[5:n]...)
		t.buf = t.buf[n:]
	}
	if len(t.hs) > 0 {
		return helloName(t.hs, true)
	}
	return "", pending
}

// ---------- QUIC ----------

var quicSalt = []byte{0x38, 0x76, 0x2c, 0xf7, 0xf5, 0x59, 0x34, 0xb3, 0x4d, 0x17, 0x9a, 0xe6, 0xa4, 0xc8, 0x0c, 0xad, 0xcc, 0xbb, 0x7f, 0x0a}

func isQuicInitial(p []byte) bool {
	return len(p) >= 1200 && p[0]&0xF0 == 0xC0 && binary.BigEndian.Uint32(p[1:]) == 1
}

func expandLabel(secret []byte, label string, n int) []byte {
	l := "tls13 " + label
	info := append([]byte{byte(n >> 8), byte(n), byte(len(l))}, l...)
	b, _ := hkdf.Expand(sha256.New, secret, string(append(info, 0)), n)
	return b
}

func varint(b []byte) (uint64, int) {
	if len(b) == 0 {
		return 0, 0
	}
	n := 1 << (b[0] >> 6)
	if len(b) < n {
		return 0, 0
	}
	v := uint64(b[0] & 0x3f)
	for i := 1; i < n; i++ {
		v = v<<8 | uint64(b[i])
	}
	return v, n
}

type quicName struct {
	dcid []byte // أول DCID هو اللي المفاتيح طالعة منه
	fr   map[uint64][]byte
	scid int
}

// feed بتفك Initial واحدة وتضيف قطع CRYPTO اللي فيها. كل قطع Initial في الاتصال بنفس مفاتيح أول DCID
func (q *quicName) feed(p []byte) (string, int) {
	if !isQuicInitial(p) {
		return "", unreadable
	}
	i := 5
	dl := int(p[i])
	if i+1+dl >= len(p) || dl > 20 {
		return "", unreadable
	}
	dcid := p[i+1 : i+1+dl]
	i += 1 + dl
	sl := int(p[i])
	i += 1 + sl
	if i >= len(p) {
		return "", unreadable
	}
	if q.dcid == nil {
		q.dcid = append([]byte{}, dcid...)
		q.fr = map[uint64][]byte{}
		q.scid = sl
	}
	tl, n := varint(p[i:])
	i += n + int(tl)
	if n == 0 || i >= len(p) {
		return "", unreadable
	}
	ln, n := varint(p[i:])
	i += n
	if n == 0 || i+int(ln) > len(p) || ln < 20 {
		return "", unreadable
	}
	m := hmac.New(sha256.New, quicSalt)
	m.Write(q.dcid)
	sec := expandLabel(m.Sum(nil), "client in", 32)
	hp, _ := aes.NewCipher(expandLabel(sec, "quic hp", 16))
	var mask [16]byte
	if i+20 > len(p) {
		return "", unreadable
	}
	hp.Encrypt(mask[:], p[i+4:i+20])
	h := append([]byte(nil), p[:i+4]...)
	h[0] ^= mask[0] & 0x0f
	pn := int(h[0]&3) + 1
	for k := 0; k < pn; k++ {
		h[i+k] ^= mask[1+k]
	}
	h = h[:i+pn]
	iv := expandLabel(sec, "quic iv", 12)
	for k := 0; k < pn; k++ {
		iv[12-pn+k] ^= h[i+k]
	}
	blk, _ := aes.NewCipher(expandLabel(sec, "quic key", 16))
	g, _ := cipher.NewGCM(blk)
	pl, err := g.Open(nil, iv, p[i+pn:i+int(ln)], h)
	if err != nil {
		return "", unreadable
	}
	for len(pl) > 0 {
		switch pl[0] {
		case 0, 1:
			pl = pl[1:]
			continue
		case 6:
			off, a := varint(pl[1:])
			l, b := varint(pl[1+a:])
			s := 1 + a + b
			if a == 0 || b == 0 || s+int(l) > len(pl) {
				return "", unreadable
			}
			q.fr[off] = append([]byte(nil), pl[s:s+int(l)]...)
			pl = pl[s+int(l):]
			continue
		}
		break // ACK وغيره: مش محتاجينه
	}
	off := make([]uint64, 0, len(q.fr))
	for o := range q.fr {
		off = append(off, o)
	}
	sort.Slice(off, func(a, b int) bool { return off[a] < off[b] })
	var hs []byte
	for _, o := range off {
		x := q.fr[o]
		if o > uint64(len(hs)) {
			return partialSNI(q.fr) // فيه فجوة: يمكن الاسم كامل جوه قطعة لوحدها
		}
		if e := o + uint64(len(x)); e > uint64(len(hs)) {
			hs = append(hs, x[uint64(len(hs))-o:]...)
		}
	}
	if nm, st := helloName(hs, true); st != pending {
		return nm, st
	}
	if nm, st := helloName(hs, false); st == named {
		return nm, st
	}
	return partialSNI(q.fr)
}

// partialSNI: الاسم ممكن يبقى كامل جوه قطعة CRYPTO واحدة حتى لو باقي الرسالة في حزمة تانية
func partialSNI(fr map[uint64][]byte) (string, int) {
	for _, x := range fr {
		for i := 0; i+9 < len(x); i++ {
			if x[i] != 0 || x[i+1] != 0 || x[i+6] != 0 {
				continue
			}
			e, l, n := int(x[i+2])<<8|int(x[i+3]), int(x[i+4])<<8|int(x[i+5]), int(x[i+7])<<8|int(x[i+8])
			if e == l+2 && l == n+3 && n > 3 && i+9+n <= len(x) && strings.Contains(string(x[i+9:i+9+n]), ".") {
				return strings.ToLower(string(x[i+9 : i+9+n])), named
			}
		}
	}
	return "", pending
}

// ---------- القواعد ----------

type rule struct {
	R     string   `json:"r"`
	On    string   `json:"on"`   // server | cf | web | google | dns | all | بداية-مدى/بت
	From  float64  `json:"from"` // ثواني من بداية التجربة
	To    float64  `json:"to"`   // 0 = للآخر
	Names []string `json:"names"`
	Act   string   `json:"act"`   // drop (الافتراضي) | reset
	P     float64  `json:"p"`     // لقواعد الحظ
	Port  []int    `json:"port"`  // لو موجودة: المنافذ دي بس
	Proto string   `json:"proto"` // tcp | udp | "" = الاتنين
	id    int
	name  string
	level int
	open  bool
}

type rstate struct{ v int } // 0 = لسه · 1 = عدّى · 2 = مقفول

func (r *rule) init(i int) {
	r.id = i
	if r.On == "" {
		r.On = "server"
	}
	f := strings.Split(r.R, ".")
	r.name = f[0]
	for _, x := range f[1:] {
		switch x {
		case "L1", "L2", "L3":
			r.level = int(x[1] - '0')
		case "open":
			r.open = true
		case "reset":
			r.Act = "reset"
		}
	}
	if r.name == "name" || r.name == "family" || r.name == "block" {
		r.open = true
	}
}

func nameIn(n string, list []string) bool {
	for _, s := range list {
		if n == s || strings.HasSuffix(n, "."+s) {
			return true
		}
	}
	return false
}

func (r *rule) on(t float64) bool { return t >= r.From && (r.To == 0 || t < r.To) }

// hit: "" = يعدّي · "drop" · "reset"
func (r *rule) hit(up bool, p *pkt, f *flow, rnd *rand.Rand) string {
	const drop = "drop"
	yes := func(b bool) string {
		if b {
			return drop
		}
		return ""
	}
	if r.Proto == "tcp" && !f.tcp || r.Proto == "udp" && f.tcp {
		return ""
	}
	if len(r.Port) > 0 {
		ok := false
		for _, x := range r.Port {
			ok = ok || x == int(f.dport)
		}
		if !ok {
			return ""
		}
	}
	st := f.rs[r.id]
	if st == nil {
		st = &rstate{}
		f.rs[r.id] = st
	}
	switch r.name {
	case "closed":
		return drop
	case "tcp_up":
		return yes(f.tcp && up)
	case "tcp_down":
		return yes(f.tcp && !up)
	case "tcp_443":
		return yes(f.tcp && f.dport == 443)
	case "tls_only":
		if f.tcp && up && len(p.pl) > 0 && st.v == 0 {
			st.v = 2
			if p.pl[0] == 0x16 {
				st.v = 1
			}
		}
		return yes(f.tcp && st.v == 2)
	case "udp_up":
		return yes(!f.tcp && up)
	case "udp_down":
		return yes(!f.tcp && !up)
	case "udp_first":
		return yes(!f.tcp && (!up || f.up > 1))
	case "udp_first_ok":
		return yes(!f.tcp && up && f.up > 1)
	case "udp_big":
		return yes(!f.tcp && up && len(p.pl) > 1000)
	case "udp_443":
		return yes(!f.tcp && f.dport == 443)
	case "no_quic":
		return yes(!f.tcp && up && len(p.pl) > 5 && p.pl[0]&0xC0 == 0xC0 && binary.BigEndian.Uint32(p.pl[1:]) == 1)
	case "quic_only":
		if !f.tcp && up && st.v == 0 {
			st.v = 2
			if len(p.pl) > 5 && p.pl[0]&0xC0 == 0xC0 && binary.BigEndian.Uint32(p.pl[1:]) == 1 {
				st.v = 1
			}
		}
		return yes(!f.tcp && st.v == 2)
	case "udp_flap": // كل اتصال UDP جديد بينجح بنسبة P بس، ومصيره بيتحدد من أوله
		if !f.tcp && st.v == 0 {
			st.v = 2
			if rnd.Float64() < r.P {
				st.v = 1
			}
		}
		return yes(!f.tcp && st.v == 2)
	case "loss":
		return yes(rnd.Float64() < r.P)
	case "allow", "name", "family", "block": // بالاسم على TCP: allow = المسموح بس · الباقي = الممنوع بس
		if !f.tcp {
			return ""
		}
		if st.v == 2 {
			return drop
		}
		if !up || len(p.pl) == 0 || st.v == 1 {
			return ""
		}
		nm, s := f.tn[r.level-1].feed(p.seq, p.pl, r.level)
		if s == pending {
			return ""
		}
		return r.judge(nm, s, st, f)
	case "qallow", "qblock": // نفس الفكرة على QUIC. L1 = لازم الاسم يتقري من أول حزمة · L2 = بيجمّع لحد 4 حزم
		if f.tcp {
			return ""
		}
		if st.v == 2 {
			return drop
		}
		if !up || st.v == 1 {
			return ""
		}
		nm, s := f.qname, f.qstate
		if s == pending && (r.level == 1 || f.up >= 4) {
			s = unreadable
		}
		if s == pending {
			return ""
		}
		return r.judge(nm, s, st, f)
	}
	panic("قاعدة مش معروفة: " + r.R)
}

func (r *rule) judge(nm string, s int, st *rstate, f *flow) string {
	ok := r.open
	if s == named {
		ok = len(r.Names) == 0 || nameIn(nm, r.Names)
		if r.name == "name" || r.name == "family" || r.name == "block" || r.name == "qblock" {
			ok = !nameIn(nm, r.Names)
		}
	}
	if ok {
		st.v = 1
		return ""
	}
	st.v = 2
	if r.Act == "reset" && f.tcp {
		return "reset"
	}
	return "drop"
}
