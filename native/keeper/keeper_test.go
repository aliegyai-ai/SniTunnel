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
	if e.mode.Load() == 1 {
		c.Close()
		return
	}
	target, br, err := socksAccept(c)
	if err != nil {
		c.Close()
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
	pipe := func(dst net.Conn, src io.Reader) {
		buf := make([]byte, 32<<10)
		for {
			n, err := src.Read(buf)
			if n > 0 && e.mode.Load() == 0 {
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
	go pipe(up, br)
	go pipe(c, up)
}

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

func newRig(t *testing.T, ttl time.Duration) *rig {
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
