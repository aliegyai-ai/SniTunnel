package main

import (
	"bufio"
	"bytes"
	"crypto/sha256"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"sync"
	"testing"
	"time"
)

func site(t *testing.T, h func(net.Conn)) string {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go h(c)
		}
	}()
	return l.Addr().String()
}

// echo101: بيرجّع اسمه وكل اللي وصله زي ما هو
func raw(name string) func(net.Conn) {
	return func(c net.Conn) {
		defer c.Close()
		fmt.Fprintf(c, "%s|", name)
		io.Copy(c, c)
	}
}

func start(t *testing.T, fallback string, routes ...route) (*door, string) {
	d := newDoor(fallback, routes)
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	go d.serve(l)
	return d, l.Addr().String()
}

func talk(t *testing.T, addr, send string, want string) {
	t.Helper()
	c, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(5 * time.Second))
	io.WriteString(c, send)
	b := make([]byte, len(want))
	if _, err := io.ReadFull(c, b); err != nil || string(b) != want {
		t.Errorf("%q ← %q (%v)، المفروض %q", send, b, err, want)
	}
}

func TestRouting(t *testing.T) {
	ws, ws2, old := site(t, raw("vless")), site(t, raw("vless2")), site(t, raw("ws80"))
	d, a := start(t, old, route{"/vless", ws}, route{"/vless2", ws2}, route{"/dead", "127.0.0.1:1"})
	up := func(p string) string {
		return "GET " + p + " HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n"
	}
	talk(t, a, up("/vless"), "vless|"+up("/vless"))
	talk(t, a, up("/vless2?ed=2048"), "vless2|"+up("/vless2?ed=2048"))
	talk(t, a, up("/"), "ws80|"+up("/"))
	talk(t, a, up("/dead"), "ws80|"+up("/dead")) // Xray واقع ← ws80
	for _, s := range []string{"PATCH a@b/x [split]CONNECT\r\n\r\n", "GET / HTTP/1.1\r\n", "GET-RAY / HTTP/1.1\r\nHost: x\r\n\r\n"} {
		talk(t, a, s, "ws80|"+s) // بايت بايت زي ما هو
	}
	if d.failed.Load() != 1 || d.known.Load() != 3 {
		t.Errorf("العدّادات: %s", d.stats())
	}
	if err := d.alive(a); err != nil {
		t.Error(err)
	}
}

// بعد الترقية: الاتجاهين، 20 ميجا، ونص قفل
func TestPipeBothWays(t *testing.T) {
	data := bytes.Repeat([]byte("0123456789abcdef"), 20<<16)
	x := site(t, func(c net.Conn) {
		defer c.Close()
		br := bufio.NewReader(c)
		http.ReadRequest(br)
		h := sha256.New()
		io.Copy(h, br)
		fmt.Fprintf(c, "%x", h.Sum(nil))
	})
	d, a := start(t, "127.0.0.1:1", route{"/vless", x})
	c, _ := net.Dial("tcp", a)
	io.WriteString(c, "GET /vless HTTP/1.1\r\nUpgrade: websocket\r\n\r\n")
	c.Write(data)
	c.(*net.TCPConn).CloseWrite()
	got, _ := io.ReadAll(c)
	if want := fmt.Sprintf("%x", sha256.Sum256(data)); string(got) != want {
		t.Fatalf("%s ≠ %s", got, want)
	}
	c.Close()
	for i := 0; d.open.Load() != 0 && i < 100; i++ {
		time.Sleep(20 * time.Millisecond)
	}
	if d.open.Load() != 0 {
		t.Error("اتصالات لسه مفتوحة: ", d.stats())
	}
}

// XHTTP: طلبات كتير على نفس الاتصال، لمسارات مختلفة، ورد ماشي مع الرفع
func TestHTTPKeepAliveMixed(t *testing.T) {
	serve := func(name string) string {
		l, _ := net.Listen("tcp", "127.0.0.1:0")
		t.Cleanup(func() { l.Close() })
		go http.Serve(l, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			b, _ := io.ReadAll(r.Body)
			fmt.Fprintf(w, "%s %s %s %d", name, r.Host, r.URL, len(b))
		}))
		return l.Addr().String()
	}
	_, a := start(t, serve("ws80"), route{"/xh", serve("xh")})
	cl := &http.Client{Transport: &http.Transport{MaxConnsPerHost: 1}}
	for i := 0; i < 20; i++ {
		p, want := "/xh/a?x_padding=XX", "xh h.example /xh/a?x_padding=XX 1000"
		if i > 0 && i%3 == 0 {
			p, want = "/other", "ws80 h.example /other 1000"
		}
		r, _ := http.NewRequest("POST", "http://"+a+p, strings.NewReader(strings.Repeat("x", 1000)))
		r.Host = "h.example"
		res, err := cl.Do(r)
		if err != nil {
			t.Fatal(err)
		}
		b, _ := io.ReadAll(res.Body)
		res.Body.Close()
		if string(b) != want {
			t.Fatalf("%q ≠ %q", b, want)
		}
	}
}

func TestManyIdle(t *testing.T) {
	x := site(t, raw("vless"))
	d, a := start(t, "127.0.0.1:1", route{"/vless", x})
	var wg sync.WaitGroup
	var mu sync.Mutex
	var cs []net.Conn
	for i := 0; i < 500; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			c, err := net.Dial("tcp", a)
			if err != nil {
				t.Error(err)
				return
			}
			io.WriteString(c, "GET /vless HTTP/1.1\r\nUpgrade: websocket\r\n\r\n")
			io.ReadFull(c, make([]byte, 6))
			mu.Lock()
			cs = append(cs, c)
			mu.Unlock()
		}()
	}
	wg.Wait()
	if n := d.open.Load(); n != 500 {
		t.Errorf("%d", n)
	}
	for _, c := range cs {
		c.Close()
	}
}
