package witness

// الرسايل بين «المحقّق» (الموبايل) و«الشاهد» (الخادم) — problems.md #100.
//
// المفتاح مشتق من سر الاتنين عارفينه أصلاً (UUID بتاع VLESS أو كلمة مرور Hysteria2)، فمفيش حاجة تتنسخ.
// كل رسالة عليها علامة 16 بايت شكلها عشوائي: من غير المفتاح ماتتميّزش عن أي بيانات، والشاهد مابيردّش على غيرها.

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/binary"
	"strings"
	"time"
)

const (
	tcpSlots = 32 // عدّاد 0..31: كل تجربة TCP واحد
	calSlot  = 31 // معايرة: SYN على منفذ متفق عليه — علامة الـ MSS بتوصل سليمة على الشبكة دي؟
	udpSlots = 224
	tagLen   = 16
	repLen   = tcpSlots*5/8 + udpSlots/8 // 20 + 28
	replyLen = 9 + tagLen + repLen

	epochSec = 600              // العلامة صالحة للفترة دي واللي جنبها (لحد 20 دقيقة)
	keepFor  = 30 * time.Minute // أطول من صلاحية العلامة: رسالة قديمة متعادة مابتاخدش رد تاني

	smallMin, smallMax = 220, 239   // UDP صغير
	bigMin, bigMax     = 1180, 1199 // UDP كبير وQUIC: أقل من 1200 بالقصد — خادم QUIC الحقيقي بيتجاهلها من غير رد
	rawLen             = 300        // TCP مش TLS

	mssMin, mssCodes = 800, 450 // العلامة جوه الـ SYN نفسه: قيمة MSS (من غير root). أقل من أي MSS عادي
	calMin, calPorts = 20000, 12000
)

// بتات تجربة TCP زي ما الخادم شافها
const (
	bSynIn  = 1 << iota // الـ SYN وصل (في المعايرة: وبالـ MSS بتاعه)
	bSynOut             // الخادم رد عليه
	bDatIn              // أول بيانات وصلت (في المعايرة: وصل بس الشبكة غيّرت الـ MSS)
	bDatOut             // الخادم رد على البيانات (أو قفل)
	bRstOut             // الخادم نفسه بعت RST — فالـ RST عند الموبايل مش من الشبكة
)

type Key [32]byte

func deriveKey(secret string) Key {
	m := hmac.New(sha256.New, []byte("snitunnel-witness-v1"))
	m.Write([]byte(strings.ToLower(strings.TrimSpace(secret))))
	return Key(m.Sum(nil))
}

// السر لازم يكون عشوائي طويل: العلامات ظاهرة على الشبكة، وكلمة مرور قصيرة كانت هتتخمّن منها
func goodSecret(s string) bool { return len(strings.TrimSpace(s)) >= 16 }

func (k *Key) prf(label string, parts ...[]byte) []byte {
	m := hmac.New(sha256.New, k[:])
	m.Write([]byte(label))
	for _, p := range parts {
		m.Write(p)
	}
	return m.Sum(nil)
}

type SID [4]byte

func epoch(t time.Time) uint32 { return uint32(t.Unix() / epochSec) }

func (k *Key) tag(sid SID, ctr byte, ep uint32) (t [tagLen]byte) {
	copy(t[:], sid[:])
	t[4] = ctr ^ k.prf("ctr", sid[:])[0]
	copy(t[5:], k.prf("tag", sid[:], []byte{ctr}, binary.BigEndian.AppendUint32(nil, ep)))
	return
}

func (k *Key) check(b []byte, now time.Time) (sid SID, ctr byte, ok bool) {
	if len(b) < tagLen {
		return
	}
	copy(sid[:], b)
	ctr = b[4] ^ k.prf("ctr", sid[:])[0]
	for d := -1; d <= 1; d++ {
		want := k.tag(sid, ctr, epoch(now)+uint32(d))
		if hmac.Equal(want[:], b[:tagLen]) {
			return sid, ctr, true
		}
	}
	return
}

// كود MSS لكل تجربة TCP في الجلسة — من غير تكرار جوه الجلسة
func (k *Key) synCodes(sid SID) (c [tcpSlots]uint16) {
	used := map[uint16]bool{}
	for i := range c {
		v := binary.BigEndian.Uint16(k.prf("syn", sid[:], []byte{byte(i)})) % mssCodes
		for used[v] {
			v = (v + 1) % mssCodes
		}
		used[v] = true
		c[i] = mssMin + v
	}
	return
}

func (k *Key) calPort(sid SID) int {
	return calMin + int(binary.BigEndian.Uint16(k.prf("cal", sid[:]))%calPorts)
}

// Report = اللي الخادم شافه من الجلسة كلها
type Report struct {
	TCP [tcpSlots]byte
	UDP [udpSlots / 8]byte
}

func (r *Report) got(ctr byte) bool {
	i := int(ctr) - tcpSlots
	return i >= 0 && r.UDP[i/8]>>(i%8)&1 == 1
}
func (r *Report) mark(ctr byte) {
	i := int(ctr) - tcpSlots
	r.UDP[i/8] |= 1 << (i % 8)
}
func (r *Report) merge(o *Report) {
	for i := range r.TCP {
		r.TCP[i] |= o.TCP[i]
	}
	for i := range r.UDP {
		r.UDP[i] |= o.UDP[i]
	}
}
func (r *Report) bytes() []byte {
	b := make([]byte, tcpSlots*5/8, repLen)
	for i, v := range r.TCP {
		for j := 0; j < 5; j++ {
			b[(i*5+j)/8] |= (v >> j & 1) << ((i*5 + j) % 8)
		}
	}
	return append(b, r.UDP[:]...)
}
func parseReport(b []byte) (r Report, ok bool) {
	if len(b) != repLen {
		return
	}
	for i := range r.TCP {
		for j := 0; j < 5; j++ {
			r.TCP[i] |= (b[(i*5+j)/8] >> ((i*5 + j) % 8) & 1) << j
		}
	}
	copy(r.UDP[:], b[tcpSlots*5/8:])
	return r, true
}

// رد الشاهد: 9 بايت شكل + 16 تأكيد + التقرير متشفّر. أصغر من أصغر رسالة، فمايتستخدمش في تضخيم هجوم.
func (k *Key) reply(lead [9]byte, sid SID, ctr byte, r *Report) []byte {
	p := r.bytes()
	out := append(lead[:], k.prf("rep", sid[:], []byte{ctr}, p)[:tagLen]...)
	return append(out, k.crypt(sid, ctr, p)...)
}
func (k *Key) crypt(sid SID, ctr byte, p []byte) []byte {
	ks := append(k.prf("ks0", sid[:], []byte{ctr}), k.prf("ks1", sid[:], []byte{ctr})...)
	out := make([]byte, len(p))
	for i := range p {
		out[i] = p[i] ^ ks[i]
	}
	return out
}
func (k *Key) openReply(b []byte, sid SID, ctr byte) (Report, bool) {
	if len(b) != replyLen {
		return Report{}, false
	}
	p := k.crypt(sid, ctr, b[9+tagLen:])
	if !hmac.Equal(k.prf("rep", sid[:], []byte{ctr}, p)[:tagLen], b[9:9+tagLen]) {
		return Report{}, false
	}
	return parseReport(p)
}
