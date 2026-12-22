package main

// shaper — تهدية الفيديو على الخادم (problems.md #99).
//
//	shaper -config /usr/local/etc/video-shaper/config.json [-stats /run/video-shaper/stats.json]
//
// SOCKS5 محلي بمنفذ لكل خدمة فيديو. Xray بيعرف الخدمة من اسم الموقع ويبعتها هنا، والمنظّم بيبعت الفيديو للموبايل
// على قد المشاهدة بدل ما ينزل كله بسرعة. مابيفكّش أي تشفير ومابيسجّلش أسماء المواقع.
//
// SIGHUP = يقرا السرعة والتشغيل/الإيقاف من الإعداد من غير قطع · SIGUSR1 = يصفّر العدّاد

import (
	"flag"
	"log"
	"os"
	"os/signal"
	"syscall"
	"time"
)

func main() {
	path := flag.String("config", "", "ملف الإعداد")
	statsPath := flag.String("stats", "", "ملف العدّاد (اختياري)")
	check := flag.Bool("check", false, "يفحص الإعداد ويخرج")
	allowPrivate := flag.Bool("allow-private", false, "للاختبار بس: يسمح بالاتصال بعناوين داخلية")
	flag.Parse()
	lg := log.New(os.Stderr, "shaper ", 0)

	cfg, err := loadConfig(*path)
	if err != nil {
		lg.Fatal("الإعداد غلط: ", err)
	}
	if *check {
		lg.Print("الإعداد سليم: ", cfg)
		return
	}
	s, err := newShaper(cfg, *allowPrivate)
	if err != nil {
		lg.Fatal(err)
	}
	lg.Print(cfg)
	save := func() {
		if *statsPath != "" {
			if err := s.writeStats(*statsPath); err != nil {
				lg.Print("العدّاد ماتكتبش: ", err)
			}
		}
	}
	save()

	sig := make(chan os.Signal, 4)
	signal.Notify(sig, syscall.SIGHUP, syscall.SIGUSR1, syscall.SIGINT, syscall.SIGTERM)
	tick := time.NewTicker(2 * time.Second)
	for {
		select {
		case <-tick.C:
		case g := <-sig:
			switch g {
			case syscall.SIGHUP:
				if cfg, err := loadConfig(*path); err != nil {
					lg.Print("الإعداد الجديد غلط — مكمّل بالقديم: ", err)
				} else if err := s.reload(cfg); err != nil {
					lg.Print(err)
				} else {
					lg.Print(cfg)
				}
			case syscall.SIGUSR1:
				s.zero()
			default:
				save()
				s.close()
				return
			}
		}
		save()
	}
}
