//go:build !android

package witness

// «الشاهد» على الخادم: بيتفرّج على الحزم اللي شبه تجارب المحقّق، وبيرد على اللي عليها علامة صحيحة بس.
//   • مابيفتحش أي منفذ: packet socket بيشوف الحزم قبل الجدار الناري والتحويلات، والخدمات الحقيقية مابتتلمسش.
//   • مابيحفظش أي IP: الاتصال بيتعرّف بـ hash عشوائي لكل تشغيل، وكل حاجة في الذاكرة وبتتمسح بعد 30 دقيقة.

import (
	"bufio"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"hash/maphash"
	"net"
	"os"
	"os/signal"
	"regexp"
	"strings"
	"sync"
	"syscall"
	"time"
)

type sessKey struct {
	k   int
	sid SID
}
type session struct {
	seen time.Time
	udp  Report // UDP بس
}
type flow struct {
	at    time.Time
	port  int
	mss   int
	bits  byte
	known bool // العلامة اللي جوه البيانات وصلت
	s     sessKey
	slot  byte
}

type witness struct {
	mu       sync.Mutex
	keys     []Key
	seed     maphash.Seed
	flows    map[uint64]*flow
	order    []uint64 // الأقدم الأول: لو حد بيمسح المنافذ الجدول مابيتقفلش علينا
	sessions map[sessKey]*session
	start    time.Time
	packets  int // عدّى من فلتر النواة
	replies  int
	now      func() time.Time
}

const maxFlows, maxSessions = 8192, 256

func newWitness(keys []Key) *witness {
	return &witness{keys: keys, seed: maphash.MakeSeed(), flows: map[uint64]*flow{}, sessions: map[sessKey]*session{}, start: time.Now(), now: time.Now}
}

func (w *witness) id(p *packet, out bool) uint64 {
	cl, cp, sp := p.src, p.sp, p.dp
	if out {
		cl, cp, sp = p.dst, p.dp, p.sp
	}
	return maphash.Comparable(w.seed, [3]any{cl, cp, sp})
}

func (w *witness) add(id uint64, f *flow) *flow {
	for len(w.flows) >= maxFlows && len(w.order) > 0 {
		delete(w.flows, w.order[0])
		w.order = w.order[1:]
	}
	f.at = w.now()
	w.flows[id] = f
	w.order = append(w.order, id)
	return f
}

func (w *witness) find(tag []byte) (s sessKey, ctr byte, ok bool) {
	for i := range w.keys {
		if sid, c, y := w.keys[i].check(tag, w.now()); y {
			return sessKey{i, sid}, c, true
		}
	}
	return
}

// حزمة عدّت من الفلتر. لو محتاجة رد بيرجّعه
func (w *witness) see(b []byte, out bool) (reply []byte) {
	p, ok := parseIP(b)
	if !ok {
		return
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	w.packets++
	if p.proto == 6 {
		w.tcp(&p, out)
		return
	}
	n := len(p.data)
	if out || !(n >= smallMin && n <= smallMax || n >= bigMin && n <= bigMax) {
		return
	}
	s, ctr, ok := w.find(udpTag(p.data))
	if !ok || ctr < tcpSlots {
		return
	}
	se := w.sessions[s]
	if se == nil {
		if len(w.sessions) >= maxSessions {
			return
		}
		se = &session{}
		w.sessions[s] = se
	}
	se.seen = w.now()
	if se.udp.got(ctr) {
		return // متكررة أو متعادة من حد بيراقب — مفيش رد
	}
	se.udp.mark(ctr)
	var lead [9]byte
	copy(lead[:], random(9))
	lead[0] &= 0x3f
	if isQuic(p.data) { // شكل حزمة QUIC عادية راجعة لنفس الاتصال
		lead[0] |= 0x40
		copy(lead[1:], p.data[15:23])
	}
	r := w.report(s)
	w.replies++
	return udpPacket(p.dst, p.src, p.dp, p.sp, w.keys[s.k].reply(lead, s.sid, ctr, &r))
}

func (w *witness) tcp(p *packet, out bool) {
	const fin, syn, rst, ack = 1, 2, 4, 16
	id := w.id(p, out)
	f := w.flows[id]
	if out {
		if f == nil {
			return
		}
		if p.flags&rst != 0 {
			f.bits |= bRstOut
		}
		if p.flags&syn != 0 {
			f.bits |= bSynOut
		} else if p.flags&(fin|rst) != 0 || len(p.data) > 0 {
			f.bits |= bDatOut
		}
		return
	}
	if p.flags&(syn|ack|rst) == syn {
		if f == nil && (p.mss >= mssMin && p.mss < mssMin+mssCodes || p.dp >= calMin && p.dp < calMin+calPorts) {
			w.add(id, &flow{port: p.dp, mss: p.mss, bits: bSynIn})
		}
		return
	}
	t := tcpTag(p.data)
	if t == nil {
		return
	}
	if s, ctr, ok := w.find(t); ok && ctr < tcpSlots {
		if f == nil { // الـ SYN وصل بس الشبكة غيّرت علامته
			f = w.add(id, &flow{port: p.dp, bits: bSynIn | bSynOut})
		}
		f.known, f.s, f.slot = true, s, ctr
		f.bits |= bDatIn
	}
}

// التقرير لجلسة (المتصل ماسك القفل)
func (w *witness) report(s sessKey) (r Report) {
	if se := w.sessions[s]; se != nil {
		r = se.udp
	}
	k := &w.keys[s.k]
	codes, cal := k.synCodes(s.sid), k.calPort(s.sid)
	for _, f := range w.flows {
		if f.known {
			if f.s == s {
				r.TCP[f.slot] |= f.bits
			}
			continue
		}
		if f.port == cal {
			if f.mss == int(codes[calSlot]) {
				r.TCP[calSlot] |= f.bits
			} else {
				r.TCP[calSlot] |= bDatIn
			}
			continue
		}
		for i, c := range codes[:calSlot] {
			if f.mss == int(c) {
				r.TCP[i] |= f.bits
			}
		}
	}
	return
}

func (w *witness) sweep() {
	w.mu.Lock()
	defer w.mu.Unlock()
	old := w.now().Add(-keepFor)
	n := 0
	for ; n < len(w.order); n++ {
		if f := w.flows[w.order[n]]; f != nil {
			if !f.at.Before(old) {
				break
			}
			delete(w.flows, w.order[n])
		}
	}
	w.order = append([]uint64(nil), w.order[n:]...)
	for i, s := range w.sessions {
		if s.seen.Before(old) {
			delete(w.sessions, i)
		}
	}
}

// ---------- الأوامر المحلية (socket جوه /run) ----------

func (w *witness) answer(line string) any {
	f := strings.Fields(line)
	w.mu.Lock()
	defer w.mu.Unlock()
	up := int(w.now().Sub(w.start).Seconds())
	switch {
	case len(f) == 1 && f[0] == "status":
		return map[string]any{"up": up, "keys": len(w.keys), "sessions": len(w.sessions), "packets": w.packets, "replies": w.replies}
	case len(f) == 2 && f[0] == "report":
		b, err := hex.DecodeString(f[1])
		if err != nil || len(b) != 4 {
			break
		}
		var r Report
		for k := range w.keys {
			x := w.report(sessKey{k, SID(b)})
			r.merge(&x)
		}
		return map[string]any{"up": up, "report": hex.EncodeToString(r.bytes())}
	}
	return map[string]any{"error": "bad command"}
}

func (w *witness) local(path string) error {
	os.Remove(path)
	l, err := net.Listen("unix", path)
	if err != nil {
		return err
	}
	os.Chmod(path, 0o600)
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				c.SetDeadline(time.Now().Add(5 * time.Second))
				line, _ := bufio.NewReader(c).ReadString('\n')
				json.NewEncoder(c).Encode(w.answer(line))
			}()
		}
	}()
	return nil
}

func ask(path, line string) (string, error) {
	c, err := net.DialTimeout("unix", path, 3*time.Second)
	if err != nil {
		return "", err
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(5 * time.Second))
	fmt.Fprintln(c, line)
	return bufio.NewReader(c).ReadString('\n')
}

// ---------- الحزم ----------

// فلتر جوه النواة (cBPF): زحمة النفق مابتوصلش للبرنامج أصلاً. بيعدّي:
//
//	UDP بأطوال التجارب بس · TCP: SYN/FIN/RST، أو بداية رسالة TLS (مصافحة/تنبيه)، أو طول 300 بالظبط
func filter() []syscall.SockFilter {
	const (
		ldb, ldh, ldbx, ldhx = 0x30, 0x28, 0x50, 0x48 // مطلق / بالنسبة لـ X
		msh                  = 0xb1                   // X = 4*(P[k]&15)
		jeq, jge, jgt, jset  = 0x15, 0x35, 0x25, 0x45
		and, rsh, sub, addx  = 0x54, 0x74, 0x1c, 0x0c // sub = A-X
		tax, ret, st, ldm    = 0x07, 0x06, 0x02, 0x60
	)
	type in struct {
		op     uint16
		k      uint32
		jt, jf string
	}
	prog := []struct {
		label string
		in
	}{
		{"", in{ldb, 0, "", ""}}, {"", in{and, 0xf0, "", ""}}, {"", in{jeq, 0x40, "", "no"}},
		{"", in{ldh, 6, "", ""}}, {"", in{jset, 0x1fff, "no", ""}}, // جزء من حزمة متقسمة
		{"", in{msh, 0, "", ""}},
		{"", in{ldb, 9, "", ""}}, {"", in{jeq, 6, "tcp", ""}}, {"", in{jeq, 17, "", "no"}},
		{"", in{ldhx, 4, "", ""}},
		{"", in{jge, 8 + smallMin, "", "no"}}, {"", in{jgt, 8 + smallMax, "", "yes"}},
		{"", in{jge, 8 + bigMin, "", "no"}}, {"", in{jgt, 8 + bigMax, "no", "yes"}},
		{"tcp", in{ldbx, 13, "", ""}}, {"", in{jset, 7, "yes", ""}},
		{"", in{ldbx, 12, "", ""}}, {"", in{rsh, 4, "", ""}}, {"", in{0x64, 2, "", ""}}, // طول هيدر TCP (lsh 2)
		{"", in{addx, 0, "", ""}}, {"", in{tax, 0, "", ""}}, // X = بداية البيانات
		{"", in{ldh, 2, "", ""}}, {"", in{sub, 0, "", ""}}, {"", in{jeq, rawLen, "yes", ""}},
		{"", in{ldhx, 0, "", ""}}, {"", in{jeq, 0x1603, "yes", ""}}, {"", in{jeq, 0x1503, "yes", "no"}},
		{"yes", in{ret, 2048, "", ""}},
		{"no", in{ret, 0, "", ""}},
	}
	at := map[string]int{}
	for i, x := range prog {
		if x.label != "" {
			at[x.label] = i
		}
	}
	out := make([]syscall.SockFilter, len(prog))
	for i, x := range prog {
		to := func(l string) uint8 {
			if l == "" {
				return 0
			}
			return uint8(at[l] - i - 1)
		}
		out[i] = syscall.SockFilter{Code: x.op, Jt: to(x.jt), Jf: to(x.jf), K: x.k}
	}
	return out
}

func htons(v uint16) uint16 { return v<<8 | v>>8 }

// بروتوكول 0 الأول عشان مفيش حزمة تدخل قبل ما الفلتر يتركّب
func openSocket() (int, error) {
	fd, err := syscall.Socket(syscall.AF_PACKET, syscall.SOCK_DGRAM|syscall.SOCK_CLOEXEC, 0)
	if err != nil {
		return -1, fmt.Errorf("packet socket: %w", err)
	}
	if err = syscall.AttachLsf(fd, filter()); err != nil {
		return -1, fmt.Errorf("filter: %w", err)
	}
	syscall.SetsockoptInt(fd, syscall.SOL_SOCKET, syscall.SO_RCVBUF, 1<<20)
	// ETH_P_ALL مش ETH_P_IP: النواة مابتوريش الحزم الخارجة (ردود الخادم) غير للنوع ده. الفلتر بيشيل الباقي
	if err = syscall.Bind(fd, &syscall.SockaddrLinklayer{Protocol: htons(syscall.ETH_P_ALL)}); err != nil {
		return -1, fmt.Errorf("bind: %w", err)
	}
	return fd, nil
}

func serve(keys []Key, sock string) error {
	w := newWitness(keys)
	fd, err := openSocket()
	if err != nil {
		return err
	}
	if err = w.local(sock); err != nil {
		return err
	}
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGTERM, syscall.SIGINT)
	go func() { <-stop; os.Remove(sock); os.Exit(0) }()
	go func() {
		for range time.Tick(time.Minute) {
			w.sweep()
		}
	}()
	fmt.Printf("witness: %d keys\n", len(keys))
	buf := make([]byte, 2048)
	for {
		n, from, err := syscall.Recvfrom(fd, buf, 0)
		if err == syscall.EINTR || err == syscall.ENETDOWN { // كارت شبكة اتقفل (awg0 مثلاً) — مش مشكلة
			continue
		}
		if err != nil {
			return err
		}
		ll, ok := from.(*syscall.SockaddrLinklayer)
		if !ok || ll.Pkttype != syscall.PACKET_HOST && ll.Pkttype != syscall.PACKET_OUTGOING {
			continue
		}
		if r := w.see(buf[:n], ll.Pkttype == syscall.PACKET_OUTGOING); r != nil {
			// على السلك مباشرة لنفس الكارت والـ MAC: لو عدّى من iptables كان بيترمي على المنافذ المتحوّلة (UDP 53)
			syscall.Sendto(fd, r, 0, &syscall.SockaddrLinklayer{Protocol: htons(syscall.ETH_P_IP), Ifindex: ll.Ifindex, Halen: ll.Halen, Addr: ll.Addr})
		}
	}
}

// ---------- أوامر الخادم ----------

func serverCmd(cmd, keyFile, sock string, args []string) {
	switch cmd {
	case "keys": // مفاتيح مشتقة بس — الأسرار نفسها مابتتكتبش
		done := map[Key]bool{}
		for _, f := range args {
			b, _ := os.ReadFile(f)
			for _, s := range secretsIn(string(b)) {
				if k := deriveKey(s); !done[k] {
					done[k] = true
					fmt.Println(hex.EncodeToString(k[:]))
				}
			}
		}
	case "serve":
		b, err := os.ReadFile(keyFile)
		if err != nil {
			die("%v", err)
		}
		var keys []Key
		for _, l := range strings.Fields(string(b)) {
			if k, err := hex.DecodeString(l); err == nil && len(k) == 32 {
				keys = append(keys, Key(k))
			}
		}
		if len(keys) == 0 {
			die("no keys")
		}
		die("%v", serve(keys, sock))
	case "status", "report":
		s, err := ask(sock, strings.Join(append([]string{cmd}, args...), " "))
		if err != nil {
			die("witness is not running: %v", err)
		}
		fmt.Print(s)
	}
}

var (
	reUUID = regexp.MustCompile(`"id"\s*:\s*"([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})"`)
	reHy   = regexp.MustCompile(`(?m)^auth:\s*\n(?:[ \t]+.*\n)*?[ \t]+password:[ \t]*["']?([^"'\s#]+)`)
)

// المفاتيح المشتقة من ملفات إعداد Xray وHysteria2 على الخادم
func secretsIn(conf string) (out []string) {
	for _, re := range []*regexp.Regexp{reUUID, reHy} {
		for _, m := range re.FindAllStringSubmatch(conf, -1) {
			if goodSecret(m[1]) {
				out = append(out, m[1])
			}
		}
	}
	return
}
