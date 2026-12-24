package main

// موقع اختبار: GET / = تنزيل من غير آخر، PUT = بلع. وعميل بيقيس عبر SOCKS: tool dl|ul|page socks target seconds
import ("context";"fmt";"io";"net";"net/http";"net/url";"os";"strconv";"sync";"sync/atomic";"time")
func main() {
	if os.Args[1] == "site" {
		buf := make([]byte, 64<<10)
		panic(http.ListenAndServe(os.Args[2], http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Method != "GET" { b := make([]byte, 64<<10); for { n, e := r.Body.Read(b); got.Add(int64(n)); if e != nil { return } } }
			if r.URL.Path == "/got" { fmt.Fprint(w, got.Load()); return }
			if n, _ := strconv.Atoi(r.URL.Query().Get("n")); n > 0 { w.Write(make([]byte, n)); return }
			for { if _, e := w.Write(buf); e != nil { return } }
		})))
	}
	u, _ := url.Parse("socks5://" + os.Args[2]); sec, _ := strconv.ParseFloat(os.Args[4], 64); d := time.Duration(sec * 1e9)
	tr := &http.Transport{Proxy: http.ProxyURL(u), DisableKeepAlives: os.Args[1] == "page"}; if os.Args[2] == "-" { tr.Proxy = nil }; c := &http.Client{Transport: tr}
	switch os.Args[1] {
	case "dl":
		t0 := time.Now(); r, e := c.Get("http://" + os.Args[3] + "/"); if e != nil { fmt.Println("dl فشل", e); return }
		var n, last atomic.Int64; go func() { b := make([]byte, 64<<10); for { k, e := r.Body.Read(b); n.Add(int64(k)); if e != nil { return } } }()
		s := ""; for time.Since(t0) < d { time.Sleep(time.Second); x := n.Load(); s += fmt.Sprintf(" %.1f", float64(x-last.Load())*8/1e6); last.Store(x) }
		fmt.Printf("dl %.1f Mbps |%s\n", float64(n.Load())*8/1e6/time.Since(t0).Seconds(), s)
	case "ul":
		n := &cnt{end: time.Now().Add(d)}; t0 := time.Now(); q, _ := http.NewRequest("PUT", "http://"+os.Args[3]+"/", n); cx, cc := context.WithTimeout(context.Background(), d); defer cc(); r, _ := c.Do(q.WithContext(cx)); e := ""
		fmt.Printf("ul %.1f Mbps (%v)\n", float64(n.n)*8/1e6/time.Since(t0).Seconds(), e); if r != nil { r.Body.Close() }
	case "page": // صفحة: 12 ملف 30 كيلو، كل ثانيتين
		var l []int64; t0 := time.Now(); bad := 0
		for time.Since(t0) < d { t := time.Now(); var wg sync.WaitGroup; var f atomic.Int32
			for i := 0; i < 12; i++ { wg.Add(1); go func() { defer wg.Done(); cc := &http.Client{Transport: tr, Timeout: 15 * time.Second}; r, e := cc.Get("http://" + os.Args[3] + "/?n=30000"); if e != nil { f.Add(1); return }; if _, e := io.Copy(io.Discard, r.Body); e != nil { f.Add(1) }; r.Body.Close() }() }
			wg.Wait(); if f.Load() > 0 { bad++ }; l = append(l, time.Since(t).Milliseconds()); time.Sleep(max(0, 2*time.Second-time.Since(t))) }
		fmt.Printf("page ms %v فشل %d\n", l, bad)
	}
	_ = net.Dial
}
var got atomic.Int64

type cnt struct{ n int64; end time.Time }
func (c *cnt) Read(b []byte) (int, error) { if time.Now().After(c.end) { return 0, io.EOF }; c.n += int64(len(b)); return len(b), nil }
