package quicmove

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	"github.com/quic-go/quic-go"
)

// Event — سطر للتطبيق. الترتيب: open ← probe ← down ← up ← hold، وبعدهم direct لكل اسم
type Event struct {
	E     string `json:"e"`
	OK    bool   `json:"ok"`
	Ms    int64  `json:"ms"`
	Bytes int    `json:"bytes,omitempty"`
	In    int64  `json:"in,omitempty"`   // حزم رجعت على المنفذ المباشر
	Name  string `json:"name,omitempty"` // direct: الاسم اللي في المصافحة
	Err   string `json:"err,omitempty"`
}

type Options struct {
	Via    string   // SOCKS5 بتاع الجلسة 1
	Names  []string // أسماء المقارنة: مصافحة عادية على الطريق المباشر
	Down   int
	Up     int
	Hold   time.Duration
	Expect time.Duration // مهلة تجربة الطريق
}

// counted بيعدّ الحزم الراجعة على المنفذ المباشر: «ولا حزمة» غير «وصلت وماكملتش»
type counted struct {
	net.PacketConn
	in atomic.Int64
}

func (c *counted) ReadFrom(b []byte) (int, net.Addr, error) {
	n, a, err := c.PacketConn.ReadFrom(b)
	if err == nil {
		c.in.Add(1)
	}
	return n, a, err
}

func short(err error) string {
	if err == nil {
		return ""
	}
	var t interface{ Timeout() bool }
	if errors.Is(err, context.DeadlineExceeded) || errors.As(err, &t) && t.Timeout() {
		return "timeout"
	}
	s := err.Error()
	return s[:min(len(s), 120)]
}

func Run(ctx context.Context, code Code, o Options, out func(Event)) {
	moved(ctx, code, o, out)
	// المقارنة آخر حاجة، وكل واحدة من منفذ جديد: حجبها مايأثرش على تجربة النقل
	for _, n := range o.Names {
		if n != "" && ctx.Err() == nil {
			out(direct(ctx, code, n))
		}
	}
}

func tlsConf(code Code, name string) *tls.Config {
	return &tls.Config{ServerName: name, NextProtos: []string{"h3"}, MinVersion: tls.VersionTLS13, InsecureSkipVerify: true, // البصمة تحت هي التحقق
		VerifyPeerCertificate: func(raw [][]byte, _ [][]*x509.Certificate) error {
			if len(raw) > 0 {
				if h := sha256.Sum256(raw[0]); hex.EncodeToString(h[:]) == code.Pin {
					return nil
				}
			}
			return errors.New("pin mismatch")
		}}
}

func moved(ctx context.Context, code Code, o Options, out func(Event)) {
	raddr, err := net.ResolveUDPAddr("udp", code.addr())
	if err != nil {
		out(Event{E: "open", Err: short(err)})
		return
	}
	t := time.Now()
	ms := func() int64 { return time.Since(t).Milliseconds() }
	sp, err := socksUDP(ctx, o.Via)
	if err != nil {
		out(Event{E: "open", Ms: ms(), Err: "socks: " + short(err)})
		return
	}
	tr1 := &quic.Transport{Conn: sp}
	defer sp.Close()
	defer tr1.Close()
	dctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	c, err := tr1.Dial(dctx, raddr, tlsConf(code, "localhost"), quicConf())
	if err != nil {
		out(Event{E: "open", Ms: ms(), Err: short(err)})
		return
	}
	defer c.CloseWithError(0, "")
	before, err := info(c, code, 8*time.Second)
	out(Event{E: "open", OK: err == nil, Ms: ms(), Err: short(err)})
	if err != nil {
		return
	}

	// الطريق المباشر: منفذين مختلفين قبل ما نحكم
	var pc *counted
	for try := 0; try < 2; try++ {
		u, e := net.ListenUDP("udp", nil)
		if e != nil {
			out(Event{E: "probe", Err: short(e)})
			return
		}
		pc = &counted{PacketConn: u}
		tr2 := &quic.Transport{Conn: pc}
		defer u.Close()
		defer tr2.Close()
		t = time.Now()
		p, e := c.AddPath(tr2)
		if e == nil {
			pctx, stop := context.WithTimeout(ctx, o.Expect)
			e = p.Probe(pctx)
			stop()
		}
		if e == nil {
			e = p.Switch()
		}
		if err = e; err == nil {
			break
		}
		if p != nil {
			p.Close()
		}
	}
	if err != nil {
		out(Event{E: "probe", Ms: ms(), In: pc.in.Load(), Err: short(err)})
		return
	}
	probeMs := ms()
	sp.cut() // الجلسة 1 مابقتش في الطريق خالص: أي بايت بعد كده مباشر
	after, err := info(c, code, 8*time.Second)
	if err == nil && after == before {
		err = errors.New("not moved")
	}
	out(Event{E: "probe", OK: err == nil, Ms: probeMs, In: pc.in.Load(), Err: short(err)})
	if err != nil {
		return
	}

	t = time.Now()
	n, err := down(c, code, o.Down, 30*time.Second)
	out(Event{E: "down", OK: n >= o.Down, Bytes: n, Ms: ms(), In: pc.in.Load(), Err: short(err)})
	if n < o.Down {
		return
	}
	t = time.Now()
	n, err = up(c, code, o.Up, 30*time.Second)
	out(Event{E: "up", OK: n >= o.Up, Bytes: n, Ms: ms(), Err: short(err)})
	if n < o.Up {
		return
	}
	// بيفضل عايش؟ طلب صغير كل 5 ثواني
	t = time.Now()
	for time.Since(t) < o.Hold && err == nil && ctx.Err() == nil {
		time.Sleep(min(5*time.Second, o.Hold))
		_, err = info(c, code, 8*time.Second)
	}
	out(Event{E: "hold", OK: err == nil, Ms: ms(), Err: short(err)})
}

// direct — زي أي اتصال QUIC عادي: مصافحة ظاهرة على الطريق المباشر، ونص ميجا
func direct(ctx context.Context, code Code, name string) Event {
	t := time.Now()
	e := Event{E: "direct", Name: name}
	defer func() { e.Ms = time.Since(t).Milliseconds() }()
	raddr, err := net.ResolveUDPAddr("udp", code.addr())
	if err != nil {
		e.Err = short(err)
		return e
	}
	u, err := net.ListenUDP("udp", nil)
	if err != nil {
		e.Err = short(err)
		return e
	}
	defer u.Close()
	tr := &quic.Transport{Conn: u}
	defer tr.Close()
	dctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	c, err := tr.Dial(dctx, raddr, tlsConf(code, name), quicConf())
	if err == nil {
		defer c.CloseWithError(0, "")
		e.Bytes, err = down(c, code, 512<<10, 10*time.Second)
	}
	e.OK, e.Err, e.Ms = err == nil && e.Bytes == 512<<10, short(err), time.Since(t).Milliseconds()
	return e
}

func req(c *quic.Conn, code Code, cmd string, n int, d time.Duration) (*quic.Stream, error) {
	ctx, cancel := context.WithTimeout(c.Context(), d)
	defer cancel()
	st, err := c.OpenStreamSync(ctx)
	if err != nil {
		return nil, err
	}
	st.SetDeadline(time.Now().Add(d))
	b, _ := json.Marshal(ask{code.Key, cmd, n})
	_, err = st.Write(append(b, '\n'))
	return st, err
}

func info(c *quic.Conn, code Code, d time.Duration) (string, error) {
	st, err := req(c, code, "info", 0, d)
	if err != nil {
		return "", err
	}
	defer st.Close()
	s, _, err := readLine(st)
	return s, err
}

func down(c *quic.Conn, code Code, n int, d time.Duration) (int, error) {
	st, err := req(c, code, "down", n, d)
	if err != nil {
		return 0, err
	}
	defer st.Close()
	got, err := io.Copy(io.Discard, st)
	return int(got), err
}

func up(c *quic.Conn, code Code, n int, d time.Duration) (int, error) {
	st, err := req(c, code, "up", n, d)
	if err != nil {
		return 0, err
	}
	defer st.Close()
	buf := make([]byte, 16<<10)
	for left := n; left > 0; {
		w, err := st.Write(buf[:min(left, len(buf))])
		if err != nil {
			return 0, err
		}
		left -= w
	}
	s, _, err := readLine(st)
	if err != nil {
		return 0, err
	}
	return strconv.Atoi(s)
}

// ---- SOCKS5 UDP ASSOCIATE: منفذ UDP ماشي جوه الجلسة 1 ----

// المنفذ متخبّي في net.PacketConn عن قصد: لو quic-go شاف *net.UDPConn بيبعت منه مباشرة ويتخطى WriteTo، يعني يتخطى الجلسة 1
type socksPC struct {
	net.PacketConn
	u     *net.UDPConn
	tcp   net.Conn
	relay netip.AddrPort
	dead  atomic.Bool
}

func socksUDP(ctx context.Context, via string) (*socksPC, error) {
	d := net.Dialer{Timeout: 3 * time.Second}
	t, err := d.DialContext(ctx, "tcp", via)
	if err != nil {
		return nil, err
	}
	fail := func(e error) (*socksPC, error) { t.Close(); return nil, e }
	t.SetDeadline(time.Now().Add(5 * time.Second))
	r := make([]byte, 10)
	if _, err = t.Write([]byte{5, 1, 0}); err != nil {
		return fail(err)
	}
	if _, err = io.ReadFull(t, r[:2]); err != nil || r[1] != 0 {
		return fail(fmt.Errorf("auth %v", err))
	}
	if _, err = t.Write([]byte{5, 3, 0, 1, 0, 0, 0, 0, 0, 0}); err != nil {
		return fail(err)
	}
	if _, err = io.ReadFull(t, r); err != nil || r[1] != 0 || r[3] != 1 {
		return fail(fmt.Errorf("no udp (%d) %v", r[1], err))
	}
	t.SetDeadline(time.Time{})
	ip := netip.AddrFrom4([4]byte(r[4:8]))
	if ip.IsUnspecified() {
		ip = netip.MustParseAddr("127.0.0.1")
	}
	u, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		return fail(err)
	}
	return &socksPC{PacketConn: u, u: u, tcp: t, relay: netip.AddrPortFrom(ip, binary.BigEndian.Uint16(r[8:10]))}, nil
}

// cut يقطع الجلسة 1 من غير ما يقفل المنفذ المحلي: لو اتقفل، quic-go بيقفل الاتصال كله حتى لو اتنقل
func (s *socksPC) cut() { s.dead.Store(true); s.tcp.Close() }

func (s *socksPC) Close() error { s.tcp.Close(); return s.u.Close() }

func (s *socksPC) WriteTo(b []byte, a net.Addr) (int, error) {
	if s.dead.Load() {
		return len(b), nil
	}
	u := a.(*net.UDPAddr).AddrPort()
	h := []byte{0, 0, 0}
	if ip := u.Addr().Unmap(); ip.Is4() {
		v := ip.As4()
		h = append(append(h, 1), v[:]...)
	} else {
		v := ip.As16()
		h = append(append(h, 4), v[:]...)
	}
	h = binary.BigEndian.AppendUint16(h, u.Port())
	if _, err := s.u.WriteToUDPAddrPort(append(h, b...), s.relay); err != nil {
		return 0, err
	}
	return len(b), nil
}

func (s *socksPC) ReadFrom(b []byte) (int, net.Addr, error) {
	buf := make([]byte, 2048)
	for {
		n, _, err := s.u.ReadFromUDPAddrPort(buf)
		if err != nil {
			return 0, nil, err
		}
		if s.dead.Load() {
			continue
		}
		h, l := 0, 0
		if n > 4 && buf[2] == 0 {
			switch buf[3] {
			case 1:
				l = 4
			case 4:
				l = 16
			}
			h = 4 + l + 2
		}
		if l == 0 || n < h {
			continue
		}
		ip, _ := netip.AddrFromSlice(buf[4 : 4+l])
		return copy(b, buf[h:n]), &net.UDPAddr{IP: ip.AsSlice(), Port: int(binary.BigEndian.Uint16(buf[h-2 : h]))}, nil
	}
}

func names(s string) (l []string) {
	for _, x := range strings.Split(s, ",") {
		if x = strings.TrimSpace(x); x != "" && len(l) < 4 {
			l = append(l, x)
		}
	}
	return
}
