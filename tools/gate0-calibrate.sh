#!/bin/bash
# Gate 0.0 — تأكيد مرجع المعايرة (docs/redesign.md §3.4)
#
# قبل التشغيل:
#   1) افتح البيانات الخلوية (فودافون).
#   2) اقفل الواي فاي.
#   3) اقفل أي VPN شغّال.
#
# التشغيل (في Termux على الموبايل):
#   bash tools/gate0-calibrate.sh
#
# المخرجات على stdout = محتوى planprofiles/602-02.json (لو نجح)،
# أو تقرير بلوك (لو فشل).

set -u

# -------- إعدادات --------
HOST="${HOST:-web.vodafone.com.eg}"
MCC="${MCC:-602}"
MNC="${MNC:-02}"
NAME="${NAME:-Vodafone EG}"
TARGET_BYTES=1048576   # 1 MiB
WAIT_SEC=8
RETRY_SEC=20

# -------- اكتشاف الـiface الخلوي --------
# 1) جرّب /proc/net/route (شغّال من غير صلاحيات، ومعتمد في أندرويد)
IFACE=$(awk 'NR>1 && $2=="00000000" && $8=="00000000" {print $1; exit}' /proc/net/route 2>/dev/null)

# 2) جرّب ip route كـfallback
if [ -z "${IFACE:-}" ]; then
  IFACE=$(ip route get 8.8.8.8 2>/dev/null \
    | awk '{ for(i=1;i<=NF;i++) if($i=="dev"){ print $(i+1); exit } }')
fi

# 3) آخر fallback: iface خلوي عليه حركة فعلية
if [ -z "${IFACE:-}" ]; then
  for candidate in /sys/class/net/rmnet_data* /sys/class/net/rmnet* /sys/class/net/ccmni* /sys/class/net/wwan*; do
    [ -d "$candidate" ] || continue
    name=$(basename "$candidate")
    rx=$(cat "$candidate/statistics/rx_bytes" 2>/dev/null || echo 0)
    if [ "${rx:-0}" -gt 100000 ]; then
      IFACE=$name
      break
    fi
  done
fi

if [ -z "${IFACE:-}" ]; then
  # تشخيص: اطبع الـinterfaces و/proc/net/route عشان نشوف
  IFACES_LIST=$(ls /sys/class/net/ 2>/dev/null | tr '\n' ',' | sed 's/,$//')
  ROUTE_DUMP=$(cat /proc/net/route 2>/dev/null | head -5 | tr '\n' '|' | sed 's/|$//')
  cat <<EOF
{
  "gate": "0.0",
  "status": "block",
  "reason": "iface_not_detected",
  "diagnostic": {
    "interfaces": "$IFACES_LIST",
    "proc_net_route_head": "$ROUTE_DUMP"
  },
  "advice": "ابعت الـJSON ده كله لـClaude عشان يصلّح الاكتشاف."
}
EOF
  exit 1
fi

# فلتر خلوي (rmnet*/ccmni*/pdp*/wwan*). لو الاسم مش من دول،
# غالباً الواي فاي شغّال أو tethering.
if ! echo "$IFACE" | grep -qE "^(rmnet|ccmni|pdp|wwan|rmnet_data|v4-rmnet)"; then
  cat <<EOF
{
  "gate": "0.0",
  "status": "block",
  "reason": "iface_not_cellular",
  "iface": "$IFACE",
  "advice": "اقفل الواي فاي وشغّل البيانات الخلوية بس، بعدين جرّب تاني."
}
EOF
  exit 1
fi

RX_FILE="/sys/class/net/$IFACE/statistics/rx_bytes"
if [ ! -r "$RX_FILE" ]; then
  cat <<EOF
{
  "gate": "0.0",
  "status": "block",
  "reason": "rx_unreadable",
  "iface": "$IFACE",
  "advice": "Android مانعك من قراءة العداد. جرّب Termux:API أو جرّب iface تاني."
}
EOF
  exit 1
fi

# -------- دالة قياس واحدة --------
measure() {
  local host="$1"
  local rx0 rx1 delta downloaded attempts
  rx0=$(cat "$RX_FILE")
  downloaded=0
  attempts=0
  # curl بيحمّل من الهوست لحد ما نجمّع ~1 MiB أو 20 محاولة
  while [ $downloaded -lt $TARGET_BYTES ] && [ $attempts -lt 20 ]; do
    size=$(curl -sSL -o /dev/null -w "%{size_download}" \
      --max-time 15 --connect-timeout 5 \
      "https://$host/?p=$RANDOM-$attempts" 2>/dev/null || echo 0)
    [ -z "$size" ] && size=0
    downloaded=$((downloaded + size))
    attempts=$((attempts + 1))
    # لو الهوست مش راد خالص بعد 3 محاولات، وقف
    if [ $downloaded -eq 0 ] && [ $attempts -ge 3 ]; then
      break
    fi
  done
  sleep $WAIT_SEC
  rx1=$(cat "$RX_FILE")
  delta=$((rx1 - rx0))
  echo "$host|$rx0|$rx1|$delta|$downloaded|$attempts"
}

# -------- الحكم --------
verdict_for() {
  local delta=$1
  if [ $delta -lt 0 ]; then
    echo "unknown|0.0|meter_reset"
  elif [ $delta -lt 20480 ]; then
    echo "unmetered|0.95|delta_lt_20KB"
  elif [ $delta -lt 51200 ]; then
    echo "unmetered|0.80|delta_lt_50KB"
  elif [ $delta -lt 102400 ]; then
    echo "unknown|0.30|delta_in_50_100KB"
  else
    echo "metered|0.80|delta_gt_100KB"
  fi
}

# -------- المحاولة الأولى --------
R1=$(measure "$HOST")
IFS='|' read -r h1 rx0_1 rx1_1 delta_1 dl_1 att_1 <<< "$R1"
V1=$(verdict_for "$delta_1")
IFS='|' read -r state_1 conf_1 bucket_1 <<< "$V1"

# -------- إعادة محاولة لو Unknown في المنطقة الملتبسة --------
RETRIED="false"
if [ "$state_1" = "unknown" ] && [ "$bucket_1" = "delta_in_50_100KB" ]; then
  sleep $RETRY_SEC
  R2=$(measure "$HOST")
  IFS='|' read -r h2 rx0_2 rx1_2 delta_2 dl_2 att_2 <<< "$R2"
  V2=$(verdict_for "$delta_2")
  IFS='|' read -r state_1 conf_1 bucket_1 <<< "$V2"
  # لو لسه unknown بعد إعادة المحاولة → unknown نهائي confidence 0.0
  if [ "$state_1" = "unknown" ]; then
    conf_1="0.0"
  fi
  # للتسجيل، ناخد delta المحاولة التانية
  delta_1=$delta_2; rx0_1=$rx0_2; rx1_1=$rx1_2; dl_1=$dl_2; att_1=$att_2
  RETRIED="true"
fi

NOW=$(date -u +"%Y-%m-%dT%H:%M:%SZ")

# -------- النتيجة --------
# المرجع يُعتبر «مؤكد» لو state=unmetered (أي delta < 50 KB).
if [ "$state_1" = "unmetered" ]; then
  # planprofiles/602-02.json
  cat <<EOF
{
  "mcc": "$MCC",
  "mnc": "$MNC",
  "name": "$NAME",
  "unmeteredDomains": ["$HOST"],
  "freeServices": [],
  "verifiedAt": "$NOW",
  "notes": null,
  "_calibration": {
    "gate": "0.0",
    "iface": "$IFACE",
    "host": "$HOST",
    "target_bytes": $TARGET_BYTES,
    "downloaded_via_host": $dl_1,
    "attempts": $att_1,
    "wait_sec": $WAIT_SEC,
    "rx0": $rx0_1,
    "rx1": $rx1_1,
    "routeDelta": $delta_1,
    "state": "$state_1",
    "confidence": $conf_1,
    "bucket": "$bucket_1",
    "retried": $RETRIED
  }
}
EOF
  exit 0
else
  # تقرير بلوك — يتلصق في problems.md
  cat <<EOF
{
  "gate": "0.0",
  "status": "block",
  "host": "$HOST",
  "iface": "$IFACE",
  "rx0": $rx0_1,
  "rx1": $rx1_1,
  "routeDelta": $delta_1,
  "downloaded_via_host": $dl_1,
  "attempts": $att_1,
  "state": "$state_1",
  "confidence": $conf_1,
  "bucket": "$bucket_1",
  "retried": $RETRIED,
  "advice": "جرّب HOST=www.vodafone.com.eg bash tools/gate0-calibrate.sh. لو كمان فشل، جرّب دومينات تانية داخل نطاق المشغل. لو كلهم فشلوا، سجّل بلوك في problems.md."
}
EOF
  exit 2
fi
