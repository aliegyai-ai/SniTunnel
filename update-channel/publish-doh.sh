#!/bin/bash
# RDE Phase 4.5 — نشر base64(envelope) كـTXT record عبر Cloudflare API.
# بيشتغل على الـdomain `snitunnel.site` اللي على Cloudflare.
#
# محتاج:
#   CF_API_TOKEN       — Cloudflare API token مع permission Zone:DNS:Edit
#   CF_ZONE_ID         — zone id لـsnitunnel.site
#   CF_RECORD_NAME     — الاسم (الافتراضي: _snitunnel)
#
# Usage: bash update-channel/publish-doh.sh update-channel/current.json

set -euo pipefail

FILE="${1:-update-channel/current.json}"
[ -f "$FILE" ] || { echo "ERR: $FILE مش موجود" >&2; exit 1; }

: "${CF_API_TOKEN:?set CF_API_TOKEN}"
: "${CF_ZONE_ID:?set CF_ZONE_ID}"
: "${CF_RECORD_NAME:=_snitunnel}"

# encode: base64 لمحتوى الملف. TXT record محدود ~255 حرف لكل string،
# فنقسم على 240 لو أكبر. Cloudflare بتدعم مصفوفة strings داخل TXT record واحد.
B64=$(base64 -w0 < "$FILE")
LEN=${#B64}

# قسّم على 240
CHUNKS=()
i=0
while [ $i -lt $LEN ]; do
    CHUNKS+=("${B64:$i:240}")
    i=$((i + 240))
done

# ابنِ content: "chunk1" "chunk2" ... (TXT concatenation)
CONTENT=""
for c in "${CHUNKS[@]}"; do
    CONTENT="$CONTENT\"$c\" "
done
CONTENT="${CONTENT% }"

echo "منشور $LEN char ← ${#CHUNKS[@]} chunks"

# شوف لو الـrecord موجود
LIST=$(curl -s -H "Authorization: Bearer $CF_API_TOKEN" \
    "https://api.cloudflare.com/client/v4/zones/$CF_ZONE_ID/dns_records?type=TXT&name=$CF_RECORD_NAME.snitunnel.site")

ID=$(echo "$LIST" | python3 -c "import json,sys; d=json.load(sys.stdin); r=d.get('result',[]); print(r[0]['id'] if r else '')")

BODY=$(python3 -c "import json,sys; print(json.dumps({'type':'TXT','name':sys.argv[1],'content':sys.argv[2],'ttl':300}))" \
    "$CF_RECORD_NAME" "$CONTENT")

if [ -n "$ID" ]; then
    echo "تحديث record موجود: $ID"
    RES=$(curl -s -X PUT -H "Authorization: Bearer $CF_API_TOKEN" \
        -H "Content-Type: application/json" \
        "https://api.cloudflare.com/client/v4/zones/$CF_ZONE_ID/dns_records/$ID" \
        --data "$BODY")
else
    echo "إنشاء record جديد"
    RES=$(curl -s -X POST -H "Authorization: Bearer $CF_API_TOKEN" \
        -H "Content-Type: application/json" \
        "https://api.cloudflare.com/client/v4/zones/$CF_ZONE_ID/dns_records" \
        --data "$BODY")
fi

SUCCESS=$(echo "$RES" | python3 -c "import json,sys; print(json.load(sys.stdin).get('success'))")
if [ "$SUCCESS" = "True" ]; then
    echo "✅ منشور على $CF_RECORD_NAME.snitunnel.site"
    echo "   تأكد: dig TXT $CF_RECORD_NAME.snitunnel.site @1.1.1.1"
else
    echo "❌ فشل:" >&2
    echo "$RES" >&2
    exit 1
fi
