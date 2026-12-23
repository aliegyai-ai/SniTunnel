package main

// keeper share — «شارك النفق» (2.99.62، problems.md #123): جهاز تاني على نقطة اتصال الهاتف يعدّي من نفس النفق.
// منفذ واحد بيفهم الاتنين: وكيل HTTP (المتصفحات والأنظمة) وSOCKS5. والاتصالات كلها بتطلع من SOCKS المحلي اللي hev بيستخدمه،
// فالأسماء بتتحل على الخادم مش على شبكة الجوال.
//
//	keeper share -port 8899        (الأوامر على stdin، سطر سطر)
//	  listen 192.168.43.1,10.42.0.1     يسمع على العناوين دي بس (سطر من غير عناوين = يقفل الكل)
//	  socks 127.0.0.1:1080              النفق دلوقتي على المنفذ ده
//
// بيرجّع: READY · LISTEN <عنوان> ok|fail · STAT <أجهزة> <اتصالات مفتوحة> <بايت طالع> <بايت نازل>

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"net/url"
	"os"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const (
	shareMaxConns = 1000
	shareHeadMax  = 64 << 10
	shareSeen     = 60 * time.Second // الجهاز «متصل» لو طلب حاجة في آخر دقيقة
)

type share struct {
	port  int
	socks atomic.Value // string
	idle  time.Duration
	event func(string)
	logf  func(string, ...any)

	mu    sync.Mutex
	lns   map[string]net.Listener
	seen  map[string]time.Time
	open  atomic.Int64
	up    atomic.Int64
	down  atomic.Int64
	local bool // للاختبار بس: يقبل عملاء وأهداف على 127.0.0.1
}

func newShare(port int) *share {
	s := &share{port: port, idle: 10 * time.Minute, event: func(string) {}, logf: func(string, ...any) {}, lns: map[string]net.Listener{}, seen: map[string]time.Time{}}
	s.socks.Store("127.0.0.1:1080")
	return s
}

func (s *share) commands(r io.Reader) {
	sc := bufio.NewScanner(r)
	for sc.Scan() {
		cmd, arg, _ := strings.Cut(strings.TrimSpace(sc.Text()), " ")
		arg = strings.TrimSpace(arg)
		switch cmd {
		case "listen":
			s.listen(arg)
		case "socks":
			if arg != "" {
				s.socks.Store(arg)
			}
		}
	}
}

func (s *share) listen(csv string) {
	want := map[string]bool{}
	for _, a := range strings.Split(csv, ",") {
		if ip, err := netip.ParseAddr(strings.TrimSpace(a)); err == nil && (s.local || ip.IsPrivate()) {
			want[ip.String()] = true
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	for a, l := range s.lns {
		if !want[a] {
			l.Close()
			delete(s.lns, a)
		}
	}
	for a := range want {
		if s.lns[a] != nil {
			continue
		}
		l, err := net.Listen("tcp", net.JoinHostPort(a, strconv.Itoa(s.port)))
		if err != nil {
			s.event("LISTEN " + a + " fail")
			s.logf("شارك النفق: لا يمكن الاستماع: %v", err)
			continue
		}
		s.lns[a] = l
		s.event("LISTEN " + a + " ok")
		go s.serve(l)
	}
}

func (s *share) serve(l net.Listener) {
	for {
		c, err := l.Accept()
		if err != nil {
			if errors.Is(err, net.ErrClosed) {
				return
			}
			time.Sleep(100 * time.Millisecond) // زي EMFILE
			continue
		}
		ap, err := netip.ParseAddrPort(c.RemoteAddr().String())
		if err != nil || !(s.local || ap.Addr().Unmap().IsPrivate()) || s.open.Load() >= shareMaxConns {
			c.Close()
			continue
		}
		who := ap.Addr().Unmap().String()
		s.mu.Lock()
		s.seen[who] = time.Now()
		s.mu.Unlock()
		s.open.Add(1)
		go func() {
			defer s.open.Add(-1)
			defer c.Close()
			s.handle(c)
		}()
	}
}

// stat: أجهزة نشيطة، واتصالات، وبايتات
func (s *share) stat() string {
	s.mu.Lock()
	n := 0
	for a, t := range s.seen {
		if time.Since(t) < shareSeen {
			n++
		} else {
			delete(s.seen, a)
		}
	}
	s.mu.Unlock()
	return fmt.Sprintf("STAT %d %d %d %d", n, s.open.Load(), s.up.Load(), s.down.Load())
}

func (s *share) handle(c net.Conn) {
	c.SetDeadline(time.Now().Add(30 * time.Second))
	br := bufio.NewReaderSize(c, 4096)
	b, err := br.Peek(1)
	if err != nil {
		return
	}
	if b[0] == 5 {
		s.socks5(c, br)
	} else {
		s.http(c, br)
	}
}

// ── الأهداف الممنوعة: الهاتف نفسه والخادم من جوه ──

func (s *share) blocked(host string) bool {
	h := strings.ToLower(strings.TrimSuffix(host, "."))
	if ip, err := netip.ParseAddr(h); err == nil {
		if s.local && ip.IsLoopback() {
			return false
		}
		ip = ip.Unmap()
		return !ip.IsGlobalUnicast() || ip.IsPrivate() || netip.MustParsePrefix("100.64.0.0/10").Contains(ip) || netip.MustParsePrefix("0.0.0.0/8").Contains(ip)
	}
	return !strings.Contains(h, ".") || strings.HasSuffix(h, ".localhost") || strings.HasSuffix(h, ".local")
}

func (s *share) dial(target string) (net.Conn, error) {
	return socksDial(s.socks.Load().(string), target, 25*time.Second)
}

// ── SOCKS5 (TCP بس) ──

func (s *share) socks5(c net.Conn, br *bufio.Reader) {
	h := make([]byte, 2)
	if _, err := io.ReadFull(br, h); err != nil {
		return
	}
	methods := make([]byte, h[1])
	if _, err := io.ReadFull(br, methods); err != nil {
		return
	}
	if !bytes.Contains(methods, []byte{0}) {
		c.Write([]byte{5, 0xff})
		return
	}
	c.Write([]byte{5, 0})
	req := make([]byte, 4)
	if _, err := io.ReadFull(br, req); err != nil {
		return
	}
	host, err := readAddr(br, req[3])
	if err != nil {
		return
	}
	pb := make([]byte, 2)
	if _, err := io.ReadFull(br, pb); err != nil {
		return
	}
	reply := func(code byte) { c.Write([]byte{5, code, 0, 1, 0, 0, 0, 0, 0, 0}) }
	if req[1] != cmdConnect {
		reply(7)
		return
	}
	if s.blocked(host) {
		reply(2)
		return
	}
	t, err := s.dial(net.JoinHostPort(host, strconv.Itoa(int(binary.BigEndian.Uint16(pb)))))
	if err != nil {
		reply(1)
		return
	}
	defer t.Close()
	reply(0)
	s.splice(c, br, t)
}

// ── وكيل HTTP ──

func httpSay(c net.Conn, code, ctype, body string) {
	fmt.Fprintf(c, "HTTP/1.1 %s\r\nContent-Type: %s\r\nContent-Length: %d\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n%s", code, ctype, len(body), body)
}

func readHead(br *bufio.Reader) ([]string, error) {
	var out []string
	for n := 0; ; {
		l, err := br.ReadString('\n')
		if err != nil {
			return nil, err
		}
		if n += len(l); n > shareHeadMax {
			return nil, errors.New("رأس طويل")
		}
		l = strings.TrimRight(l, "\r\n")
		if l == "" {
			if len(out) == 0 {
				continue
			}
			return out, nil
		}
		out = append(out, l)
	}
}

func (s *share) http(c net.Conn, br *bufio.Reader) {
	head, err := readHead(br)
	if err != nil {
		return
	}
	p := strings.SplitN(head[0], " ", 3)
	if len(p) != 3 || !strings.HasPrefix(p[2], "HTTP/") {
		httpSay(c, "400 Bad Request", "text/plain; charset=utf-8", "")
		return
	}
	if p[0] == "CONNECT" {
		host, port, err := net.SplitHostPort(p[1])
		if err != nil || port == "" || s.blocked(host) {
			httpSay(c, "403 Forbidden", "text/plain; charset=utf-8", "")
			return
		}
		t, err := s.dial(p[1])
		if err != nil {
			httpSay(c, "502 Bad Gateway", "text/plain; charset=utf-8", "")
			return
		}
		defer t.Close()
		if _, err := io.WriteString(c, "HTTP/1.1 200 Connection established\r\n\r\n"); err != nil {
			return
		}
		s.splice(c, br, t)
		return
	}
	if strings.HasPrefix(p[1], "/") { // فتح عنوان الهاتف نفسه في المتصفح
		s.page(c, p[1])
		return
	}
	u, err := url.Parse(p[1])
	if err != nil || u.Scheme != "http" || u.Host == "" || s.blocked(u.Hostname()) {
		httpSay(c, "403 Forbidden", "text/plain; charset=utf-8", "")
		return
	}
	port := u.Port()
	if port == "" {
		port = "80"
	}
	t, err := s.dial(net.JoinHostPort(u.Hostname(), port))
	if err != nil {
		httpSay(c, "502 Bad Gateway", "text/plain; charset=utf-8", "")
		return
	}
	defer t.Close()
	// طلب واحد في كل اتصال: «Connection: close» بتخلّي الموقع يقفل بعد الرد، فالطلب التاني (ممكن لموقع تاني) بييجي في اتصال جديد
	var b strings.Builder
	b.WriteString(p[0] + " " + u.RequestURI() + " " + p[2] + "\r\n")
	upgrade := false
	for _, l := range head[1:] {
		k, v, _ := strings.Cut(l, ":")
		switch strings.ToLower(strings.TrimSpace(k)) {
		case "proxy-connection", "proxy-authorization", "keep-alive":
			continue
		case "connection":
			if strings.Contains(strings.ToLower(v), "upgrade") {
				upgrade = true
			}
			continue
		}
		b.WriteString(l + "\r\n")
	}
	if upgrade {
		b.WriteString("Connection: Upgrade\r\n\r\n")
	} else {
		b.WriteString("Connection: close\r\n\r\n")
	}
	if _, err := io.WriteString(t, b.String()); err != nil {
		return
	}
	s.up.Add(int64(b.Len()))
	s.splice(c, br, t)
}

func (s *share) page(c net.Conn, path string) {
	me := c.LocalAddr().String()
	if path == "/proxy.pac" || path == "/wpad.dat" {
		// من غير DIRECT في الآخر: لو النفق وقف، الموقع مايفتحش من برّه النفق من غير ما حد ياخد باله
		httpSay(c, "200 OK", "application/x-ns-proxy-autoconfig", "function FindProxyForURL(url, host) {\n"+
			"  if (isPlainHostName(host) || /^(127|10|192\\.168|169\\.254|172\\.(1[6-9]|2\\d|3[01]))\\./.test(host)) return \"DIRECT\";\n"+
			"  return \"PROXY "+me+"\";\n}\n")
		return
	}
	if path != "/" {
		httpSay(c, "404 Not Found", "text/plain; charset=utf-8", "")
		return
	}
	host, port, _ := net.SplitHostPort(me)
	httpSay(c, "200 OK", "text/html; charset=utf-8", `<!DOCTYPE html><html lang="ar" dir="rtl"><meta name="viewport" content="width=device-width,initial-scale=1"><title>شارك النفق</title>`+
		`<body style="font:18px/1.8 system-ui,sans-serif;background:#E6DCC3;color:#2B2A1F;max-width:34rem;margin:2rem auto;padding:0 1rem"><h1>هذا الجهاز وصل إلى الهاتف</h1>`+
		`<p>اكتب هذا في إعدادات الوكيل (Proxy) على هذا الجهاز:</p><p>العنوان: <b dir="ltr">`+host+`</b><br>المنفذ: <b dir="ltr">`+port+`</b></p>`+
		`<p>أو اكتب هذا الرابط في خانة الإعداد التلقائي:<br><b dir="ltr">http://`+me+`/proxy.pac</b></p></body></html>`)
}

// splice: بايتات في الاتجاهين لحد ما الاتنين يخلصوا، أو يسكتوا [idle]
func (s *share) splice(c net.Conn, br *bufio.Reader, t net.Conn) {
	c.SetDeadline(time.Time{})
	t.SetDeadline(time.Time{})
	var last atomic.Int64
	last.Store(time.Now().UnixNano())
	done := make(chan struct{}, 2)
	cp := func(dst net.Conn, src io.Reader, sum *atomic.Int64) {
		buf := make([]byte, 16<<10)
		for {
			n, err := src.Read(buf)
			if n > 0 {
				last.Store(time.Now().UnixNano())
				if _, e := dst.Write(buf[:n]); e != nil {
					break
				}
				sum.Add(int64(n))
			}
			if err != nil {
				break
			}
		}
		closeWrite(dst)
		done <- struct{}{}
	}
	go cp(t, br, &s.up)
	go cp(c, t, &s.down)
	tick := time.NewTicker(s.idle / 4)
	defer tick.Stop()
	for left := 2; left > 0; {
		select {
		case <-done:
			left--
		case <-tick.C:
			quiet := time.Since(time.Unix(0, last.Load()))
			if quiet > s.idle || left == 1 && quiet > s.idle/5 { // نص مقفول وساكت
				c.Close()
				t.Close()
			}
		}
	}
}

func shareMain(port int, logf func(string, ...any)) {
	s := newShare(port)
	var mu sync.Mutex
	s.event = func(e string) { mu.Lock(); fmt.Fprintln(os.Stdout, e); mu.Unlock() }
	s.logf = logf
	s.event("READY")
	go func() {
		old := ""
		for range time.Tick(2 * time.Second) {
			if now := s.stat(); now != old {
				old = now
				s.event(now)
			}
		}
	}()
	go func() { wait(); os.Exit(0) }()
	s.commands(os.Stdin) // stdin اتقفل = التطبيق مات
}
