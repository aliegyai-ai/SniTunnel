package main

// «الترزي»: المحرّك الحقيقي ← وسيط على loopback بيعمل زي شبكة بتحجب ← محرّك خادم حقيقي.  go test -race ./...

import (
	"bytes"
	"cmp"
	"context"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
	"golang.org/x/crypto/curve25519"
)

func TestParseAndFit(t *testing.T) {
	const iface = "private_key=00\njc=4\njmin=40\ns4=7\ni1=<b 0xc3>\n"
	for _, c := range []struct {
		line           string
		cut, rate, per int
		jc, i1         bool
	}{
		{"cut=1", 1, 10, 1, false, false}, {"cut=1 rate=50 new=3", 1, 50, 1, false, false}, {"cut=2", 2, 10, 1, false, true},
		{"cut=5", 5, 10, 4, false, true}, {"cut=6 rate=0", 6, 1, 5, true, true}, {"cut=0", 0, 10, 0, true, true},
	} {
		s, err := parseShape(c.line)
		if err != nil {
			t.Fatal(c.line, err)
		}
		got := s.fit(iface)
		if s.cut != c.cut || s.rate != c.rate || s.perPort() != c.per || strings.Contains(got, "jc=") != c.jc || strings.Contains(got, "i1=") != c.i1 {
			t.Errorf("%s ← %+v %q", c.line, s, got)
		}
		if c.cut > 0 && s.idleLen != device.MessageKeepaliveSize+7 {
			t.Error("idleLen", s.idleLen)
		}
	}
	for _, bad := range []string{"cut=x", "cut=-1", "rate=5000", "cut"} {
		if _, err := parseShape(bad); err == nil {
			t.Error(bad)
		}
	}
}

func seg(port uint16, flags byte, data int) []byte {
	p := make([]byte, 40+data)
	p[0], p[9], p[32], p[33] = 0x45, 6, 0x50, flags
	binary.BigEndian.PutUint16(p[2:], uint16(len(p)))
	binary.BigEndian.PutUint16(p[20:], port)
	return p
}

func TestFairQueue(t *testing.T) {
	now, stuck := time.Now(), 0
	d := newFairTun(nil, shape{cut: 1, rate: 20, burst: 200}, func() { stuck++ })
	d.last, d.tokens = now, 0 // من غير رصيد: الطابور بيقف عند room
	take := func() int {
		p, _ := d.take(now)
		if p == nil {
			return -1
		}
		return int(binary.BigEndian.Uint16(p[20:]))*10000 + len(p)
	}
	// رفع كبير على 1، وبعده طلب صغير على 2: الطلب مابيستناش الرفع كله
	for range 100 {
		d.add(seg(1, 0x10, 1200), now)
	}
	d.add(seg(2, 0x18, 100), now)
	d.tokens = d.burst
	if a, b, c := take(), take(), take(); a != 11240 || b != 20140 || c != 11240 {
		t.Fatal(a, b, c)
	}
	if n := len(d.flows[flowKey(seg(1, 0x10, 1))].q); n != d.room-2 {
		t.Fatal("الطابور", n, d.room)
	}
	for take() > 0 {
	}
	// التأكيدات بتتجمّع: الأول بعد لحظة، والتاني بعد ackHold، وبيانات وراه بتشيله معاها
	d.add(seg(3, 0x10, 0), now)
	if take() != -1 {
		t.Fatal("التأكيد مااستناش")
	}
	now = now.Add(ackMerge)
	if take() != 30040 {
		t.Fatal("التأكيد ماطلعش")
	}
	for range 50 {
		d.add(seg(3, 0x10, 0), now)
	}
	now = now.Add(d.hold() - time.Millisecond)
	if take() != -1 {
		t.Fatal("بدري")
	}
	now = now.Add(time.Millisecond)
	if take() != 30040 || take() != -1 {
		t.Fatal("50 تأكيد = واحد")
	}
	d.add(seg(3, 0x10, 0), now)
	d.add(seg(3, 0x18, 60), now)
	if take() != 30100 || take() != -1 {
		t.Fatal("البيانات بتشيل التأكيد")
	}
	// الرصيد: burst مرة واحدة، وبعده rate في الثانية
	d.tokens, d.rate, d.room = 5, 20, 1000
	for range 100 {
		d.add(seg(4, 0x18, 10), now)
	}
	n := 0
	for end := now.Add(2 * time.Second); now.Before(end); now = now.Add(time.Millisecond) {
		for take() > 0 {
			n++
		}
	}
	if n < 43 || n > 46 {
		t.Fatal("المفروض 5 + 40:", n)
	}
	// إعادة إرسال بعد سكوت = المنفذ اتقفل · إعادة سريعة أو بيانات جديدة = عادي
	stuck = 0
	for _, x := range []struct {
		seq  uint32
		wait time.Duration
		want int
	}{{1000, 0, 0}, {1100, stall * 2, 0}, {1000, stall / 2, 0}, {1000, stall * 2, 1}, {1100, stall * 2, 1}} {
		now = now.Add(x.wait)
		p := seg(5, 0x18, 100)
		binary.BigEndian.PutUint32(p[24:], x.seq)
		if d.add(p, now); stuck != x.want {
			t.Error(x, stuck)
		}
	}
}

func flowKey(p []byte) flow { k, _, _, _ := flowOf(p); return k }

// censor: كل منفذ من ناحية العميل = اتصال لوحده ناحية الخادم، وup بيقول الحزمة رقم n تعدّي ولا لأ
type censor struct {
	c     *net.UDPConn
	flows atomic.Int64
	most  atomic.Int64
}

func newCensor(t *testing.T, server int, up func(n int, first, b []byte) bool) *censor {
	c, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	x := &censor{c: c}
	type st struct {
		out   *net.UDPConn
		n     int
		first []byte
	}
	m := map[netip.AddrPort]*st{}
	go func() {
		b := make([]byte, 4096)
		for {
			n, from, err := c.ReadFromUDPAddrPort(b)
			if err != nil {
				return
			}
			f := m[from]
			if f == nil {
				out, err := net.DialUDP("udp", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: server})
				if err != nil {
					continue
				}
				t.Cleanup(func() { out.Close() })
				f = &st{out: out, first: append([]byte(nil), b[:n]...)}
				m[from] = f
				x.flows.Add(1)
				go func() {
					r := make([]byte, 4096)
					for {
						n, err := out.Read(r)
						if err != nil {
							return
						}
						c.WriteToUDPAddrPort(r[:n], from)
					}
				}()
			}
			f.n++
			x.most.Store(max(x.most.Load(), int64(f.n)))
			if up(f.n, f.first, b[:n]) {
				f.out.Write(b[:n])
			}
		}
	}()
	return x
}

type lab struct {
	dev  *device.Device
	net  *netstack.Net
	http *http.Client
	tun  *fairTun
}

func newLab(t *testing.T, line string, i1 bool, up func(n int, first, b []byte) bool) (*lab, *censor) {
	key := func(s string) (sk, pk string) {
		k := [32]byte{}
		copy(k[:], s)
		k[0], k[31] = k[0]&248, k[31]&127|64
		p, _ := curve25519.X25519(k[:], curve25519.Basepoint)
		return hex.EncodeToString(k[:]), hex.EncodeToString(p)
	}
	ssk, spk := key("server")
	csk, cpk := key("client")
	const obf = "jc=4\njmin=40\njmax=70\ns1=30\ns2=95\nh1=1234567\nh2=2345678\nh3=3456789\nh4=4567890\n"
	st, sn, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.66.0.1")}, nil, 1280)
	if err != nil {
		t.Fatal(err)
	}
	srv := device.NewDevice(st, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, ""))
	t.Cleanup(srv.Close)
	must := func(err error) {
		if err != nil {
			t.Helper()
			t.Fatal(err)
		}
	}
	free, err := net.ListenUDP("udp", nil)
	must(err)
	port := free.LocalAddr().(*net.UDPAddr).Port
	free.Close()
	must(srv.IpcSet(fmt.Sprintf("private_key=%s\nlisten_port=%d\n", ssk, port) + obf + "public_key=" + cpk + "\nallowed_ip=10.66.0.2/32\n"))
	must(srv.Up())
	dns, err := sn.ListenUDPAddrPort(netip.MustParseAddrPort("10.66.0.1:53"))
	must(err)
	go func() {
		b := make([]byte, 4096)
		for {
			n, from, err := dns.ReadFrom(b)
			if err != nil {
				return
			}
			dns.WriteTo(b[:n], from)
		}
	}()
	l, err := sn.ListenTCPAddrPort(netip.MustParseAddrPort("10.66.0.1:80"))
	must(err)
	t.Cleanup(func() { // قبل قفل الخادم: المكتبة نفسها فيها سباق بين Close وآخر حزمة طالعة
		dns.Close()
		l.Close()
		time.Sleep(50 * time.Millisecond)
	})
	go http.Serve(l, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		n, _ := io.Copy(io.Discard, r.Body)
		if n == 0 {
			fmt.Sscan(r.URL.Query().Get("n"), &n)
		}
		w.Write(make([]byte, n))
	}))

	x := newCensor(t, port, up)
	s, err := parseShape(cmp.Or(line, "cut=1000"))
	must(err)
	iface := "private_key=" + csk + "\n" + obf
	if i1 {
		iface += "i1=<b 0xc300000001" + strings.Repeat("ab", 1195) + ">\n"
	}
	iface = s.fit(iface)
	ct, cn, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.66.0.2")}, nil, 1280)
	must(err)
	if !noRACK(cn) {
		t.Fatal("مكتبة netstack اتغيّرت (stack.go)")
	}
	shaped, bind := s.wrap(ct)
	if line == "" { // -shapes
		shaped, bind = ct, newProbeBind(s)
	}
	dev := device.NewDevice(shaped, bind, device.NewLogger(device.LogLevelError, ""))
	t.Cleanup(dev.Close)
	must(dev.IpcSet(iface + "public_key=" + spk + "\nallowed_ip=0.0.0.0/0\nendpoint=" + x.c.LocalAddr().String() + "\npersistent_keepalive_interval=25\n"))
	must(dev.Up())
	ft, _ := shaped.(*fairTun)
	return &lab{dev, cn, &http.Client{Timeout: 15 * time.Second, Transport: &http.Transport{DisableKeepAlives: true, DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		return cn.DialContextTCPAddrPort(ctx, netip.MustParseAddrPort("10.66.0.1:80"))
	}}}, ft}, x
}

func (l *lab) echo(n int) error {
	r, err := l.http.Post("http://x/", "", bytes.NewReader(make([]byte, n)))
	if err != nil {
		return err
	}
	defer r.Body.Close()
	if m, err := io.Copy(io.Discard, r.Body); int(m) != n {
		return fmt.Errorf("رجع %d من %d: %v", m, n, err)
	}
	return nil
}

func TestThroughCensor(t *testing.T) {
	quic := func(b []byte) bool { return b[0]&0xC0 == 0xC0 && bytes.Equal(b[1:5], []byte{0, 0, 0, 1}) }
	firstN := func(k int) func(int, []byte, []byte) bool { return func(n int, _, _ []byte) bool { return n <= k } }
	for _, c := range []struct {
		name, line string
		i1         bool
		most       int64
		up         func(n int, first, b []byte) bool
	}{
		{"أول حزمة بس", "cut=1 rate=1000", true, 1, firstN(1)},
		{"أول 3", "cut=3 rate=1000", false, 3, firstN(3)},
		{"أول 3 ولازم شكل QUIC", "cut=3 rate=1000", true, 3, func(n int, first, _ []byte) bool { return n <= 3 && quic(first) }},
		{"شكل QUIC بس", "cut=1000", true, 1000, func(_ int, first, _ []byte) bool { return quic(first) }},
		{"مفتوحة", "cut=1000", false, 1000, firstN(1 << 30)},
	} {
		t.Run(c.name, func(t *testing.T) {
			l, x := newLab(t, c.line, c.i1, c.up)
			t0 := time.Now()
			if err := l.echo(150_000); err != nil {
				t.Fatal(err)
			}
			if m := x.most.Load(); m > c.most {
				t.Error("حزم في منفذ واحد:", m)
			}
			t.Log("رفع وتنزيل 150 كيلو في", time.Since(t0))
			t0 = time.Now()
			a := x.flows.Load()
			r, err := l.http.Get("http://x/?n=3000000")
			if err != nil {
				t.Fatal(err)
			}
			n, _ := io.Copy(io.Discard, r.Body)
			r.Body.Close()
			if n != 3_000_000 {
				t.Fatal("التنزيل", n)
			}
			t.Log("منافذ: رفع وتنزيل 150 كيلو", a, "· تنزيل 3 ميجا", x.flows.Load()-a, "في", time.Since(t0))
		})
	}
}

// الاتصال اللي اتقفل بيرجع لوحده على منفذ جديد، من غير إعادة اتصال
func TestSilenceMovesToANewPort(t *testing.T) {
	var kill atomic.Bool
	dead := map[int]bool{}
	var mu sync.Mutex
	flow := 0
	l, x := newLab(t, "cut=1000", true, func(n int, _, _ []byte) bool {
		mu.Lock()
		defer mu.Unlock()
		if n == 1 {
			flow++
		}
		if kill.Swap(false) {
			dead[flow] = true
		}
		return !dead[flow]
	})
	if err := l.echo(1000); err != nil {
		t.Fatal(err)
	}
	kill.Store(true)
	t0 := time.Now()
	if err := l.echo(1000); err != nil {
		t.Fatal(err)
	}
	if d := time.Since(t0); d < stall || d > silence {
		t.Error("رجع بعد", d)
	}
	if x.flows.Load() != 2 {
		t.Error("منافذ", x.flows.Load())
	}
}

// قفل وفتح المحرّك (تغيير الشبكة) + مفيش برامج أو منافذ بتفضل مفتوحة
func TestReopenAndCleanUp(t *testing.T) {
	before := runtime.NumGoroutine()
	t.Run("lab", func(t *testing.T) {
		l, _ := newLab(t, "cut=1 rate=1000", false, func(n int, _, _ []byte) bool { return n == 1 })
		for range 3 {
			if err := l.echo(50_000); err != nil {
				t.Fatal(err)
			}
			if err := l.dev.Down(); err != nil {
				t.Fatal(err)
			}
			if err := l.dev.Up(); err != nil {
				t.Fatal(err)
			}
		}
		b := l.dev.Bind().(*cutBind)
		if err := l.echo(50_000); err != nil {
			t.Fatal(err)
		}
		time.Sleep(linger + 500*time.Millisecond)
		b.mu.Lock()
		n := len(b.ports)
		b.mu.Unlock()
		if n != 1 {
			t.Error("منافذ مفتوحة وهو ساكت:", n)
		}
	})
	time.Sleep(time.Second)
	if n := runtime.NumGoroutine(); n > before+5 {
		t.Error("goroutines:", before, "←", n)
	}
}

// منفذ مقفول على الخادم (ICMP refused): مانقفلش ومانلفش، وأول ما الخادم يقوم نتصل
func TestRefused(t *testing.T) {
	c := newCutBind(shape{cut: 3, rate: 20})
	if _, _, err := c.Open(0); err != nil {
		t.Fatal(err)
	}
	ep, _ := c.ParseEndpoint("127.0.0.1:9")
	for range 20 {
		if err := c.Send([][]byte{make([]byte, 100)}, ep); err != nil {
			t.Fatal(err)
		}
		time.Sleep(5 * time.Millisecond)
	}
	c.mu.Lock()
	if c.opened != 7 {
		t.Error("منافذ", c.opened)
	}
	c.mu.Unlock()
	c.Close()
	if err := c.Send([][]byte{{1}}, ep); err != net.ErrClosed {
		t.Error(err)
	}
}

// زحمة منافذ: الأقدم بيتقفل، ومفيش زيادة عن maxOpen
func TestPortCap(t *testing.T) {
	sink, _ := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	defer sink.Close()
	c := newCutBind(shape{cut: 1, rate: 1000})
	c.Open(0)
	defer c.Close()
	ep, _ := c.ParseEndpoint(sink.LocalAddr().String())
	seen := map[int]bool{}
	for range maxOpen + 100 {
		if err := c.Send([][]byte{{1}}, ep); err != nil {
			t.Fatal(err)
		}
		c.mu.Lock()
		p := c.ports[len(c.ports)-1].LocalAddr().(*net.UDPAddr).Port
		if len(c.ports) > maxOpen || seen[p] {
			t.Fatal("منافذ", len(c.ports), "تكرار", seen[p])
		}
		seen[p] = true
		c.mu.Unlock()
	}
}

func TestShapes(t *testing.T) {
	quic := func(b []byte) bool { return b[0]&0xC0 == 0xC0 && bytes.Equal(b[1:5], []byte{0, 0, 0, 1}) }
	for _, c := range []struct {
		name, want string
		i1         bool
		up         func(n int, first, b []byte) bool
	}{
		{"مفتوحة", "cut=0 mtu=1280 i1=1", true, func(int, []byte, []byte) bool { return true }},
		{"مفتوحة من غير I1", "cut=0 mtu=1280 i1=1", false, func(int, []byte, []byte) bool { return true }},
		{"أول حزمة", "cut=1 mtu=1280 i1=1", true, func(n int, _, _ []byte) bool { return n == 1 }},
		{"أول 3", "cut=3 mtu=1280 i1=", true, func(n int, _, _ []byte) bool { return n <= 3 }},
		{"أول 6", "cut=6 mtu=1280 i1=1", true, func(n int, _, _ []byte) bool { return n <= 6 }},
		{"QUIC بس", "cut=0 mtu=1280 i1=1", true, func(_ int, f, _ []byte) bool { return quic(f) }},
		{"QUIC وأول 3", "cut=3 mtu=1280 i1=1", true, func(n int, f, _ []byte) bool { return n <= 3 && quic(f) }},
		{"QUIC ممنوع", "cut=1000 mtu=1280 i1=0", true, func(_ int, f, _ []byte) bool { return !quic(f) }},
		{"حزم كبيرة", "cut=0 mtu=900 i1=1", false, func(_ int, _, b []byte) bool { return len(b) <= 1000 }},
		{"أكبر من 600", "cut=0 mtu=576 i1=1", false, func(_ int, _, b []byte) bool { return len(b) <= 640 }},
		{"أول حزمة وصغيرة", "cut=1 mtu=900 i1=1", true, func(n int, _, b []byte) bool { return n == 1 && len(b) <= 1000 }},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			t0 := time.Now()
			l, _ := newLab(t, "", c.i1, c.up)
			if _, ok := waitHandshake(l.dev, l.net, netip.MustParseAddr("10.66.0.1"), 6*time.Second); !ok {
				t.Fatal("مفيش مصافحة")
			}
			got := l.dev.Bind().(*probeBind).measure(l.net, &config{mtu: 1280, dns: []netip.Addr{netip.MustParseAddr("10.66.0.1")}}, 0)
			if !strings.HasPrefix(got, "SHAPE "+c.want) {
				t.Error(got)
			}
			t.Log(time.Since(t0))
		})
	}
}
