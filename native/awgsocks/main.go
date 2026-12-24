// awgsocks: عميل AmneziaWG كامل في مساحة المستخدم (من غير TUN حقيقي ومن غير root).
//
// بيقرا ملف .conf بنفس صيغة تطبيق AmneziaWG، ويعمل النفق جوه netstack (gVisor)،
// وبعدين بيفتح SOCKS5 محلي (CONNECT + UDP ASSOCIATE) — فالتطبيق بيوصّله بـ hev-socks5-tunnel
// زي Hysteria2 وXray بالظبط.
//
//	awgsocks -c client.conf -listen 127.0.0.1:10808      تشغيل عادي
//	awgsocks -c client.conf -test                        اختبار: مصافحة + DNS جوه النفق وبعدين يقفل
//	awgsocks -c client.conf -shapes                      أنهي شكل حزم بيعدّي (shapes.go) وبعدين يقفل
//
// السطور اللي التطبيق بيقراها:
//
//	READY handshake_ms=N           الـ SOCKS فتح بعد مصافحة ناجحة
//	TEST ok handshake_ms=N dns_ms=M
//	FATAL <سبب>                    فشل — والعملية بتقفل بكود 1
package main

import (
	"bufio"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
	"golang.org/x/time/rate"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
)

func fatal(format string, a ...any) {
	fmt.Printf("FATAL "+format+"\n", a...)
	os.Exit(1)
}

// ───────────────────────── قراءة ملف الإعداد ─────────────────────────

type config struct {
	uapi      string
	addresses []netip.Addr
	dns       []netip.Addr
	mtu       int
	endpoint  string
	shape     shape
}

// مفاتيح التمويه بتاعة AmneziaWG — بتتبعت للمحرّك زي ما هي (بحروف صغيرة)
var awgKeys = map[string]bool{
	"jc": true, "jmin": true, "jmax": true,
	"s1": true, "s2": true, "s3": true, "s4": true,
	"h1": true, "h2": true, "h3": true, "h4": true,
	"i1": true, "i2": true, "i3": true, "i4": true, "i5": true,
}

func keyHex(b64 string) (string, error) {
	raw, err := base64.StdEncoding.DecodeString(strings.TrimSpace(b64))
	if err != nil || len(raw) != 32 {
		return "", errors.New("مفتاح مش صحيح (لازم base64 طوله 32 بايت)")
	}
	return hex.EncodeToString(raw), nil
}

func splitList(v string) []string {
	var out []string
	for _, p := range strings.Split(v, ",") {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

func parseConfig(path string) (*config, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()

	c := &config{mtu: 1280}
	var iface, peer strings.Builder
	section := ""
	peers := 0
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64*1024), 4*1024*1024) // سطور I1 ممكن تبقى طويلة جداً
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if i := strings.IndexAny(line, "#;"); i == 0 {
			if s, ok := strings.CutPrefix(line, "#shape "); ok { // 2.99.52: «الترزي» (shape.go)
				if c.shape, err = parseShape(s); err != nil {
					return nil, err
				}
			}
			continue
		}
		if line == "" {
			continue
		}
		if strings.HasPrefix(line, "[") {
			section = strings.ToLower(strings.Trim(line, "[] "))
			if section == "peer" {
				peers++
			}
			continue
		}
		eq := strings.IndexByte(line, '=')
		if eq < 0 {
			continue
		}
		k := strings.ToLower(strings.TrimSpace(line[:eq]))
		v := strings.TrimSpace(line[eq+1:])
		switch section {
		case "interface":
			switch {
			case k == "privatekey":
				h, err := keyHex(v)
				if err != nil {
					return nil, fmt.Errorf("PrivateKey: %w", err)
				}
				fmt.Fprintf(&iface, "private_key=%s\n", h)
			case k == "listenport":
				fmt.Fprintf(&iface, "listen_port=%s\n", v)
			case k == "address":
				for _, a := range splitList(v) {
					p, err := netip.ParsePrefix(a)
					if err != nil {
						ad, err2 := netip.ParseAddr(a)
						if err2 != nil {
							return nil, fmt.Errorf("Address غلط: %s", a)
						}
						c.addresses = append(c.addresses, ad)
						continue
					}
					c.addresses = append(c.addresses, p.Addr())
				}
			case k == "dns":
				for _, d := range splitList(v) {
					if ad, err := netip.ParseAddr(d); err == nil {
						c.dns = append(c.dns, ad)
					}
				}
			case k == "mtu":
				m, err := strconv.Atoi(v)
				if err != nil || m < 576 || m > 1500 {
					return nil, fmt.Errorf("MTU غلط: %s", v)
				}
				c.mtu = m
			case awgKeys[k]:
				fmt.Fprintf(&iface, "%s=%s\n", k, v)
			}
		case "peer":
			if peers > 1 {
				continue // بنستخدم أول Peer بس
			}
			switch k {
			case "publickey":
				h, err := keyHex(v)
				if err != nil {
					return nil, fmt.Errorf("PublicKey: %w", err)
				}
				fmt.Fprintf(&peer, "public_key=%s\n", h)
			case "presharedkey":
				h, err := keyHex(v)
				if err != nil {
					return nil, fmt.Errorf("PresharedKey: %w", err)
				}
				fmt.Fprintf(&peer, "preshared_key=%s\n", h)
			case "endpoint":
				c.endpoint = v
			case "persistentkeepalive":
				fmt.Fprintf(&peer, "persistent_keepalive_interval=%s\n", v)
			case "allowedips":
				for _, a := range splitList(v) {
					fmt.Fprintf(&peer, "allowed_ip=%s\n", a)
				}
			}
		}
	}
	if err := sc.Err(); err != nil {
		return nil, err
	}
	if !strings.Contains(iface.String(), "private_key=") {
		return nil, errors.New("PrivateKey ناقص في [Interface]")
	}
	if !strings.Contains(peer.String(), "public_key=") {
		return nil, errors.New("PublicKey ناقص في [Peer]")
	}
	if c.endpoint == "" {
		return nil, errors.New("Endpoint ناقص في [Peer]")
	}
	if len(c.addresses) == 0 {
		return nil, errors.New("Address ناقص في [Interface]")
	}
	if len(c.dns) == 0 {
		c.dns = []netip.Addr{netip.MustParseAddr("1.1.1.1"), netip.MustParseAddr("8.8.8.8")}
	}
	if !strings.Contains(peer.String(), "allowed_ip=") {
		peer.WriteString("allowed_ip=0.0.0.0/0\n")
	}

	// Endpoint ممكن يبقى اسم دومين — بنحوّله لـ IP (المحرّك بيقبل IP بس)
	ep, err := resolveEndpoint(c.endpoint)
	if err != nil {
		return nil, err
	}
	c.endpoint = ep
	c.uapi = c.shape.fit(iface.String()) + "replace_peers=true\n" + peer.String() + "endpoint=" + ep + "\n"
	return c, nil
}

func resolveEndpoint(ep string) (string, error) {
	host, port, err := net.SplitHostPort(ep)
	if err != nil {
		return "", fmt.Errorf("Endpoint غلط (لازم host:port): %s", ep)
	}
	if ad, err := netip.ParseAddr(host); err == nil {
		return netip.AddrPortFrom(ad, mustPort(port)).String(), nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip", host)
	if err != nil || len(ips) == 0 {
		return "", fmt.Errorf("مش قادر أحل اسم السيرفر %s", host)
	}
	pick := ips[0]
	for _, ip := range ips {
		if ip.Unmap().Is4() {
			pick = ip.Unmap()
			break
		}
	}
	return netip.AddrPortFrom(pick, mustPort(port)).String(), nil
}

func mustPort(p string) uint16 {
	n, _ := strconv.Atoi(p)
	return uint16(n)
}

// ───────────────────────── المصافحة ─────────────────────────

func handshakeDone(dev *device.Device) bool {
	s, err := dev.IpcGet()
	if err != nil {
		return false
	}
	for _, l := range strings.Split(s, "\n") {
		if strings.HasPrefix(l, "last_handshake_time_sec=") {
			return strings.TrimPrefix(l, "last_handshake_time_sec=") != "0"
		}
	}
	return false
}

// بنبعت استعلام DNS صغير جوه النفق عشان المحرّك يبدأ المصافحة فوراً
func kick(tnet *netstack.Net, dns netip.Addr) {
	c, err := tnet.DialUDPAddrPort(netip.AddrPort{}, netip.AddrPortFrom(dns, 53))
	if err != nil {
		return
	}
	defer c.Close()
	q := []byte{0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1} // استعلام للجذر "."
	c.Write(q)
}

func waitHandshake(dev *device.Device, tnet *netstack.Net, dns netip.Addr, timeout time.Duration) (time.Duration, bool) {
	t0 := time.Now()
	lastKick := time.Time{}
	for time.Since(t0) < timeout {
		if handshakeDone(dev) {
			return time.Since(t0), true
		}
		if time.Since(lastKick) > 2*time.Second {
			go kick(tnet, dns)
			lastKick = time.Now()
		}
		time.Sleep(50 * time.Millisecond)
	}
	return time.Since(t0), false
}

// ───────────────────────── SOCKS5 ─────────────────────────

type socks struct {
	tnet  *netstack.Net
	verb  bool
	local []netip.Addr // عناوين النفق (من Address) — UDP لازم يتربط بواحد منهم
}

func (s *socks) localFor(v6 bool) (netip.Addr, bool) {
	for _, a := range s.local {
		if a.Is6() == v6 {
			return a, true
		}
	}
	return netip.Addr{}, false
}

func (s *socks) resolve(host string) (netip.Addr, error) {
	if ad, err := netip.ParseAddr(host); err == nil {
		return ad.Unmap(), nil
	}
	addrs, err := s.tnet.LookupHost(host)
	if err != nil || len(addrs) == 0 {
		return netip.Addr{}, fmt.Errorf("dns %s: %v", host, err)
	}
	for _, a := range addrs {
		if ad, err := netip.ParseAddr(a); err == nil && ad.Unmap().Is4() {
			return ad.Unmap(), nil
		}
	}
	return netip.ParseAddr(addrs[0])
}

func readAddr(r io.Reader) (string, uint16, error) {
	var t [1]byte
	if _, err := io.ReadFull(r, t[:]); err != nil {
		return "", 0, err
	}
	var host string
	switch t[0] {
	case 1:
		b := make([]byte, 4)
		if _, err := io.ReadFull(r, b); err != nil {
			return "", 0, err
		}
		host = netip.AddrFrom4([4]byte(b)).String()
	case 4:
		b := make([]byte, 16)
		if _, err := io.ReadFull(r, b); err != nil {
			return "", 0, err
		}
		host = netip.AddrFrom16([16]byte(b)).String()
	case 3:
		var l [1]byte
		if _, err := io.ReadFull(r, l[:]); err != nil {
			return "", 0, err
		}
		b := make([]byte, l[0])
		if _, err := io.ReadFull(r, b); err != nil {
			return "", 0, err
		}
		host = string(b)
	default:
		return "", 0, fmt.Errorf("atyp %d", t[0])
	}
	var p [2]byte
	if _, err := io.ReadFull(r, p[:]); err != nil {
		return "", 0, err
	}
	return host, binary.BigEndian.Uint16(p[:]), nil
}

func appendAddr(b []byte, ap netip.AddrPort) []byte {
	a := ap.Addr().Unmap()
	if a.Is4() {
		v := a.As4()
		b = append(b, 1)
		b = append(b, v[:]...)
	} else {
		v := a.As16()
		b = append(b, 4)
		b = append(b, v[:]...)
	}
	return binary.BigEndian.AppendUint16(b, ap.Port())
}

func reply(c net.Conn, code byte, bind netip.AddrPort) {
	if !bind.IsValid() {
		bind = netip.AddrPortFrom(netip.IPv4Unspecified(), 0)
	}
	c.Write(appendAddr([]byte{5, code, 0}, bind))
}

func (s *socks) handle(c net.Conn) {
	defer c.Close()
	c.SetDeadline(time.Now().Add(20 * time.Second))
	br := bufio.NewReader(c)
	var h [2]byte
	if _, err := io.ReadFull(br, h[:]); err != nil || h[0] != 5 {
		return
	}
	methods := make([]byte, h[1])
	if _, err := io.ReadFull(br, methods); err != nil {
		return
	}
	c.Write([]byte{5, 0})
	var req [3]byte
	if _, err := io.ReadFull(br, req[:]); err != nil || req[0] != 5 {
		return
	}
	host, port, err := readAddr(br)
	if err != nil {
		return
	}
	switch req[1] {
	case 1: // CONNECT
		ip, err := s.resolve(host)
		if err != nil {
			reply(c, 4, netip.AddrPort{})
			return
		}
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		rc, err := s.tnet.DialContextTCPAddrPort(ctx, netip.AddrPortFrom(ip, port))
		cancel()
		if err != nil {
			if s.verb {
				fmt.Printf("connect %s:%d: %v\n", host, port, err)
			}
			reply(c, 5, netip.AddrPort{})
			return
		}
		defer rc.Close()
		reply(c, 0, netip.AddrPort{})
		c.SetDeadline(time.Time{})
		done := make(chan struct{}, 2)
		// 2.99.3: «حد السرعة» — القراية نفسها بتستنى، فالضغط بيرجع للتطبيق (TCP) على طول
		go func() { io.Copy(rc, limited(br, upLim)); rc.CloseWrite(); done <- struct{}{} }()
		go func() { io.Copy(c, limited(rc, downLim)); done <- struct{}{} }()
		<-done
		<-done
	case 3: // UDP ASSOCIATE
		s.udpAssociate(c, br)
	default:
		reply(c, 7, netip.AddrPort{})
	}
}

func (s *socks) udpAssociate(ctrl net.Conn, br *bufio.Reader) {
	local, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		reply(ctrl, 1, netip.AddrPort{})
		return
	}
	defer local.Close()
	reply(ctrl, 0, local.LocalAddr().(*net.UDPAddr).AddrPort())
	ctrl.SetDeadline(time.Time{})

	var mu sync.Mutex
	var client *net.UDPAddr
	remotes := map[bool]*gonet.UDPConn{} // اتصال واحد لكل عيلة (IPv4 / IPv6)
	defer func() {
		mu.Lock()
		for _, r := range remotes {
			r.Close()
		}
		mu.Unlock()
	}()

	// من النفق → للتطبيق
	pump := func(remote *gonet.UDPConn) {
		buf := make([]byte, 65535)
		for {
			n, from, err := remote.ReadFrom(buf)
			if err != nil {
				return
			}
			ua, ok := from.(*net.UDPAddr)
			if !ok {
				continue
			}
			mu.Lock()
			cl := client
			mu.Unlock()
			if cl == nil {
				continue
			}
			waitLim(downLim, n)
			pkt := appendAddr([]byte{0, 0, 0}, ua.AddrPort())
			pkt = append(pkt, buf[:n]...)
			local.WriteToUDP(pkt, cl)
		}
	}
	remoteFor := func(v6 bool) *gonet.UDPConn {
		mu.Lock()
		defer mu.Unlock()
		if r := remotes[v6]; r != nil {
			return r
		}
		la, ok := s.localFor(v6)
		if !ok {
			return nil
		}
		r, err := s.tnet.ListenUDPAddrPort(netip.AddrPortFrom(la, 0))
		if err != nil {
			if s.verb {
				fmt.Printf("udp listen: %v\n", err)
			}
			return nil
		}
		remotes[v6] = r
		go pump(r)
		return r
	}

	// من التطبيق → للنفق
	go func() {
		buf := make([]byte, 65535)
		for {
			n, from, err := local.ReadFromUDP(buf)
			if err != nil {
				return
			}
			if n < 10 || buf[2] != 0 { // مفيش دعم للتجزئة FRAG
				continue
			}
			mu.Lock()
			client = from
			mu.Unlock()
			r := &sliceReader{b: buf[3:n]}
			host, port, err := readAddr(r)
			if err != nil {
				continue
			}
			if noQuic && port == 443 { // 2.99.3: وقت الحد QUIC ممنوع — المتصفح يرجع لـ TCP اللي الحد بيظبطه بدقة
				continue
			}
			waitLim(upLim, len(r.b))
			ip, err := s.resolve(host)
			if err != nil {
				continue
			}
			remote := remoteFor(ip.Is6())
			if remote == nil {
				continue
			}
			remote.WriteTo(r.b, net.UDPAddrFromAddrPort(netip.AddrPortFrom(ip, port)))
		}
	}()

	// الارتباط بيعيش طول ما اتصال التحكم TCP مفتوح
	io.Copy(io.Discard, br)
}

// ───────────────────────── حد السرعة (2.99.3) ─────────────────────────
//
// -down / -up بالكيلوبت/ث (0 = بلا حد) — زي «حد السرعة» في التطبيق (Hysteria2 بيعمله بـ Brutal). TCP: القراية بتستنى
// الحد، فالتطبيق بيبطّأ من أول لحظة. UDP: كل حزمة بتستنى دورها (الزيادة بتقع في مخزن النظام). -noquic: وقت الحد UDP 443
// (QUIC) بيتمنع، فالمتصفحات بترجع لـ TCP.

var upLim, downLim *rate.Limiter

// 2.99.4: مخزن الاستقبال على مدخل SOCKS وقت حد الرفع (النواة بتضاعفه ← 64 كيلو) — زي SpeedLimit.RCVBUF_BYTES
const rcvBufBytes = 32 * 1024

var noQuic bool

const limBurst = 64 * 1024

func newLimiter(kbps int) *rate.Limiter {
	if kbps <= 0 {
		return nil
	}
	return rate.NewLimiter(rate.Limit(kbps*1000/8), limBurst)
}

type limReader struct {
	r io.Reader
	l *rate.Limiter
}

func (lr limReader) Read(p []byte) (int, error) {
	if len(p) > limBurst/2 {
		p = p[:limBurst/2]
	}
	n, err := lr.r.Read(p)
	if n > 0 {
		lr.l.WaitN(context.Background(), n)
	}
	return n, err
}

func limited(r io.Reader, l *rate.Limiter) io.Reader {
	if l == nil {
		return r
	}
	return limReader{r, l}
}

func waitLim(l *rate.Limiter, n int) {
	if l == nil || n <= 0 {
		return
	}
	if n > limBurst {
		n = limBurst
	}
	l.WaitN(context.Background(), n)
}

type sliceReader struct{ b []byte }

func (r *sliceReader) Read(p []byte) (int, error) {
	if len(r.b) == 0 {
		return 0, io.EOF
	}
	n := copy(p, r.b)
	r.b = r.b[n:]
	return n, nil
}

// ───────────────────────── main ─────────────────────────

func main() {
	cfgPath := flag.String("c", "", "ملف الإعداد (.conf)")
	listen := flag.String("listen", "127.0.0.1:10808", "عنوان SOCKS5")
	test := flag.Bool("test", false, "اختبار المصافحة وبس")
	shapes := flag.Bool("shapes", false, "أنهي شكل حزم بيعدّي على الشبكة دي (shapes.go)")
	timeout := flag.Int("timeout", 12, "مهلة المصافحة بالثواني")
	verbose := flag.Bool("v", false, "سجل تفصيلي")
	down := flag.Int("down", 0, "حد التنزيل بالكيلوبت/ث (0 = بلا حد)")
	up := flag.Int("up", 0, "حد الرفع بالكيلوبت/ث (0 = بلا حد)")
	smallIn := flag.Bool("smallin", false, "مخزن استقبال صغير على مدخل SOCKS («منظّم الرفع» في التطبيق)")
	noq := flag.Bool("noquic", false, "منع QUIC (UDP 443) — وقت حد السرعة")
	flag.Parse()
	downLim, upLim, noQuic = newLimiter(*down), newLimiter(*up), *noq
	if *cfgPath == "" {
		fatal("مفيش ملف إعداد (-c)")
	}

	cfg, err := parseConfig(*cfgPath)
	if err != nil {
		fatal("الإعداد: %v", err)
	}

	tdev, tnet, err := netstack.CreateNetTUN(cfg.addresses, cfg.dns, cfg.mtu)
	if err != nil {
		fatal("netstack: %v", err)
	}
	noRACK(tnet)
	level := device.LogLevelError
	if *verbose {
		level = device.LogLevelVerbose
	}
	shaped, bind := cfg.shape.wrap(tdev)
	var probe *probeBind
	if *shapes {
		s := shape{cut: noLimit}
		s.fit(cfg.uapi)
		probe = newProbeBind(s)
		shaped, bind = tdev, probe
	}
	if *shapes || *test { // إعادة المصافحة كل ثانيتين بدل 5: الاختبار قصير
		cfg.uapi = "rekey_timeout=2\n" + cfg.uapi
	}
	dev := device.NewDevice(shaped, bind, device.NewLogger(level, "awg: "))
	if cfg.shape.cut > 0 && cfg.shape.perPort() < 10 { // تأكيدات QUIC متشفّرة ومابتتجمّعش، فكل واحد بمنفذ — TCP أرخص بكتير
		noQuic = true
	}
	if err := dev.IpcSet(cfg.uapi); err != nil {
		fatal("المحرّك رفض الإعداد: %v", err)
	}
	if err := dev.Up(); err != nil {
		fatal("تشغيل المحرّك: %v", err)
	}
	fmt.Printf("INFO endpoint=%s mtu=%d limit_down_kbps=%d limit_up_kbps=%d noquic=%v small_rcvbuf=%v cut=%d rate=%d\n", cfg.endpoint, cfg.mtu, *down, *up, noQuic, *up > 0, cfg.shape.cut, cfg.shape.rate)

	hs, ok := waitHandshake(dev, tnet, cfg.dns[0], time.Duration(*timeout)*time.Second)
	if !ok {
		dev.Close()
		fatal("no handshake: السيرفر مارجّعش خلال %d ثانية (UDP %s)", *timeout, cfg.endpoint)
	}

	if *shapes {
		fmt.Println(probe.measure(tnet, cfg, hs))
		dev.Close()
		return
	}

	if *test {
		t1 := time.Now()
		_, derr := tnet.LookupHost("www.google.com")
		if derr != nil {
			fmt.Printf("TEST partial handshake_ms=%d dns_err=%v\n", hs.Milliseconds(), derr)
		} else {
			fmt.Printf("TEST ok handshake_ms=%d dns_ms=%d\n", hs.Milliseconds(), time.Since(t1).Milliseconds())
		}
		dev.Close()
		return
	}

	// 2.99.4: وقت حد الرفع مخزن استقبال صغير على مدخل SOCKS (الاتصالات المقبولة بتورثه). الحد بيقرا بالراحة، فمن غيره
	// أندرويد (حوالي 6 ميجا لكل اتصال) كان بيكوّم الرفع هنا بسرعة كاملة والعدّاد بيعدّه (problems.md #57)
	lc := net.ListenConfig{}
	if *up > 0 || *smallIn {
		lc.Control = func(network, address string, c syscall.RawConn) error {
			var serr error
			if err := c.Control(func(fd uintptr) {
				serr = syscall.SetsockoptInt(int(fd), syscall.SOL_SOCKET, syscall.SO_RCVBUF, rcvBufBytes)
			}); err != nil {
				return err
			}
			return serr
		}
	}
	ln, err := lc.Listen(context.Background(), "tcp", *listen)
	if err != nil {
		dev.Close()
		fatal("SOCKS: %v", err)
	}
	fmt.Printf("READY handshake_ms=%d\n", hs.Milliseconds())

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGTERM, syscall.SIGINT)
	go func() {
		<-sig
		ln.Close()
		dev.Close()
		os.Exit(0)
	}()

	s := &socks{tnet: tnet, verb: *verbose, local: cfg.addresses}
	for {
		c, err := ln.Accept()
		if errors.Is(err, net.ErrClosed) {
			return
		}
		if err != nil { // حد الملفات خلص لحظة (منافذ واتصالات كتير) — مانقفلش النفق كله
			time.Sleep(50 * time.Millisecond)
			continue
		}
		go s.handle(c)
	}
}
