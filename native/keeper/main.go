package main

// keeper — «الجلسة الدائمة» (docs/keeper-design.md، problems.md #77).
//
//	keeper client -listen 127.0.0.1:1080 -server 127.0.0.1:7443 -via 127.0.0.1:10808[,127.0.0.1:10809]
//	keeper server -listen 127.0.0.1:7443 [-out 127.0.0.1:10900 | direct] [-ttl 15m]
//
// المرحلة ب: البرنامج والاختبار بس — مش جوه التطبيق ومش شغّال على الخادم.

import (
	"flag"
	"fmt"
	"log"
	"os"
	"os/signal"
	"strings"
	"syscall"
)

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, "الاستخدام: keeper client|server [خيارات]")
		os.Exit(2)
	}
	lg := log.New(os.Stderr, "keeper ", log.LstdFlags)
	logf := func(f string, a ...any) { lg.Printf(f, a...) }
	switch os.Args[1] {
	case "client":
		cfg := defaultClientConfig()
		fs := flag.NewFlagSet("client", flag.ExitOnError)
		fs.StringVar(&cfg.listen, "listen", "127.0.0.1:1080", "SOCKS5 اللي hev بيكلّمه")
		fs.StringVar(&cfg.server, "server", "127.0.0.1:7443", "عنوان keeper الخادم زي ما المحرّك بيشوفه")
		vias := fs.String("via", "", "SOCKS المحرّكات بالترتيب، مفصولة بفاصلة")
		fs.DurationVar(&cfg.pingEach, "ping", cfg.pingEach, "PING كل")
		fs.DurationVar(&cfg.deadIn, "dead", cfg.deadIn, "الحامل ميت لو مفيش رد المدة دي")
		fs.Parse(os.Args[2:])
		for _, v := range strings.Split(*vias, ",") {
			if v = strings.TrimSpace(v); v != "" {
				cfg.vias = append(cfg.vias, v)
			}
		}
		if len(cfg.vias) == 0 {
			lg.Fatal("لازم -via")
		}
		cfg.logf = logf
		c := newClient(cfg)
		if err := c.start(); err != nil {
			lg.Fatal(err)
		}
		logf("شغّال على %s ← %s عبر %v", cfg.listen, cfg.server, cfg.vias)
		wait()
		c.close()
	case "server":
		cfg := defaultServerConfig()
		fs := flag.NewFlagSet("server", flag.ExitOnError)
		fs.StringVar(&cfg.listen, "listen", "127.0.0.1:7443", "بيسمع فين (من جوه الأنفاق بس)")
		fs.StringVar(&cfg.out, "out", cfg.out, "direct أو SOCKS محلي (Xray)")
		fs.DurationVar(&cfg.ttl, "ttl", cfg.ttl, "يمسك الجلسة قد إيه بعد ما الحامل يقع")
		fs.Parse(os.Args[2:])
		cfg.logf = logf
		sv := newServer(cfg)
		if err := sv.start(); err != nil {
			lg.Fatal(err)
		}
		logf("شغّال على %s ← %s (الجلسة بتستنى %s)", cfg.listen, cfg.out, cfg.ttl)
		wait()
		sv.close()
	default:
		fmt.Fprintln(os.Stderr, "الاستخدام: keeper client|server [خيارات]")
		os.Exit(2)
	}
}

func wait() {
	ch := make(chan os.Signal, 1)
	signal.Notify(ch, syscall.SIGINT, syscall.SIGTERM)
	<-ch
}
