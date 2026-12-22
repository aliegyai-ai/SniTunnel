package main

import (
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"strconv"
	"syscall"
	"time"
)

var (
	errSocks   = errors.New("طلب SOCKS مش مدعوم")
	errPrivate = errors.New("عنوان داخلي ممنوع")
	cgnat      = netip.MustParsePrefix("100.64.0.0/10")
)

const (
	repOK      = 0
	repFail    = 1
	repRefused = 2 // ممنوع بالقواعد
	repBadCmd  = 7
)

// socksAccept: SOCKS5 من غير كلمة مرور، CONNECT بس. (بيسمع على 127.0.0.1 واللي بيكلّمه Xray)
func socksAccept(c net.Conn) (string, error) {
	b := make([]byte, 256)
	if _, err := io.ReadFull(c, b[:2]); err != nil {
		return "", err
	}
	if b[0] != 5 {
		return "", errSocks
	}
	if _, err := io.ReadFull(c, b[:b[1]]); err != nil {
		return "", err
	}
	if _, err := c.Write([]byte{5, 0}); err != nil {
		return "", err
	}
	if _, err := io.ReadFull(c, b[:4]); err != nil {
		return "", err
	}
	if b[0] != 5 || b[1] != 1 {
		socksReply(c, repBadCmd)
		return "", errSocks
	}
	var host string
	switch b[3] {
	case 1, 4:
		n := net.IPv4len
		if b[3] == 4 {
			n = net.IPv6len
		}
		if _, err := io.ReadFull(c, b[:n]); err != nil {
			return "", err
		}
		host = net.IP(b[:n]).String()
	case 3:
		if _, err := io.ReadFull(c, b[:1]); err != nil {
			return "", err
		}
		n := int(b[0])
		if _, err := io.ReadFull(c, b[:n]); err != nil {
			return "", err
		}
		host = string(b[:n])
	default:
		return "", errSocks
	}
	if _, err := io.ReadFull(c, b[:2]); err != nil {
		return "", err
	}
	return net.JoinHostPort(host, strconv.Itoa(int(binary.BigEndian.Uint16(b)))), nil
}

func socksReply(c net.Conn, code byte) {
	c.Write([]byte{5, code, 0, 1, 0, 0, 0, 0, 0, 0})
}

func isPrivate(ip netip.Addr) bool {
	ip = ip.Unmap()
	return !ip.IsValid() || ip.IsLoopback() || ip.IsPrivate() || ip.IsUnspecified() ||
		ip.IsLinkLocalUnicast() || ip.IsMulticast() || cgnat.Contains(ip)
}

// newDialer: الفحص على العنوان الحقيقي بعد ما الاسم يتحل وقبل الاتصال — فاسم بيشاور على عنوان داخلي بيترفض كمان
func newDialer(allowPrivate bool) *net.Dialer {
	d := &net.Dialer{Timeout: 10 * time.Second}
	if !allowPrivate {
		d.Control = func(_, addr string, _ syscall.RawConn) error {
			ap, err := netip.ParseAddrPort(addr)
			if err != nil || isPrivate(ap.Addr()) {
				return errPrivate
			}
			return nil
		}
	}
	return d
}
