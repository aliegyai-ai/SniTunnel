//go:build !android

package witness

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/tls"
	"net"
	"net/netip"
	"slices"
	"testing"
	"time"
)

const secret = "00112233445566778899aabbccddeeff"

func TestTagOnlyOpensWithTheSameSecretAndTime(t *testing.T) {
	k, other := deriveKey(secret), deriveKey(secret+"0")
	now := time.Now()
	sid := SID{1, 2, 3, 4}
	for _, c := range []byte{0, 31, 32, 255} {
		tag := k.tag(sid, c, epoch(now))
		for _, d := range []time.Duration{-epochSec * time.Second, 0, epochSec * time.Second} {
			if s, ctr, ok := k.check(tag[:], now.Add(d)); !ok || s != sid || ctr != c {
				t.Fatalf("ctr %d at %v: %v %d %v", c, d, s, ctr, ok)
			}
		}
		if _, _, ok := k.check(tag[:], now.Add(3*epochSec*time.Second)); ok {
			t.Fatal("علامة قديمة اتقبلت")
		}
		if _, _, ok := other.check(tag[:], now); ok {
			t.Fatal("سر تاني اتقبل")
		}
	}
	if deriveKey(" "+secret+"\n") != k || deriveKey("AA11") != deriveKey("aa11") {
		t.Fatal("المفتاح لازم يطلع واحد على الجهتين")
	}
}

func TestReportAndReplyRoundTrip(t *testing.T) {
	k := deriveKey(secret)
	var r Report
	for i := range r.TCP {
		r.TCP[i] = byte(i % 32)
	}
	for _, c := range []byte{32, 40, 255} {
		r.mark(c)
	}
	b := k.reply([9]byte{}, SID{9}, 77, &r)
	if got, ok := k.openReply(b, SID{9}, 77); !ok || got != r {
		t.Fatal("التقرير اتغيّر في الطريق")
	}
	if !r.got(40) || r.got(41) || r.got(5) {
		t.Fatal("got/mark")
	}
	if len(b) >= smallMin {
		t.Fatalf("الرد (%d) لازم يبقى أصغر من أصغر تجربة (%d)", len(b), smallMin)
	}
	for i := 9; i < len(b); i++ {
		x := slices.Clone(b)
		x[i] ^= 1
		if _, ok := k.openReply(x, SID{9}, 77); ok {
			t.Fatalf("رد متعدّل في بايت %d اتقبل", i)
		}
	}
}

func TestSynCodesAreUnique(t *testing.T) {
	k := deriveKey(secret)
	for i := range 200 {
		c := k.synCodes(SID{byte(i)})
		s := slices.Clone(c[:])
		slices.Sort(s)
		if len(slices.Compact(s)) != tcpSlots || s[0] < mssMin || s[len(s)-1] >= mssMin+mssCodes {
			t.Fatal("كود متكرر أو برّه المدى")
		}
	}
}

// مكتبة TLS الحقيقية بتقرا رسالتنا
func TestClientHelloIsRealTLS(t *testing.T) {
	k := deriveKey(secret)
	tag := k.tag(SID{1}, 3, epoch(time.Now()))
	h := clientHello("yt3.ggpht.com", tag)
	if !bytes.Equal(tcpTag(h), tag[:]) {
		t.Fatal("العلامة ضاعت")
	}
	a, b := net.Pipe()
	name := make(chan string, 1)
	go func() {
		tls.Server(b, &tls.Config{GetConfigForClient: func(i *tls.ClientHelloInfo) (*tls.Config, error) { name <- i.ServerName; return nil, net.ErrClosed }}).Handshake()
		b.Close()
	}()
	go a.Write(h)
	select {
	case n := <-name:
		if n != "yt3.ggpht.com" {
			t.Fatal(n)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("مكتبة TLS ماقبلتش الرسالة")
	}
}

// بنفكّ الحزمة زي أي جهاز فحص (RFC 9001): الاسم لازم يبان، والطول أقل من 1200 عشان خادم QUIC حقيقي يسكت
func TestQuicInitialDecrypts(t *testing.T) {
	k := deriveKey(secret)
	for n := bigMin; n <= bigMax; n++ {
		tag := k.tag(SID{7}, 100, epoch(time.Now()))
		p := quicInitial("www.youtube.com", tag, n)
		if len(p) != n || n >= 1200 || !bytes.Equal(udpTag(p), tag[:]) {
			t.Fatalf("طول %d", len(p))
		}
		key, iv, hp := initialKeys(p[6:14])
		const pn = 26
		h, _ := aes.NewCipher(hp)
		var m [16]byte
		h.Encrypt(m[:], p[pn+4:pn+20])
		p[0] ^= m[0] & 15
		p[pn] ^= m[1]
		p[pn+1] ^= m[2]
		blk, _ := aes.NewCipher(key)
		g, _ := cipher.NewGCM(blk)
		iv[len(iv)-1] ^= p[pn+1]
		iv[len(iv)-2] ^= p[pn]
		d, err := g.Open(nil, iv, p[pn+2:], p[:pn+2])
		if err != nil || !bytes.Contains(d, []byte("www.youtube.com")) {
			t.Fatal("الحزمة مابتتفكّش أو الاسم مش جواها", err)
		}
	}
}

func TestWitnessAnswersOnlyTaggedPackets(t *testing.T) {
	k := deriveKey(secret)
	w := newWitness([]Key{deriveKey("another-long-secret"), k})
	ph, sv := netip.MustParseAddr("198.51.100.7"), netip.MustParseAddr("203.0.113.10")
	sid, ep := SID{5, 6, 7, 8}, epoch(time.Now())
	if w.see(udpPacket(ph, sv, 5000, 443, random(smallMin)), false) != nil {
		t.Fatal("رد على حزمة غريبة")
	}
	req := udpPacket(ph, sv, 5000, 443, quicInitial("a.example", k.tag(sid, 40, ep), bigMin))
	b := w.see(req, false)
	p, ok := parseIP(b)
	if !ok || p.src != sv || p.dst != ph || p.sp != 443 || p.dp != 5000 || len(b) >= len(req)/4 {
		t.Fatal("الرد مش سليم أو كبير")
	}
	if r, ok := k.openReply(p.data, sid, 40); !ok || !r.got(40) || r.got(41) {
		t.Fatal("التقرير غلط")
	}
	if w.see(req, false) != nil {
		t.Fatal("رد مرتين على نفس الحزمة")
	}
	w.now = func() time.Time { return time.Now().Add(keepFor + time.Minute) }
	w.sweep()
	if len(w.sessions)+len(w.flows)+len(w.order) != 0 {
		t.Fatal("لسه فاكر بعد 30 دقيقة")
	}
}

func TestFlowTableStaysBounded(t *testing.T) {
	w := newWitness([]Key{deriveKey(secret)})
	for i := range uint64(3 * maxFlows) {
		w.add(i, &flow{bits: bSynIn})
	}
	if len(w.flows) != maxFlows || len(w.order) != maxFlows || w.flows[3*maxFlows-1] == nil {
		t.Fatal(len(w.flows), len(w.order))
	}
}

func TestSecretsInServerConfigs(t *testing.T) {
	const id = "3f2504e0-4f89-41d3-9a0c-0305e82c3301" // مثال من ويكيبيديا
	got := secretsIn(`{"clients":[{"id": "` + id + `"}],"shortIds":["0123456789abcdef"]}`)
	got = append(got, secretsIn("listen: :443\nauth:\n  type: password\n  password: \"0123456789abcdef0\"\nobfs:\n  type: salamander\n  salamander:\n    password: not-this-one-please\n")...)
	got = append(got, secretsIn("auth:\n  type: password\n  password: short\n")...)
	if !slices.Equal(got, []string{id, "0123456789abcdef0"}) {
		t.Fatal(got)
	}
}

// كل نوع لوحده وكل نوعين مع بعض: لو كل التجارب اتعملت والنتيجة نضيفة، الحقيقة لازم تبقى جوه الحكم
func TestEveryRuleIsRecognised(t *testing.T) {
	t.Setenv("WITNESS_LAB", "1")
	for _, h := range hyps {
		var ev []seen
		for range 2 {
			for i := range probes {
				ev = append(ev, seen{&probes[i], expect(h, &probes[i])})
			}
		}
		v := judge(ev)
		if v.Status != "ok" || !slices.ContainsFunc(v.Group, func(g []string) bool { return slices.Equal(g, h.names()) }) {
			t.Fatalf("%v ← %+v", h.names(), v)
		}
	}
}

func TestImpossibleResultIsUnknown(t *testing.T) {
	var ev []seen
	for range 2 {
		for i := range probes {
			f := expect(0, &probes[i])
			if probes[i].id == "T4" { // المنفذ البديل بس هو اللي مقفول — مفيش نوع كده في المكتبة
				f = []fact{-1, -1, 0, 0, 0}
			}
			ev = append(ev, seen{&probes[i], f})
		}
	}
	if v := judge(ev); v.Status != "unknown" {
		t.Fatalf("%+v", v)
	}
}
