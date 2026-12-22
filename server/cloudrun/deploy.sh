#!/usr/bin/env bash
# «نفق جوجل» على Google Cloud Run — بيتشغّل من Google Cloud Shell (المتصفح، من غير ما تسطّب حاجة). problems.md #97
#
#   bash deploy.sh                 ← التركيب (أو التحديث) وبيطبع رابط vless للتطبيق
#   bash deploy.sh --link          ← يطبع الرابط تاني بس
#   bash deploy.sh --delete        ← يشيل الخدمة (التكلفة بتقف)
#   bash deploy.sh --region R      ← منطقة غير europe-west1
#
# التكلفة (أسعار جوجل، اتأكد منها في صفحة Cloud Run pricing): فيه حتة ببلاش كل شهر، وبعدها بتدفع على وقت
# الاتصال (تقريباً 0.09 دولار في الساعة وانت متصل) وعلى البيانات اللي بتنزل (تقريباً 0.12–0.19 دولار للجيجا).
# max-instances 1 عشان مايعديش نسخة واحدة. اعمل «Budget alert» في Billing عشان يبعتلك لو التكلفة عدّت حد.
set -euo pipefail
REGION=europe-west1
NAME=snitunnel-gw
STATE="$HOME/.snitunnel-cloudrun"
MODE=deploy
while [ $# -gt 0 ]; do
  case "$1" in
    --region) REGION="${2:?}"; shift;;
    --link|--delete) MODE="$1";;
    *) echo "خيار مش معروف: $1"; exit 1;;
  esac
  shift
done
command -v gcloud >/dev/null || { echo "❌ شغّله من Google Cloud Shell (shell.cloud.google.com)"; exit 1; }
PROJECT=$(gcloud config get-value project 2>/dev/null || true)
[ -n "$PROJECT" ] || { echo "❌ مفيش مشروع مختار. اعمل مشروع من console.cloud.google.com وبعدين: gcloud config set project <ID>"; exit 1; }

link() {
  local url host path
  url=$(gcloud run services describe "$NAME" --region "$REGION" --format='value(status.url)' 2>/dev/null || true)
  [ -n "$url" ] || { echo "❌ الخدمة مش موجودة في $REGION"; exit 1; }
  host=${url#https://}
  # shellcheck disable=SC1090
  . "$STATE"
  path=${WSPATH//\//%2F}
  echo
  echo "انسخ السطر ده كله، والصقه في التطبيق: الأدوات ← المختبر ← «اختبار نفق جوجل»"
  echo "(ماتبعتهوش لحد ومتحطهوش في الريبو — اللي معاه الرابط يقدر يستخدم الخدمة على حسابك)"
  echo
  echo "vless://$UUID@$host:443?encryption=none&security=tls&sni=$host&type=ws&host=$host&path=$path&fp=chrome#Google-CloudRun"
  echo
}

if [ "$MODE" = --delete ]; then
  gcloud run services delete "$NAME" --region "$REGION" --quiet && echo "✅ الخدمة اتشالت — مفيش تكلفة وقت تاني."
  echo "(الصورة المتخزنة في Artifact Registry ممكن تشيلها من الكونسول لو عايز — حجمها صغير)"
  exit 0
fi
if [ "$MODE" = --link ]; then link; exit 0; fi

# الفوترة لازم تكون شغّالة (Cloud Run مايشتغلش من غيرها، حتى في الحتة اللي ببلاش)
BILL=$(gcloud billing projects describe "$PROJECT" --format='value(billingEnabled)' 2>/dev/null || true)
if [ "$BILL" != "True" ]; then
  echo "❌ الفوترة مش مفعّلة على المشروع $PROJECT — فعّلها من console.cloud.google.com/billing (محتاج كارت)."
  exit 1
fi
echo "• تفعيل خدمات Cloud Run وCloud Build (أول مرة بس — دقيقة أو اتنين)…"
gcloud services enable run.googleapis.com cloudbuild.googleapis.com artifactregistry.googleapis.com --quiet

if [ ! -f "$STATE" ]; then
  umask 077
  { echo "UUID=$(cat /proc/sys/kernel/random/uuid)"
    echo "WSPATH=/$(head -c 12 /dev/urandom | od -An -tx1 | tr -d ' \n')"; } > "$STATE"
  echo "• اتعمل مفتاح جديد (محفوظ في $STATE على Cloud Shell بس)"
fi
# shellcheck disable=SC1090
. "$STATE"

cd "$(dirname "$0")"
echo "• البناء والتشغيل في $REGION (أول مرة حوالي 5 دقايق)…"
gcloud run deploy "$NAME" --source . --region "$REGION" --allow-unauthenticated \
  --set-env-vars "UUID=$UUID,WSPATH=$WSPATH" \
  --port 8080 --timeout 3600 --concurrency 200 --min-instances 0 --max-instances 1 \
  --cpu 1 --memory 256Mi --quiet
echo "✓ الخدمة شغّالة"
link
