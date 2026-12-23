package main

import (
	"bytes"
	"context"
	"net/http"
	"runtime"
	"testing"
	"time"
)

// رفعات صغيرة على طابور ضيق: كل رفعة بيضيع منها كذا حزمة، ولا واحدة تقف للأبد. من غير noRACK كان بيقف كتير (problems.md #102)
func TestLostTail(t *testing.T) {
	defer runtime.GOMAXPROCS(runtime.GOMAXPROCS(1)) // العيب بيبان لما المعالج مشغول
	l, _ := newLab(t, "cut=1000 rate=1000 burst=1000", false, func(int, []byte, []byte) bool { return true })
	for i := range 100 {
		l.tun.mu.Lock()
		l.tun.room, l.tun.tokens, l.tun.burst, l.tun.rate = 14+i%5, 12, 12, 1e5
		l.tun.mu.Unlock()
		ctx, stop := context.WithTimeout(t.Context(), 5*time.Second)
		req, _ := http.NewRequestWithContext(ctx, "POST", "http://x/", bytes.NewReader(make([]byte, 60000)))
		if r, err := l.http.Do(req); err != nil {
			t.Error(i, err)
		} else {
			r.Body.Close()
		}
		stop()
	}
}
