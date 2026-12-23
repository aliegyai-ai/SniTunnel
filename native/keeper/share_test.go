package main

// «شارك النفق»: عميل حقيقي ← الوكيل ← SOCKS مزيّف (النفق) ← موقع اختبار

import (
	"bufio"
	"bytes"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// tunnelSocks: النفق. أي هدف بيروح لـ [to]، وبيسجّل اللي اتطلب بالاسم
func tunnelSocks(t *testing.T, to string, asked *sync.Map) string {
	return listen(t, func(c net.Conn) {
		defer c.Close()
		target, br, err := socksAccept(c)
		if err != nil {
			return
		}
		asked.Store(target, true)
		o, err := net.Dial("tcp", to)
		if err != nil {
			return
		}
		defer o.Close()
		go func() { io.Copy(o, br); closeWrite(o) }()
		io.Copy(c, o)
	})
}

func startShare(t *testing.T, socks string) (*share, string) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := l.Addr().(*net.TCPAddr).Port
	l.Close()
	s := newShare(port)
	s.local = true
	r, w := io.Pipe()
	go s.commands(r)
	fmt.Fprintf(w, "socks %s\nlisten 127.0.0.1\n", socks)
	addr := fmt.Sprintf("127.0.0.1:%d", port)
	for i := 0; ; i++ {
		if c, err := net.Dial("tcp", addr); err == nil {
			c.Close()
			break
		} else if i > 100 {
			t.Fatal(err)
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Cleanup(func() { w.Close(); s.listen("") })
	return s, addr
}

func via(addr, scheme string) *http.Client {
	u, _ := url.Parse(scheme + "://" + addr)
	return &http.Client{Timeout: 20 * time.Second, Transport: &http.Transport{Proxy: http.ProxyURL(u), TLSClientConfig: nil, MaxIdleConnsPerHost: 50}}
}

func TestShareHTTPAndSocks(t *testing.T) {
	big := bytes.Repeat([]byte("snitunnel"), 300_000)
	site := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Proxy-Connection") != "" || strings.HasPrefix(r.RequestURI, "http") {
			http.Error(w, "رأس الوكيل وصل للموقع", 500)
			return
		}
		if r.Method == "POST" {
			n, _ := io.Copy(io.Discard, r.Body)
			fmt.Fprint(w, n)
			return
		}
		w.Write(big)
	}))
	defer site.Close()
	var asked sync.Map
	s, addr := startShare(t, tunnelSocks(t, site.Listener.Addr().String(), &asked))
	for _, scheme := range []string{"http", "socks5"} {
		c := via(addr, scheme)
		var wg sync.WaitGroup
		var bad atomic.Int64
		for i := 0; i < 40; i++ {
			wg.Add(1)
			go func(i int) {
				defer wg.Done()
				r, err := c.Get(fmt.Sprintf("http://site%d.example/x?q=1", i%7))
				if err != nil {
					bad.Add(1)
					t.Log(err)
					return
				}
				b, _ := io.ReadAll(r.Body)
				r.Body.Close()
				if r.StatusCode != 200 || !bytes.Equal(b, big) {
					bad.Add(1)
				}
			}(i)
		}
		wg.Wait()
		if bad.Load() > 0 {
			t.Fatalf("%s: %d فشلوا", scheme, bad.Load())
		}
		r, err := c.Post("http://up.example/", "x/y", bytes.NewReader(big))
		if err != nil {
			t.Fatal(err)
		}
		b, _ := io.ReadAll(r.Body)
		if string(b) != fmt.Sprint(len(big)) {
			t.Fatalf("%s: الرفع وصل منه %s", scheme, b)
		}
	}
	// الأسماء بتوصل للنفق أسماء (مفيش DNS على الهاتف)
	if _, ok := asked.Load("site3.example:80"); !ok {
		t.Fatal("الاسم ماوصلش للنفق")
	}
	if f := strings.Fields(s.stat()); f[1] != "1" || f[4] == "0" {
		t.Fatalf("العدّاد غلط: %v", f)
	}
	t.Log("✓ 80 تحميلاً ورفعان عبر HTTP وSOCKS5")
}

// HTTPS (CONNECT): البايتات بتعدّي زي ما هي في الاتجاهين، والقفل من ناحية بيوصل للتانية
func TestShareConnectTunnel(t *testing.T) {
	echo := listen(t, func(c net.Conn) { defer c.Close(); io.Copy(c, c) })
	var asked sync.Map
	_, addr := startShare(t, tunnelSocks(t, echo, &asked))
	c, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(10 * time.Second))
	// أول بايتات TLS ممكن تيجي لازقة في الطلب نفسه
	io.WriteString(c, "CONNECT www.example.com:443 HTTP/1.1\r\nHost: www.example.com:443\r\n\r\nhello")
	br := bufio.NewReader(c)
	l, _ := br.ReadString('\n')
	br.ReadString('\n')
	if !strings.Contains(l, " 200 ") {
		t.Fatal(l)
	}
	io.WriteString(c, " world")
	c.(*net.TCPConn).CloseWrite()
	b, _ := io.ReadAll(br)
	if string(b) != "hello world" {
		t.Fatalf("%q", b)
	}
	if _, ok := asked.Load("www.example.com:443"); !ok {
		t.Fatal("الهدف غلط")
	}
}

// الهاتف نفسه والخادم من جوه ممنوعين، والعناوين العامة عادي
func TestShareBlocksInside(t *testing.T) {
	s := newShare(1)
	for _, h := range []string{"127.0.0.1", "localhost", "router", "a.localhost", "tv.local", "10.0.0.1", "192.168.1.1", "172.16.0.9", "169.254.1.1", "100.64.0.1", "0.0.0.0", "0.1.2.3", "::1", "::ffff:127.0.0.1", "fe80::1", "fd00::1", "224.0.0.1", "LOCALHOST."} {
		if !s.blocked(h) {
			t.Errorf("%s عدّى", h)
		}
	}
	for _, h := range []string{"www.google.com", "8.8.8.8", "2606:4700::1111", "a.b.example."} {
		if s.blocked(h) {
			t.Errorf("%s اتمنع", h)
		}
	}
	_, addr := startShare(t, "127.0.0.1:1")
	for _, x := range []struct{ req, want string }{
		{"CONNECT 192.168.1.1:80 HTTP/1.1\r\n\r\n", "403"}, {"GET http://localhost/ HTTP/1.1\r\n\r\n", "403"}, {"CONNECT a.com:443 HTTP/1.1\r\n\r\n", "502"},
		{"GET /proxy.pac HTTP/1.1\r\n\r\n", "PROXY " + addr}, {"GET / HTTP/1.1\r\n\r\n", "/proxy.pac"}, {"\x05\x01\x00\x05\x01\x00\x01\x0a\x00\x00\x01\x00\x50", "\x05\x00\x05\x02"},
	} {
		c, _ := net.Dial("tcp", addr)
		c.SetDeadline(time.Now().Add(5 * time.Second))
		io.WriteString(c, x.req)
		b, _ := io.ReadAll(c)
		c.Close()
		if !strings.Contains(string(b), x.want) {
			t.Errorf("%q ← %q", x.req, b)
		}
	}
}

// نقطة الاتصال اتقفلت أو عنوانها اتغيّر: القديم بيتقفل، وعنوان مش خاص مايتسمعش عليه أبداً
func TestShareListenSet(t *testing.T) {
	s, addr := startShare(t, "127.0.0.1:1")
	s.listen("")
	if c, err := net.DialTimeout("tcp", addr, time.Second); err == nil {
		c.Close()
		t.Fatal("لسه بيسمع")
	}
	s = newShare(1)
	s.listen("0.0.0.0,8.8.8.8,127.0.0.1,كلام")
	if len(s.lns) != 0 {
		t.Fatalf("سمع على %v", s.lns)
	}
}
