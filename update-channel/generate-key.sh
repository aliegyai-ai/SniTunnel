#!/bin/bash
# RDE Phase 4.5 — توليد Ed25519 keypair للـRendezvous envelopes.
# بيتعمل مرة واحدة، والـprivate key مابيُنشرش.
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
KEYS="$DIR/.keys"
mkdir -p "$KEYS"
chmod 700 "$KEYS"

SEC="$KEYS/rde-rendezvous.key"
PUB_HEX="$KEYS/rde-rendezvous.pub.hex"
PUB_RAW="$KEYS/rde-rendezvous.pub.raw"

if [ -f "$SEC" ]; then
    echo "⚠️  مفتاح موجود بالفعل: $SEC"
    echo "    لاستبداله، احذفه يدوياً أولاً (ده سيبطل أي envelope موقّع به)."
    exit 1
fi

# توليد: PKCS8 PEM للـsec، raw للـpub
openssl genpkey -algorithm ed25519 -out "$SEC"
chmod 600 "$SEC"

# استخرج الـpublic key كـraw bytes (32 bytes) ثم hex
openssl pkey -in "$SEC" -pubout -outform DER \
    | tail -c 32 > "$PUB_RAW"
xxd -p -c 64 "$PUB_RAW" > "$PUB_HEX"

echo "✅ تم توليد الـkeypair:"
echo "   sec: $SEC"
echo "   pub: $PUB_HEX ($(wc -c < "$PUB_HEX") chars)"
echo
echo "الخطوة التالية: نسخ الـpub hex لـRendezvousMesh.kt (شوف update-channel/README.md §2)."
cat "$PUB_HEX"
