// door — «الباب» قدّام ws80 على منفذ 80 (problems.md #119).
//
// المسارات المعروفة (Xray) بتعدّي عليه مباشرة، وأي حاجة تانية بتتسلّم لـ ws80 زي ما هي بالبايت.
// المنفذ 80 نفسه بيفضل مع ws80: قاعدة iptables بتحوّل الاتصالات **الجديدة** للباب، ولو الباب وقف القاعدة بتتشال
// (systemd ExecStopPost) فكل حاجة ترجع لـ ws80 لوحدها.
package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

type route struct{ path, addr string }

type door struct {
	routes   []route
	fallback string
	token    string // مسار الفحص الذاتي: عشوائي كل تشغيل
	web      chan net.Conn

	open, total, known, other, failed atomic.Int64
}

func newDoor(fallback string, routes []route) *door {
	b := make([]byte, 16)
	rand.Read(b)
	return &door{routes: routes, fallback: fallback, token: "/" + hex.EncodeToString(b), web: make(chan net.Conn, 256)}
}

// match: المسار ده بتاع Xray؟ (نفس طريقة ws80: بداية المسار). الأطول بيكسب
func (d *door) match(p string) string {
	best := route{}
	for _, r := range d.routes {
		if strings.HasPrefix(p, r.path) && len(r.path) > len(best.path) {
			best = r
		}
	}
	return best.addr
}

func tune(c net.Conn) {
	t, ok := c.(*net.TCPConn)
	if !ok {
		return
	}
	t.SetKeepAliveConfig(net.KeepAliveConfig{Enable: true, Idle: 30 * time.Second, Interval: 10 * time.Second, Count: 4})
	if r, err := t.SyscallConn(); err == nil {
		r.Control(func(fd uintptr) { syscall.SetsockoptInt(int(fd), syscall.IPPROTO_TCP, 18, 60_000) }) // TCP_USER_TIMEOUT
	}
}

// ── نقل البايتات ──
// io.Copy بين سوكيتين بيستعمل splice = 4 ملفات زيادة لكل اتصال. هنا ملفين بس، والمخزن بيتاخد لما ييجي كلام بالفعل.

var bufs = sync.Pool{New: func() any { b := make([]byte, 64<<10); return &b }}

func flow(dst, src *net.TCPConn) {
	rc, err := src.SyscallConn()
	if err != nil {
		return
	}
	for {
		var b *[]byte
		var n int
		var rerr error
		err := rc.Read(func(fd uintptr) bool {
			b = bufs.Get().(*[]byte)
			for {
				if n, rerr = syscall.Read(int(fd), *b); rerr != syscall.EINTR {
					break
				}
			}
			if rerr == syscall.EAGAIN {
				bufs.Put(b)
				b = nil
				return false
			}
			return true
		})
		if err != nil || rerr != nil || n <= 0 {
			if b != nil {
				bufs.Put(b)
			}
			return
		}
		_, werr := dst.Write((*b)[:n])
		bufs.Put(b)
		if werr != nil {
			return
		}
	}
}

// pipe: الاتصال كله لأول عنوان يرد
func (d *door) pipe(c *net.TCPConn, head []byte, addrs ...string) {
	var u net.Conn
	var err error
	for _, a := range addrs {
		if u, err = net.DialTimeout("tcp", a, 5*time.Second); err == nil {
			break
		}
		d.failed.Add(1)
	}
	if u == nil {
		return
	}
	defer u.Close()
	tune(u)
	if _, err = u.Write(head); err != nil {
		return
	}
	done := make(chan struct{}, 2)
	cp := func(a, b *net.TCPConn) { flow(a, b); a.CloseWrite(); done <- struct{}{} }
	go cp(u.(*net.TCPConn), c)
	go cp(c, u.(*net.TCPConn))
	<-done
	select {
	case <-done:
	case <-time.After(20 * time.Second):
	}
}

// preConn: اتصال اتقرا أوله قبل ما نقرر
type preConn struct {
	*net.TCPConn
	r    io.Reader
	once sync.Once
	done func()
}

func (p *preConn) Read(b []byte) (int, error) { return p.r.Read(b) }
func (p *preConn) Close() error               { p.once.Do(p.done); return p.TCPConn.Close() }

func target(buf []byte) string {
	line, _, _ := bytes.Cut(buf, []byte("\r\n"))
	if f := bytes.Fields(line); len(f) > 1 {
		return string(f[1])
	}
	return ""
}

func (d *door) handle(c *net.TCPConn) {
	d.open.Add(1)
	given := false
	defer func() {
		if x := recover(); x != nil {
			log.Print("panic: ", x)
		}
		if !given {
			c.Close()
			d.open.Add(-1)
		}
	}()
	tune(c)
	buf := make([]byte, 0, 8192)
	c.SetReadDeadline(time.Now().Add(20 * time.Second))
	for !bytes.Contains(buf, []byte("\r\n\r\n")) && len(buf) < cap(buf) {
		n, err := c.Read(buf[len(buf):cap(buf)])
		buf = buf[:len(buf)+n]
		if err != nil {
			if len(buf) == 0 {
				return
			}
			break
		}
		if p := target(buf); bytes.Contains(buf, []byte("\r\n")) && d.match(p) == "" && p != d.token {
			break // مش بتاعنا: يتسلّم فوراً
		}
	}
	c.SetReadDeadline(time.Time{})
	p := target(buf)
	if p == d.token {
		io.WriteString(c, "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")
		return
	}
	d.total.Add(1)
	a := d.match(p)
	if a == "" {
		d.other.Add(1)
		d.pipe(c, buf, d.fallback)
		return
	}
	d.known.Add(1)
	if bytes.Contains(bytes.ToLower(buf), []byte("\r\nupgrade:")) {
		d.pipe(c, buf, a, d.fallback) // Xray واقع؟ ws80 يحاول زي زمان
		return
	}
	given = true // طلبات HTTP عادية (XHTTP): طلب طلب، عشان Cloudflare بيعيد استخدام نفس الاتصال لمسارات مختلفة
	d.web <- &preConn{TCPConn: c, r: io.MultiReader(bytes.NewReader(buf), c), done: func() { d.open.Add(-1) }}
}

type inbox struct {
	d *door
	a net.Addr
}

func (i inbox) Accept() (net.Conn, error) { return <-i.d.web, nil }
func (i inbox) Close() error              { return nil }
func (i inbox) Addr() net.Addr            { return i.a }

func (d *door) httpServer(a net.Addr) {
	tr := &http.Transport{MaxIdleConnsPerHost: 256, IdleConnTimeout: 60 * time.Second, DisableCompression: true,
		DialContext: func(ctx context.Context, n, addr string) (net.Conn, error) {
			nd := net.Dialer{Timeout: 5 * time.Second}
			c, err := nd.DialContext(ctx, n, addr)
			if err != nil && addr != d.fallback && ctx.Err() == nil { // Xray واقع أو منفذه اتغيّر ← ws80 زي زمان
				d.failed.Add(1)
				return nd.DialContext(ctx, n, d.fallback)
			}
			return c, err
		}}
	rp := &httputil.ReverseProxy{Transport: tr, FlushInterval: -1, ErrorLog: log.New(io.Discard, "", 0),
		Rewrite: func(r *httputil.ProxyRequest) {
			h := d.match(r.In.URL.Path)
			if h == "" {
				h = d.fallback
			}
			r.SetURL(&url.URL{Scheme: "http", Host: h})
			r.Out.Host = r.In.Host
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			w.WriteHeader(http.StatusBadGateway)
		}}
	h := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.NewResponseController(w).EnableFullDuplex()
		rp.ServeHTTP(w, r)
	})
	s := &http.Server{Handler: h, IdleTimeout: 2 * time.Minute, ReadHeaderTimeout: 20 * time.Second, ErrorLog: log.New(io.Discard, "", 0)}
	log.Print(s.Serve(inbox{d, a}))
}

func (d *door) serve(l net.Listener) {
	go d.httpServer(l.Addr())
	for {
		c, err := l.Accept()
		if err != nil {
			if ne, ok := err.(net.Error); !ok || !ne.Timeout() {
				if strings.Contains(err.Error(), "use of closed") {
					return
				}
			}
			log.Print("accept: ", err) // الزحمة = استنّى، مش تموت (دي اللي كانت بتوقّع ws80)
			time.Sleep(50 * time.Millisecond)
			continue
		}
		go d.handle(c.(*net.TCPConn))
	}
}

// ── الفحص الذاتي + systemd ──

// alive: اتصال حقيقي من الأول (accept + قراءة + رد)
func (d *door) alive(addr string) error {
	c, err := net.DialTimeout("tcp", addr, 3*time.Second)
	if err != nil {
		return err
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(3 * time.Second))
	fmt.Fprintf(c, "GET %s HTTP/1.1\r\n\r\n", d.token)
	b := make([]byte, 12)
	if _, err = io.ReadFull(c, b); err == nil && string(b) != "HTTP/1.1 204" {
		err = fmt.Errorf("bad reply %q", b)
	}
	return err
}

func notify(state string) {
	if s := os.Getenv("NOTIFY_SOCKET"); s != "" {
		if c, err := net.Dial("unixgram", s); err == nil {
			c.Write([]byte(state))
			c.Close()
		}
	}
}

func (d *door) stats() string {
	return fmt.Sprintf("open=%d total=%d tunnel=%d other=%d failed=%d\n", d.open.Load(), d.total.Load(), d.known.Load(), d.other.Load(), d.failed.Load())
}

func main() {
	listen := flag.String("listen", ":8079", "المنفذ اللي القاعدة بتحوّل عليه")
	fallback := flag.String("fallback", "127.0.0.1:80", "ws80")
	statsFile := flag.String("stats", "", "ملف العدّادات (كل 5 ثواني)")
	var routes []route
	flag.Func("route", "/path=127.0.0.1:port (ممكن تتكرر)", func(s string) error {
		p, a, ok := strings.Cut(s, "=")
		if !ok || len(p) < 2 || p[0] != '/' {
			return fmt.Errorf("route غلط: %q", s)
		}
		routes = append(routes, route{p, a})
		return nil
	})
	flag.Parse()
	d := newDoor(*fallback, routes)
	l, err := (&net.ListenConfig{}).Listen(context.Background(), "tcp4", *listen)
	if err != nil {
		log.Fatal(err)
	}
	go d.serve(l)
	self := fmt.Sprintf("127.0.0.1:%d", l.Addr().(*net.TCPAddr).Port)
	if err := d.alive(self); err != nil {
		log.Fatal("self check: ", err)
	}
	notify("READY=1")
	log.Printf("ready on %s, %d tunnel paths", *listen, len(routes))
	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGTERM, syscall.SIGINT)
	each := 5 * time.Second
	if us, err := strconv.Atoi(os.Getenv("WATCHDOG_USEC")); err == nil && us > 0 {
		each = min(each, time.Duration(us)*time.Microsecond/3)
	}
	t := time.NewTicker(each)
	for {
		if *statsFile != "" {
			os.WriteFile(*statsFile, []byte(d.stats()), 0o644)
		}
		select {
		case <-sig:
			return
		case <-t.C:
			if err := d.alive(self); err == nil {
				notify("WATCHDOG=1") // معلّق؟ systemd بيقتله والقاعدة بتتشال
			} else {
				log.Print("self check: ", err)
			}
		}
	}
}
