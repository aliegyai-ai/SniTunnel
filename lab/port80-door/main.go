// door — باب منفذ 80 قدّام ws80: المسارات المعروفة على Xray مباشرة، وأي حاجة تانية تتسلّم لـ ws80 زي ما هي.
package main

import ("bytes"; "context"; "flag"; "fmt"; "io"; "log"; "net"; "net/http"; "net/http/httputil"; "net/url"; "strings"; "sync"; "sync/atomic"; "syscall"; "time")

type route struct{ path, addr string }
var routes []route; var fallback string; var open_, total atomic.Int64

func match(p string) string { for _, r := range routes { if strings.HasPrefix(p, r.path) { return r.addr } }; return "" }
func tune(c net.Conn) { if t, ok := c.(*net.TCPConn); ok { t.SetKeepAliveConfig(net.KeepAliveConfig{Enable: true, Idle: 30e9, Interval: 10e9, Count: 4}); if r, e := t.SyscallConn(); e == nil { r.Control(func(fd uintptr) { syscall.SetsockoptInt(int(fd), 6, 18, 60000) }) } } }

// conn بيرجّع اللي اتقرا قبل ما نقرر
type pre struct{ *net.TCPConn; r io.Reader; done func() }
func (p *pre) Read(b []byte) (int, error) { return p.r.Read(b) }
func (p *pre) Close() error { p.done(); return p.TCPConn.Close() }
type inbox struct{ ch chan net.Conn; a net.Addr }
func (i *inbox) Accept() (net.Conn, error) { return <-i.ch, nil }
func (i *inbox) Close() error { return nil }
func (i *inbox) Addr() net.Addr { return i.a }

// io.Copy بين سوكيتين بيستعمل splice = 4 ملفات زيادة لكل اتصال. هنا: ملفين بس، والمخزن بيتاخد لما ييجي كلام بالفعل
var bufs = sync.Pool{New: func() any { b := make([]byte, 64<<10); return &b }}
func flow(dst, src *net.TCPConn) {
	rc, e := src.SyscallConn(); if e != nil { return }
	for {
		var b *[]byte; n := 0; var re error
		e := rc.Read(func(fd uintptr) bool { b = bufs.Get().(*[]byte); for { n, re = syscall.Read(int(fd), *b); if re != syscall.EINTR { break } }; if re == syscall.EAGAIN { bufs.Put(b); b = nil; return false }; return true })
		if e != nil || re != nil || n <= 0 { if b != nil { bufs.Put(b) }; return }
		_, we := dst.Write((*b)[:n]); bufs.Put(b); if we != nil { return }
	}
}
func pipe(c *net.TCPConn, head []byte, addrs ...string) {
	var u net.Conn; var e error
	for _, a := range addrs { if a == "" { continue }; if u, e = net.DialTimeout("tcp", a, 5*time.Second); e == nil { break } }
	if u == nil { return }
	defer u.Close(); tune(u)
	if _, e = u.Write(head); e != nil { return }
	d := make(chan int, 2); cp := func(a, b *net.TCPConn) { flow(a, b); a.CloseWrite(); d <- 1 }
	go cp(u.(*net.TCPConn), c); go cp(c, u.(*net.TCPConn)); <-d
	select { case <-d: case <-time.After(20 * time.Second): }
}
func handle(c *net.TCPConn, web *inbox) {
	open_.Add(1); total.Add(1); given := false
	defer func() { if x := recover(); x != nil { log.Print("panic: ", x) }; if !given { c.Close(); open_.Add(-1) } }()
	tune(c); buf := make([]byte, 0, 4096); c.SetReadDeadline(time.Now().Add(20 * time.Second))
	for !bytes.Contains(buf, []byte("\r\n\r\n")) && len(buf) < 4096 {
		n, e := c.Read(buf[len(buf):cap(buf)]); buf = buf[:len(buf)+n]
		if e != nil { if len(buf) == 0 { return }; break }
		if f := bytes.Fields(buf); len(f) > 1 && bytes.Contains(buf, []byte("\r\n")) && match(string(f[1])) == "" { break }   // مش بتاعنا: يتسلّم فوراً
	}
	c.SetReadDeadline(time.Time{}); f := bytes.Fields(buf); a := ""; if len(f) > 1 { a = match(string(f[1])) }
	if a == "" { pipe(c, buf, fallback); return }
	if bytes.Contains(bytes.ToLower(buf), []byte("\r\nupgrade:")) { pipe(c, buf, a, fallback); return }
	given = true; var once atomic.Bool
	web.ch <- &pre{c, io.MultiReader(bytes.NewReader(buf), c), func() { if !once.Swap(true) { open_.Add(-1) } }}
}
func main() {
	var ls, st string; flag.StringVar(&ls, "listen", ":8079", ""); flag.StringVar(&st, "stats", "", ""); flag.StringVar(&fallback, "fallback", "127.0.0.1:80", "")
	flag.Func("route", "/path=host:port", func(s string) error { p, a, ok := strings.Cut(s, "="); if !ok { return fmt.Errorf("bad route") }; routes = append(routes, route{p, a}); return nil }); flag.Parse()
	l, e := (&net.ListenConfig{}).Listen(context.Background(), "tcp", ls); if e != nil { log.Fatal(e) }
	web := &inbox{make(chan net.Conn, 256), l.Addr()}
	tr := &http.Transport{MaxIdleConnsPerHost: 256, IdleConnTimeout: 60e9, DisableCompression: true, DialContext: (&net.Dialer{Timeout: 5e9}).DialContext}
	rp := &httputil.ReverseProxy{Transport: tr, FlushInterval: -1, Rewrite: func(r *httputil.ProxyRequest) { a := match(r.In.URL.Path); if a == "" { a = fallback }; r.SetURL(&url.URL{Scheme: "http", Host: a}); r.Out.Host = r.In.Host }}
	h := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { http.NewResponseController(w).EnableFullDuplex(); rp.ServeHTTP(w, r) })
	go (&http.Server{Handler: h, IdleTimeout: 120e9, ReadHeaderTimeout: 20e9}).Serve(web)
	if st != "" { go http.ListenAndServe(st, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { fmt.Fprintf(w, "%d open, %d total\n", open_.Load(), total.Load()) })) }
	for { c, e := l.Accept(); if e != nil { log.Print("accept: ", e); time.Sleep(50 * time.Millisecond); continue }   // الزحمة = استنّى، مش تموت
		go handle(c.(*net.TCPConn), web) }
}
