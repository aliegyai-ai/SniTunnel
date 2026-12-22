package witness

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"net/netip"
)

func random(n int) []byte { b := make([]byte, n); rand.Read(b); return b }
func unhex(s string) []byte {
	b, err := hex.DecodeString(s)
	if err != nil {
		panic(err)
	}
	return b
}
func u16(v int) []byte { return binary.BigEndian.AppendUint16(nil, uint16(v)) }

// ---------- IP ----------

type packet struct {
	proto    byte
	src, dst netip.Addr
	sp, dp   int
	flags    byte   // TCP
	mss      int    // TCP SYN
	data     []byte // بعد هيدر TCP/UDP
}

func parseIP(b []byte) (p packet, ok bool) {
	if len(b) < 20 || b[0]>>4 != 4 {
		return
	}
	ihl := int(b[0]&15) * 4
	if tot := int(binary.BigEndian.Uint16(b[2:])); tot >= ihl && tot < len(b) {
		b = b[:tot]
	}
	p.proto, p.src, p.dst = b[9], netip.AddrFrom4([4]byte(b[12:16])), netip.AddrFrom4([4]byte(b[16:20]))
	if ihl < 20 || len(b) < ihl+8 {
		return
	}
	l := b[ihl:]
	p.sp, p.dp = int(binary.BigEndian.Uint16(l)), int(binary.BigEndian.Uint16(l[2:]))
	switch p.proto {
	case 17:
		p.data = l[8:]
	case 6:
		if len(l) < 20 {
			return
		}
		off := int(l[12]>>4) * 4
		if off < 20 || off > len(l) {
			return
		}
		p.flags, p.data = l[13], l[off:]
		for o := l[20:off]; len(o) >= 2 && o[0] != 0; {
			if o[0] == 1 {
				o = o[1:]
				continue
			}
			n := int(o[1])
			if n < 2 || n > len(o) {
				break
			}
			if o[0] == 2 && n == 4 {
				p.mss = int(binary.BigEndian.Uint16(o[2:]))
			}
			o = o[n:]
		}
	default:
		return
	}
	return p, true
}

func sum(b []byte, s uint32) uint32 {
	for ; len(b) >= 2; b = b[2:] {
		s += uint32(b[0])<<8 | uint32(b[1])
	}
	if len(b) == 1 {
		s += uint32(b[0]) << 8
	}
	return s
}
func fold(s uint32) uint16 {
	for s > 0xffff {
		s = s>>16 + s&0xffff
	}
	return ^uint16(s)
}

func udpPacket(src, dst netip.Addr, sp, dp int, data []byte) []byte {
	n := 28 + len(data)
	b := make([]byte, 20, n)
	b[0], b[8], b[9] = 0x45, 64, 17
	b[6] = 0x40 // DF
	binary.BigEndian.PutUint16(b[2:], uint16(n))
	s, d := src.As4(), dst.As4()
	copy(b[12:], s[:])
	copy(b[16:], d[:])
	binary.BigEndian.PutUint16(b[10:], fold(sum(b, 0)))
	b = append(b, u16(sp)...)
	b = append(b, u16(dp)...)
	b = append(b, u16(8+len(data))...)
	b = append(append(b, 0, 0), data...)
	c := fold(sum(b[20:], sum(b[12:20], 17+uint32(8+len(data)))))
	if c == 0 {
		c = 0xffff
	}
	binary.BigEndian.PutUint16(b[26:], c)
	return b
}

// ---------- TLS ----------

func ext(t int, d []byte) []byte { return append(append(u16(t), u16(len(d))...), d...) }
func sniExt(name string) []byte {
	l := append(append([]byte{0}, u16(len(name))...), name...)
	return ext(0, append(u16(len(l)), l...))
}

// ClientHello عادي (TLS 1.3 و1.2) — session id = العلامة + 16 عشوائي، زي أي متصفح
func clientHello(name string, tag [tagLen]byte) []byte {
	e := sniExt(name)
	e = append(e, ext(0x0a, unhex("0006001d00170018"))...)
	e = append(e, ext(0x0b, unhex("0100"))...)
	e = append(e, ext(0x0d, unhex("001004030804040105030805050108060601"))...)
	e = append(e, ext(0x10, unhex("000c02683208687474702f312e31"))...)
	e = append(e, ext(0x2b, unhex("0403040303"))...)
	e = append(e, ext(0x2d, unhex("0101"))...)
	e = append(e, ext(0x33, append(unhex("0024001d0020"), random(32)...))...)
	b := append(unhex("0303"), random(32)...)
	b = append(append(append(b, 32), tag[:]...), random(16)...)
	b = append(b, unhex("000c130113021303c02bc02fc030")...)
	b = append(b, 1, 0)
	b = append(append(b, u16(len(e))...), e...)
	h := append([]byte{1, 0}, append(u16(len(b)), b...)...)
	return append(append([]byte{22, 3, 1}, u16(len(h))...), h...)
}

// العلامة جوه أول بيانات TCP: في session id لو TLS، أو بعد أول 8 بايت لو البيانات عشوائية
func tcpTag(d []byte) []byte {
	switch {
	case len(d) >= 60 && d[0] == 22 && d[1] == 3 && d[5] == 1 && d[43] == 32:
		return d[44:60]
	case len(d) == rawLen:
		return d[8 : 8+tagLen]
	}
	return nil
}
func rawData(tag [tagLen]byte) []byte {
	b := random(rawLen)
	b[0] = 7 // مش TLS (22) ومش HTTP
	copy(b[8:], tag[:])
	return b
}

// ---------- UDP ----------

func isQuic(d []byte) bool {
	return len(d) >= 24 && d[0]&0xC0 == 0xC0 && string(d[1:5]) == "\x00\x00\x00\x01" && d[5] == 8 && d[14] == 8
}

// في QUIC العلامة = رقمي الاتصال (8 + 8)، فالحزمة مطابقة للمواصفات
func udpTag(d []byte) []byte {
	if isQuic(d) {
		return append(append([]byte{}, d[6:14]...), d[15:23]...)
	}
	if len(d) >= 8+tagLen {
		return d[8 : 8+tagLen]
	}
	return nil
}
func randomUDP(tag [tagLen]byte, n int) []byte {
	b := random(n)
	b[0] &= 0x3f // مش QUIC
	copy(b[8:], tag[:])
	return b
}

func quicHead(first byte, tag [tagLen]byte) []byte {
	h := append([]byte{first, 0, 0, 0, 1, 8}, tag[:8]...)
	return append(append(h, 8), tag[8:]...)
}

// باقي حزم الاتصال (Handshake): شكل سليم ومحتوى متشفّر
func quicNext(tag [tagLen]byte, n int) []byte {
	h := quicHead(0xE0|random(1)[0]&15, tag)
	return append(append(h, u16(0x4000|(n-len(h)-2))...), random(n-len(h)-2)...)
}

// QUIC v1 Initial حقيقي (RFC 9001) جواه ClientHello بالاسم — جهاز الفحص بيقدر يفكّه ويقرا الاسم.
// نفس فكرة profile/QuicInitial.kt، بس الحشو جوه الحزمة والعلامة هي رقمي الاتصال.
func quicInitial(name string, tag [tagLen]byte, n int) []byte {
	tp := unhex("01048000ea60" + "040480100000" + "050480100000" + "060480100000" + "070480100000" + "08024080" + "09024080" + "0f08")
	tp = append(tp, tag[8:]...)
	e := append(ext(0x33, append(unhex("0024001d0020"), random(32)...)), ext(0x2b, unhex("020304"))...)
	e = append(e, ext(0x0d, unhex("0012040308040401050308050501020108070808"))...)
	e = append(e, ext(0x0a, unhex("0006001d00170018"))...)
	e = append(append(e, sniExt(name)...), ext(0x10, unhex("0003026833"))...)
	e = append(e, ext(0x39, tp)...)
	b := append(append(unhex("0303"), random(32)...), 0)
	b = append(b, unhex("00061301130213030100")...)
	b = append(append(b, u16(len(e))...), e...)
	hello := append([]byte{1, 0}, append(u16(len(b)), b...)...)

	head := append(quicHead(0xC1, tag), 0) // رقم الحزمة 2 بايت، ومفيش token
	pn := len(head) + 2
	head = append(append(head, u16(0x4000|(n-pn))...), 0, 0)
	pay := append([]byte{6, 0}, append(u16(0x4000|len(hello)), hello...)...)
	pay = append(pay, make([]byte, n-len(head)-16-len(pay))...) // PADDING

	key, iv, hp := initialKeys(tag[:8])
	blk, _ := aes.NewCipher(key)
	gcm, _ := cipher.NewGCM(blk)
	out := gcm.Seal(append([]byte{}, head...), iv, pay, head)
	h, _ := aes.NewCipher(hp)
	var mask [16]byte
	h.Encrypt(mask[:], out[pn+4:pn+20])
	out[0] ^= mask[0] & 15
	out[pn] ^= mask[1]
	out[pn+1] ^= mask[2]
	return out
}

func initialKeys(dcid []byte) (key, iv, hp []byte) {
	mac := func(k []byte, p ...[]byte) []byte {
		m := hmac.New(sha256.New, k)
		for _, x := range p {
			m.Write(x)
		}
		return m.Sum(nil)
	}
	label := func(s []byte, l string, n int) []byte {
		l = "tls13 " + l
		return mac(s, u16(n), []byte{byte(len(l))}, []byte(l), []byte{0, 1})[:n]
	}
	s := label(mac(unhex("38762cf7f55934b34d179ae6a4c80cadccbb7f0a"), dcid), "client in", 32)
	return label(s, "quic key", 16), label(s, "quic iv", 12), label(s, "quic hp", 16)
}
