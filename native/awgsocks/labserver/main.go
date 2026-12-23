// خادم AmneziaWG صغير لمعمل «التوأم» بس (.github/scripts/twin_lab.py) — مش جزء من التطبيق ولا الخادم الحقيقي.
// نفس مكتبة المحرّك اللي في التطبيق، وجواه HTTP على 10.66.0.1:8000 بيقرا اللي اترفع ويرد بنفس الحجم (أو ?n=)، وDNS على 53
// بيرد على أي سؤال بنفس حجمه (عشان «قياس الشكل» في shapes.go).
//
//	labserver <ملف UAPI>
package main

import (
	"fmt"
	"io"
	"net/http"
	"net/netip"
	"os"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

func must(err error) {
	if err != nil {
		fmt.Fprintln(os.Stderr, "FATAL", err)
		os.Exit(1)
	}
}

func main() {
	conf, err := os.ReadFile(os.Args[1])
	must(err)
	tun, tnet, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.66.0.1")}, nil, 1280)
	must(err)
	dev := device.NewDevice(tun, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, ""))
	must(dev.IpcSet(string(conf)))
	must(dev.Up())
	dns, err := tnet.ListenUDPAddrPort(netip.MustParseAddrPort("10.66.0.1:53"))
	must(err)
	go func() {
		b := make([]byte, 4096)
		for {
			n, from, err := dns.ReadFrom(b)
			if err == nil && n > 12 {
				b[2] |= 0x80 // رد
				dns.WriteTo(b[:n], from)
			}
		}
	}()
	l, err := tnet.ListenTCPAddrPort(netip.MustParseAddrPort("10.66.0.1:8000"))
	must(err)
	must(http.Serve(l, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		n, err := io.Copy(io.Discard, r.Body)
		if err != nil {
			return
		}
		if n == 0 {
			fmt.Sscan(r.URL.Query().Get("n"), &n)
		}
		w.Write(make([]byte, n))
	})))
}
