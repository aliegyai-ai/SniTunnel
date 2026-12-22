package main

import (
	"crypto/sha256"
	"encoding/binary"
	"encoding/json"
	"io"
	"math/rand"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"testing"
	"time"
)

func freePort(t *testing.T) int {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	return ln.Addr().(*net.TCPAddr).Port
}

// موقع: بيستنى بايت طلب واحد، ويبعت البيانات، ويقفل
func origin(t *testing.T, data []byte) (host string, port int) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				if _, err := io.ReadFull(c, make([]byte, 1)); err == nil {
					c.Write(data)
				}
			}()
		}
	}()
	return "127.0.0.1", ln.Addr().(*net.TCPAddr).Port
}

func start(t *testing.T, cfg *config, allowPrivate bool) *shaper {
	t.Helper()
	if err := cfg.check(); err != nil {
		t.Fatal(err)
	}
	s, err := newShaper(cfg, allowPrivate)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.close)
	return s
}

func one(t *testing.T, kbps, burst, free int) *config {
	return &config{On: true, Services: []service{{"youtube", freePort(t), kbps, burst, free}}}
}

// dial بـ SOCKS5 (atyp 3 = اسم، 1 = عنوان) ← رد الـ SOCKS
func dial(t *testing.T, socks int, cmd, atyp byte, host string, port int) (net.Conn, byte) {
	t.Helper()
	c, err := net.Dial("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(socks)))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	c.SetDeadline(time.Now().Add(30 * time.Second))
	req := []byte{5, 1, 0, 5, cmd, 0, atyp}
	switch atyp {
	case 3:
		req = append(append(req, byte(len(host))), host...)
	case 1:
		req = append(req, net.ParseIP(host).To4()...)
	case 4:
		req = append(req, net.ParseIP(host).To16()...)
	}
	req = binary.BigEndian.AppendUint16(req, uint16(port))
	if _, err := c.Write(req); err != nil {
		t.Fatal(err)
	}
	r := make([]byte, 12)
	if _, err := io.ReadFull(c, r); err != nil {
		t.Fatal(err)
	}
	return c, r[3]
}

func get(t *testing.T, socks int, host string, port int) (int64, [32]byte, time.Duration) {
	c, code := dial(t, socks, 1, 1, host, port)
	if code != repOK {
		t.Fatalf("SOCKS رد %d", code)
	}
	t0 := time.Now()
	c.Write([]byte("x"))
	h := sha256.New()
	n, err := io.Copy(h, c)
	if err != nil {
		t.Error(err)
	}
	return n, [32]byte(h.Sum(nil)), time.Since(t0)
}

func between(t *testing.T, what string, got, lo, hi time.Duration) {
	t.Helper()
	if got < lo || got > hi {
		t.Errorf("%s: خد %v والمتوقع من %v لـ %v", what, got, lo, hi)
	}
}

func random(n int) []byte {
	b := make([]byte, n)
	rand.New(rand.NewSource(1)).Read(b)
	return b
}

// 8 ميجابت ← 1 ميجابايت في الثانية. 6 اتصالات مع بعض لازم ياخدوا نفس وقت اتصال واحد بنفس المجموع، والملف يوصل سليم.
func TestSpeedIsSharedAndDataIntact(t *testing.T) {
	data := random(500_000)
	h, p := origin(t, data)
	cfg := one(t, 8000, 0, 0)
	s := start(t, cfg, true)
	time.Sleep(20 * time.Millisecond)
	t0 := time.Now()
	var wg sync.WaitGroup
	for range 6 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if n, sum, _ := get(t, cfg.Services[0].Port, h, p); n != 500_000 || sum != sha256.Sum256(data) {
				t.Errorf("الملف وصل غلط: %d", n)
			}
		}()
	}
	wg.Wait()
	between(t, "6 اتصالات × 500 كيلو", time.Since(t0), 2500*time.Millisecond, 3500*time.Millisecond) // 3 ث − ربع ثانية رصيد
	if b := s.stats().Services["youtube"].Bytes; b != 3_000_000 {
		t.Errorf("العدّاد: %d", b)
	}
}

func TestBurstStartsFast(t *testing.T) {
	h, p := origin(t, random(1<<20))
	cfg := one(t, 1000, 1024, 0)
	start(t, cfg, true)
	_, _, d := get(t, cfg.Services[0].Port, h, p)
	between(t, "أول 1 ميجا من الرصيد", d, 0, 400*time.Millisecond)
	h, p = origin(t, random(100_000)) // الرصيد خلص: 100 كيلو على 1 ميجابت = 0.8 ث
	_, _, d = get(t, cfg.Services[0].Port, h, p)
	between(t, "بعد ما الرصيد خلص", d, 500*time.Millisecond, 1300*time.Millisecond)
}

func TestFreePerConnection(t *testing.T) {
	h, p := origin(t, random(300_000))
	cfg := one(t, 200, 0, 512)
	start(t, cfg, true)
	for range 4 { // صور صغيرة: كل واحدة في اتصال، ولا واحدة تتهدّى
		_, _, d := get(t, cfg.Services[0].Port, h, p)
		between(t, "صورة أصغر من free_kb", d, 0, 300*time.Millisecond)
	}
}

// الإيقاف والتشغيل على اتصال مفتوح من غير ما يتقطع
func TestReloadAppliesToOpenConnection(t *testing.T) {
	data := random(3_000_000)
	h, p := origin(t, data)
	cfg := one(t, 800, 0, 0) // 100 كيلوبايت/ث ← 30 ثانية لو فضل كده
	s := start(t, cfg, true)
	done := make(chan time.Duration)
	go func() {
		n, sum, d := get(t, cfg.Services[0].Port, h, p)
		if n != 3_000_000 || sum != sha256.Sum256(data) {
			t.Errorf("الملف وصل غلط: %d", n)
		}
		done <- d
	}()
	time.Sleep(time.Second)
	if b := s.stats().Services["youtube"].Bytes; b < 50_000 || b > 200_000 {
		t.Errorf("بعد ثانية على 800 كيلوبت: %d بايت", b)
	}
	off := *cfg
	off.On = false
	if err := s.reload(&off); err != nil {
		t.Fatal(err)
	}
	between(t, "بعد الإيقاف", <-done, time.Second, 2*time.Second)
	if s.stats().On {
		t.Error("الحالة لسه شغّالة")
	}
	moved := *cfg
	moved.Services = []service{{"youtube", cfg.Services[0].Port + 1, 800, 0, 0}}
	if s.reload(&moved) == nil {
		t.Error("تغيير المنفذ لازم يتطلب إعادة تشغيل")
	}
}

func TestPrivateTargetsRefused(t *testing.T) {
	_, p := origin(t, []byte("سر"))
	cfg := one(t, 1000, 0, 0)
	start(t, cfg, false)
	for _, x := range []struct {
		atyp byte
		host string
	}{{1, "127.0.0.1"}, {3, "localhost"}, {3, "127.0.0.1"}, {4, "::1"}, {4, "::ffff:127.0.0.1"}, {1, "0.0.0.0"},
		{1, "10.0.0.1"}, {1, "192.168.1.1"}, {1, "172.16.0.1"}, {1, "169.254.169.254"}, {1, "100.64.0.1"}, {4, "fe80::1"}, {4, "fd00::1"}} {
		if _, code := dial(t, cfg.Services[0].Port, 1, x.atyp, x.host, p); code == repOK {
			t.Errorf("%s اتسمح بيه", x.host)
		}
	}
}

func TestBadRequests(t *testing.T) {
	h, p := origin(t, nil)
	cfg := one(t, 1000, 0, 0)
	start(t, cfg, true)
	if _, code := dial(t, cfg.Services[0].Port, 3, 1, h, p); code != repBadCmd { // UDP ASSOCIATE
		t.Errorf("UDP: رد %d", code)
	}
	if _, code := dial(t, cfg.Services[0].Port, 1, 1, h, freePort(t)); code != repFail {
		t.Errorf("منفذ مقفول: رد %d", code)
	}
}

// الموبايل قفل الفيديو: الاتصال بالموقع لازم يتقفل، والباقي مايتبعتش
func TestClientGoneStopsDownload(t *testing.T) {
	h, p := origin(t, random(5_000_000))
	cfg := one(t, 2000, 0, 0)
	s := start(t, cfg, true)
	c, _ := dial(t, cfg.Services[0].Port, 1, 1, h, p)
	c.Write([]byte("x"))
	io.ReadFull(c, make([]byte, 100_000))
	c.Close()
	end := time.Now().Add(3 * time.Second)
	for s.stats().Services["youtube"].Conns != 0 {
		if time.Now().After(end) {
			t.Fatal("الاتصال فضل مفتوح بعد ما الموبايل قفل")
		}
		time.Sleep(20 * time.Millisecond)
	}
	if b := s.stats().Services["youtube"].Bytes; b > 400_000 {
		t.Errorf("كمّل يبعت بعد القفل: %d", b)
	}
}

// رفع كامل بعد ما الموقع قفل ناحيته (half-close)
func TestUploadFinishesAfterRemoteEOF(t *testing.T) {
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	defer ln.Close()
	got := make(chan int64, 1)
	go func() {
		c, _ := ln.Accept()
		c.(*net.TCPConn).CloseWrite()
		n, _ := io.Copy(io.Discard, c)
		got <- n
	}()
	cfg := one(t, 1000, 0, 0)
	start(t, cfg, true)
	c, _ := dial(t, cfg.Services[0].Port, 1, 1, "127.0.0.1", ln.Addr().(*net.TCPAddr).Port)
	time.Sleep(100 * time.Millisecond)
	c.Write(random(2_000_000))
	c.(*net.TCPConn).CloseWrite()
	if n := <-got; n != 2_000_000 {
		t.Errorf("وصل %d", n)
	}
}

func TestStatsFileAndZero(t *testing.T) {
	h, p := origin(t, random(10_000))
	cfg := one(t, 1000, 64, 0)
	s := start(t, cfg, true)
	get(t, cfg.Services[0].Port, h, p)
	f := filepath.Join(t.TempDir(), "stats.json")
	read := func() (st stats) {
		if err := s.writeStats(f); err != nil {
			t.Fatal(err)
		}
		b, _ := os.ReadFile(f)
		if err := json.Unmarshal(b, &st); err != nil {
			t.Fatal(err)
		}
		return
	}
	if st := read(); st.Services["youtube"].Bytes != 10_000 || !st.On {
		t.Errorf("%+v", st)
	}
	s.zero()
	if st := read(); st.Services["youtube"].Bytes != 0 {
		t.Errorf("بعد التصفير: %+v", st)
	}
}

func TestConfigErrors(t *testing.T) {
	f := filepath.Join(t.TempDir(), "c.json")
	for name, x := range map[string]string{
		"فاضي":       `{"on":true,"services":[]}`,
		"سرعة صفر":   `{"on":true,"services":[{"name":"a","port":1,"kbps":0}]}`,
		"منفذ متكرر": `{"on":true,"services":[{"name":"a","port":1,"kbps":500},{"name":"b","port":1,"kbps":500}]}`,
		"اسم متكرر":  `{"on":true,"services":[{"name":"a","port":1,"kbps":500},{"name":"a","port":2,"kbps":500}]}`,
		"حقل غلط":    `{"on":true,"services":[{"name":"a","port":1,"kbit":500}]}`,
		"مش JSON":    `on`,
	} {
		os.WriteFile(f, []byte(x), 0o600)
		if _, err := loadConfig(f); err == nil {
			t.Errorf("%s: اتقبل", name)
		}
	}
	os.WriteFile(f, []byte(`{"on":true,"services":[{"name":"youtube","port":7450,"kbps":1500,"burst_kb":1024}]}`), 0o600)
	if _, err := loadConfig(f); err != nil {
		t.Error(err)
	}
}
