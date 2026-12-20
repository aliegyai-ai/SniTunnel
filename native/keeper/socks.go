package main

// SOCKS5 بأقل شكل: سيرفر (اللي hev بيكلّمه على الموبايل) + عميل (الحامل عبر المحرّك،
// وطلوع الخادم للنت عبر SOCKS بتاع Xray المحلي عشان قواعد WARP والتوجيه تفضل زي ما هي).

import (
	"bufio"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"strconv"
	"time"
)

func isEOF(err error) bool { return errors.Is(err, io.EOF) }

func closeWrite(c net.Conn) {
	if cw, ok := c.(interface{ CloseWrite() error }); ok {
		cw.CloseWrite()
		return
	}
	c.Close()
}

// socksAccept: يقرا طلب CONNECT ويرجّع "host:port". الرد بالنجاح بيتبعت على طول (من غير
// ما نستنى الخادم) عشان مانزوّدش رحلة ذهاب وعودة على كل اتصال — لو الموقع رفض، RESET بيقفله.
func socksAccept(c net.Conn) (string, *bufio.Reader, error) {
	c.SetDeadline(time.Now().Add(15 * time.Second))
	defer c.SetDeadline(time.Time{})
	br := bufio.NewReader(c)
	h := make([]byte, 2)
	if _, err := io.ReadFull(br, h); err != nil {
		return "", nil, err
	}
	if h[0] != 5 {
		return "", nil, errors.New("مش SOCKS5")
	}
	if _, err := io.ReadFull(br, make([]byte, h[1])); err != nil {
		return "", nil, err
	}
	if _, err := c.Write([]byte{5, 0}); err != nil {
		return "", nil, err
	}
	req := make([]byte, 4)
	if _, err := io.ReadFull(br, req); err != nil {
		return "", nil, err
	}
	host, err := readAddr(br, req[3])
	if err != nil {
		return "", nil, err
	}
	pb := make([]byte, 2)
	if _, err := io.ReadFull(br, pb); err != nil {
		return "", nil, err
	}
	if req[1] != 1 { // CONNECT بس — UDP في المرحلة ج
		c.Write([]byte{5, 7, 0, 1, 0, 0, 0, 0, 0, 0})
		return "", nil, errors.New("أمر SOCKS مش مدعوم")
	}
	if _, err := c.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0}); err != nil {
		return "", nil, err
	}
	return net.JoinHostPort(host, strconv.Itoa(int(binary.BigEndian.Uint16(pb)))), br, nil
}

func readAddr(r io.Reader, atyp byte) (string, error) {
	switch atyp {
	case 1:
		b := make([]byte, 4)
		if _, err := io.ReadFull(r, b); err != nil {
			return "", err
		}
		return net.IP(b).String(), nil
	case 4:
		b := make([]byte, 16)
		if _, err := io.ReadFull(r, b); err != nil {
			return "", err
		}
		return net.IP(b).String(), nil
	case 3:
		l := make([]byte, 1)
		if _, err := io.ReadFull(r, l); err != nil {
			return "", err
		}
		b := make([]byte, l[0])
		if _, err := io.ReadFull(r, b); err != nil {
			return "", err
		}
		return string(b), nil
	}
	return "", errors.New("نوع عنوان SOCKS غلط")
}

// socksDial: اتصال بـ target عن طريق SOCKS5 على proxy (من غير اسم وكلمة سر)
func socksDial(proxy, target string, timeout time.Duration) (net.Conn, error) {
	c, err := net.DialTimeout("tcp", proxy, timeout)
	if err != nil {
		return nil, err
	}
	c.SetDeadline(time.Now().Add(timeout))
	fail := func(e error) (net.Conn, error) { c.Close(); return nil, e }
	host, ps, err := net.SplitHostPort(target)
	if err != nil {
		return fail(err)
	}
	port, err := strconv.Atoi(ps)
	if err != nil {
		return fail(err)
	}
	req := []byte{5, 1, 0, 5, 1, 0}
	if ip := net.ParseIP(host); ip != nil && ip.To4() != nil {
		req = append(req, 1)
		req = append(req, ip.To4()...)
	} else if ip != nil {
		req = append(req, 4)
		req = append(req, ip.To16()...)
	} else {
		if len(host) > 255 {
			return fail(errors.New("اسم طويل"))
		}
		req = append(req, 3, byte(len(host)))
		req = append(req, host...)
	}
	req = binary.BigEndian.AppendUint16(req, uint16(port))
	if _, err := c.Write(req); err != nil {
		return fail(err)
	}
	resp := make([]byte, 2)
	if _, err := io.ReadFull(c, resp); err != nil || resp[1] != 0 {
		return fail(errors.New("SOCKS رفض طريقة الدخول"))
	}
	h := make([]byte, 4)
	if _, err := io.ReadFull(c, h); err != nil {
		return fail(err)
	}
	if h[1] != 0 {
		return fail(errors.New("SOCKS رفض الاتصال (كود " + strconv.Itoa(int(h[1])) + ")"))
	}
	if _, err := readAddr(c, h[3]); err != nil {
		return fail(err)
	}
	if _, err := io.ReadFull(c, make([]byte, 2)); err != nil {
		return fail(err)
	}
	c.SetDeadline(time.Time{})
	return c, nil
}
