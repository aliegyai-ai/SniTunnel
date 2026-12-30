// Package quicmove — تجربة «نقل الجلسة» (problems.md #175): اتصال QUIC بيتفتح من جوه الجلسة 1، وبعدين بيتنقل للطريق المباشر
// (RFC 9000 §9). السؤال الوحيد: الشبكة بتعدّي اتصال QUIC ماشافتش مصافحته ولا لأ؟ تجربة بس، مش نفق.
package quicmove

import (
	"bufio"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net"
	"strconv"
	"strings"
	"time"

	"github.com/quic-go/quic-go"
)

const (
	prefix  = "snmove1."
	maxAsk  = 20 << 20 // أكبر طلب واحد
	maxConn = 80 << 20 // كل اللي اتصال واحد ياخده
)

// Code — كل اللي الموبايل محتاجه، في سطر واحد بيتنسخ من الخادم
type Code struct {
	Host string `json:"h"`
	Port int    `json:"p"`
	Key  string `json:"k"`
	Pin  string `json:"c"` // sha256 للشهادة
}

func (c Code) String() string {
	b, _ := json.Marshal(c)
	return prefix + base64.RawURLEncoding.EncodeToString(b)
}

func ParseCode(s string) (c Code, err error) {
	s = strings.TrimSpace(s)
	if !strings.HasPrefix(s, prefix) {
		return c, errors.New("bad code")
	}
	b, err := base64.RawURLEncoding.DecodeString(s[len(prefix):])
	if err != nil {
		return c, err
	}
	if err = json.Unmarshal(b, &c); err != nil {
		return c, err
	}
	if net.ParseIP(c.Host) == nil || c.Port < 1 || c.Port > 65535 || c.Key == "" || len(c.Pin) != 64 {
		return c, errors.New("bad code")
	}
	return c, nil
}

func (c Code) addr() string { return net.JoinHostPort(c.Host, strconv.Itoa(c.Port)) }

// سطر JSON واحد لكل طلب، على stream لوحده
type ask struct {
	Key string `json:"k"`
	Cmd string `json:"cmd"` // info | down | up
	N   int    `json:"n"`
}

func readLine(r io.Reader) (string, *bufio.Reader, error) {
	br := bufio.NewReaderSize(r, 4096)
	b, err := br.ReadSlice('\n')
	return strings.TrimSpace(string(b)), br, err
}

func quicConf() *quic.Config {
	return &quic.Config{MaxIdleTimeout: 30 * time.Second, KeepAlivePeriod: 5 * time.Second, HandshakeIdleTimeout: 8 * time.Second,
		InitialPacketSize: 1200, DisablePathMTUDiscovery: true} // 1200: يعدّي جوه أي نفق
}
