// Package witness — «المحقّق» (الموبايل) و«الشاهد» (الخادم). problems.md #100، docs/investigator-design.md
//
//	الخادم:   witness serve -keys <ملف> · witness status · witness report <جلسة> · witness keys <ملفات إعداد…>
//	الموبايل: نفس الأوامر جوه libkeeper.so (keeper witness probe …) — برنامج واحد بدل اتنين، فحجم التطبيق مايزيدش
//	          probe … · judge -state <ملف> <رد الخادم>
package witness

import (
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"strings"
	"time"
)

const sockPath = "/run/snitunnel-witness/sock"

func die(f string, a ...any) { fmt.Fprintf(os.Stderr, f+"\n", a...); os.Exit(1) }

type state struct {
	SID   string `json:"sid"`
	Start int64  `json:"start"`
	Obs   []raw  `json:"obs"`
	Cal   bool   `json:"cal"`
}
type result struct {
	verdict
	Seen    bool    `json:"seen"`              // الشاهد رد على الموبايل
	Pending bool    `json:"pending,omitempty"` // محتاج تقرير الخادم
	SID     string  `json:"sid,omitempty"`
	KB      float64 `json:"kb"`
	Sec     float64 `json:"sec"`
	Done    string  `json:"done,omitempty"` // التجارب بالترتيب
	Facts   string  `json:"facts,omitempty"`
}

func show(ev []seen) (done, facts string) {
	for _, o := range ev {
		done += o.p.id + " "
		facts += o.p.id + ":"
		for _, x := range o.f {
			facts += string("-?+"[x+1])
		}
		facts += " "
	}
	return strings.TrimSpace(done), strings.TrimSpace(facts)
}

func out(v any) { json.NewEncoder(os.Stdout).Encode(v) }

// Main بينفّذ أمر واحد (args من غير اسم البرنامج)
func Main(args []string) {
	if len(args) < 1 {
		die("witness serve|status|report|keys|probe|judge")
	}
	cmd := args[0]
	fs := flag.NewFlagSet(cmd, flag.ExitOnError)
	sock := fs.String("sock", sockPath, "")
	keyFile := fs.String("keys", "", "")
	stateFile := fs.String("state", "", "")
	hello := fs.Bool("hello", false, "الشاهد موجود؟ وبس")
	var t target
	fs.StringVar(&t.IP, "ip", "", "")
	fs.IntVar(&t.TLS, "tls", 443, "")
	fs.IntVar(&t.AltTLS, "tls-alt", 5228, "")
	fs.IntVar(&t.UDP, "udp", 443, "")
	fs.IntVar(&t.AltUDP, "udp-alt", 51443, "")
	fs.StringVar(&t.Ours, "name", "www.youtube.com", "")
	fs.StringVar(&t.Other, "other", "www.microsoft.com", "")
	fs.StringVar(&t.Quic, "quic", "www.youtube.com", "")
	fs.StringVar(&t.Control, "control", "", "")
	fs.Parse(args[1:])

	switch cmd {
	case "keys", "serve", "status", "report":
		serverCmd(cmd, *keyFile, *sock, fs.Args())
	case "probe":
		secret := os.Getenv("WITNESS_SECRET")
		if !goodSecret(secret) || t.IP == "" {
			die("missing secret or ip")
		}
		start := time.Now()
		p := newPhone(t, deriveKey(secret))
		r := result{SID: hex.EncodeToString(p.sid[:])}
		if *hello {
			for _, id := range []string{"U3", "U4", "U3"} {
				if p.run(kind(id)); p.seen {
					break
				}
			}
		} else {
			r.verdict, r.Pending = p.investigate()
			if r.Pending && *stateFile != "" {
				b, _ := json.Marshal(state{r.SID, start.Unix(), p.obs, p.calDone})
				if err := os.WriteFile(*stateFile, b, 0o600); err != nil {
					die("%v", err)
				}
			}
		}
		r.Seen, r.KB = p.seen, kb(p.bytes)
		r.Sec = float64(time.Since(start).Milliseconds()/100) / 10
		r.Done, r.Facts = show(p.evidence())
		out(r)
	case "judge": // رد الخادم اتأخر (وصل عبر النفق): نفس التجارب، والحكم من الجهتين
		var s state
		b, err := os.ReadFile(*stateFile)
		if err == nil {
			err = json.Unmarshal(b, &s)
		}
		if err != nil {
			die("state: %v", err)
		}
		var a struct {
			Up     int64  `json:"up"`
			Report string `json:"report"`
		}
		json.Unmarshal([]byte(strings.Join(fs.Args(), "")), &a)
		h, _ := hex.DecodeString(a.Report)
		rep, ok := parseReport(h)
		age := time.Now().Unix() - s.Start
		if !ok || age > int64(keepFor.Seconds())-60 || a.Up+1 < age { // الشاهد اتشغّل بعد التجارب أو نسيها
			die("report is missing or too late")
		}
		ev := evidence(s.Obs, &rep, len(s.Obs), s.Cal)
		r := result{verdict: judge(ev), SID: s.SID}
		r.Seen = true
		r.Done, r.Facts = show(ev)
		out(r)
	default:
		die("unknown command %s", cmd)
	}
}
