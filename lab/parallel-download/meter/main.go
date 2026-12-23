// origin <addr> | get <socks> <url> <n> <sec> | page <socks> <addr> <count> | hash <socks> <url> | put <socks> <addr> <MB>
package main
import ("context";"crypto/sha256";"fmt";"io";"net";"net/http";"net/url";"os";"sort";"strconv";"sync";"sync/atomic";"time")
type gen struct{ off, n int64 }
func (g *gen) Read(p []byte) (int, error) { if g.off >= g.n { return 0, io.EOF }; if int64(len(p)) > g.n-g.off { p = p[:g.n-g.off] }; for i := range p { x := uint64(g.off+int64(i)); p[i] = byte((x*2654435761)>>13) ^ byte(x>>7) }; g.off += int64(len(p)); return len(p), nil }
func cl(p string) *http.Client { u, _ := url.Parse("socks5h://" + p); u.Scheme = "socks5"; return &http.Client{Transport: &http.Transport{Proxy: http.ProxyURL(u), DisableKeepAlives: true, DisableCompression: true, ReadBufferSize: 64 << 10}} }
func at(i int) string { return os.Args[i] }
func num(i int) int { n, _ := strconv.Atoi(at(i)); return n }
func main() { switch at(1) {
case "origin":
	http.HandleFunc("/d/", func(w http.ResponseWriter, r *http.Request) { n, _ := strconv.ParseInt(r.URL.Path[3:], 10, 64); w.Header().Set("Content-Length", strconv.FormatInt(n, 10)); io.CopyBuffer(struct{ io.Writer }{w}, &gen{0, n}, make([]byte, 64<<10)) })
	http.HandleFunc("/up", func(w http.ResponseWriter, r *http.Request) { h := sha256.New(); n, _ := io.Copy(h, r.Body); fmt.Fprintf(w, "%d %x", n, h.Sum(nil)[:6]) })
	http.ListenAndServe(at(2), nil)
case "fwd":
	l, _ := net.Listen("tcp", at(2)); for { a, _ := l.Accept(); go func() { b, e := net.Dial("tcp", at(3)); if e != nil { a.Close(); return }; go func() { io.Copy(b, a); b.Close() }(); io.Copy(a, b); a.Close() }() }
case "get": // سرعة: n تنزيلات sec ثانية، وأطول وقفة، وكام واحد وقع
	c := cl(at(2)); n, sec := num(4), num(5); var tot atomic.Int64; var fail atomic.Int32; ctx, stop := context.WithTimeout(context.Background(), time.Duration(sec)*time.Second); defer stop(); var wg sync.WaitGroup; per := make([]int64, n)
	for i := 0; i < n; i++ { wg.Add(1); go func() { defer wg.Done(); r, _ := http.NewRequestWithContext(ctx, "GET", at(3), nil); x, e := c.Do(r); if e != nil { fail.Add(1); return }; b := make([]byte, 64<<10); for { k, e := x.Body.Read(b); tot.Add(int64(k)); per[i] += int64(k); if e != nil { if ctx.Err() == nil && e != io.EOF { fail.Add(1) }; return } } }() }
	var stall, cur time.Duration; var last int64; sl := []float64{}; t := time.NewTicker(100 * time.Millisecond); var sb int64; k := 0
	for ctx.Err() == nil { <-t.C; v := tot.Load(); if v == last { cur += 100 * time.Millisecond; if cur > stall && v > 0 { stall = cur } } else { cur = 0 }; last = v; if k++; k%10 == 0 { sl = append(sl, float64(v-sb)*8/1e6); sb = v } }
	wg.Wait(); fmt.Printf("%.1f Mbps  stall=%.1fs fail=%d  per-sec:", float64(tot.Load())*8/1e6/float64(sec), stall.Seconds(), fail.Load()); for _, x := range sl { fmt.Printf(" %.0f", x) }; fmt.Println()
case "page": // صفحة: 24 ملف (4–60 كيلو) كل واحد باتصال، 5 مرات
	c := cl(at(2)); var first, all []float64
	for k := 0; k < 5; k++ { t0 := time.Now(); var mu sync.Mutex; var wg sync.WaitGroup; f := 0.0; for i := 0; i < num(4); i++ { wg.Add(1); go func() { defer wg.Done(); r, e := c.Get(fmt.Sprintf("http://%s/d/%d", at(3), 4000+(i*7919)%56000)); if e != nil { fmt.Print("FAIL "); return }; io.Copy(io.Discard, r.Body); r.Body.Close(); mu.Lock(); if f == 0 { f = float64(time.Since(t0).Milliseconds()) }; mu.Unlock() }() }; wg.Wait(); first = append(first, f); all = append(all, float64(time.Since(t0).Milliseconds())); time.Sleep(300 * time.Millisecond) }
	sort.Float64s(first); sort.Float64s(all); fmt.Printf("first %.0f ms, all %.0f ms (worst %.0f)\n", first[2], all[2], all[4])
case "hash":
	t0 := time.Now(); r, e := cl(at(2)).Get(at(3)); if e != nil { fmt.Println("FAIL", e); return }; h := sha256.New(); n, e := io.Copy(h, r.Body); w := sha256.New(); io.Copy(w, &gen{0, r.ContentLength}); fmt.Printf("%d bytes, same=%v err=%v %.1fs\n", n, fmt.Sprintf("%x", h.Sum(nil)) == fmt.Sprintf("%x", w.Sum(nil)), e, time.Since(t0).Seconds())
case "put":
	n := int64(num(4)) << 20; w := sha256.New(); io.Copy(w, &gen{0, n}); t0 := time.Now(); r, e := cl(at(2)).Post("http://"+at(3)+"/up", "x/y", io.LimitReader(&gen{0, n}, n)); if e != nil { fmt.Println("FAIL", e); return }; b, _ := io.ReadAll(r.Body); s := time.Since(t0).Seconds(); fmt.Printf("%.1f Mbps same=%v\n", float64(n)*8/1e6/s, string(b) == fmt.Sprintf("%d %x", n, w.Sum(nil)[:6]))
} }
var _ = net.IPv4
