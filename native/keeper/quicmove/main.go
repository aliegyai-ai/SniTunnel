package quicmove

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"net"
	"os"
	"os/signal"
	"sync"
	"syscall"
	"time"
)

// Main — keeper move … على الموبايل، وkeeper move-server … على الخادم (server/move-test.sh)
func Main(server bool, args []string) {
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	fail := func(err error) { fmt.Fprintln(os.Stderr, "move:", err); os.Exit(1) }
	if server {
		fs := flag.NewFlagSet("move-server", flag.ExitOnError)
		host := fs.String("host", "", "عنوان الخادم زي ما الموبايل بيشوفه")
		port := fs.Int("port", 0, "منفذ UDP")
		life := fs.Duration("for", 6*time.Hour, "يقفل لوحده بعد")
		file := fs.String("code", "", "يكتب الكود في الملف ده (صلاحية 600)")
		fs.Parse(args)
		if net.ParseIP(*host) == nil || *port == 0 {
			fail(fmt.Errorf("-host -port"))
		}
		pc, err := net.ListenPacket("udp", fmt.Sprintf(":%d", *port))
		if err != nil {
			fail(err)
		}
		s, err := NewServer(pc, *host, *port, 2<<30)
		if err != nil {
			fail(err)
		}
		if *file != "" {
			if err = os.WriteFile(*file, []byte(s.Code.String()+"\n"), 0600); err != nil {
				fail(err)
			}
		} else {
			fmt.Println(s.Code)
		}
		c, cancel := context.WithTimeout(ctx, *life)
		defer cancel()
		s.Serve(c)
		s.Close()
		return
	}
	fs := flag.NewFlagSet("move", flag.ExitOnError)
	via := fs.String("via", "", "SOCKS5 بتاع الجلسة 1")
	nm := fs.String("names", "", "أسماء المقارنة بفاصلة")
	mb := fs.Int("mb", 5, "ميجا للتنزيل")
	fs.Parse(args)
	// الكود من stdin مش من سطر الأوامر: فيه مفتاح
	var line string
	fmt.Fscanln(os.Stdin, &line)
	code, err := ParseCode(line)
	if err != nil {
		fail(err)
	}
	var mu sync.Mutex
	c, cancel := context.WithTimeout(ctx, 3*time.Minute)
	defer cancel()
	Run(c, code, Options{Via: *via, Names: names(*nm), Down: min(max(*mb, 1), 20) << 20, Up: 1 << 20, Hold: 20 * time.Second, Expect: 7 * time.Second}, func(e Event) {
		mu.Lock()
		defer mu.Unlock()
		b, _ := json.Marshal(e)
		fmt.Println(string(b))
	})
	fmt.Println(`{"e":"end"}`)
}
