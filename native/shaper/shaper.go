package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"strconv"
	"sync"
	"sync/atomic"
	"time"
)

const (
	chunk     = 8 << 10          // قطعة صغيرة = تهدية ناعمة
	lingering = 60 * time.Second // بعد ما طرف يقفل ناحيته، التاني قدامه المدة دي وهو ساكت
)

type lane struct {
	name   string
	bucket bucket
	free   atomic.Int64
	bytes  atomic.Int64
	conns  atomic.Int64
}

type shaper struct {
	dialer *net.Dialer
	lanes  map[string]*lane
	lns    []net.Listener
	mu     sync.Mutex
	cfg    *config
	since  time.Time
}

func newShaper(cfg *config, allowPrivate bool) (*shaper, error) {
	s := &shaper{dialer: newDialer(allowPrivate), lanes: map[string]*lane{}, since: time.Now()}
	for _, sv := range cfg.Services {
		ln, err := net.Listen("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(sv.Port)))
		if err != nil {
			s.close()
			return nil, err
		}
		l := &lane{name: sv.Name}
		s.lanes[sv.Name] = l
		s.lns = append(s.lns, ln)
		go s.accept(ln, l)
	}
	s.apply(cfg)
	return s, nil
}

func (s *shaper) close() {
	for _, ln := range s.lns {
		ln.Close()
	}
}

func (s *shaper) apply(cfg *config) {
	s.mu.Lock()
	s.cfg = cfg
	s.mu.Unlock()
	for _, sv := range cfg.Services {
		l := s.lanes[sv.Name]
		kbps := sv.Kbps
		if !cfg.On {
			kbps = 0
		}
		l.free.Store(int64(sv.FreeKB) << 10)
		l.bucket.set(kbps, sv.BurstKB)
	}
}

// reload: السرعة والتشغيل/الإيقاف بيتغيّروا على الاتصالات المفتوحة من غير قطع. الخدمات والمنافذ محتاجة إعادة تشغيل.
func (s *shaper) reload(cfg *config) error {
	s.mu.Lock()
	old := s.cfg
	s.mu.Unlock()
	if len(cfg.Services) != len(old.Services) {
		return errors.New("الخدمات اتغيّرت — محتاج إعادة تشغيل")
	}
	for i, sv := range cfg.Services {
		if sv.Name != old.Services[i].Name || sv.Port != old.Services[i].Port {
			return errors.New("الخدمات أو المنافذ اتغيّرت — محتاج إعادة تشغيل")
		}
	}
	s.apply(cfg)
	return nil
}

func (s *shaper) accept(ln net.Listener, l *lane) {
	for {
		c, err := ln.Accept()
		if errors.Is(err, net.ErrClosed) {
			return
		}
		if err != nil { // الملفات المفتوحة خلصت مثلاً — مانلفّش على الفاضي
			time.Sleep(100 * time.Millisecond)
			continue
		}
		go s.serve(c.(*net.TCPConn), l)
	}
}

func (s *shaper) serve(c *net.TCPConn, l *lane) {
	defer c.Close()
	c.SetDeadline(time.Now().Add(15 * time.Second))
	target, err := socksAccept(c)
	if err != nil {
		return
	}
	uc, err := s.dialer.Dial("tcp", target) // مابنسجّلش الهدف ولا الخطأ (فيه اسم الموقع)
	if err != nil {
		code := byte(repFail)
		if errors.Is(err, errPrivate) {
			code = repRefused
		}
		socksReply(c, code)
		return
	}
	u := uc.(*net.TCPConn)
	defer u.Close()
	socksReply(c, repOK)
	c.SetDeadline(time.Time{})
	l.conns.Add(1)
	defer l.conns.Add(-1)

	upDone := make(chan struct{})
	go func() { // الرفع: من غير حد
		io.Copy(u, c)
		u.CloseWrite()
		close(upDone)
	}()
	if l.down(c, u, upDone) != nil {
		return
	}
	c.CloseWrite()
	select {
	case <-upDone:
	case <-time.After(lingering):
	}
}

// down: التنزيل للموبايل — هنا التهدية. بيرجّع nil لو الموقع قفل عادي.
func (l *lane) down(c, u *net.TCPConn, upDone <-chan struct{}) error {
	buf := make([]byte, chunk)
	var total int64
	for {
		select {
		case <-upDone: // الموبايل قفل ناحيته: مانستناش موقع ساكت للأبد
			u.SetReadDeadline(time.Now().Add(lingering))
		default:
		}
		n, err := u.Read(buf)
		if n > 0 {
			total += int64(n)
			if total > l.free.Load() {
				if w := l.bucket.take(n, time.Now()); w > 0 {
					time.Sleep(w)
				}
			}
			if _, werr := c.Write(buf[:n]); werr != nil {
				return werr
			}
			l.bytes.Add(int64(n))
		}
		if err == io.EOF {
			return nil
		}
		if err != nil {
			return err
		}
	}
}

// ---- العدّاد: ملف صغير بيقراه video-shaper.sh --status (أرقام بس، من غير أسماء مواقع) ----

type laneStats struct {
	Bytes int64 `json:"bytes"`
	Conns int64 `json:"conns"`
}

type stats struct {
	Since    int64                `json:"since"`
	On       bool                 `json:"on"`
	Services map[string]laneStats `json:"services"`
}

func (s *shaper) stats() stats {
	s.mu.Lock()
	defer s.mu.Unlock()
	st := stats{Since: s.since.Unix(), On: s.cfg.On, Services: map[string]laneStats{}}
	for n, l := range s.lanes {
		st.Services[n] = laneStats{l.bytes.Load(), l.conns.Load()}
	}
	return st
}

func (s *shaper) zero() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.since = time.Now()
	for _, l := range s.lanes {
		l.bytes.Store(0)
	}
}

func (s *shaper) writeStats(path string) error {
	b, err := json.Marshal(s.stats())
	if err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, append(b, '\n'), 0o644); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

func (c *config) String() string {
	out := "التهدية شغّالة"
	if !c.On {
		out = "التهدية متوقفة (بيعدّي من غير حد)"
	}
	for _, s := range c.Services {
		out += fmt.Sprintf(" · %s %d كيلوبت على 127.0.0.1:%d", s.Name, s.Kbps, s.Port)
	}
	return out
}
