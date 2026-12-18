#!/bin/sh
# 2.99.7: باتش SniTunnel على apernet/quic-go (مكتبة QUIC اللي Xray بيستخدمها لـ Hysteria2) — problems.md #59.
# «QUIC بشكل Chrome» كان بيثبّت مهلة الاتصال على 30 ثانية زي Chrome، فلما الهاتف ينام أكتر من 30 ثانية الخادم بيقفل
# الاتصال ← «received a stateless reset». الباتش: مع شكل Chrome القيمة الأكبر من 30 اللي التطبيق بيطلبها بتتاخد، وكل
# حاجة تانية زي Chrome. بيتشغّل من جوه فولدر Xray (بعد bump-go-deps.sh): ينسخ نسخة المكتبة اللي Xray محتاجها، يطبّق
# الباتش، ويخلّي Xray يستخدمها (go mod edit -replace). لو نسخة المكتبة اتغيّرت والباتش ماطابقش ← البناء بيقف (حدّث الباتش).
set -e
M=github.com/apernet/quic-go
PATCH="$GITHUB_WORKSPACE/native/xray/0001-quic-chrome-idle.patch"
DIR=$(env GOOS= GOARCH= GOFLAGS=-mod=mod go mod download -json "$M" | python3 -c 'import json,sys; print(json.load(sys.stdin)["Dir"])')
VER=$(env GOOS= GOARCH= GOFLAGS=-mod=mod go list -m -f '{{.Version}}' "$M")
echo "quic-go: $VER ($DIR)"
rm -rf /tmp/quic-go-patched
cp -r "$DIR" /tmp/quic-go-patched
chmod -R u+w /tmp/quic-go-patched
(cd /tmp/quic-go-patched && patch -p1 --forward --no-backup-if-mismatch < "$PATCH")
grep -q "SniTunnel: except a longer idle timeout" /tmp/quic-go-patched/config.go
go mod edit -replace "$M=/tmp/quic-go-patched"
echo "✓ quic-go متباتش (مهلة أطول مع شكل Chrome)"
