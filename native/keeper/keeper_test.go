package main

// اختبار حقيقي (اتصالات TCP حقيقية على الجهاز): keeper موبايل ⇄ «محرّك مزيّف» بنقدر نقطعه ⇄ keeper خادم ⇄ مواقع اختبار.
//
//	go test -race ./...                       — سريع (انقطاعات ثواني)
//	KEEPER_REAL=1 go test -v -timeout 15m     — CI: نفس أرقام التطبيق، انقطاع 90 ثانية و5 دقايق
//
// «المحرّك المزيّف» بيعمل اللي بيحصل على فودافون:
//   cut  = الاتصال يتقفل (reset) والجديد يترفض
//   hole = الاتصال يفضل مفتوح بس مفيش أي حاجة بتعدّي (نوم الهاتف / فودافون بيبلع الحزم)

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"math/rand"
	"net"
	"os"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

var real = os.Getenv("KEEPER_REAL") == "1"

func dur(short, long time.Duration) time.Duration {
	if real {
		return long
	}
	return short
}

// ── المحرّك المزيّف (SOCKS5 بنقدر نقطعه) ──

type fakeEngine struct {
	ln    net.Listener
	mode  atomic.Int32 // 0 up, 1 cut, 2 hole
	mu    sync.Mutex
	conns []net.Conn
	n     atomic.Int32 // كام حامل عدّى
	epoch atomic.Int32 // رقم كل اتصال بيدخل المحرّك
	rate  atomic.Int64 // بايت/ث لكل اتصال واتجاه (0 = من غير حد)
	stall atomic.Bool  // الاتجاهين واقفين من غير ما حاجة تضيع، وبيكمّلوا بعدها (لحظة شبكة وحشة)
	upLim *lineLimit   // خط بيت: الرفع كله من نفس الماسورة
	stale atomic.Int32 // الاتصالات اللي رقمها ≤ ده «ماتت» من غير ما تتقفل (زي حامل نام عليه فودافون)
}

func newFakeEngine(t *testing.T) *fakeEngine {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	e := &fakeEngine{ln: ln}
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go e.serve(c)
		}
	}()
	t.Cleanup(func() { ln.Close(); e.closeAll() })
	return e
}

func (e *fakeEngine) addr() string { return e.ln.Addr().String() }

func (e *fakeEngine) track(c net.Conn) {
	e.mu.Lock()
	e.conns = append(e.conns, c)
	e.mu.Unlock()
}

func (e *fakeEngine) closeAll() {
	e.mu.Lock()
	for _, c := range e.conns {
		c.Close()
	}
	e.conns = nil
	e.mu.Unlock()
}

func (e *fakeEngine) serve(c net.Conn) {
	e.track(c)
	ep := e.epoch.Add(1)
	if e.mode.Load() == 1 {
		c.Close()
		return
	}
	target, br, cmd, err := socksAcceptCmd(c, true)
	if err != nil {
		c.Close()
		return
	}
	if cmd == cmdUDPAssociate {
		e.udp(c, br)
		return
	}
	if e.mode.Load() == 2 { // بلّاعة: بياخد ومابيوصّلش
		io.Copy(io.Discard, br)
		return
	}
	up, err := net.Dial("tcp", target)
	if err != nil {
		c.Close()
		return
	}
	e.track(up)
	e.n.Add(1)
	pipe := func(dst net.Conn, src io.Reader, lim *lineLimit) {
		buf := make([]byte, 32<<10)
		for {
			n, err := src.Read(buf)
			if r := e.rate.Load(); r > 0 && n > 0 {
				time.Sleep(time.Duration(n) * time.Second / time.Duration(r))
			}
			for e.stall.Load() {
				time.Sleep(5 * time.Millisecond)
			}
			if lim != nil {
				lim.wait(n)
			}
			if n > 0 && e.mode.Load() == 0 && ep > e.stale.Load() {
				if _, werr := dst.Write(buf[:n]); werr != nil {
					break
				}
			}
			if err != nil {
				break
			}
		}
		dst.Close()
	}
	go pipe(up, br, e.upLim)
	go pipe(c, up, nil)
}

// lineLimit: ماسورة واحدة بسرعة محدودة لكل اللي بيعدّي منها
type lineLimit struct {
	mu   sync.Mutex
	rate float64
	free time.Time
}

func (l *lineLimit) wait(n int) {
	l.mu.Lock()
	now := time.Now()
	if l.free.Before(now) {
		l.free = now
	}
	l.free = l.free.Add(time.Duration(float64(n) / l.rate * 1e9))
	d := l.free.Sub(now)
	l.mu.Unlock()
	time.Sleep(d)
}

// udp: UDP ASSOCIATE بأبسط شكل (زي المحرّكات): حزمة من العميل ← للعنوان، والرد ← للعميل بنفس الهيدر
func (e *fakeEngine) udp(c net.Conn, br io.Reader) {
	pc, _ := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	defer pc.Close()
	e.track(c)
	p := pc.LocalAddr().(*net.UDPAddr).Port
	c.Write([]byte{5, 0, 0, 1, 127, 0, 0, 1, byte(p >> 8), byte(p)})
	go func() { io.Copy(io.Discard, br); pc.Close() }()
	var cl *net.UDPAddr
	hdrs := map[string][]byte{}
	buf := make([]byte, 65535)
	for {
		n, from, err := pc.ReadFromUDP(buf)
		if err != nil {
			return
		}
		if e.mode.Load() != 0 {
			continue
		}
		if h, ok := hdrs[from.String()]; ok && (cl == nil || from.String() != cl.String()) {
			pc.WriteToUDP(append(append([]byte(nil), h...), buf[:n]...), cl)
			continue
		}
		cl = from
		host, port, hl, err := parseUDPHeader(buf[:n])
		if err != nil {
			continue
		}
		dst := &net.UDPAddr{IP: net.ParseIP(host), Port: port}
		hdrs[dst.String()] = append([]byte(nil), buf[:hl]...)
		pc.WriteToUDP(buf[hl:n], dst)
	}
}

// staleOld: الحوامل الحالية تبقى بلّاعة، والجديدة تشتغل عادي (اللي بيحصل بعد نوم الهاتف على فودافون)
func (e *fakeEngine) staleOld() { e.stale.Store(e.epoch.Load()) }

func (e *fakeEngine) cut()  { e.mode.Store(1); e.closeAll() }
func (e *fakeEngine) hole() { e.mode.Store(2) }

// restore: بعد البلّاعة، الحوامل القديمة اعتبرها ماتت (زي ما الخادم بيقفلها بعد النوم)
func (e *fakeEngine) restore() { e.closeAll(); e.mode.Store(0) }

// ── مواقع الاختبار ──

func listen(t *testing.T, h func(net.Conn)) string {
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
			go h(c)
		}
	}()
	return ln.Addr().String()
}

func payload(n int, seed int64) []byte {
	b := make([]byte, n)
	rand.New(rand.NewSource(seed)).Read(b)
	return b
}

// تحميل: أول سطر من العميل = الحجم، والموقع يبعت البيانات ويقفل
func fileServer(t *testing.T) string {
	return listen(t, func(c net.Conn) {
		defer c.Close()
		var line []byte
		one := make([]byte, 1)
		for {
			if _, err := c.Read(one); err != nil {
				return
			}
			if one[0] == '\n' {
				break
			}
			line = append(line, one[0])
		}
		n, _ := strconv.Atoi(string(line))
		c.Write(payload(n, int64(n)))
	})
}

func echoServer(t *testing.T) string {
	return listen(t, func(c net.Conn) { defer c.Close(); io.Copy(c, c) })
}

// رفع: الموقع يقرا لحد EOF ويرجّع sha256
func sinkServer(t *testing.T) string {
	return listen(t, func(c net.Conn) {
		defer c.Close()
		h := sha256.New()
		io.Copy(h, c)
		c.Write([]byte(hex.EncodeToString(h.Sum(nil))))
	})
}

// ── التركيبة ──

type rig struct {
	eng *fakeEngine
	sv  *server
	cl  *client
}

func newRig(t *testing.T, ttl time.Duration, opts ...func(*clientConfig)) *rig {
	logf := func(f string, a ...any) { t.Logf(f, a...) }
	scfg := defaultServerConfig()
	scfg.listen = "127.0.0.1:0"
	scfg.allowPrivate = true
	scfg.ttl = ttl
	if !real {
		scfg.idle = 3 * time.Second
	}
	scfg.logf = logf
	sv := newServer(scfg)
	if err := sv.start(); err != nil {
		t.Fatal(err)
	}
	eng := newFakeEngine(t)
	ccfg := defaultClientConfig()
	ccfg.listen = "127.0.0.1:0"
	ccfg.server = sv.ln.Addr().String()
	ccfg.vias = []string{eng.addr()}
	if !real {
		ccfg.pingEach = 500 * time.Millisecond
		ccfg.deadIn = 2 * time.Second
	}
	ccfg.logf = logf
	for _, o := range opts {
		o(&ccfg)
	}
	cl := newClient(ccfg)
	if err := cl.start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { cl.close(); sv.close() })
	return &rig{eng: eng, sv: sv, cl: cl}
}

func (r *rig) dial(t *testing.T, target string) net.Conn {
	c, err := socksDial(r.cl.ln.Addr().String(), target, 10*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

func (r *rig) resumes() int {
	r.cl.statMu.Lock()
	defer r.cl.statMu.Unlock()
	return r.cl.resumes
}

func (r *rig) rejects() int {
	r.cl.statMu.Lock()
	defer r.cl.statMu.Unlock()
	return r.cl.rejects
}

// ── الاختبارات ──

// تحميل 20 ميجا، والحامل «بيبلع» في النص (نوم/فودافون) لمدة 90 ثانية في CI. لازم الملف يكمل صح ومن غير reset.
func TestDownloadSurvivesOutage(t *testing.T) {
	t.Parallel()
	r := newRig(t, 15*time.Minute)
	files := fileServer(t)
	const size = 20 << 20
	c := r.dial(t, files)
	defer c.Close()
	fmt.Fprintf(c, "%d\n", size)
	h := sha256.New()
	if _, err := io.CopyN(h, c, 5<<20); err != nil {
		t.Fatalf("أول 5 ميجا: %v", err)
	}
	out := dur(3*time.Second, 90*time.Second)
	t.Logf("بلّاعة %s في نص التحميل", out)
	r.eng.hole()
	time.Sleep(out)
	r.eng.restore()
	c.SetReadDeadline(time.Now().Add(60 * time.Second))
	n, err := io.Copy(h, c)
	if err != nil {
		t.Fatalf("الاتصال اتقطع بعد الانقطاع: %v (وصل %d)", err, 5<<20+n)
	}
	if 5<<20+n != size {
		t.Fatalf("وصل %d بدل %d", 5<<20+n, size)
	}
	want := sha256.Sum256(payload(size, size))
	if !bytes.Equal(h.Sum(nil), want[:]) {
		t.Fatal("الملف وصل غلط (sha256)")
	}
	if r.resumes() < 1 {
		t.Fatal("الجلسة ماكمّلتش على حامل جديد")
	}
	t.Logf("✓ 20 ميجا وصلوا صح بعد انقطاع %s (الجلسة كمّلت %d مرة)", out, r.resumes())
}

// رفع 10 ميجا، والحامل يتقفل (reset) مرتين في النص.
func TestUploadSurvivesCuts(t *testing.T) {
	t.Parallel()
	r := newRig(t, 15*time.Minute)
	sink := sinkServer(t)
	data := payload(10<<20, 7)
	c := r.dial(t, sink)
	defer c.Close()
	go func() {
		for i := 0; i < len(data); i += 1 << 20 {
			c.Write(data[i : i+1<<20])
			if i == 3<<20 || i == 7<<20 {
				r.eng.cut()
				time.Sleep(dur(1*time.Second, 10*time.Second))
				r.eng.restore()
			}
		}
		closeWrite(c)
	}()
	c.SetReadDeadline(time.Now().Add(120 * time.Second))
	got, err := io.ReadAll(c)
	if err != nil {
		t.Fatal(err)
	}
	want := sha256.Sum256(data)
	if string(got) != hex.EncodeToString(want[:]) {
		t.Fatalf("الرفع وصل غلط: %q", got)
	}
	t.Logf("✓ 10 ميجا رفع وصلوا صح بعد قطعين (الجلسة كمّلت %d مرة)", r.resumes())
}

// اتصال ساكت (زي واتساب) والحامل ميت 5 دقايق في CI — لازم يفضل مفتوح ويشتغل بعدها.
func TestQuietConnSurvivesLongOutage(t *testing.T) {
	t.Parallel()
	r := newRig(t, 15*time.Minute)
	echo := echoServer(t)
	c := r.dial(t, echo)
	defer c.Close()
	check := func(msg string) {
		c.SetDeadline(time.Now().Add(30 * time.Second))
		if _, err := c.Write([]byte(msg)); err != nil {
			t.Fatalf("كتابة %q: %v", msg, err)
		}
		b := make([]byte, len(msg))
		if _, err := io.ReadFull(c, b); err != nil || string(b) != msg {
			t.Fatalf("الصدى %q: %v (%q)", msg, err, b)
		}
	}
	check("أهلاً قبل")
	out := dur(4*time.Second, 5*time.Minute)
	t.Logf("الحامل ميت %s والاتصال ساكت", out)
	r.eng.hole()
	time.Sleep(out)
	r.eng.restore()
	check("أهلاً بعد")
	t.Logf("✓ الاتصال الساكت فضل مفتوح بعد %s", out)
}

// الخادم بيمسك الجلسة لحد ttl بس. بعدها الاتصالات القديمة تتقفل (زي النهارده) والجديدة تشتغل.
func TestSessionExpires(t *testing.T) {
	t.Parallel()
	r := newRig(t, 2*time.Second)
	echo := echoServer(t)
	c := r.dial(t, echo)
	defer c.Close()
	c.Write([]byte("x"))
	io.ReadFull(c, make([]byte, 1))
	r.eng.cut()
	time.Sleep(dur(6*time.Second, 70*time.Second)) // الخادم لازم يعرف إن الحامل مات (idle) + ttl
	r.eng.restore()
	c.SetReadDeadline(time.Now().Add(20 * time.Second))
	if _, err := c.Read(make([]byte, 1)); err == nil {
		t.Fatal("الاتصال القديم كان المفروض يتقفل بعد انتهاء الجلسة")
	}
	c2 := r.dial(t, echo)
	defer c2.Close()
	c2.SetDeadline(time.Now().Add(20 * time.Second))
	c2.Write([]byte("y"))
	b := make([]byte, 1)
	if _, err := io.ReadFull(c2, b); err != nil || b[0] != 'y' {
		t.Fatalf("اتصال جديد بعد انتهاء الجلسة: %v", err)
	}
	if r.rejects() < 1 {
		t.Fatal("الخادم ماقالش إن الجلسة انتهت")
	}
	t.Log("✓ الجلسة انتهت بعد ttl، والاتصالات الجديدة شغّالة")
}

// موقع مقفول ← الاتصال يتقفل بسرعة (مايفضلش معلّق)
func TestDialFailureResets(t *testing.T) {
	t.Parallel()
	r := newRig(t, 15*time.Minute)
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	dead := ln.Addr().String()
	ln.Close()
	c := r.dial(t, dead)
	defer c.Close()
	start := time.Now()
	c.SetReadDeadline(time.Now().Add(10 * time.Second))
	if _, err := c.Read(make([]byte, 1)); err == nil {
		t.Fatal("المفروض يتقفل")
	}
	if time.Since(start) > 5*time.Second {
		t.Fatalf("خد %s عشان يتقفل", time.Since(start))
	}
}

// 40 تحميل مع بعض والحامل يتقفل في النص — كل واحد لازم يكمل صح
func TestManyStreamsWithCut(t *testing.T) {
	t.Parallel()
	r := newRig(t, 15*time.Minute)
	files := fileServer(t)
	const n, size = 40, 1 << 20
	var wg sync.WaitGroup
	errs := make(chan error, n)
	started := make(chan struct{}, n)
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			sz := size + i
			c, err := socksDial(r.cl.ln.Addr().String(), files, 10*time.Second)
			if err != nil {
				errs <- err
				return
			}
			defer c.Close()
			fmt.Fprintf(c, "%d\n", sz)
			h := sha256.New()
			if _, err := io.CopyN(h, c, 64<<10); err != nil {
				errs <- err
				return
			}
			started <- struct{}{}
			c.SetReadDeadline(time.Now().Add(90 * time.Second))
			if _, err := io.Copy(h, c); err != nil {
				errs <- fmt.Errorf("تحميل %d: %v", i, err)
				return
			}
			want := sha256.Sum256(payload(sz, int64(sz)))
			if !bytes.Equal(h.Sum(nil), want[:]) {
				errs <- fmt.Errorf("تحميل %d وصل غلط", i)
			}
		}(i)
	}
	for i := 0; i < n; i++ {
		select {
		case <-started:
		case err := <-errs:
			t.Fatal(err)
		}
	}
	r.eng.cut()
	time.Sleep(dur(1*time.Second, 5*time.Second))
	r.eng.restore()
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Error(err)
	}
	t.Logf("✓ %d تحميل مع بعض كمّلوا صح بعد القطع", n)
}

// التطبيق بيغيّر المحرّك (Reality ← Hysteria2 مثلاً): ملف المسار بيتغيّر والمحرّك القديم بيموت.
// الجلسة لازم تكمّل على المحرّك الجديد من غير ما التحميل يتقطع.
func TestEngineSwitchKeepsSession(t *testing.T) {
	t.Parallel()
	routeFile := t.TempDir() + "/route"
	var r *rig
	engB := newFakeEngine(t)
	r = newRig(t, 15*time.Minute, func(c *clientConfig) { c.routeFile = routeFile })
	write := func(e *fakeEngine) {
		if err := os.WriteFile(routeFile, []byte(e.addr()+" "+r.cl.cfg.server+"\n"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	write(r.eng)
	files := fileServer(t)
	const size = 8 << 20
	c := r.dial(t, files)
	defer c.Close()
	fmt.Fprintf(c, "%d\n", size)
	h := sha256.New()
	if _, err := io.CopyN(h, c, 2<<20); err != nil {
		t.Fatal(err)
	}
	write(engB)
	r.eng.cut()
	c.SetReadDeadline(time.Now().Add(60 * time.Second))
	n, err := io.Copy(h, c)
	if err != nil || 2<<20+n != size {
		t.Fatalf("التحميل اتقطع بعد تغيير المحرّك: %v (%d)", err, 2<<20+n)
	}
	want := sha256.Sum256(payload(size, size))
	if !bytes.Equal(h.Sum(nil), want[:]) {
		t.Fatal("الملف وصل غلط")
	}
	if engB.n.Load() < 1 {
		t.Fatal("الحامل مارحش للمحرّك الجديد")
	}
	t.Log("✓ المحرّك اتغيّر في نص التحميل والملف كمّل صح على المحرّك الجديد")
}

// UDP: DNS جوه الجلسة (حتى والحامل ميت لحظتها)، وQUIC بيترمي، وأي UDP تاني للمحرّك مباشرة.
func TestUDP(t *testing.T) {
	t.Parallel()
	// خادم «DNS على TCP» مزيّف: بيرد بـ "ans:" + السؤال
	dnsTCP := listen(t, func(c net.Conn) {
		defer c.Close()
		lb := make([]byte, 2)
		if _, err := io.ReadFull(c, lb); err != nil {
			return
		}
		q := make([]byte, int(lb[0])<<8|int(lb[1]))
		io.ReadFull(c, q)
		a := append([]byte("ans:"), q...)
		c.Write(append([]byte{byte(len(a) >> 8), byte(len(a))}, a...))
	})
	_, dp, _ := net.SplitHostPort(dnsTCP)
	dnsPort, _ := strconv.Atoi(dp)
	// صدى UDP (زي أي خدمة UDP)
	ue, _ := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	defer ue.Close()
	go func() {
		b := make([]byte, 2048)
		for {
			n, a, err := ue.ReadFromUDP(b)
			if err != nil {
				return
			}
			ue.WriteToUDP(b[:n], a)
		}
	}()
	r := newRig(t, 15*time.Minute, func(c *clientConfig) { c.dnsPort = dnsPort; c.noQuic = true })

	ctrl, relay, err := socksUDPAssociate(r.cl.ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer ctrl.Close()
	pc, _ := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	defer pc.Close()
	send := func(port int, data string) (string, bool) {
		h := []byte{0, 0, 0, 1, 127, 0, 0, 1, byte(port >> 8), byte(port)}
		for try := 0; try < 3; try++ { // أول حزمة ممكن تسبق فتح UDP عند المحرّك
			pc.WriteToUDP(append(h, data...), relay)
			pc.SetReadDeadline(time.Now().Add(3 * time.Second))
			b := make([]byte, 2048)
			n, _, err := pc.ReadFromUDP(b)
			if err == nil {
				_, _, hl, err := parseUDPHeader(b[:n])
				if err == nil {
					return string(b[hl:n]), true
				}
			}
		}
		return "", false
	}
	if got, ok := send(dnsPort, "q1"); !ok || got != "ans:q1" {
		t.Fatalf("DNS جوه الجلسة: %q %v", got, ok)
	}
	// DNS والحامل ميت لحظة السؤال ← الرد ييجي لما يرجع
	r.eng.cut()
	go func() { time.Sleep(time.Second); r.eng.restore() }()
	if got, ok := send(dnsPort, "q2"); !ok || got != "ans:q2" {
		t.Fatalf("DNS والحامل بيرجع: %q %v", got, ok)
	}
	if _, ok := send(443, "quic"); ok {
		t.Fatal("QUIC كان المفروض يترمي")
	}
	ep := ue.LocalAddr().(*net.UDPAddr).Port
	if got, ok := send(ep, "ping"); !ok || got != "ping" {
		t.Fatalf("UDP عبر المحرّك: %q %v", got, ok)
	}
	t.Log("✓ DNS جوه الجلسة (وكمّل بعد قطع)، QUIC اترمى، وUDP التاني عدّى عبر المحرّك")
}

func (r *rig) wakeStats() (swaps, ok, carriers int) {
	r.cl.statMu.Lock()
	defer r.cl.statMu.Unlock()
	return r.cl.swaps, r.cl.wakeOK, r.cl.carriers
}

// الهاتف صحي والحامل القديم مات من غير ما يتقفل: لازم نبدّل لحامل جديد خلال ~wakeRace
// (مش wakeWait ولا deadIn)، والتحميل يكمل صح.
func TestWakeSwapsDeadCarrier(t *testing.T) {
	t.Parallel()
	r := newRig(t, 15*time.Minute, func(c *clientConfig) {
		c.deadIn = time.Minute   // عشان نتأكد إن اللي أنقذنا هو التبديل مش كشف الموت
		c.wakeWait = time.Minute // ولا الاحتياطي
		c.wakeRace = 300 * time.Millisecond
	})
	files := fileServer(t)
	const size = 8 << 20
	c := r.dial(t, files)
	defer c.Close()
	fmt.Fprintf(c, "%d\n", size)
	h := sha256.New()
	if _, err := io.CopyN(h, c, 2<<20); err != nil {
		t.Fatal(err)
	}
	r.eng.staleOld()
	t0 := time.Now()
	r.cl.fakeWake <- struct{}{}
	c.SetReadDeadline(time.Now().Add(20 * time.Second))
	n, err := io.Copy(h, c)
	if err != nil || 2<<20+n != size {
		t.Fatalf("التحميل ماكملش بعد الصحيان: %v (وصل %d)", err, 2<<20+n)
	}
	want := sha256.Sum256(payload(size, size))
	if !bytes.Equal(h.Sum(nil), want[:]) {
		t.Fatal("الملف وصل غلط (sha256)")
	}
	swaps, _, _ := r.wakeStats()
	if swaps != 1 {
		t.Fatalf("التبديلات %d بدل 1", swaps)
	}
	if d := time.Since(t0); d > 10*time.Second {
		t.Fatalf("خد %s", d)
	}
	t.Logf("✓ اتبدّل الحامل بعد الصحيان والتحميل كمل في %s", time.Since(t0).Round(time.Millisecond))
}

// الهاتف صحي والحامل سليم: مانقفلوش ولا نفتح حامل جديد على الخادم.
func TestWakeKeepsHealthyCarrier(t *testing.T) {
	t.Parallel()
	r := newRig(t, 15*time.Minute, func(c *clientConfig) { c.wakeRace = time.Second })
	echo := echoServer(t)
	c := r.dial(t, echo)
	defer c.Close()
	buf := make([]byte, 5)
	c.Write([]byte("hello"))
	if _, err := io.ReadFull(c, buf); err != nil {
		t.Fatal(err)
	}
	_, _, before := r.wakeStats()
	for i := 0; i < 3; i++ {
		r.cl.fakeWake <- struct{}{}
		time.Sleep(1500 * time.Millisecond)
	}
	swaps, ok, after := r.wakeStats()
	if swaps != 0 || after != before || ok != 3 {
		t.Fatalf("swaps=%d ok=%d carriers %d→%d", swaps, ok, before, after)
	}
	c.Write([]byte("again"))
	if _, err := io.ReadFull(c, buf); err != nil || string(buf) != "again" {
		t.Fatalf("الاتصال بعد الصحيان: %v %q", err, buf)
	}
	t.Logf("✓ 3 صحيانات والحامل فضل هو هو")
}

// الحامل يتبدّل لوحده وهو لسه سليم، قبل ما الشبكة تقطعه. التحميل يكمل والملف يطلع نفس الـ sha256.
func TestSliceRotatesLiveCarrier(t *testing.T) {
	t.Parallel()
	r := newRig(t, 15*time.Minute, func(c *clientConfig) {
		c.sliceEvery = 250 * time.Millisecond
		c.deadIn = 30 * time.Second
	})
	r.eng.rate.Store(200 << 10) // بطيء بما يكفي عشان التبديل يحصل في نص التحميل
	files := fileServer(t)
	const size = 1 << 20
	c := r.dial(t, files)
	defer c.Close()
	fmt.Fprintf(c, "%d\n", size)
	h := sha256.New()
	c.SetReadDeadline(time.Now().Add(30 * time.Second))
	n, err := io.Copy(h, c)
	if err != nil || n != size {
		t.Fatalf("التحميل اتقطع أثناء تبديل الحامل: %v (وصل %d)", err, n)
	}
	want := sha256.Sum256(payload(size, size))
	if !bytes.Equal(h.Sum(nil), want[:]) {
		t.Fatal("الملف وصل غلط")
	}
	r.cl.statMu.Lock()
	slices, resumes := r.cl.slices, r.cl.resumes
	r.cl.statMu.Unlock()
	if slices < 1 || resumes < 1 {
		t.Fatalf("الحامل ماتبدّلش لوحده: slices=%d resumes=%d carriers=%d", slices, resumes, r.eng.n.Load())
	}
	if r.eng.n.Load() < 2 {
		t.Fatalf("المحرّك ماشافش حامل تاني: %d", r.eng.n.Load())
	}
	t.Logf("✓ الحامل اتبدّل %d مرة والملف كمّل صح", slices)
}

// 2.99.42 (problems.md #92): عنوان AmneziaWG الداخلي مش موجود وقت التشغيل (الخادم عمل إعادة تشغيل وawg0 لسه ماقامش):
// keeper لازم يشتغل على 127.0.0.1 ويلحق العنوان التاني لما يبقى متاح — بدل ما يقع كله.
func TestLateSecondAddress(t *testing.T) {
	blocker, err := net.Listen("tcp", "127.0.0.1:0") // العنوان التاني «مش متاح» (محجوز)
	if err != nil {
		t.Fatal(err)
	}
	late := blocker.Addr().String()
	scfg := defaultServerConfig()
	scfg.listen = "127.0.0.1:0," + late
	scfg.retryEvery = 100 * time.Millisecond
	scfg.logf = t.Logf
	sv := newServer(scfg)
	if err := sv.start(); err != nil {
		t.Fatalf("keeper وقع بسبب العنوان التاني: %v", err)
	}
	defer sv.close()
	if c, err := net.Dial("tcp", sv.ln.Addr().String()); err != nil {
		t.Fatalf("العنوان الأول مش شغّال: %v", err)
	} else {
		c.Close()
	}
	blocker.Close() // «awg0 قام»
	deadline := time.Now().Add(3 * time.Second)
	for {
		sv.mu.Lock()
		n := len(sv.lns)
		sv.mu.Unlock()
		if n == 2 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("keeper ماسمعش على العنوان التاني بعد ما بقى متاح")
		}
		time.Sleep(50 * time.Millisecond)
	}
	if _, err := net.Listen("tcp", late); err == nil {
		t.Fatal("العنوان التاني فاضي — keeper مش ماسكه")
	}
	// العنوان الأول لازم يقع لو مش متاح (ده 127.0.0.1 — لو مش شغّال يبقى فيه مشكلة حقيقية)
	bad := newServer(serverConfig{listen: late, logf: t.Logf})
	if err := bad.start(); err == nil {
		bad.close()
		t.Fatal("المفروض يرفض لو العنوان الأول مش متاح")
	}
}
