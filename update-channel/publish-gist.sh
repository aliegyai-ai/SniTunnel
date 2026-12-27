#!/bin/bash
# RDE Phase 4.5 — نشر envelope على GitHub Gist.
# محتاج `gh` CLI مُوثّق على حسابك.
#
# Usage: bash update-channel/publish-gist.sh update-channel/current.json

set -euo pipefail

FILE="${1:-update-channel/current.json}"
[ -f "$FILE" ] || { echo "ERR: الملف مش موجود: $FILE" >&2; exit 1; }

GIST_NAME="snitunnel-rendezvous"
TARGET_FILENAME="current.json"
ID_FILE="update-channel/.gist-id"

if ! command -v gh >/dev/null; then
    echo "ERR: gh CLI غير مثبت. ثبّته من https://cli.github.com/" >&2
    exit 1
fi

if [ -f "$ID_FILE" ]; then
    GIST_ID=$(cat "$ID_FILE")
    echo "تحديث gist موجود: $GIST_ID"
    gh gist edit "$GIST_ID" -a "$FILE" -f "$TARGET_FILENAME"
else
    echo "إنشاء gist جديد باسم $GIST_NAME"
    GIST_URL=$(gh gist create "$FILE" --public --desc "$GIST_NAME (RDE Rendezvous envelopes)")
    GIST_ID=$(basename "$GIST_URL")
    echo "$GIST_ID" > "$ID_FILE"
    echo "✅ gist جديد: $GIST_URL"
fi

GH_USER=$(gh api user --jq .login)
RAW_URL="https://gist.githubusercontent.com/$GH_USER/$GIST_ID/raw/$TARGET_FILENAME"
echo
echo "RAW URL للـGithubGistSourceImpl:"
echo "  $RAW_URL"
echo
echo "لو ده URL مختلف عن اللي في GithubGistSourceImpl.DEFAULT_RAW_URL، عدّله."
