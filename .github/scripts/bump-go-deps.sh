#!/bin/sh
# بيحدّث مكتبات Go الفرعية اللي Trivy لقى فيها ثغرات لآخر نسخة — من غير ما يغيّر نسخة المحرّك نفسه.
# لو التحديث كسر البناء، بيرجّع go.mod/go.sum زي ما كانوا ويكمّل (البناء عمره ما يقف بسببه).
# الاستخدام (من جوه فولدر الموديول):  sh bump-go-deps.sh <مسار الباكدج اللي بيتبني، مثلاً ./main>
PKG="${1:-./}"
export GOTOOLCHAIN=auto
# ريبو فيه go.work (زي Hysteria2): التعديل بيتعمل على go.mod بتاع الموديول ده (GOWORK=off)،
# والبناء الحقيقي بيفضل في وضع الـ workspace وبياخد النسخ الأحدث منه.
WS=$(GOOS= GOARCH= go env GOWORK 2>/dev/null)
if [ -n "$WS" ] && [ "$WS" != "off" ]; then echo "workspace: $WS"; M="env GOWORK=off GOFLAGS=-mod=mod GOOS= GOARCH="; else M="env GOFLAGS=-mod=mod GOOS= GOARCH="; fi
cp go.mod /tmp/bump.go.mod.bak; cp go.sum /tmp/bump.go.sum.bak 2>/dev/null
changed=0; shown=0
for m in golang.org/x/crypto golang.org/x/net golang.org/x/text github.com/klauspost/compress github.com/pion/dtls/v3; do
  if $M go list -m "$m" >/dev/null 2>/tmp/bump.list.err; then
    before=$($M go list -m -f '{{.Version}}' "$m")
    if $M go get "$m@latest" >/dev/null 2>&1; then
      after=$($M go list -m -f '{{.Version}}' "$m")
      echo "bump $m: $before -> $after"; [ "$before" != "$after" ] && changed=1
    else
      echo "bump $m: failed, keeping $before"
    fi
  elif [ "$shown" = 0 ] && ! grep -q "not a known dependency\|no matching versions\|not in the main module" /tmp/bump.list.err; then
    shown=1; echo "go list -m: $(head -2 /tmp/bump.list.err)"
  fi
done
[ "$changed" = 0 ] && exit 0
$M go mod tidy >/dev/null 2>&1
# فحص سريع بنفس وضع البناء الحقيقي: لو مابيتبنيش بعد التحديث نرجع للنسخ القديمة
if ! GOOS=linux GOARCH=amd64 CGO_ENABLED=0 go build -o /dev/null "$PKG" 2>/tmp/bump.err; then
  echo "::warning::تحديث المكتبات كسر البناء في $(pwd) — رجعت للنسخ القديمة"; tail -5 /tmp/bump.err
  cp /tmp/bump.go.mod.bak go.mod; cp /tmp/bump.go.sum.bak go.sum 2>/dev/null
fi
exit 0
