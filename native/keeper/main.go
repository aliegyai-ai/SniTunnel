package main

// keeper — «الجلسة الدائمة» (docs/keeper-design.md، problems.md #77).
//
//	keeper client -listen 127.0.0.1:1080 -server 127.0.0.1:7443 -via 127.0.0.1:10808[,127.0.0.1:10809]
//	keeper bond   -listen 127.0.0.1:1080 -fallback 127.0.0.1:1091   (الأوامر على stdin — bond_net.go)
//	keeper share  -port 8899   (الأوامر على stdin — share.go)
//	keeper direct -listen 127.0.0.1:1095 -dns 192.168.1.1   (direct.go)
//	keeper server -listen 127.0.0.1:7443 [-out 127.0.0.1:10900 | direct] [-ttl 15m]
//
// المرحلة ب: البرنامج والاختبار بس — مش جوه التطبيق ومش شغّال على الخادم.

import (
	"flag"
	"fmt"
	"io"
	"log"
	"os"
	"os/signal"
	"strings"
	"sync"
	"syscall"

	"snitunnel/keeper/quicmove"
	"snitunnel/witness"
)

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, "الاستخدام: keeper client|server [خيارات]")
		os.Exit(2)
	}
	lg := log.New(os.Stderr, "keeper ", log.LstdFlags)
	logf := func(f string, a ...any) { lg.Printf(f, a...) }
	switch os.Args[1] {
	case "witness": // «المحقّق» — بيتشغّل من مستكشف المسارات (net/Investigator.kt)
		witness.Main(os.Args[2:])
	case "move", "move-server": // تجربة «نقل الجلسة» (problems.md #175)
		quicmove.Main(os.Args[1] == "move-server", os.Args[2:])
	case "client":
		cfg := defaultClientConfig()
		fs := flag.NewFlagSet("client", flag.ExitOnError)
		fs.StringVar(&cfg.listen, "listen", "127.0.0.1:1080", "SOCKS5 اللي hev بيكلّمه")
		fs.StringVar(&cfg.server, "server", "127.0.0.1:7443", "عنوان keeper الخادم زي ما المحرّك بيشوفه")
		vias := fs.String("via", "", "SOCKS المحرّكات بالترتيب، مفصولة بفاصلة")
		fs.DurationVar(&cfg.pingEach, "ping", cfg.pingEach, "PING كل")
		fs.DurationVar(&cfg.deadIn, "dead", cfg.deadIn, "الحامل ميت لو مفيش رد المدة دي")
		fs.StringVar(&cfg.routeFile, "route", "", "ملف المسار: كل سطر «SOCKS المحرّك  عنوان keeper الخادم» (بيتقرا قبل كل حامل)")
		fs.DurationVar(&cfg.giveUp, "giveup", cfg.giveUp, "مفيش حامل المدة دي ← الاتصالات المستنية تتقفل")
		fs.BoolVar(&cfg.noQuic, "noquic", false, "يرمي UDP 443 (QUIC) فالتطبيقات ترجع لـ TCP المحمي")
		fs.IntVar(&cfg.dnsPort, "dnsport", cfg.dnsPort, "UDP للمنفذ ده بيعدّي جوه الجلسة كـ DNS على TCP")
		fs.Parse(os.Args[2:])
		for _, v := range strings.Split(*vias, ",") {
			if v = strings.TrimSpace(v); v != "" {
				cfg.vias = append(cfg.vias, v)
			}
		}
		if len(cfg.vias) == 0 && cfg.routeFile == "" {
			lg.Fatal("لازم -via أو -route")
		}
		cfg.logf = logf
		cfg.event = func(e string) { fmt.Fprintln(os.Stdout, e) } // سطور حالة للتطبيق
		c := newClient(cfg)
		if err := c.start(); err != nil {
			lg.Fatal(err)
		}
		logf("يعمل على %s (المسار: %v %s)", cfg.listen, cfg.vias, cfg.routeFile)
		fmt.Fprintln(os.Stdout, "READY")
		wait()
		c.close()
	case "bond": // 2.99.58: «التنزيل المتوازي» — الطرق بتيجي من التطبيق سطر سطر على stdin
		cfg := defaultBondConfig()
		fs := flag.NewFlagSet("bond", flag.ExitOnError)
		fs.StringVar(&cfg.listen, "listen", "127.0.0.1:1080", "SOCKS5 اللي hev بيكلّمه")
		fs.StringVar(&cfg.fallback, "fallback", "", "SOCKS للتوزيع العادي لما مفيش طريق متوازي")
		block := fs.String("block", "", "ملف نطاقات تتقفل في الموبايل (سطر لكل نطاق)")
		fs.BoolVar(&cfg.noQuic, "noquic", false, "والمتوازي شغّال: يرمي UDP 443 فالتطبيقات ترجع لـ TCP")
		fs.IntVar(&cfg.dnsPort, "dnsport", cfg.dnsPort, "UDP للمنفذ ده بيعدّي جوه الجلسة")
		fs.Parse(os.Args[2:])
		if *block != "" {
			cfg.block = readBlock(*block)
		}
		cfg.logf = logf
		var mu sync.Mutex
		cfg.event = func(e string) { mu.Lock(); fmt.Fprintln(os.Stdout, e); mu.Unlock() }
		c := newBondClient(cfg)
		if err := c.start(); err != nil {
			lg.Fatal(err)
		}
		cfg.event("READY")
		go func() { wait(); os.Exit(0) }()
		c.commands(os.Stdin) // stdin اتقفل = التطبيق مات
		c.close()
	case "share": // 2.99.62: «شارك النفق»
		fs := flag.NewFlagSet("share", flag.ExitOnError)
		port := fs.Int("port", 8899, "منفذ الوكيل على نقطة الاتصال")
		fs.Parse(os.Args[2:])
		shareMain(*port, logf)
	case "direct": // 2.99.64: مخرج مباشر لـ «منظّم الرفع»
		if err := directMain(os.Args[2:], logf); err != nil {
			lg.Fatal(err)
		}
		fmt.Fprintln(os.Stdout, "READY")
		go func() { wait(); os.Exit(0) }()
		io.Copy(io.Discard, os.Stdin) // stdin اتقفل = التطبيق مات
	case "server":
		cfg := defaultServerConfig()
		fs := flag.NewFlagSet("server", flag.ExitOnError)
		fs.StringVar(&cfg.listen, "listen", "127.0.0.1:7443", "بيسمع فين (من جوه الأنفاق بس) — أكتر من عنوان بفاصلة")
		fs.StringVar(&cfg.out, "out", cfg.out, "direct أو SOCKS محلي (Xray)")
		fs.DurationVar(&cfg.ttl, "ttl", cfg.ttl, "يمسك الجلسة قد إيه بعد ما الحامل يقع")
		fs.BoolVar(&cfg.allowPrivate, "allow-private", false, "للاختبار بس: يسمح بالاتصال بعناوين داخلية")
		fs.Parse(os.Args[2:])
		cfg.logf = logf
		sv := newServer(cfg)
		if err := sv.start(); err != nil {
			lg.Fatal(err)
		}
		logf("يعمل على %s ← %s (تُحفظ الجلسة %s)", cfg.listen, cfg.out, cfg.ttl)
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
