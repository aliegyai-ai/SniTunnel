package main

// keeper direct — مخرج مباشر من غير نفق (2.99.64، problems.md #126). «منظّم الرفع» بيحتاجه في حالتين:
//   - وقت بحث مستكشف المسارات (مفيش نفق): التطبيقات بتعدّي من هنا لنفس شبكتها، والرفع بيتنظّم في hev قبل ما يوصل.
//   - تطبيق «خارج التمويه» بيرفع كتير وإنت متصل: يفضل يخرج بعنوانه الحقيقي، ورفعه بس هو اللي بيتنظّم.
//
//	keeper direct -listen 127.0.0.1:1095 -dns 192.168.1.1,1.1.1.1 [-vdns 10.0.0.53]
//
// التطبيق نفسه (والبرنامج ده معاه) مستثنى من الـ VPN، فالاتصالات من هنا بتخرج على الشبكة على طول. -dns = خوادم الشبكة نفسها:
// أي سؤال DNS لعنوان -vdns بيروحلها، والأسماء بتتحل منها.

import (
	"bufio"
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"
	"time"
)

type direct struct {
	listen string
	dns    []string // ip:port
	vdns   string
	idle   time.Duration
	udpTTL time.Duration
	logf   func(string, ...any)
	res    *net.Resolver
	turn   atomic.Uint32
	ln     net.Listener
}

// smallBufListen: مخزن استقبال صغير — الرفع المنظّم مايتكوّمش هنا، والتطبيق اللي بيرفع يحس بالسرعة الحقيقية على طول
func smallBufListen(addr string) (net.Listener, error) {
	lc := net.ListenConfig{Control: func(_, _ string, c syscall.RawConn) error {
		return c.Control(func(fd uintptr) { syscall.SetsockoptInt(int(fd), syscall.SOL_SOCKET, syscall.SO_RCVBUF, 32<<10) })
	}}
	return lc.Listen(context.Background(), "tcp", addr)
}

func newDirect(listen, dnsCSV, vdns string, logf func(string, ...any)) *direct {
	d := &direct{listen: listen, vdns: vdns, idle: 10 * time.Minute, udpTTL: 90 * time.Second, logf: logf}
	for _, s := range strings.Split(dnsCSV, ",") {
		if s = strings.TrimSpace(s); s == "" {
			continue
		}
		if _, _, err := net.SplitHostPort(s); err != nil {
			s = net.JoinHostPort(s, "53")
		}
		d.dns = append(d.dns, s)
	}
	if len(d.dns) == 0 {
		d.dns = []string{"1.1.1.1:53", "8.8.8.8:53"}
	}
	// أندرويد مفيهوش resolv.conf، فبنحدد الخوادم بإيدينا. كل محاولة على اللي بعده
	d.res = &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
		return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, network, d.dns[int(d.turn.Add(1)-1)%len(d.dns)])
	}}
	return d
}

func (d *direct) start() error {
	ln, err := smallBufListen(d.listen)
	if err != nil {
		return err
	}
	d.ln = ln
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				if errors.Is(err, net.ErrClosed) {
					return
				}
				time.Sleep(50 * time.Millisecond) // زي EMFILE
				continue
			}
			go d.handle(c)
		}
	}()
	return nil
}

func (d *direct) close() { d.ln.Close() }

func (d *direct) handle(c net.Conn) {
	defer c.Close()
	target, br, cmd, err := socksAcceptCmd(c, true)
	if err != nil {
		return
	}
	if cmd == cmdUDPAssociate {
		d.udp(c, br)
		return
	}
	host, port, err := net.SplitHostPort(target)
	if err != nil {
		return
	}
	if host == d.vdns && port == "53" {
		target = d.dns[0]
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	t, err := (&net.Dialer{Resolver: d.res}).DialContext(ctx, "tcp4", target)
	cancel()
	if err != nil {
		return
	}
	defer t.Close()
	(&share{idle: d.idle}).splice(c, br, t)
}

func (d *direct) lookup(host string) (netip.Addr, error) {
	if ip, err := netip.ParseAddr(host); err == nil {
		return ip.Unmap(), nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	ips, err := d.res.LookupNetIP(ctx, "ip4", host)
	if err != nil || len(ips) == 0 {
		return netip.Addr{}, errors.New("الاسم مش موجود")
	}
	return ips[0].Unmap(), nil
}

// udp: مقبس واحد لكل اتصال UDP من التطبيق (زي ما كان هيخرج من غيرنا — المكالمات محتاجة نفس المنفذ لكل الوجهات)
func (d *direct) udp(lc net.Conn, br *bufio.Reader) {
	in, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		lc.Write([]byte{5, 1, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer in.Close()
	out, err := net.ListenUDP("udp4", nil)
	if err != nil {
		lc.Write([]byte{5, 1, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer out.Close()
	rep := []byte{5, 0, 0, 1, 127, 0, 0, 1, 0, 0}
	binary.BigEndian.PutUint16(rep[8:], uint16(in.LocalAddr().(*net.UDPAddr).Port))
	if _, err := lc.Write(rep); err != nil {
		return
	}
	go func() { // hev قفل التحكم ← خلص
		io.Copy(io.Discard, br)
		in.Close()
		out.Close()
	}()

	var app atomic.Pointer[netip.AddrPort]
	// الرد لازم يرجع بنفس العنوان اللي التطبيق بعتله (الاسم أو خادم DNS الوهمي)
	heads := map[netip.AddrPort][]byte{}
	type back struct {
		from netip.AddrPort
		head []byte
	}
	learn := make(chan back, 64)
	go func() {
		defer in.Close()
		buf := make([]byte, 64<<10)
		for {
			out.SetReadDeadline(time.Now().Add(d.udpTTL))
			n, from, err := out.ReadFromUDPAddrPort(buf[300:])
			if err != nil {
				return
			}
			for more := true; more; {
				select {
				case b := <-learn:
					heads[b.from] = b.head
				default:
					more = false
				}
			}
			from = netip.AddrPortFrom(from.Addr().Unmap(), from.Port())
			h := heads[from]
			if h == nil {
				a := from.Addr().As4()
				h = binary.BigEndian.AppendUint16(append([]byte{0, 0, 0, 1}, a[:]...), from.Port())
			}
			to := app.Load()
			if to == nil {
				continue
			}
			copy(buf[300-len(h):], h)
			in.WriteToUDPAddrPort(buf[300-len(h):300+n], *to)
		}
	}()

	names := map[string]netip.AddrPort{}
	buf := make([]byte, 64<<10)
	for {
		n, from, err := in.ReadFromUDPAddrPort(buf)
		if err != nil {
			return
		}
		app.Store(&from)
		host, port, hl, err := parseUDPHeader(buf[:n])
		if err != nil || hl > 300 {
			continue
		}
		key := string(buf[3:hl])
		to, ok := names[key]
		if !ok {
			if host == d.vdns && port == 53 {
				to, err = netip.ParseAddrPort(d.dns[0])
			} else {
				var ip netip.Addr
				ip, err = d.lookup(host)
				to = netip.AddrPortFrom(ip, uint16(port))
			}
			if err != nil {
				continue
			}
			names[key] = to
			select {
			case learn <- back{to, append([]byte{0, 0, 0}, buf[3:hl]...)}:
			default:
			}
		}
		out.SetReadDeadline(time.Now().Add(d.udpTTL))
		out.WriteToUDPAddrPort(buf[hl:n], to)
	}
}

func directMain(args []string, logf func(string, ...any)) error {
	get := func(k, def string) string {
		for i, a := range args {
			if a == k && i+1 < len(args) {
				return args[i+1]
			}
		}
		return def
	}
	d := newDirect(get("-listen", "127.0.0.1:1095"), get("-dns", ""), get("-vdns", ""), logf)
	if err := d.start(); err != nil {
		return err
	}
	logf("مخرج مباشر على %s (%s خوادم أسماء)", d.listen, strconv.Itoa(len(d.dns)))
	return nil
}
