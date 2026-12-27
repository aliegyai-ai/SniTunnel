#!/bin/bash
# RDE Phase 1b — CI gate: ProbeEngine package ممنوع تفتح سوكيت/HTTP
# redesign.md §2.1: snscan هو المالك الوحيد للسوكيت والبصمة والتصنيف.
# أي كلاس في app/src/main/java/com/redteam/snitunnel/rde/probe/ بيستخدم:
#   Socket( | SSLContext | SSLSocket | createConnection | OkHttpClient | HttpURLConnection
# بيفشّل البناء.
#
# التشغيل: bash tools/ci_no_socket.sh
# الـexit code: 0 لو نظيف، 1 لو فيه مخالفة.

set -u

PROBE_DIR="app/src/main/java/com/redteam/snitunnel/rde/probe"

if [ ! -d "$PROBE_DIR" ]; then
    echo "SKIP ci_no_socket: $PROBE_DIR مش موجود (قبل RDE Phase 1b)."
    exit 0
fi

PATTERN='Socket\(|SSLContext|SSLSocket|createConnection|OkHttpClient|HttpURLConnection'

# نستثني comments: السطور اللي تبدأ بـ // أو * أو ضمن /* */
# grep -n بيدي رقم السطر، -E لـregex
VIOLATIONS=$(
    grep -rnE "$PATTERN" "$PROBE_DIR" 2>/dev/null \
        | grep -vE '^\s*//' \
        | grep -vE '^\s*\*' \
        | grep -vE ':\s*//.*'"$PATTERN" \
        || true
)

if [ -n "$VIOLATIONS" ]; then
    echo "❌ ci_no_socket: سوكيت/HTTP برّه snscan في ProbeEngine:" >&2
    echo "$VIOLATIONS" >&2
    echo >&2
    echo "القاعدة: redesign.md §2.1 — snscan هو المالك الوحيد." >&2
    echo "ProbeEngine بيعمل scheduling + aggregation + timeouts فقط." >&2
    exit 1
fi

echo "✅ ci_no_socket: $PROBE_DIR نظيف من سوكيت/HTTP"
exit 0
