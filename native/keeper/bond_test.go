package main

// اختبار «التنزيل المتوازي» الحقيقي (اتصالات TCP على الجهاز): keeper bond ⇄ كذا «محرّك مزيّف» بنقطعهم ⇄ keeper الخادم ⇄ مواقع.

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"testing"
	"time"
)

type bondRig struct {
	eng []*fakeEngine
	sv  *server
	cl  *bondClient
	mu  sync.Mutex
	ev  []string
}

func newBondRig(t *testing.T, ways int, opts ...func(*bondConfig)) *bondRig {
	return newBondRigS(t, ways, func(*serverConfig) {}, opts...)
}

func newBondRigS(t *testing.T, ways int, srv func(*serverConfig), opts ...func(*bondConfig)) *bondRig {
	logf := func(f string, a ...any) { t.Logf(f, a...) }
	scfg := defaultServerConfig()
	scfg.listen, scfg.allowPrivate, scfg.logf = "127.0.0.1:0", true, logf
	srv(&scfg)
	r := &bondRig{sv: newServer(scfg)}
	if err := r.sv.start(); err != nil {
		t.Fatal(err)
	}
	cfg := defaultBondConfig()
	cfg.listen, cfg.logf = "127.0.0.1:0", logf
	cfg.event = func(e string) { r.mu.Lock(); r.ev = append(r.ev, e); r.mu.Unlock() }
	for _, o := range opts {
		o(&cfg)
	}
	r.cl = newBondClient(cfg)
	if err := r.cl.start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { r.cl.close(); r.sv.close() })
	for i := 0; i < ways; i++ {
		r.add(t, fmt.Sprintf("w%d", i), "free")
	}
	r.waitUp(t, ways)
	return r
}

func (r *bondRig) add(t *testing.T, name, kind string) *fakeEngine {
	e := newFakeEngine(t)
	r.eng = append(r.eng, e)
	if err := r.cl.command(fmt.Sprintf("WAY %s %s %s %s", name, e.addr(), r.sv.ln.Addr(), kind)); err != nil {
		t.Fatal(err)
	}
	return e
}

func (r *bondRig) waitUp(t *testing.T, n int) {
	t.Helper()
	for end := time.Now().Add(20 * time.Second); r.cl.current().up() != n; time.Sleep(10 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("الطرق الشغّالة %d والمطلوب %d", r.cl.current().up(), n)
		}
	}
}

func (r *bondRig) has(prefix string) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	for _, e := range r.ev {
		if strings.HasPrefix(e, prefix) {
			return true
		}
	}
	return false
}

func (r *bondRig) dial(t *testing.T, target string) net.Conn {
	t.Helper()
	c, err := socksDial(r.cl.ln.Addr().String(), target, 10*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	c.SetDeadline(time.Now().Add(60 * time.Second))
	return c
}

func (r *bondRig) fetch(t *testing.T, site string, n int) {
	t.Helper()
	c := r.dial(t, site)
	defer c.Close()
	fmt.Fprintf(c, "%d\n", n)
	got, err := io.ReadAll(c)
	if err != nil || !bytes.Equal(got, payload(n, int64(n))) {
		t.Fatalf("الملف مش مظبوط: %d من %d، %v", len(got), n, err)
	}
}

// slowSite: بيبعت بسرعة محدودة عشان القطع يحصل في النص
func slowSite(t *testing.T, n, perSec int) (string, []byte) {
	data := payload(n, 7)
	return listen(t, func(c net.Conn) {
		defer c.Close()
		for i := 0; i < n; i += perSec / 50 {
			if _, err := c.Write(data[i:min(n, i+perSec/50)]); err != nil {
				return
			}
			time.Sleep(20 * time.Millisecond)
		}
	}), data
}

// ملف واحد على 4 طرق: سليم بالبايت، والأربعة كلهم اشتغلوا
func TestBondSplitsOneDownload(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 4)
	for _, e := range r.eng { // من غير حد، طريقين على نفس الجهاز بيكفّوا والباقي مابيتحتاجش
		e.rate.Store(8 << 20)
	}
	r.fetch(t, fileServer(t), 40<<20)
	time.Sleep(1200 * time.Millisecond)
	s := r.cl.current()
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, w := range s.ways {
		t.Logf("%s: %d كيلو", w.name, w.rx>>10)
		if w.rx < 1<<20 {
			t.Errorf("%s ماشالش حاجة", w.name)
		}
	}
	if len(s.streams) != 0 || s.held != 0 || s.readyN != 0 || s.winExtra != 0 {
		t.Errorf("باقي حاجة بعد ما خلص: %d اتصال، held %d، ready %d، win %d", len(s.streams), s.held, s.readyN, s.winExtra)
	}
}

// كل شوية طريق يقع (قفل أو سكوت) والتنزيل شغّال. لازم الملف يوصل كله سليم
func TestBondSurvivesWayLoss(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 4)
	site, data := slowSite(t, 24<<20, 4<<20)
	c := r.dial(t, site)
	defer c.Close()
	go func() {
		time.Sleep(700 * time.Millisecond)
		r.eng[0].cut()
		time.Sleep(700 * time.Millisecond)
		r.eng[1].hole()
		r.eng[2].hole()
		time.Sleep(1500 * time.Millisecond)
		r.eng[0].restore()
	}()
	got, err := io.ReadAll(c)
	if err != nil || !bytes.Equal(got, data) {
		t.Fatalf("%d من %d، %v", len(got), len(data), err)
	}
}

// كل الطرق وقعت مع بعض 3 ثواني: الاتصال المفتوح والرفع يكمّلوا
func TestBondAllWaysDown(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 3)
	up := r.dial(t, sinkServer(t))
	defer up.Close()
	echo := r.dial(t, echoServer(t))
	defer echo.Close()
	data := payload(12<<20, 3)
	go func() {
		time.Sleep(200 * time.Millisecond)
		for _, e := range r.eng {
			e.cut()
		}
		time.Sleep(3 * time.Second)
		for _, e := range r.eng {
			e.restore()
		}
	}()
	for i := 0; i < len(data); i += 1 << 20 {
		if _, err := up.Write(data[i:min(len(data), i+1<<20)]); err != nil {
			t.Fatal(err)
		}
		time.Sleep(50 * time.Millisecond)
	}
	closeWrite(up)
	sum, err := io.ReadAll(up)
	want := sha256.Sum256(data)
	if err != nil || string(sum) != hex.EncodeToString(want[:]) {
		t.Fatalf("الرفع: %q %v", sum, err)
	}
	fmt.Fprint(echo, "لسه هنا")
	b := make([]byte, len("لسه هنا"))
	if _, err := io.ReadFull(echo, b); err != nil || string(b) != "لسه هنا" {
		t.Fatalf("الاتصال القديم: %q %v", b, err)
	}
}

// 200 اتصال مع بعض، وطريق بيقع في النص
func TestBondManyStreams(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 4)
	site := fileServer(t)
	go func() { time.Sleep(150 * time.Millisecond); r.eng[3].cut() }()
	var wg sync.WaitGroup
	for i := 0; i < 200; i++ {
		wg.Add(1)
		go func(n int) {
			defer wg.Done()
			c, err := socksDial(r.cl.ln.Addr().String(), site, 10*time.Second)
			if err != nil {
				t.Error(err)
				return
			}
			defer c.Close()
			c.SetDeadline(time.Now().Add(60 * time.Second))
			fmt.Fprintf(c, "%d\n", n)
			got, err := io.ReadAll(c)
			if err != nil || !bytes.Equal(got, payload(n, int64(n))) {
				t.Errorf("%d من %d، %v", len(got), n, err)
			}
		}(1000 + i*997)
	}
	wg.Wait()
}

// موقع مش موجود ← reset على طول، مش انتظار
func TestBondDialFailure(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 2)
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	dead := ln.Addr().String()
	ln.Close()
	c := r.dial(t, dead)
	defer c.Close()
	t0 := time.Now()
	if _, err := io.ReadAll(c); err == nil || time.Since(t0) > 3*time.Second {
		t.Fatalf("المفروض reset سريع: %v بعد %v", err, time.Since(t0))
	}
}

// الخادم اتعمله restart: الجلسة القديمة تتقفل، والجديد يشتغل لوحده
func TestBondServerRestart(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 2)
	old := r.dial(t, echoServer(t))
	defer old.Close()
	fmt.Fprint(old, "x")
	io.ReadFull(old, make([]byte, 1))
	addr := r.sv.ln.Addr().String()
	r.sv.close()
	cfg := r.sv.cfg
	cfg.listen = addr
	var err error
	for i := 0; i < 50; i++ {
		r.sv = newServer(cfg)
		if err = r.sv.start(); err == nil {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if err != nil {
		t.Fatal(err)
	}
	old.SetReadDeadline(time.Now().Add(15 * time.Second))
	if _, err := old.Read(make([]byte, 1)); err == nil {
		t.Fatal("الاتصال القديم المفروض يتقفل")
	}
	r.waitUp(t, 2)
	r.fetch(t, fileServer(t), 1<<20)
}

// الخادم نسي الجلسة: اللي يتفتح والطرق لسه بترجع يستناها، ومايطلعش من التوزيع العادي (كان بيفضل على طريق واحد لحد ما يخلص)
func TestBondNewSessionWaitsForWays(t *testing.T) {
	t.Parallel()
	fb := newFakeEngine(t)
	r := newBondRig(t, 2, func(c *bondConfig) { c.fallback = fb.addr() })
	site := fileServer(t)
	old := r.dial(t, echoServer(t))
	defer old.Close()
	fmt.Fprint(old, "x")
	io.ReadFull(old, make([]byte, 1))
	r.sv.mu.Lock()
	for id, b := range r.sv.bonds {
		delete(r.sv.bonds, id)
		go b.sess.kill()
	}
	r.sv.mu.Unlock()
	old.SetReadDeadline(time.Now().Add(10 * time.Second))
	if _, err := old.Read(make([]byte, 1)); err == nil {
		t.Fatal("الاتصال القديم المفروض يتقفل")
	}
	r.fetch(t, site, 1<<20) // زي تطبيق بيعيد في نفس اللحظة
	// الطرق كلها واقعة أكتر من مهلة الانتظار، والموبايل صحي ← نفس الكلام
	s := r.cl.current()
	s.mu.Lock()
	for _, w := range append([]*bway(nil), s.ways...) {
		s.drop(w, "اختبار")
	}
	s.noWay = time.Now().Add(-time.Minute)
	s.woke(time.Now())
	s.mu.Unlock()
	r.fetch(t, site, 1<<20)
	if n := fb.epoch.Load(); n != 0 {
		t.Errorf("%d اتصال طلع من التوزيع العادي", n)
	}
}

// خادم قديم (keeper من غير التنزيل المتوازي): الاتصالات تطلع من التوزيع العادي على طول، والتطبيق يعرف السبب
func TestBondOldServerFallsBack(t *testing.T) {
	t.Parallel()
	oldSrv := listen(t, func(c net.Conn) { readFrame(c); c.Close() })
	fb := newFakeEngine(t)
	r := newBondRig(t, 0, func(c *bondConfig) { c.fallback = fb.addr() })
	e := newFakeEngine(t)
	if err := r.cl.command("WAY w0 " + e.addr() + " " + oldSrv + " free"); err != nil {
		t.Fatal(err)
	}
	t0 := time.Now()
	r.fetch(t, fileServer(t), 1<<20)
	if d := time.Since(t0); d > 3*time.Second {
		t.Errorf("بطيء: %v", d)
	}
	for end := time.Now().Add(5 * time.Second); !r.has("FAIL w0 OLD"); time.Sleep(10 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("السبب ماوصلش: %v", r.ev)
		}
	}
}

// الداتا: الواي فاي سليم ← صفر. الواي فاي مات ← الداتا تكمّل. الباقة خلصت ← تقف
func TestBondPaidWay(t *testing.T) {
	r := newBondRig(t, 2)
	if err := r.cl.command("PAID 625000 6000000"); err != nil {
		t.Fatal(err)
	}
	r.add(t, "data", "paid")
	r.waitUp(t, 3)
	paid := func() uint64 {
		s := r.cl.current()
		s.mu.Lock()
		defer s.mu.Unlock()
		return s.paidUsed
	}
	r.fetch(t, fileServer(t), 20<<20)
	time.Sleep(1500 * time.Millisecond)
	if u := paid(); u > 300<<10 {
		t.Fatalf("الواي فاي سليم والداتا اتصرف منها %d كيلو", u>>10)
	}
	t.Logf("الواي فاي سليم: الداتا %d بايت", paid())
	r.eng[0].cut()
	r.eng[1].cut()
	r.waitUp(t, 1)
	c := r.dial(t, fileServer(t))
	defer c.Close()
	fmt.Fprintf(c, "%d\n", 3<<20)
	got, err := io.ReadAll(c)
	if err != nil || !bytes.Equal(got, payload(3<<20, 3<<20)) {
		t.Fatalf("بالداتا لوحدها: %d، %v", len(got), err)
	}
	c2 := r.dial(t, fileServer(t))
	defer c2.Close()
	c2.SetDeadline(time.Now().Add(6 * time.Second))
	fmt.Fprintf(c2, "%d\n", 30<<20)
	n, _ := io.Copy(io.Discard, c2)
	if u := paid(); u > 7_000_000 || n > 7_000_000 {
		t.Fatalf("عدّت الباقة: %d (وصل %d)", u, n)
	}
	t.Logf("الباقة 6 ميجا: اتصرف %d كيلو ووقفت", paid()>>10)
}

// قراءة رسايل غلط ماتوقّعش الخادم
func TestBondGarbage(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 1)
	for i := 0; i < 50; i++ {
		c, err := net.Dial("tcp", r.sv.ln.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		c.Write(append([]byte{bHello}, payload(200, int64(i))...))
		c.Close()
	}
	r.fetch(t, fileServer(t), 1<<20)
}

func TestBondBlock(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 1, func(c *bondConfig) { c.block = map[string]bool{"ads.example": true, "127.0.0.1": true} })
	for _, h := range []string{"ads.example:443", "x.Ads.example:443"} {
		c := r.dial(t, h)
		if _, err := io.ReadAll(c); err == nil {
			t.Errorf("%s المفروض يتقفل", h)
		}
		c.Close()
		if !r.has("BLOCK " + h) {
			t.Errorf("%s مااتعدّش", h)
		}
	}
	if r.cl.blocked("badads.example:443") || r.cl.blocked("example:443") {
		t.Error("قفل موقع مش في القايمة")
	}
	r.fetch(t, fileServer(t), 1<<20)
}

// 2.99.59 (problems.md #120): الشبكة غابت 12 ثانية (كل حاجة بتتبلع، والمحاولات الجديدة كمان) ورجعت. «NET» ← الطرق كلها ترجع في لحظتها
// والاتصال المفتوح يكمّل. من غيرها المحاولة اللي بدأت والشبكة غايبة بتفضل مستنية لحد 10 ثواني.
func TestBondNetBack(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 3)
	echo := r.dial(t, echoServer(t))
	defer echo.Close()
	fmt.Fprint(echo, "a")
	io.ReadFull(echo, make([]byte, 1))
	for _, e := range r.eng {
		e.hole()
	}
	fmt.Fprint(echo, "b")
	r.waitUp(t, 0)
	time.Sleep(4 * time.Second) // محاولات جديدة بدأت واتبلعت
	for _, e := range r.eng {
		e.mode.Store(0) // من غير ما نقفل حاجة: المبلوع بيفضل معلّق زي الحقيقة
	}
	t0 := time.Now()
	if err := r.cl.command("NET"); err != nil {
		t.Fatal(err)
	}
	r.waitUp(t, 3)
	b := make([]byte, 1)
	if _, err := io.ReadFull(echo, b); err != nil || b[0] != 'b' {
		t.Fatalf("المفتوح: %q %v", b, err)
	}
	if d := time.Since(t0); d > 2*time.Second {
		t.Fatalf("رجعوا بعد %s", d)
	}
}

// الموبايل ساب الجلسة: نص ساعة وهي موجودة، وبعد ساعة تتشال. ولو المتسابة ماسكين ذاكرة كتير الأقدم بيروح الأول
func TestBondOrphans(t *testing.T) {
	t.Parallel()
	cfg := defaultServerConfig()
	cfg.logf = t.Logf
	sv := newServer(cfg)
	add := func(n byte, ago time.Duration, held int) {
		s := newBondSession(false, bondLimits{winMax: 1 << 20, winAll: 1 << 20, hold: 1 << 20}, t.Logf)
		s.noWay, s.held = time.Now().Add(-ago), held
		sv.bonds[[32]byte{n}] = &bondHost{sess: s, born: time.Now()}
	}
	left := func() (l string) {
		for i := byte(1); i < 9; i++ {
			if sv.bonds[[32]byte{i}] != nil {
				l += fmt.Sprint(i)
			}
		}
		return
	}
	add(1, 30*time.Minute, 0)
	add(2, 61*time.Minute, 0)
	add(3, 40*time.Minute, 40<<20)
	sv.bondSweep()
	if got := left(); got != "13" {
		t.Fatalf("فاضل %s", got)
	}
	add(4, time.Minute, 40<<20) // المجموع 80 ← الأقدم اللي ماسك (3) يروح، واللي مش ماسك حاجة (1) يفضل
	sv.bondSweep()
	if got := left(); got != "14" {
		t.Fatalf("فاضل %s", got)
	}
}

// ── 2.99.63 (problems.md #124) ──

// التطبيق القديم مع الخادم الجديد، والعكس: كل واحد يتكلم باللغة اللي الناحيتين فاهمينها، والبيانات سليمة
func TestBondOldAndNewTogether(t *testing.T) {
	t.Parallel()
	for _, x := range []struct{ app, srv bool }{{true, false}, {false, true}, {false, false}} {
		r := newBondRigS(t, 3, func(c *serverConfig) { c.v1 = x.srv }, func(c *bondConfig) { c.v1 = x.app })
		r.fetch(t, fileServer(t), 12<<20)
		s := r.cl.current()
		s.mu.Lock()
		v2 := s.v2
		s.mu.Unlock()
		if v2 != (!x.app && !x.srv) {
			t.Errorf("التطبيق قديم=%v والخادم قديم=%v ← v2=%v", x.app, x.srv, v2)
		}
		up := r.dial(t, sinkServer(t))
		sum := upload(t, up, payload(5<<20, 9))
		if sum == "" {
			t.Errorf("الرفع وقف (التطبيق قديم=%v، الخادم قديم=%v)", x.app, x.srv)
		}
		up.Close()
	}
}

func upload(t *testing.T, up net.Conn, data []byte) string {
	t.Helper()
	if _, err := up.Write(data); err != nil {
		t.Error(err)
		return ""
	}
	closeWrite(up)
	got, err := io.ReadAll(up)
	h := sha256.Sum256(data)
	if err != nil || strings.TrimSpace(string(got)) != hex.EncodeToString(h[:]) {
		t.Errorf("الرفع وصل غلط: %q %v", got, err)
		return ""
	}
	return string(got)
}

// رفع مالي خط البيت (250 كيلو/ث لكل الطرق مع بعض) وتنزيل في نفس الوقت. قبل 2.99.63 تأكيدات التنزيل كانت بتستنى ورا الرفع والتنزيل بيقف
func TestBondDownloadDuringUpload(t *testing.T) {
	line := &lineLimit{rate: 250 << 10}
	r := newBondRig(t, 0)
	for i := 0; i < 4; i++ {
		e := newFakeEngine(t)
		e.upLim = line
		if err := r.cl.command(fmt.Sprintf("WAY w%d %s %s free", i, e.addr(), r.sv.ln.Addr())); err != nil {
			t.Fatal(err)
		}
	}
	r.waitUp(t, 4)
	big := listen(t, func(c net.Conn) { // تنزيل من غير آخر
		defer c.Close()
		for b := make([]byte, 64<<10); ; {
			if _, err := c.Write(b); err != nil {
				return
			}
		}
	})
	up := r.dial(t, sinkServer(t))
	defer up.Close()
	go io.Copy(up, bytes.NewReader(payload(64<<20, 4)))
	time.Sleep(2 * time.Second)
	c := r.dial(t, big)
	defer c.Close()
	c.SetDeadline(time.Now().Add(5 * time.Second))
	n, _ := io.Copy(io.Discard, c)
	s := r.cl.current()
	s.mu.Lock()
	rate, q := s.lineRate, s.lineQ
	s.mu.Unlock()
	t.Logf("وصل %d كيلو في 5 ثواني · الرفع %.0f كيلو/ث · الطابور %v", n>>10, rate/1024, q)
	if n < 8<<20 {
		t.Errorf("التنزيل اتخنق ورا الرفع: %d كيلو في 5 ثواني", n>>10)
	}
}

// طريق وقف 3 ثواني ورجع: التنزيل مايحسّش، والطريق يكمّل من غير ما يتقفل ويدخل من الأول
func TestBondStalledWayRests(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 4)
	for _, e := range r.eng {
		e.rate.Store(2 << 20)
	}
	site, data := slowSite(t, 16<<20, 2<<20)
	c := r.dial(t, site)
	defer c.Close()
	go func() {
		time.Sleep(1500 * time.Millisecond)
		r.eng[1].stall.Store(true)
		time.Sleep(3 * time.Second)
		r.eng[1].stall.Store(false)
	}()
	var got bytes.Buffer
	buf, last, worst := make([]byte, 64<<10), time.Now(), time.Duration(0)
	for {
		n, err := c.Read(buf)
		got.Write(buf[:n])
		worst, last = max(worst, time.Since(last)), time.Now()
		if err != nil {
			break
		}
	}
	if !bytes.Equal(got.Bytes(), data) {
		t.Fatalf("%d من %d", got.Len(), len(data))
	}
	t.Logf("أطول وقفة %v", worst)
	if worst > 2*time.Second {
		t.Errorf("التنزيل وقف %v", worst)
	}
	if r.has("DOWN") {
		t.Errorf("الطريق اتقفل بدل ما يستريح: %v", r.ev)
	}
}

// ساعة الموبايل اتقدّمت أو كان نايم: الطابور الوهمي لازم يتنسي لوحده
func TestBondClockJump(t *testing.T) {
	w, now := &bway{}, time.Now()
	send := func(d time.Duration, skew int64) { // قطعة وصلت بعد d من ساعة الناحية التانية المختلفة بـ skew
		w.arrived(uint64(now.Add(-d).UnixMilli()-skew), now)
	}
	for i := 0; i < 50; i++ {
		send(45*time.Millisecond, 7000)
		now = now.Add(100 * time.Millisecond)
	}
	send(145*time.Millisecond, 7000)
	if w.fwdQ < 95 || w.fwdQ > 105 {
		t.Errorf("الطابور %v والمفروض 100", w.fwdQ)
	}
	for i := 0; i < 400; i++ { // الساعة اتظبطت 600 ملي
		now = now.Add(100 * time.Millisecond)
		send(45*time.Millisecond, 7600)
	}
	if w.fwdQ > 2 {
		t.Errorf("لسه فاكر طابور وهمي %v بعد 40 ثانية", w.fwdQ)
	}
}

// ── 2.99.69 «زحمة مين؟» (problems.md #132) ──

// jamRig: خادم بيبعت، و[rate] = سرعته (بايت/ث) حسب إحنا بنزوّد ولا لأ، والطابور [q] زي ما هو. كل 100 ملي زي [police]
type jamRig struct {
	s     *bondSession
	now   time.Time
	q     time.Duration
	quiet bool // مفيش بيانات مستنية
	rate  func(push bool) float64
	tries int
	push  time.Duration // قضّينا قد إيه بنزوّد
}

func newJamRig(rate func(push bool) float64) *jamRig {
	r := &jamRig{s: newBondSession(false, bondLimits{}, func(string, ...any) {}), now: time.Now(), q: 150 * time.Millisecond, rate: rate}
	r.s.v2, r.s.lineK, r.s.calmT = true, .5, r.now.Add(-time.Hour)
	return r
}

func (r *jamRig) run(sec float64) *jamRig {
	for i := 0; i < int(sec*10); i++ {
		r.now = r.now.Add(100 * time.Millisecond)
		if r.quiet {
			r.s.calmT = r.now
		}
		r.s.hist = append(r.s.hist, rateAt{r.now, r.rate(r.s.pushing())})
		if len(r.s.hist) > 80 {
			r.s.hist = r.s.hist[1:]
		}
		was := r.s.jam
		r.s.notOurs(r.q, 100*time.Millisecond, r.now)
		if r.s.jam == jamTry && was != jamTry {
			r.tries++
		}
		if r.s.pushing() {
			r.push += 100 * time.Millisecond
		}
	}
	return r
}

func either(push, calm float64) func(bool) float64 {
	return func(on bool) float64 {
		if on {
			return push
		}
		return calm
	}
}

// زحمة عند الشركة: نزوّد، السرعة تزيد، فنكمّل، وبنتأكد كل شوية من غير ما نخسر أكتر من كام ثانية. ولما الزحمة تروح نرجع للهادي
func TestBondPushesThroughForeignJam(t *testing.T) {
	r := newJamRig(either(900e3, 150e3))
	if r.run(2); r.s.pushing() {
		t.Fatal("شك من بدري")
	}
	if r.run(4); r.s.jam != jamPush || r.s.lineFull(r.now) {
		t.Fatalf("المفروض يكمّل: %d", r.s.jam)
	}
	r.push = 0
	if r.run(300); r.push < 285*time.Second || r.tries != 1 {
		t.Fatalf("زوّد %v من 300 ثانية، وجرّب %d مرة", r.push, r.tries)
	}
	r.rate, r.q, r.s.lineK = either(900e3, 890e3), 5*time.Millisecond, 1.2 // راحت
	if r.run(90); r.s.jam != jamCalm {
		t.Fatal("الزحمة راحت ولسه بيزوّد")
	}
}

// البيانات بتخلص لحظة كل شوية (التنزيل بقى أسرع من الموقع): مش سبب نلغي التجربة ولا نرجع
func TestBondJamSurvivesShortGaps(t *testing.T) {
	r := newJamRig(either(900e3, 150e3))
	r.run(3)
	for i := 0; i < 60; i++ {
		r.quiet = true
		r.run(.3)
		r.quiet = false
		r.s.calmT = r.now
		r.run(.9)
	}
	if r.tries != 1 || !r.s.pushing() {
		t.Fatalf("جرّب %d مرة، والوضع %d", r.tries, r.s.jam)
	}
}

// الخط بتاعنا هو المليان: التجربة مازادتش، فنرجع، والتجارب بتتباعد
func TestBondKeepsCalmOnItsOwnQueue(t *testing.T) {
	r := newJamRig(either(240e3, 235e3)).run(600)
	if r.s.jam == jamPush || r.push > 80*time.Second {
		t.Fatalf("زوّد %v من 10 دقايق على خطنا", r.push)
	}
	if r.tries < 5 || r.tries > 12 {
		t.Fatalf("جرّب %d مرة", r.tries)
	}
}

// السرعة وقعت والطابور بيقول «فاضي» (24 طريق: أقلهم دايماً صفر): حد الهادي محسوب من سرعتنا نفسها، فلازم نسأل
func TestBondBreaksItsOwnSpiral(t *testing.T) {
	r := newJamRig(either(1500e3, 1700e3))
	r.q, r.s.lineK = 0, 2
	r.run(20)
	if r.tries != 0 {
		t.Fatal("مفيش سبب يشك")
	}
	r.rate = either(1500e3, 150e3)
	if r.run(7); r.s.jam != jamPush {
		t.Fatalf("فضل على 1.2 ميجا: %d", r.s.jam)
	}
}

// مفيش تنزيل كفاية (الموقع هو البطيء) أو الموبايل بيرفع: مفيش تجربة خالص
func TestBondNeverPushesWithoutDemand(t *testing.T) {
	r := newJamRig(either(100e3, 100e3))
	r.quiet = true
	if r.run(60); r.tries != 0 {
		t.Fatal("شك من غير ما يكون فيه بيانات مستنية")
	}
	c := newJamRig(either(900e3, 150e3))
	c.s.client = true
	if c.run(60); c.s.pushing() {
		t.Fatal("الموبايل مالوش دعوة")
	}
}

// «GOOD» = اللي وصل للتطبيق بالظبط، حتى لو طريق وقف في النص واتبعتت نسخ
func TestBondCountsOnlyWhatArrived(t *testing.T) {
	t.Parallel()
	r := newBondRig(t, 4)
	for _, e := range r.eng {
		e.rate.Store(4 << 20)
	}
	r.eng[1].rate.Store(200 << 10)
	r.fetch(t, fileServer(t), 24<<20)
	if !r.has(fmt.Sprintf("SERVER %d", bondLevel)) {
		t.Error("الموبايل ماعرفش إن الخادم محدّث")
	}
	if g := r.cl.got.Load(); g != 24<<20 {
		t.Fatalf("العدّاد %d والملف %d", g, 24<<20)
	}
	for end := time.Now().Add(5 * time.Second); !r.has(fmt.Sprintf("GOOD %d", 24<<20)); time.Sleep(50 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("مابلّغش الشاشة")
		}
	}
}
