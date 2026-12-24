// edge: «Cloudflare» وهمي. كل عناوين النطاقات محلية هنا، وكل /24 له سرعة. edge <خادم> <مركز> <نسبة الـ /20 الدافية> <ملف>
package main

import ("fmt";"io";"net";"os";"strconv";"sync";"time")

type bucket struct { sync.Mutex; rate, have float64; at time.Time }
func (b *bucket) take(n int) { b.Lock(); now := time.Now(); b.have += now.Sub(b.at).Seconds() * b.rate; b.at = now
	if m := b.rate * .06; b.have > m { b.have = m }; b.have -= float64(n); d := -b.have / b.rate; b.Unlock(); if d > 0 { time.Sleep(time.Duration(d * 1e9)) } }
func mix(x uint64) float64 { x ^= seed * 0x9E3779B97F4A7C15; x = (x ^ x>>30) * 0xBF58476D1CE4E5B9; x = (x ^ x>>27) * 0x94D049BB133111EB; x ^= x >> 31; return float64(x>>11) / (1 << 53) }
var seed uint64; var center uint32; var warm float64
func fast(ip uint32) bool { return ip>>8 == center>>8 || (ip>>12 == center>>12 || mix(uint64(ip>>12)|1<<40) < warm) && mix(uint64(ip>>8)|1<<41) < .5 }
func mbps(ip uint32) float64 { u := mix(uint64(ip) | 1<<42); if fast(ip) { return 14 + 10*u }; return .3 + 1.7*u }
func dead(n uint32) bool { return n != center>>8 && mix(uint64(n)|1<<43) < .3 }
func v4(s string) uint32 { b := net.ParseIP(s).To4(); return uint32(b[0])<<24 | uint32(b[1])<<16 | uint32(b[2])<<8 | uint32(b[3]) }
func main() {
	a := os.Args; center = v4(a[2]); warm, _ = strconv.ParseFloat(a[3], 64); seed, _ = strconv.ParseUint(a[4], 10, 64)
	if a[1] == "routes" { // ip -batch
		for _, c := range a[5:] { _, n, _ := net.ParseCIDR(c); one, _ := n.Mask.Size(); b := v4(n.IP.String()); fmt.Printf("route add local %s dev lo table local\n", c)
			for k := uint32(0); k < 1<<(24-one); k++ { if x := b>>8 + k; dead(x) { fmt.Printf("route add blackhole %d.%d.%d.0/24 table local\n", x>>16, x>>8&255, x&255) } } }
		return
	}
	l, e := net.Listen("tcp4", "0.0.0.0:443"); if e != nil { panic(e) }
	var mu sync.Mutex; bs := map[uint32]*bucket{}; fmt.Println("ready")
	for { c, e := l.Accept(); if e != nil { return }
		go func() { defer c.Close()
			ip := v4(c.LocalAddr().(*net.TCPAddr).IP.String())
			if mix(uint64(ip)|1<<44) > .85 { io.Copy(io.Discard, c); return } // عنوان بيفتح ومابيردّش
			mu.Lock(); b := bs[ip]; if b == nil { b = &bucket{rate: mbps(ip) * 125000, at: time.Now()}; bs[ip] = b }; mu.Unlock()
			u, e := net.Dial("tcp4", a[1]); if e != nil { return }; defer u.Close()
			go func() { io.Copy(u, c); u.(*net.TCPConn).CloseWrite() }()
			c.(*net.TCPConn).SetWriteBuffer(32768); p := make([]byte, 8192)
			for { n, e := u.Read(p); if n > 0 { b.take(n); if _, x := c.Write(p[:n]); x != nil { return } }; if e != nil { return } }
		}() }
}
