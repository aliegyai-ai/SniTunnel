package main

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"os/signal"
	"syscall"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
	"golang.org/x/sys/unix"
)

func quietLog() *log.Logger { return log.New(io.Discard, "", 0) }

// dnsUDP: الرد لازم يطلع من نفس العنوان اللي اتسأل (العناوين كلها محلية هنا)
func (w *world) dnsUDP(u *net.UDPConn) {
	rc, err := u.SyscallConn()
	must(err)
	rc.Control(func(fd uintptr) { must(unix.SetsockoptInt(int(fd), unix.IPPROTO_IP, unix.IP_PKTINFO, 1)) })
	buf, oob := make([]byte, 4096), make([]byte, 128)
	for {
		n, on, _, from, err := u.ReadMsgUDP(buf, oob)
		if err != nil {
			continue
		}
		var cm []byte
		if m, err := unix.ParseSocketControlMessage(oob[:on]); err == nil && len(m) > 0 && len(m[0].Data) >= 12 {
			i := &unix.Inet4Pktinfo{Spec_dst: [4]byte(m[0].Data[8:12])}
			cm = unix.PktInfo4(i)
		}
		if r := w.dns(bytes.Clone(buf[:n])); r != nil {
			u.WriteMsgUDP(r, cm, from)
		}
	}
}

// runAwg: خادم AmneziaWG حقيقي على TUN في الكيرنل (زي server/awg-setup.sh)
func runAwg(path string) {
	b, err := os.ReadFile(path)
	must(err)
	t, err := tun.CreateTUN("awg0", 1280)
	must(err)
	d := device.NewDevice(t, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, "awg "))
	must(d.IpcSet(string(b)))
	must(d.Up())
	fmt.Println("ready")
	x, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, syscall.SIGINT)
	defer stop()
	<-x.Done()
	d.Close()
}
