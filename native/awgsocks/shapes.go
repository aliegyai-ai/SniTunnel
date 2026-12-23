package main

// «قياس الشكل» (awgsocks -shapes، 2.99.52): أنهي شكل بيعدّي على الشبكة دي؟ في تشغيلة واحدة وبمصافحة واحدة، لأن كذا طريقة بنفس
// المفتاح ماينفعش يشتغلوا مع بعض (الخادم بيرد على آخر واحد كلّمه).
//
//  1. المصافحة العادية (I1 ثم junk ثم الرسالة). لو مفيش رد في altAfter: نفس الرسالة لوحدها في منفذ جديد، وفي منفذ تاني بعد I1 على طول.
//     المنفذ اللي الرد جه عليه = اللي بيعدّي.
//  2. منفذ جديد وفيه 16 سؤال DNS ورا بعض: آخر واحد رجع رده = كام حزمة بتعدّي من المنفذ الواحد.
//  3. وفي نفس اللحظة سؤال كبير بكل حجم، كل واحد في منفذ لوحده: أكبر حجم رجع = الـ MTU.
//
// السطر اللي التطبيق بيقراه (AwgBridge.tailor):  SHAPE cut=N mtu=M i1=0|1 handshake_ms=.. dns_ms=..

import (
	"encoding/binary"
	"fmt"
	"net"
	"net/netip"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

const (
	altAfter = 700 * time.Millisecond
	inRow    = 16   // أسئلة ورا بعض في نفس المنفذ
	bigQ     = 300  // حزمة أكبر من كده = سؤال كبير، في منفذ لوحده
	noLimit  = 1000 // cut اللي معناه «من غير حد»، بس لسه من غير junk
)

type probeBind struct {
	*cutBind
	plain map[*net.UDPConn]bool // المنافذ اللي اتبعتت فيها رسالة المصافحة لوحدها
	won   *net.UDPConn
	dress bool         // لازم I1 في أول كل منفذ
	row   *net.UDPConn // منفذ الأسئلة الصغيرة في الجولة دي (nil = أول الجولة)
}

func newProbeBind(s shape) *probeBind {
	p := &probeBind{cutBind: newCutBind(s), plain: map[*net.UDPConn]bool{}}
	p.heard = func(c *net.UDPConn) {
		if p.won == nil {
			p.won, p.dress = c, !p.plain[c] && s.decoys > 0
		}
	}
	return p
}

func (p *probeBind) Send(bufs [][]byte, ep conn.Endpoint) error {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.done == nil {
		return net.ErrClosed
	}
	if p.won == nil { // لسه مفيش نفق، فكل ده مصافحة
		p.decoy = bufs[:min(p.decoys, len(bufs)-1)]
		if err := p.open(ep); err != nil {
			return err
		}
		p.write(bufs...)
		if len(bufs) > 1 {
			hello, done := bufs[len(bufs)-1:], p.done
			time.AfterFunc(altAfter, func() {
				p.mu.Lock()
				defer p.mu.Unlock()
				if p.won != nil || p.done != done {
					return
				}
				if p.open(ep) == nil {
					p.plain[p.ports[len(p.ports)-1]] = true
					p.write(hello...)
				}
				if p.decoys > 0 && p.open(ep) == nil {
					p.write(p.decoy...)
					p.write(hello...)
				}
			})
		}
		return nil
	}
	hello := len(bufs) > 1 // إعادة مصافحة في النص: بالشكل اللي نجح، ومن غير ما تلخبط العدّ
	if hello && !p.dress {
		bufs = bufs[len(bufs)-1:]
	}
	for i, b := range bufs {
		small := !hello && len(b) <= bigQ
		if hello && i == 0 || !hello && !small || p.row == nil && len(b) > p.idleLen {
			if err := p.open(ep); err != nil {
				return err
			}
			if p.dress && !hello {
				p.write(p.decoy...)
			}
			if small {
				p.row = p.ports[len(p.ports)-1]
			}
		}
		if small && p.row != nil {
			p.row.Write(b)
		} else {
			p.write(b)
		}
	}
	return nil
}

// question: سؤال DNSKEY للجذر (رده كبير، فبيجرّب الطريقين) بحشو EDNS لحد [size] بايت (0 = من غير حشو)
func question(id uint16, size int) []byte {
	b := binary.BigEndian.AppendUint16(nil, id)
	if size == 0 {
		return append(b, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 1) // NS للجذر
	}
	b = append(b, 1, 0, 0, 1, 0, 0, 0, 0, 0, 1, 0, 0, 48, 0, 1, 0, 0, 41)
	b = binary.BigEndian.AppendUint16(b, uint16(size))
	pad := size - len(b) - 10
	b = append(b, 0, 0, 0x80, 0) // DO
	b = binary.BigEndian.AppendUint16(b, uint16(pad+4))
	b = binary.BigEndian.AppendUint16(b, 12)
	return append(binary.BigEndian.AppendUint16(b, uint16(pad)), make([]byte, pad)...)
}

type measured struct {
	row   int // كام سؤال ورا بعض عدّوا
	size  int // أكبر حجم رجع (0 = ولا واحد)
	small bool
	dns   time.Duration
}

func (m *measured) round(tnet *netstack.Net, dns netip.Addr, sizes []int) {
	c, err := tnet.DialUDPAddrPort(netip.AddrPort{}, netip.AddrPortFrom(dns, 53))
	if err != nil {
		return
	}
	defer c.Close()
	t0 := time.Now()
	for i := range inRow {
		c.Write(question(uint16(i), 0))
	}
	for i, s := range sizes {
		c.Write(question(uint16(inRow+i), min(s, 1260)-28)) // 1232 = أكبر سؤال كل خوادم DNS بتقبله
	}
	b, end := make([]byte, 4096), t0.Add(1500*time.Millisecond)
	for left := inRow + len(sizes); left > 0; left-- {
		c.SetReadDeadline(end)
		n, err := c.Read(b)
		if err != nil {
			return
		}
		if n < 12 {
			continue
		}
		if m.dns == 0 {
			m.dns = time.Since(t0)
		}
		// بعد أول رد: الباقي المفروض ييجي وراه على طول
		if e := time.Now().Add(min(m.dns, 400*time.Millisecond) + 200*time.Millisecond); e.Before(end) {
			end = e
		}
		if id := int(binary.BigEndian.Uint16(b)); id < inRow {
			m.row, m.small = max(m.row, id+1), true
		} else if id < inRow+len(sizes) {
			m.size = max(m.size, sizes[id-inRow])
		}
	}
}

// measure بعد المصافحة: جولة، ولو فيها حاجة ناقصة جولة تانية (ممكن تكون حزمة ضاعت بس)
func (p *probeBind) measure(tnet *netstack.Net, cfg *config, hs time.Duration) string {
	var m measured
	var sizes []int
	for _, s := range []int{cfg.mtu, 900, 576} {
		if s <= cfg.mtu && (len(sizes) == 0 || s < sizes[len(sizes)-1]) {
			sizes = append(sizes, s)
		}
	}
	for i := range 2 {
		p.mu.Lock()
		p.row = nil
		p.mu.Unlock()
		m.round(tnet, cfg.dns[i%len(cfg.dns)], sizes)
		if m.row > inRow-3 && m.size == cfg.mtu {
			break
		}
	}
	p.mu.Lock()
	dress, tricked := p.dress, p.decoys > 0
	p.mu.Unlock()
	cut, mtu := m.row, m.size
	if dress {
		cut += p.decoys
	}
	switch {
	case m.row > inRow-3 && (dress || !tricked): // مفيش حد، والشكل العادي بيعدّي
		cut = 0
	case m.row > inRow-3:
		cut = noLimit
	case !m.small: // المصافحة عدّت ومفيش ولا رد: DNS واقف، أو أول حزمة بس
		cut = 1
	}
	if mtu == 0 { // ولا حجم رجع: غالباً خادم DNS مابيحبش الحشو — الاختبار الكامل هو اللي يحكم
		mtu = cfg.mtu
	}
	i1 := 0
	if dress || !tricked || cut == 1 {
		i1 = 1 // مع cut=1 مالوش مكان أصلاً (fit)، فنسيب إعداد المستخدم زي ما هو
	}
	line := fmt.Sprintf("SHAPE cut=%d mtu=%d i1=%d handshake_ms=%d", cut, mtu, i1, hs.Milliseconds())
	if m.dns > 0 {
		line += fmt.Sprintf(" dns_ms=%d", m.dns.Milliseconds())
	}
	return line
}
