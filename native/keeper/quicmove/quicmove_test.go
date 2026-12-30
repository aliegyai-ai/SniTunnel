package quicmove

import (
	"context"
	"encoding/binary"
	"io"
	"net"
	"net/netip"
	"sync"
	"testing"
	"time"
)

// censor = الطريق المباشر: كل تدفّق UDP بيتبص على أول حزمة فيه. drop=true ← التدفّق كله بيترمي
func censor(t *testing.T, to net.Addr, drop func(first []byte) bool) *net.UDPAddr {
	in, _ := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	t.Cleanup(func() { in.Close() })
	go func() {
		var mu sync.Mutex
		flows := map[netip.AddrPort]*net.UDPConn{}
		b := make([]byte, 2048)
		for {
			n, a, err := in.ReadFromUDPAddrPort(b)
			if err != nil {
				return
			}
			mu.Lock()
			out, seen := flows[a]
			if !seen {
				if !drop(b[:n]) {
					out, _ = net.DialUDP("udp4", nil, to.(*net.UDPAddr))
					go func(out *net.UDPConn) {
						r := make([]byte, 2048)
						for {
							n, err := out.Read(r)
							if err != nil {
								return
							}
							in.WriteToUDPAddrPort(r[:n], a)
						}
					}(out)
				}
				flows[a] = out
			}
			mu.Unlock()
			if out != nil {
				out.Write(b[:n])
			}
		}
	}()
	return in.LocalAddr().(*net.UDPAddr)
}

// session1 = SOCKS5 UDP بيوصّل للخادم من غير ما يعدّي على الرقيب
func session1(t *testing.T, server net.Addr) string {
	l, _ := net.Listen("tcp4", "127.0.0.1:0")
	t.Cleanup(func() { l.Close() })
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				b := make([]byte, 64)
				io.ReadFull(c, b[:3])
				c.Write([]byte{5, 0})
				io.ReadFull(c, b[:10])
				u, _ := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
				out, _ := net.DialUDP("udp4", nil, server.(*net.UDPAddr))
				defer u.Close()
				defer out.Close()
				c.Write(binary.BigEndian.AppendUint16([]byte{5, 0, 0, 1, 127, 0, 0, 1}, uint16(u.LocalAddr().(*net.UDPAddr).Port)))
				go func() {
					var peer netip.AddrPort
					var head [10]byte
					first := make(chan struct{})
					go func() {
						<-first
						r := make([]byte, 2048)
						for {
							n, err := out.Read(r)
							if err != nil {
								return
							}
							u.WriteToUDPAddrPort(append(append([]byte{}, head[:]...), r[:n]...), peer)
						}
					}()
					r := make([]byte, 2048)
					for i := 0; ; i++ {
						n, a, err := u.ReadFromUDPAddrPort(r)
						if err != nil {
							return
						}
						if i == 0 {
							peer = a
							copy(head[:], r[:10])
							close(first)
						}
						out.Write(r[10:n])
					}
				}()
				io.Copy(io.Discard, c) // الاتصال اتقفل = الجلسة 1 راحت
			}()
		}
	}()
	return l.Addr().String()
}

func try(t *testing.T, drop func([]byte) bool) map[string]Event {
	pc, _ := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	s, err := NewServer(pc, "127.0.0.1", 1, 1<<30)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.Close)
	go s.Serve(context.Background())
	code, err := ParseCode(s.Code.String())
	if err != nil {
		t.Fatal(err)
	}
	code.Port = censor(t, pc.LocalAddr(), drop).Port
	got := map[string]Event{}
	Run(context.Background(), code, Options{Via: session1(t, pc.LocalAddr()), Names: []string{"a.test"}, Down: 5 << 20, Up: 1 << 20, Hold: time.Second, Expect: 2 * time.Second},
		func(e Event) { t.Logf("%+v", e); got[e.E] = e })
	return got
}

// quic-go مايشوفش غير WriteTo/ReadFrom (شوف [socksPC])
func TestHidden(t *testing.T) {
	var c net.PacketConn = &socksPC{}
	if _, ok := c.(interface {
		WriteMsgUDP(b, oob []byte, addr *net.UDPAddr) (int, int, error)
	}); ok {
		t.Fatal("الجلسة 1 بتتخطى")
	}
}

func long(b []byte) bool { return b[0]&0x80 != 0 }

// الشبكة سايبة: يتفتح جوه الجلسة 1، ويتنقل، والبيانات تكمل بعد ما الجلسة 1 تتقفل
func TestMoves(t *testing.T) {
	g := try(t, func([]byte) bool { return false })
	for _, k := range []string{"open", "probe", "down", "up", "hold", "direct"} {
		if !g[k].OK {
			t.Errorf("%s: %+v", k, g[k])
		}
	}
	if g["down"].Bytes != 5<<20 {
		t.Error("ناقص")
	}
}

// رقيب بيرمي أي UDP مابدأش بمصافحة: النقل يفشل والعادي ينجح
func TestCensorNeedsHandshake(t *testing.T) {
	g := try(t, func(b []byte) bool { return !long(b) })
	if !g["open"].OK || g["probe"].OK || g["probe"].In != 0 || !g["direct"].OK {
		t.Errorf("%+v", g)
	}
	if _, ok := g["down"]; ok {
		t.Error("حمّل من غير نقل")
	}
}

// العكس: المصافحة الظاهرة بتترمي (الاسم محجوب) والمنقول بيعدّي — ده اللي الفكرة مبنية عليه
func TestCensorBlocksHandshake(t *testing.T) {
	g := try(t, long)
	if !g["probe"].OK || !g["down"].OK || g["direct"].OK {
		t.Errorf("%+v", g)
	}
}

func TestCodeAndKey(t *testing.T) {
	for _, s := range []string{"", "x", prefix, prefix + "e30", "snmove1.!!"} {
		if _, err := ParseCode(s); err == nil {
			t.Errorf("قبل %q", s)
		}
	}
	pc, _ := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	s, _ := NewServer(pc, "127.0.0.1", pc.LocalAddr().(*net.UDPAddr).Port, 1<<30)
	defer s.Close()
	go s.Serve(context.Background())
	if e := direct(context.Background(), s.Code, "a"); !e.OK {
		t.Fatalf("%+v", e)
	}
	bad := s.Code
	bad.Key = "0"
	if e := direct(context.Background(), bad, "a"); e.OK || e.Bytes > 0 {
		t.Fatalf("مفتاح غلط واشتغل: %+v", e)
	}
	bad = s.Code
	bad.Pin = s.Code.Pin[1:] + "0"
	if e := direct(context.Background(), bad, "a"); e.OK {
		t.Fatal("بصمة غلط واشتغلت")
	}
}
