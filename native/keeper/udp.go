package main

// UDP من hev (UDP ASSOCIATE):
//   - DNS (منفذ dnsPort) ← جوه الجلسة كـ DNS على TCP، فبيكمّل حتى لو الحامل وقع ورجع.
//   - QUIC (UDP 443) ← يترمي لو noQuic، فالتطبيقات (يوتيوب وغيره) ترجع لـ TCP المحمي.
//   - أي UDP تاني (مكالمات) ← للمحرّك مباشرة زي قبل keeper (مش محمي).

import (
	"bufio"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"strconv"
	"sync"
	"time"
)

// socksUDPAssociate: يفتح UDP ASSOCIATE على SOCKS المحرّك ويرجّع اتصال التحكم وعنوان الـ relay
func socksUDPAssociate(proxy string) (net.Conn, *net.UDPAddr, error) {
	c, err := net.DialTimeout("tcp", proxy, 5*time.Second)
	if err != nil {
		return nil, nil, err
	}
	c.SetDeadline(time.Now().Add(5 * time.Second))
	fail := func(e error) (net.Conn, *net.UDPAddr, error) { c.Close(); return nil, nil, e }
	if _, err := c.Write([]byte{5, 1, 0, 5, 3, 0, 1, 0, 0, 0, 0, 0, 0}); err != nil {
		return fail(err)
	}
	r := make([]byte, 2)
	if _, err := io.ReadFull(c, r); err != nil || r[1] != 0 {
		return fail(errors.New("SOCKS رفض طريقة الدخول"))
	}
	h := make([]byte, 4)
	if _, err := io.ReadFull(c, h); err != nil {
		return fail(err)
	}
	if h[1] != 0 {
		return fail(errors.New("SOCKS رفض UDP"))
	}
	host, err := readAddr(c, h[3])
	if err != nil {
		return fail(err)
	}
	pb := make([]byte, 2)
	if _, err := io.ReadFull(c, pb); err != nil {
		return fail(err)
	}
	c.SetDeadline(time.Time{})
	ip := net.ParseIP(host)
	if ip == nil || ip.IsUnspecified() {
		ip = net.IPv4(127, 0, 0, 1)
	}
	return c, &net.UDPAddr{IP: ip, Port: int(binary.BigEndian.Uint16(pb))}, nil
}

// parseUDPHeader: [RSV 2][FRAG 1][ATYP 1][ADDR][PORT 2] ← host, port, طول الهيدر
func parseUDPHeader(b []byte) (string, int, int, error) {
	if len(b) < 4 || b[2] != 0 {
		return "", 0, 0, errBadFrame
	}
	i := 4
	var host string
	switch b[3] {
	case 1:
		if len(b) < i+4+2 {
			return "", 0, 0, errBadFrame
		}
		host = net.IP(b[i : i+4]).String()
		i += 4
	case 4:
		if len(b) < i+16+2 {
			return "", 0, 0, errBadFrame
		}
		host = net.IP(b[i : i+16]).String()
		i += 16
	case 3:
		if len(b) < i+1 {
			return "", 0, 0, errBadFrame
		}
		l := int(b[i])
		i++
		if len(b) < i+l+2 {
			return "", 0, 0, errBadFrame
		}
		host = string(b[i : i+l])
		i += l
	default:
		return "", 0, 0, errBadFrame
	}
	port := int(binary.BigEndian.Uint16(b[i : i+2]))
	return host, port, i + 2, nil
}

type udpUpstream struct {
	mu      sync.Mutex
	ctrl    net.Conn
	relay   *net.UDPAddr
	tried   time.Time
	closed  bool
	proxyFn func() string
	logf    func(string, ...any)
}

// get: الـ relay بتاع المحرّك الحالي (ولو المحرّك اتغيّر أو وقع، نفتح من جديد — مرة كل 2 ثانية بالكتير)
func (u *udpUpstream) get() *net.UDPAddr {
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.closed {
		return nil
	}
	if u.relay != nil {
		return u.relay
	}
	if time.Since(u.tried) < 2*time.Second {
		return nil
	}
	u.tried = time.Now()
	p := u.proxyFn()
	if p == "" || p == "direct" {
		return nil
	}
	ctrl, relay, err := socksUDPAssociate(p)
	if err != nil {
		u.logf("تعذّر فتح UDP عبر %s: %v", p, err)
		return nil
	}
	u.ctrl, u.relay = ctrl, relay
	go func() { // المحرّك قفل التحكم (وقع أو اتغيّر) ← نفتح تاني مع أول حزمة
		io.Copy(io.Discard, ctrl)
		u.mu.Lock()
		if u.ctrl == ctrl {
			u.ctrl, u.relay = nil, nil
		}
		u.mu.Unlock()
		ctrl.Close()
	}()
	return relay
}

func (u *udpUpstream) isRelay(a *net.UDPAddr) bool {
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.relay != nil && u.relay.Port == a.Port && u.relay.IP.Equal(a.IP)
}

func (u *udpUpstream) close() {
	u.mu.Lock()
	defer u.mu.Unlock()
	u.closed = true
	if u.ctrl != nil {
		u.ctrl.Close()
	}
}

// udpHost: مين بيخدم UDP — الجلسة الدائمة ([client]) أو التنزيل المتوازي ([bondClient])
type udpHost struct {
	logf    func(string, ...any)
	proxy   func() string // SOCKS المحرّك للـ UDP العادي
	noQuic  func() bool
	dnsPort int
	open    func(conn net.Conn, target string)
}

func (c *client) udpAssociate(lc net.Conn, br *bufio.Reader) {
	h := &udpHost{logf: c.cfg.logf, noQuic: func() bool { return c.cfg.noQuic }, dnsPort: c.cfg.dnsPort, open: c.openStream, proxy: func() string {
		if rs := c.routes(); len(rs) > 0 {
			return rs[0].socks
		}
		return ""
	}}
	h.associate(lc, br)
}

func (c *udpHost) associate(lc net.Conn, br *bufio.Reader) {
	defer lc.Close()
	pc, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		lc.Write([]byte{5, 1, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer pc.Close()
	la := pc.LocalAddr().(*net.UDPAddr)
	rep := []byte{5, 0, 0, 1, 127, 0, 0, 1, 0, 0}
	binary.BigEndian.PutUint16(rep[8:], uint16(la.Port))
	if _, err := lc.Write(rep); err != nil {
		return
	}
	up := &udpUpstream{logf: c.logf, proxyFn: c.proxy}
	defer up.close()
	go func() { // hev قفل التحكم ← الجلسة دي خلصت
		io.Copy(io.Discard, br)
		pc.Close()
	}()

	var app *net.UDPAddr // hev
	var appMu sync.Mutex
	buf := make([]byte, 64<<10)
	for {
		n, from, err := pc.ReadFromUDP(buf)
		if err != nil {
			return
		}
		if up.isRelay(from) { // رد من المحرّك ← لـ hev زي ما هو (نفس شكل هيدر SOCKS)
			appMu.Lock()
			a := app
			appMu.Unlock()
			if a != nil {
				pc.WriteToUDP(buf[:n], a)
			}
			continue
		}
		appMu.Lock()
		app = from
		appMu.Unlock()
		host, port, hl, err := parseUDPHeader(buf[:n])
		if err != nil {
			continue
		}
		if port == 443 && c.noQuic() {
			continue
		}
		if port == c.dnsPort && n > hl {
			pkt := append([]byte(nil), buf[:n]...)
			go c.dnsOverSession(pc, from, pkt[:hl], pkt[hl:], net.JoinHostPort(host, strconv.Itoa(port)))
			continue
		}
		if relay := up.get(); relay != nil {
			pc.WriteToUDP(buf[:n], relay)
		}
	}
}

// dnsOverSession: سؤال DNS واحد جوه الجلسة (DNS على TCP: طول 2 بايت + الرسالة)
func (c *udpHost) dnsOverSession(pc *net.UDPConn, app *net.UDPAddr, hdr, q []byte, target string) {
	a, b := net.Pipe()
	defer b.Close()
	c.open(a, target)
	b.SetDeadline(time.Now().Add(10 * time.Second))
	msg := make([]byte, 2+len(q))
	binary.BigEndian.PutUint16(msg, uint16(len(q)))
	copy(msg[2:], q)
	if _, err := b.Write(msg); err != nil {
		return
	}
	lb := make([]byte, 2)
	if _, err := io.ReadFull(b, lb); err != nil {
		return
	}
	resp := make([]byte, binary.BigEndian.Uint16(lb))
	if _, err := io.ReadFull(b, resp); err != nil {
		return
	}
	pc.WriteToUDP(append(append([]byte(nil), hdr...), resp...), app)
}
