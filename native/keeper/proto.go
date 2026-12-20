package main

// البروتوكول بين keeper الموبايل وkeeper الخادم، جوه «حامل» (اتصال TCP واحد عبر أي محرّك).
// كل رسالة: نوع (1) + رقم الاتصال (4) + seq (8) + طول (4) + بيانات (الطول).
// التصميم الكامل: docs/keeper-design.md

import (
	"encoding/binary"
	"errors"
	"io"
)

const (
	protoVersion = 1
	hdrLen       = 17
	maxPayload   = 32 << 10 // أكبر بيانات في رسالة واحدة
)

const (
	fHello   byte = 1  // موبايل ← خادم: [نسخة 1][جلسة 16][token 32] — جلسة أصفار = جديدة
	fWelcome byte = 2  // خادم ← موبايل: [جلسة 16][token 32] + seq=1 لو جلسة قديمة كمّلت
	fReject  byte = 3  // خادم ← موبايل: الجلسة مش موجودة (انتهت أو الخادم اتعمله restart)
	fOpen    byte = 4  // موبايل ← خادم: payload = "host:port"
	fOpened  byte = 5  // خادم ← موبايل: الاتصال بالموقع نجح
	fData    byte = 6  // بيانات: seq = رقم أول بايت في الاتصال
	fAck     byte = 7  // seq = كل اللي قبله وصل للتطبيق (أو للموقع) فعلاً
	fFin     byte = 8  // seq = آخر الاتصال من الناحية دي (مفيش بيانات بعده)
	fReset   byte = 9  // الاتصال اتقفل غصب (الموقع رفض أو التطبيق قفل فجأة)
	fPing    byte = 10 // كشف موت الحامل
	fPong    byte = 11
)

type frame struct {
	typ     byte
	id      uint32
	seq     uint64
	payload []byte
}

func writeFrame(w io.Writer, f frame) error {
	var h [hdrLen]byte
	h[0] = f.typ
	binary.BigEndian.PutUint32(h[1:5], f.id)
	binary.BigEndian.PutUint64(h[5:13], f.seq)
	binary.BigEndian.PutUint32(h[13:17], uint32(len(f.payload)))
	if len(f.payload) == 0 {
		_, err := w.Write(h[:])
		return err
	}
	// رسالة واحدة في Write واحدة (أقل syscalls وأقل حزم صغيرة)
	b := make([]byte, hdrLen+len(f.payload))
	copy(b, h[:])
	copy(b[hdrLen:], f.payload)
	_, err := w.Write(b)
	return err
}

var errBadFrame = errors.New("رسالة غلط من الناحية التانية")

func readFrame(r io.Reader) (frame, error) {
	var h [hdrLen]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return frame{}, err
	}
	f := frame{
		typ: h[0],
		id:  binary.BigEndian.Uint32(h[1:5]),
		seq: binary.BigEndian.Uint64(h[5:13]),
	}
	n := binary.BigEndian.Uint32(h[13:17])
	if n > maxPayload || f.typ == 0 || f.typ > fPong {
		return frame{}, errBadFrame
	}
	if n > 0 {
		f.payload = make([]byte, n)
		if _, err := io.ReadFull(r, f.payload); err != nil {
			return frame{}, err
		}
	}
	return f, nil
}
