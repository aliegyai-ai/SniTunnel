package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
)

// service: خدمة فيديو واحدة. Xray بيبعت كل خدمة على منفذ محلي لوحدها، فالمنظّم مابيحتاجش يعرف أسماء المواقع.
type service struct {
	Name    string `json:"name"`
	Port    int    `json:"port"`
	Kbps    int    `json:"kbps"`     // السرعة المشتركة لكل اتصالات الخدمة
	BurstKB int    `json:"burst_kb"` // رصيد بسرعة كاملة (عشان الفيديو يبدأ بسرعة)
	FreeKB  int    `json:"free_kb"`  // أول كام كيلو من كل اتصال من غير حد (للصور على فيسبوك)
}

type config struct {
	On       bool      `json:"on"` // false = بيعدّي ويعدّ من غير تهدية
	Services []service `json:"services"`
}

func loadConfig(path string) (*config, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	d := json.NewDecoder(bytes.NewReader(b))
	d.DisallowUnknownFields()
	c := &config{}
	if err := d.Decode(c); err != nil {
		return nil, err
	}
	return c, c.check()
}

func (c *config) check() error {
	if len(c.Services) == 0 {
		return fmt.Errorf("مفيش خدمات في الإعداد")
	}
	names, ports := map[string]bool{}, map[int]bool{}
	for _, s := range c.Services {
		switch {
		case s.Name == "" || names[s.Name]:
			return fmt.Errorf("اسم خدمة فاضي أو متكرر: %q", s.Name)
		case s.Port < 1 || s.Port > 65535 || ports[s.Port]:
			return fmt.Errorf("%s: منفذ غلط أو متكرر: %d", s.Name, s.Port)
		case s.Kbps < 100 || s.Kbps > 1000000:
			return fmt.Errorf("%s: السرعة لازم من 100 لـ 1000000 كيلوبت: %d", s.Name, s.Kbps)
		case s.BurstKB < 0 || s.FreeKB < 0:
			return fmt.Errorf("%s: burst_kb وfree_kb ماينفعش يكونوا بالسالب", s.Name)
		}
		names[s.Name], ports[s.Port] = true, true
	}
	return nil
}
