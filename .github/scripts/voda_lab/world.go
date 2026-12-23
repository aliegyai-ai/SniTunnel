package main

// الإنترنت المزيّف: كل مدايات Cloudflare وجوجل والمواقع بترد من هنا (عناوين محلية في namespace لوحده).
// مواقع HTTPS بأي اسم بشهادة من جهة المعمل، DNS وDoH، وحافة Cloudflare بتوصّل للخادم «خادمنا» بمسافة زيادة، وHTTP/3.

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"hash/fnv"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/quic-go/quic-go"
	"github.com/quic-go/quic-go/http3"
	"golang.org/x/net/dns/dnsmessage"
	"golang.org/x/net/http2"
)

type worldConf struct {
	Domain  string            `json:"domain"`
	Server  string            `json:"server"`
	Ranges  []string          `json:"ranges"` // مدايات Cloudflare
	Hosts   map[string]string `json:"hosts"`  // اسم (أو لاحقة) ← عنوان
	CfHosts []string          `json:"cf_hosts"`
	CfPart  float64           `json:"cf_part"` // نسبة باقي المواقع اللي ورا Cloudflare
	Paths   map[string]string `json:"paths"`   // مسار الطريقة ← منفذ Xray المحلي
	Mux     []string          `json:"mux"`     // أسماء Reality ← RealityAt
	Reality string            `json:"reality"`
	Origin  float64           `json:"origin"` // ملي ثانية من حافة Cloudflare للخادم (اتجاه واحد)
	Out     float64           `json:"out"`    // ملي ثانية من الخادم للمواقع (رايح جاي)
	Resolv  string            `json:"resolv"`
	Seed    uint64            `json:"seed"`
	Cf      cfConf            `json:"cf"`
	CA      string            `json:"ca"`     // مكان كتابة شهادة الجهة
	Served  string            `json:"served"` // سجل الردود اللي طلبها الخادم (يعني جت من جوه النفق)
}

type world struct {
	c      worldConf
	cf     []netip.Prefix
	caKey  *ecdsa.PrivateKey
	caCert *x509.Certificate
	mu     sync.Mutex
	certs  map[string]*tls.Certificate
	leaf   *ecdsa.PrivateKey
	proxy  *httputil.ReverseProxy
	served *os.File
}

func hash32(s string) uint32 { h := fnv.New32a(); h.Write([]byte(s)); return h.Sum32() }

func (w *world) isCF(a netip.Addr) bool {
	for _, p := range w.cf {
		if p.Contains(a) {
			return true
		}
	}
	return false
}

// cfHost: الاسم ده موقع عند Cloudflare؟ (حافة Cloudflare بترفض أي اسم مش عندها)
func (w *world) cfHost(h string) bool {
	if h == w.c.Domain || nameIn(h, w.c.CfHosts) {
		return true
	}
	if _, ok := w.fixed(h); ok || h == "" {
		return false
	}
	return mix(w.c.Seed, 5, uint64(hash32(h))) < w.c.CfPart
}

func (w *world) fixed(h string) (netip.Addr, bool) {
	for s := h; ; {
		if a, ok := w.c.Hosts[s]; ok {
			return netip.MustParseAddr(a), true
		}
		i := strings.IndexByte(s, '.')
		if i < 0 {
			return netip.Addr{}, false
		}
		s = s[i+1:]
	}
}

func (w *world) lookup(h string) []netip.Addr {
	h = strings.TrimSuffix(strings.ToLower(h), ".")
	if a, ok := w.fixed(h); ok {
		return []netip.Addr{a}
	}
	if !strings.Contains(h, ".") || strings.HasSuffix(h, ".invalid") {
		return nil
	}
	x := hash32(h)
	if w.cfHost(h) {
		// عنوانين لكل موقع زي Cloudflare الحقيقي، من المدايات اللي المواقع بتاخد منها فعلاً. المواقع عناوينها مفتوحة أكتر من
		// العشوائي (cf.site)، فبنلف لحد ما نلاقي عنوان حالته زي نصيب الموقع
		m, want := cfModel{c: w.c.Cf, seed: w.c.Seed}, mix(w.c.Seed, 6, uint64(x)) < w.c.Cf.Site
		at := func(k uint64) netip.Addr {
			y := uint32(mix(w.c.Seed, 7, uint64(x), k) * (1 << 31))
			b := [][3]byte{{104, 16, 0}, {104, 18, 0}, {172, 67, 0}, {104, 21, 0}, {172, 66, 0}, {104, 17, 0}, {188, 114, 96}}[x%7]
			if b[2] = byte(y); b[0] == 188 {
				b[2] = 96 + byte(y%4)
			}
			return netip.AddrFrom4([4]byte{b[0], b[1], b[2], byte(y>>8)%253 + 1})
		}
		out := []netip.Addr{}
		for k := uint64(0); k < 400 && len(out) < 2; k++ {
			if a := at(k); m.base(a) == want {
				out = append(out, a)
			}
		}
		if len(out) == 0 {
			out = append(out, at(0))
		}
		return out
	}
	return []netip.Addr{netip.AddrFrom4([4]byte{198, 19, byte(x >> 8), byte(x)%253 + 1})}
}

func (w *world) dns(q []byte) []byte {
	var m dnsmessage.Message
	if m.Unpack(q) != nil || len(m.Questions) == 0 {
		return nil
	}
	m.Response, m.RecursionAvailable, m.Additionals = true, true, nil
	k := m.Questions[0]
	as := w.lookup(k.Name.String())
	if as == nil {
		m.RCode = dnsmessage.RCodeNameError
	} else if k.Type == dnsmessage.TypeA {
		for _, a := range as {
			m.Answers = append(m.Answers, dnsmessage.Resource{Header: dnsmessage.ResourceHeader{Name: k.Name, Class: k.Class, TTL: 300},
				Body: &dnsmessage.AResource{A: a.As4()}})
		}
	}
	b, _ := m.Pack()
	return b
}

// ---------- شهادات ----------

func (w *world) makeCA() {
	w.caKey, _ = ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	w.leaf, _ = ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	t := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "WE1", Organization: []string{"Google Trust Services"}},
		NotBefore: time.Now().Add(-48 * time.Hour), NotAfter: time.Now().Add(240 * time.Hour), IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	b, err := x509.CreateCertificate(rand.Reader, t, t, &w.caKey.PublicKey, w.caKey)
	must(err)
	w.caCert, _ = x509.ParseCertificate(b)
	must(os.WriteFile(w.c.CA, []byte("-----BEGIN CERTIFICATE-----\n"+wrap(base64.StdEncoding.EncodeToString(b))+"-----END CERTIFICATE-----\n"), 0644))
}

func wrap(s string) (o string) {
	for len(s) > 64 {
		o, s = o+s[:64]+"\n", s[64:]
	}
	return o + s + "\n"
}

func (w *world) cert(h *tls.ClientHelloInfo) (*tls.Certificate, error) {
	n := strings.ToLower(h.ServerName)
	if a, err := netip.ParseAddrPort(h.Conn.LocalAddr().String()); err == nil && w.isCF(a.Addr().Unmap()) && !w.cfHost(n) {
		return nil, errors.New("الاسم مش عند Cloudflare")
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	if c := w.certs[n]; c != nil {
		return c, nil
	}
	t := &x509.Certificate{SerialNumber: big.NewInt(time.Now().UnixNano()), Subject: pkix.Name{CommonName: n},
		NotBefore: time.Now().Add(-24 * time.Hour), NotAfter: time.Now().Add(200 * time.Hour), KeyUsage: x509.KeyUsageDigitalSignature,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	if n != "" {
		t.DNSNames = []string{n}
	}
	for _, x := range []string{"1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9"} {
		t.IPAddresses = append(t.IPAddresses, net.ParseIP(x))
	}
	b, err := x509.CreateCertificate(rand.Reader, t, w.caCert, &w.leaf.PublicKey, w.caKey)
	if err != nil {
		return nil, err
	}
	c := &tls.Certificate{Certificate: [][]byte{b, w.caCert.Raw}, PrivateKey: w.leaf}
	w.certs[n] = c
	return c, nil
}

// ---------- مواقع ----------

var junk = bytes.Repeat([]byte("snitunnel-lab-0123456789abcdef\n"), 2115) // حوالي 64 كيلو

func (w *world) remote(r *http.Request) string {
	a, _ := netip.ParseAddrPort(r.RemoteAddr)
	return a.Addr().Unmap().String()
}

func (w *world) ServeHTTP(o http.ResponseWriter, r *http.Request) {
	host, _, _ := strings.Cut(strings.ToLower(r.Host), ":")
	if host == w.c.Domain {
		for p, at := range w.c.Paths {
			if strings.HasPrefix(r.URL.Path, p) {
				w.origin(o, r, at)
				return
			}
		}
	}
	o.Header().Set("Server", "lab")
	// T1 بيتقاس هنا مش من التطبيق: طلب جاي من عنوان الخادم = عدّى النفق رايح جاي (HTTPS محتاج المصافحة ترجع للموبايل الأول)
	if a := w.remote(r); w.served != nil && (a == w.c.Server || strings.HasPrefix(a, "10.66.66.")) {
		defer func() {
			b, _ := json.Marshal(map[string]any{"e": "served", "u": float64(time.Now().UnixMilli()) / 1000, "tls": r.TLS != nil, "host": host, "path": r.URL.Path})
			w.served.Write(append(b, '\n'))
		}()
	}
	switch {
	case r.URL.Path == "/generate_204" || r.URL.Path == "/gen_204":
		o.WriteHeader(204)
	case r.URL.Path == "/cdn-cgi/trace":
		fmt.Fprintf(o, "fl=1\nh=%s\nip=%s\nts=%d\nvisit_scheme=https\ncolo=LAB\nhttp=http/2\nloc=EG\ntls=TLSv1.3\nwarp=off\n", host, w.remote(r), time.Now().Unix())
	case r.URL.Path == "/dns-query" || r.URL.Path == "/resolve":
		w.doh(o, r)
	case r.URL.Path == "/__down" || r.URL.Query().Has("bytes"):
		n, _ := strconv.ParseInt(r.URL.Query().Get("bytes"), 10, 64)
		body(o, min(max(n, 0), 200<<20))
	case r.Method == "POST" || r.Method == "PUT":
		n, _ := io.Copy(io.Discard, r.Body)
		fmt.Fprintln(o, n)
	case r.URL.Path == "/robots.txt" || r.URL.Path == "/zen":
		body(o, 1200)
	case r.URL.Path == "/":
		body(o, 60000)
	default: // أي ملف: حجم ثابت لكل عنوان بين 20 و300 كيلو
		body(o, 20000+int64(hash32(host+r.URL.Path)%280000))
	}
}

func body(o http.ResponseWriter, n int64) {
	o.Header().Set("Content-Length", fmt.Sprint(n))
	o.Header().Set("Content-Type", "text/plain")
	for n > 0 {
		k := min(n, int64(len(junk)))
		if _, err := o.Write(junk[:k]); err != nil {
			return
		}
		n -= k
	}
}

func (w *world) doh(o http.ResponseWriter, r *http.Request) {
	var q []byte
	if r.Method == "POST" {
		q, _ = io.ReadAll(io.LimitReader(r.Body, 4096))
	} else if s := r.URL.Query().Get("dns"); s != "" {
		q, _ = base64.RawURLEncoding.DecodeString(strings.TrimRight(s, "="))
	} else {
		n := r.URL.Query().Get("name")
		as := w.lookup(n)
		a, st := []map[string]any{}, 3
		if as != nil {
			st = 0
			if t := strings.ToUpper(r.URL.Query().Get("type")); t == "" || t == "A" || t == "1" {
				for _, x := range as {
					a = append(a, map[string]any{"name": n, "type": 1, "TTL": 300, "data": x.String()})
				}
			}
		}
		o.Header().Set("Content-Type", "application/dns-json")
		json.NewEncoder(o).Encode(map[string]any{"Status": st, "Question": []any{map[string]any{"name": n, "type": 1}}, "Answer": a})
		return
	}
	o.Header().Set("Content-Type", "application/dns-message")
	o.Write(w.dns(q))
}

// ---------- الحافة ← الخادم ----------

// lag: مضخة بتأخّر كل قطعة d من غير ما تقلّل السرعة
func lag(dst io.Writer, src io.Reader, d time.Duration, flush func()) {
	type part struct {
		b  []byte
		at time.Time
	}
	ch := make(chan part, 256)
	done := make(chan struct{})
	go func() {
		defer close(done)
		for p := range ch {
			time.Sleep(time.Until(p.at))
			if _, err := dst.Write(p.b); err != nil {
				for range ch {
				}
				return
			}
			if flush != nil {
				flush()
			}
		}
	}()
	buf := make([]byte, 32<<10)
	for {
		n, err := src.Read(buf)
		if n > 0 {
			ch <- part{append([]byte(nil), buf[:n]...), time.Now().Add(d)}
		}
		if err != nil {
			break
		}
	}
	close(ch)
	<-done
}

// lagConn: اتصال بالخادم بعيد مسافة d (الاتجاهين)
func lagDial(at string, d time.Duration) (net.Conn, error) {
	time.Sleep(2 * d) // فتح الاتصال
	c, err := net.Dial("tcp", at)
	if err != nil {
		return nil, err
	}
	a, b := net.Pipe()
	go func() { lag(c, b, d, nil); c.(*net.TCPConn).CloseWrite() }()
	go func() { lag(b, c, d, nil); b.Close(); c.Close() }()
	return a, nil
}

func (w *world) origin(o http.ResponseWriter, r *http.Request, at string) {
	d := time.Duration(w.c.Origin * 1e6)
	if !strings.EqualFold(r.Header.Get("Upgrade"), "websocket") {
		r.URL.Scheme, r.URL.Host = "http", at
		w.proxy.ServeHTTP(o, r)
		return
	}
	h, ok := o.(http.Hijacker)
	if !ok {
		http.Error(o, "no", 400)
		return
	}
	c, rw, err := h.Hijack()
	if err != nil {
		return
	}
	defer c.Close()
	u, err := lagDial(at, d)
	if err != nil {
		fmt.Fprint(c, "HTTP/1.1 521 Origin Down\r\nContent-Length: 0\r\n\r\n")
		return
	}
	defer u.Close()
	r.Header.Set("Connection", "Upgrade")
	go func() {
		r.Write(u)
		io.Copy(u, rw)
		u.Close()
	}()
	io.Copy(c, u)
}

// ---------- منفذ 443 على عنوان الخادم: التوزيع بالاسم زي nginx (setup-sni-mux.sh) ----------

type peeked struct {
	net.Conn
	r io.Reader
}

func (p peeked) Read(b []byte) (int, error) { return p.r.Read(b) }

func (w *world) mux(c net.Conn) {
	defer c.Close()
	br := bufio.NewReaderSize(c, 17<<10)
	c.SetReadDeadline(time.Now().Add(30 * time.Second))
	name := ""
	if h, err := br.Peek(5); err == nil && h[0] == 22 {
		if x, err := br.Peek(5 + int(h[3])<<8 | int(h[4])); err == nil {
			name, _ = helloName(x[5:], false)
		}
	}
	if name == "" { // الاسم مقسوم على كذا سجل TLS: nginx بيجمّعهم
		var hs []byte
		for i := 0; ; {
			h, err := br.Peek(i + 5)
			if err != nil || h[i] != 22 {
				break
			}
			n := int(h[i+3])<<8 | int(h[i+4])
			x, err := br.Peek(i + 5 + n)
			if err != nil {
				break
			}
			hs = append(hs, x[i+5:]...)
			i += 5 + n
			if m, st := helloName(hs, true); st != pending {
				name = m
				break
			}
		}
	}
	c.SetReadDeadline(time.Time{})
	in := peeked{c, br}
	if !nameIn(name, w.c.Mux) {
		t := tls.Server(in, w.tlsConf("h2", "http/1.1"))
		if t.Handshake() == nil {
			w.serveConn(t)
		}
		return
	}
	u, err := net.Dial("tcp", w.c.Reality)
	if err != nil {
		return
	}
	defer u.Close()
	go func() { io.Copy(u, in); u.(*net.TCPConn).CloseWrite() }()
	io.Copy(c, u)
	c.(*net.TCPConn).CloseWrite()
}

func (w *world) serveConn(c *tls.Conn) {
	if c.ConnectionState().NegotiatedProtocol == "h2" {
		(&http2.Server{}).ServeConn(c, &http2.ServeConnOpts{Handler: w})
		return
	}
	l := &oneConn{ch: make(chan net.Conn, 1)}
	l.ch <- c
	http.Serve(l, w)
}

type oneConn struct{ ch chan net.Conn }

func (l *oneConn) Accept() (net.Conn, error) {
	if c, ok := <-l.ch; ok {
		close(l.ch)
		return c, nil
	}
	return nil, io.EOF
}
func (l *oneConn) Close() error   { return nil }
func (l *oneConn) Addr() net.Addr { return &net.TCPAddr{} }

func (w *world) tlsConf(alpn ...string) *tls.Config {
	return &tls.Config{GetCertificate: w.cert, NextProtos: alpn}
}

// far: الخادم بعيد شوية عن المواقع (اتصالات الموبايل المباشرة تأخيرها في net.go)
type far struct {
	net.Listener
	w *world
}

func (l far) Accept() (net.Conn, error) {
	c, err := l.Listener.Accept()
	if err != nil {
		return c, err
	}
	a, _ := netip.ParseAddrPort(c.RemoteAddr().String())
	if a.Addr().Unmap().String() == l.w.c.Server {
		return &slow{Conn: c, d: time.Duration(l.w.c.Out * 1e6)}, nil
	}
	return c, nil
}

type slow struct {
	net.Conn
	d time.Duration
	n int
}

func (s *slow) Read(b []byte) (int, error) {
	n, err := s.Conn.Read(b)
	if s.n++; s.n <= 6 { // أول كام رد بس (المصافحة والطلب) — بعد كده النقل متواصل
		time.Sleep(s.d)
	}
	return n, err
}

func runWorld(cfg string) {
	w := &world{certs: map[string]*tls.Certificate{}}
	raw, err := os.ReadFile(cfg)
	must(err)
	must(json.Unmarshal(raw, &w.c))
	for _, r := range w.c.Ranges {
		w.cf = append(w.cf, netip.MustParsePrefix(r))
	}
	w.makeCA()
	if w.c.Served != "" {
		w.served, err = os.OpenFile(w.c.Served, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o644)
		must(err)
	}
	d := time.Duration(w.c.Origin * 1e6)
	w.proxy = &httputil.ReverseProxy{Director: func(*http.Request) {}, FlushInterval: -1, ErrorHandler: func(o http.ResponseWriter, r *http.Request, e error) { o.WriteHeader(502) },
		Transport: &http2.Transport{AllowHTTP: true, DialTLSContext: func(_ context.Context, _, a string, _ *tls.Config) (net.Conn, error) { return lagDial(a, d) }}}

	srv := &http.Server{Handler: w, TLSConfig: w.tlsConf("h2", "http/1.1"), ReadHeaderTimeout: 60 * time.Second, ErrorLog: nil}
	srv.ErrorLog = quietLog()
	must(http2.ConfigureServer(srv, &http2.Server{MaxConcurrentStreams: 250}))
	for _, p := range []int{443, 2053, 2083, 2087, 2096, 8443} {
		l, err := net.Listen("tcp4", fmt.Sprintf("0.0.0.0:%d", p))
		must(err)
		l = far{l, w}
		if p == 443 {
			m := make(chan net.Conn)
			go func(l net.Listener) {
				for {
					c, err := l.Accept()
					if err != nil {
						continue
					}
					if a, _ := netip.ParseAddrPort(c.LocalAddr().String()); a.Addr().Unmap().String() == w.c.Server {
						go w.mux(c)
					} else {
						m <- c
					}
				}
			}(l)
			l = &chanListener{m, l.Addr()}
		}
		go srv.Serve(tls.NewListener(l, srv.TLSConfig))
	}
	for _, p := range []int{80, 8080, 8880, 2052, 2082, 2086, 2095} {
		l, err := net.Listen("tcp4", fmt.Sprintf("0.0.0.0:%d", p))
		must(err)
		go (&http.Server{Handler: w, ErrorLog: srv.ErrorLog}).Serve(far{l, w})
	}
	// SSH على عنوان الخادم (22 و9443): بيرد بالتعريف بس، مفيش دخول
	for _, p := range []int{22, 9443} {
		l, err := net.Listen("tcp4", fmt.Sprintf("%s:%d", w.c.Server, p))
		must(err)
		go func() {
			for {
				c, err := l.Accept()
				if err != nil {
					continue
				}
				go func() {
					defer c.Close()
					fmt.Fprint(c, "SSH-2.0-OpenSSH_9.6\r\n")
					c.SetDeadline(time.Now().Add(20 * time.Second))
					io.Copy(io.Discard, c)
				}()
			}
		}()
	}
	// DNS
	u, err := net.ListenUDP("udp4", &net.UDPAddr{Port: 53})
	must(err)
	go w.dnsUDP(u)
	t, err := net.Listen("tcp4", "0.0.0.0:53")
	must(err)
	go func() {
		for {
			c, err := t.Accept()
			if err != nil {
				continue
			}
			go func() {
				defer c.Close()
				var l [2]byte
				for {
					if _, err := io.ReadFull(c, l[:]); err != nil {
						return
					}
					b := make([]byte, int(l[0])<<8|int(l[1]))
					if _, err := io.ReadFull(c, b); err != nil {
						return
					}
					r := w.dns(b)
					c.Write(append([]byte{byte(len(r) >> 8), byte(len(r))}, r...))
				}
			}()
		}
	}()
	// HTTP/3
	q, err := net.ListenUDP("udp4", &net.UDPAddr{Port: 443})
	must(err)
	h3 := &http3.Server{Handler: w, TLSConfig: http3.ConfigureTLSConfig(w.tlsConf()), QUICConfig: &quic.Config{MaxIdleTimeout: 120 * time.Second}}
	go h3.Serve(q)
	fmt.Println("ready")
	select {}
}

type chanListener struct {
	ch chan net.Conn
	a  net.Addr
}

func (l *chanListener) Accept() (net.Conn, error) { return <-l.ch, nil }
func (l *chanListener) Close() error              { return nil }
func (l *chanListener) Addr() net.Addr            { return l.a }
