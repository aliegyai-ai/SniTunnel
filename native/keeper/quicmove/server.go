package quicmove

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"math/big"
	"net"
	"sync/atomic"
	"time"

	"github.com/quic-go/quic-go"
)

// Server بيرد على التجربة وبس: مفيش أي اتصال بيخرج منه لأي مكان، ومن غير المفتاح بيقفل على طول
type Server struct {
	Code Code
	ln   *quic.Listener
	tr   *quic.Transport
	left atomic.Int64 // سقف كل البيانات طول عمره
}

func NewServer(pc net.PacketConn, host string, port int, total int64) (*Server, error) {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, err
	}
	t := &x509.Certificate{SerialNumber: big.NewInt(time.Now().UnixNano()), Subject: pkix.Name{CommonName: "localhost"},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(30 * 24 * time.Hour)}
	der, err := x509.CreateCertificate(rand.Reader, t, t, &key.PublicKey, key)
	if err != nil {
		return nil, err
	}
	sum := sha256.Sum256(der)
	var k [16]byte
	if _, err = rand.Read(k[:]); err != nil {
		return nil, err
	}
	s := &Server{Code: Code{Host: host, Port: port, Key: hex.EncodeToString(k[:]), Pin: hex.EncodeToString(sum[:])}, tr: &quic.Transport{Conn: pc}}
	s.left.Store(total)
	c := quicConf()
	c.MaxIncomingStreams = 8
	s.ln, err = s.tr.Listen(&tls.Config{Certificates: []tls.Certificate{{Certificate: [][]byte{der}, PrivateKey: key}}, NextProtos: []string{"h3"}, MinVersion: tls.VersionTLS13}, c)
	return s, err
}

func (s *Server) Serve(ctx context.Context) error {
	for {
		c, err := s.ln.Accept(ctx)
		if err != nil {
			return err
		}
		go s.conn(c)
	}
}

func (s *Server) Close() { s.ln.Close(); s.tr.Close() }

func (s *Server) conn(c *quic.Conn) {
	var used atomic.Int64
	// من غير طلب صحيح في 10 ثواني يتقفل
	ok := make(chan struct{}, 1)
	go func() {
		select {
		case <-ok:
		case <-c.Context().Done():
		case <-time.After(10 * time.Second):
			c.CloseWithError(1, "")
		}
	}()
	for {
		st, err := c.AcceptStream(c.Context())
		if err != nil {
			return
		}
		go func() {
			defer st.Close()
			st.SetDeadline(time.Now().Add(40 * time.Second))
			line, br, err := readLine(st)
			var a ask
			if err != nil || json.Unmarshal([]byte(line), &a) != nil || subtle.ConstantTimeCompare([]byte(a.Key), []byte(s.Code.Key)) != 1 || a.N < 0 || a.N > maxAsk {
				c.CloseWithError(1, "")
				return
			}
			select {
			case ok <- struct{}{}:
			default:
			}
			if used.Add(int64(a.N)) > maxConn || s.left.Add(-int64(a.N)) < 0 {
				c.CloseWithError(2, "")
				return
			}
			switch a.Cmd {
			case "info": // الموبايل بيقارن قبل النقل وبعده بس، ومابيعرضش العنوان
				h := sha256.Sum256([]byte(s.Code.Key + c.RemoteAddr().String()))
				fmt.Fprintf(st, "%x\n", h[:8])
			case "down":
				buf := make([]byte, 16<<10)
				rand.Read(buf)
				for n := a.N; n > 0; {
					w, err := st.Write(buf[:min(n, len(buf))])
					if err != nil {
						return
					}
					n -= w
				}
			case "up":
				buf := make([]byte, 16<<10)
				got := 0
				for got < a.N {
					n, err := br.Read(buf)
					got += n
					if err != nil {
						break
					}
				}
				fmt.Fprintf(st, "%d\n", got)
			}
		}()
	}
}
