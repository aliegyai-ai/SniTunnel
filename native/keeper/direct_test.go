package main

import (
	"bytes"
	"encoding/binary"
	"io"
	"net"
	"net/netip"
	"testing"
	"time"
)

// خادم أسماء صغير: أي اسم ← 127.0.0.1
func fakeDNS(t *testing.T) string {
	pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { pc.Close() })
	go func() {
		b := make([]byte, 1500)
		for {
			n, from, err := pc.ReadFrom(b)
			if err != nil {
				return
			}
			i := 12
			for i < n && b[i] != 0 {
				i += int(b[i]) + 1
			}
			i += 5
			r := append([]byte(nil), b[:i]...)
			r[2], r[3] = 0x81, 0x80
			copy(r[6:12], []byte{0, 1, 0, 0, 0, 0})
			r = append(r, 0xc0, 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 127, 0, 0, 1)
			pc.WriteTo(r, from)
		}
	}()
	return pc.LocalAddr().String()
}

func startDirect(t *testing.T) *direct {
	d := newDirect("127.0.0.1:0", fakeDNS(t), "10.0.0.53", t.Logf)
	if err := d.start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(d.close)
	return d
}

func TestDirectTCP(t *testing.T) {
	ln, _ := net.Listen("tcp4", "127.0.0.1:0")
	defer ln.Close()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() { io.Copy(c, c); closeWrite(c) }()
		}
	}()
	_, port, _ := net.SplitHostPort(ln.Addr().String())
	d := startDirect(t)
	for _, host := range []string{"127.0.0.1", "echo.example"} {
		c, err := socksDial(d.ln.Addr().String(), net.JoinHostPort(host, port), 5*time.Second)
		if err != nil {
			t.Fatal(host, err)
		}
		want := bytes.Repeat([]byte("0123456789"), 300_000)
		go func() { c.Write(want); closeWrite(c) }()
		c.SetDeadline(time.Now().Add(10 * time.Second))
		if got, err := io.ReadAll(c); err != nil || !bytes.Equal(got, want) {
			t.Fatalf("%s: رجع %d من %d (%v)", host, len(got), len(want), err)
		}
		c.Close()
	}
	// مفيش حد بيسمع: لازم يقفل بسرعة
	c, err := socksDial(d.ln.Addr().String(), "127.0.0.1:1", 5*time.Second)
	if err == nil {
		c.SetDeadline(time.Now().Add(5 * time.Second))
		if _, err := c.Read(make([]byte, 1)); err == nil {
			t.Fatal("اتصال بمنفذ مقفول رجّع بيانات")
		}
	}
}

func TestDirectUDP(t *testing.T) {
	echo, _ := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	defer echo.Close()
	go func() {
		b := make([]byte, 2000)
		for {
			n, from, err := echo.ReadFromUDP(b)
			if err != nil {
				return
			}
			echo.WriteToUDP(b[:n], from)
		}
	}()
	port := uint16(echo.LocalAddr().(*net.UDPAddr).Port)
	d := startDirect(t)
	ctrl, relay, err := socksUDPAssociate(d.ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	c, _ := net.DialUDP("udp4", nil, relay)
	defer c.Close()
	ask := func(head, body []byte) []byte {
		c.Write(append(append([]byte(nil), head...), body...))
		c.SetReadDeadline(time.Now().Add(3 * time.Second))
		b := make([]byte, 2000)
		n, err := c.Read(b)
		if err != nil {
			t.Fatal(err)
		}
		if !bytes.HasPrefix(b[:n], head) {
			t.Fatalf("الرد رجع بعنوان تاني: %x بدل %x", b[:len(head)], head)
		}
		return b[len(head):n]
	}
	byIP := binary.BigEndian.AppendUint16([]byte{0, 0, 0, 1, 127, 0, 0, 1}, port)
	if got := ask(byIP, []byte("hi")); string(got) != "hi" {
		t.Fatalf("%q", got)
	}
	name := "echo.example"
	byName := binary.BigEndian.AppendUint16(append([]byte{0, 0, 0, 3, byte(len(name))}, name...), port)
	if got := ask(byName, []byte("yo")); string(got) != "yo" {
		t.Fatalf("%q", got)
	}
	// سؤال DNS للخادم الوهمي بيروح لخادم الشبكة، والرد بيرجع باسم الوهمي
	q := []byte{1, 2, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, 'a', 2, 'e', 'g', 0, 0, 1, 0, 1}
	r := ask([]byte{0, 0, 0, 1, 10, 0, 0, 53, 0, 53}, q)
	if a, _ := netip.AddrFromSlice(r[len(r)-4:]); a.String() != "127.0.0.1" {
		t.Fatalf("DNS: %x", r)
	}
	// قفل التحكم بيقفل المقبس
	ctrl.Close()
	time.Sleep(200 * time.Millisecond)
	c.Write(append(append([]byte(nil), byIP...), 'x'))
	c.SetReadDeadline(time.Now().Add(400 * time.Millisecond))
	if _, err := c.Read(make([]byte, 100)); err == nil {
		t.Fatal("المقبس فضل شغّال بعد قفل التحكم")
	}
}
