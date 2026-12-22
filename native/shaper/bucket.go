package main

import (
	"sync"
	"time"
)

// bucket: دلو واحد لكل خدمة، مشترك بين كل اتصالاتها — فالتطبيق مايزوّدش السرعة بفتح اتصالات أكتر.
type bucket struct {
	mu    sync.Mutex
	next  time.Time // الوقت اللي الرصيد بيبقى صفر عنده؛ في الماضي = فيه رصيد
	bps   float64   // 0 = من غير حد
	burst time.Duration
}

func (b *bucket) set(kbps, burstKB int) {
	b.mu.Lock()
	defer b.mu.Unlock()
	bps := float64(kbps) * 1000
	if bps <= 0 {
		b.bps = 0
		return
	}
	if b.bps == bps && b.burst == burstTime(bps, burstKB) {
		return // نفس الإعداد — مانرجّعش الرصيد من الأول
	}
	b.bps, b.burst = bps, burstTime(bps, burstKB)
	b.next = time.Now().Add(-b.burst)
}

// رصيد البداية بالوقت، وأقله ربع ثانية عشان السرعة ماتقلّش عن المطلوب من تقطيع النوم
func burstTime(bps float64, burstKB int) time.Duration {
	d := time.Duration(float64(burstKB<<10) * 8 / bps * float64(time.Second))
	return max(d, 250*time.Millisecond)
}

// take: يحجز n بايت ويرجّع المدة اللي لازم نستناها قبل ما نبعتهم
func (b *bucket) take(n int, now time.Time) time.Duration {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.bps == 0 {
		return 0
	}
	if lo := now.Add(-b.burst); b.next.Before(lo) {
		b.next = lo
	}
	b.next = b.next.Add(time.Duration(float64(n) * 8 / b.bps * float64(time.Second)))
	return b.next.Sub(now)
}
