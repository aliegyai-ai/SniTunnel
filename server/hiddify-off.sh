#!/bin/bash
# يوقّف Hiddify Manager من غير ما يمسحه (problems.md #112)
#
# ليه مش كفاية systemctl stop: Hiddify بيحط /etc/cron.d/hiddify_reinstall_on_reboot، وده بيشغّل install.sh بتاعه
# مع كل restart للخادم — يعني خدماته بترجع enabled وبتمسك 80 و443 حتى لو وقّفناها بإيدنا.
#
# بيعمل إيه:
#   1) systemctl stop + disable لكل خدمة اسمها hiddify* (وwg-quick@hiddify*).
#   2) بينقل /etc/cron.d/hiddify* لمجلد النسخة الاحتياطية (بينقل، مابيمسحش).
#   3) بيقفل قايمة Hiddify اللي بتفتح مع الدخول (بيحوّل سطر hiddify في ~/.bashrc لتعليق — نفس طريقتهم).
# مابيلمسش: /opt/hiddify-manager، خدمات SniTunnel، iptables/ufw، sysctl (BBR)، التوقيت.
#
#   bash hiddify-off.sh            ← الإيقاف
#   bash hiddify-off.sh --status   ← قراءة بس
#   bash hiddify-off.sh --undo     ← يرجّع كل حاجة زي ما كانت (من غير ما يشغّل الخدمات)
set -u
BK=/root/hiddify-off-backup
SD=/etc/systemd/system
OURS="hysteria-server xray xray-xhttp xray-reality ws80 nginx caddy warp-proxy keeper snitunnel-witness video-shaper awg-quick@awg0"
[ "$EUID" -eq 0 ] || { echo "run as root"; exit 1; }

units() { # كل خدمات Hiddify: المتحمّلة واللي ملفها موجود بس. القوالب (اسم@) مش خدمة لوحدها
  { systemctl list-units --all --plain --no-legend 'hiddify*' 'wg-quick@hiddify*'
    systemctl list-unit-files --no-legend 'hiddify*' 'wg-quick@hiddify*'; } 2>/dev/null |
    awk '{print $1}' | grep -v '@\.' | sort -u
}
ours() { for s in $OURS; do echo "$s $(systemctl is-active "$s" 2>/dev/null)"; done; }

status() {
  local bad=0 u a e
  echo "== hiddify"
  for u in $(units); do
    a=$(systemctl is-active "$u" 2>/dev/null); e=$(systemctl is-enabled "$u" 2>/dev/null)
    echo "$u $a $e"
    case "$a" in active|activating|reloading) bad=1;; esac
    case "$e" in enabled*) bad=1;; esac
  done
  ls "$SD"/*.wants/ 2>/dev/null | grep -q '^hiddify' && { echo "still linked to boot"; bad=1; }
  ls /etc/cron.d/hiddify* >/dev/null 2>&1 && { echo "cron: $(cd /etc/cron.d && echo hiddify*)"; bad=1; }
  crontab -l 2>/dev/null | grep -v '^[[:space:]]*#' | grep -qi hiddify && { echo "root crontab mentions hiddify"; bad=1; }
  a=$(pgrep -f '/opt/hiddify-manager/' | xargs -r ps -o comm= -p 2>/dev/null | sort | uniq -c | xargs)
  [ -n "$a" ] && { echo "processes still running: $a"; bad=1; }
  [ -d /opt/hiddify-manager ] && echo "files kept: /opt/hiddify-manager"
  echo "== snitunnel"
  for u in $OURS; do echo "$u $(systemctl is-active "$u" 2>/dev/null) $(systemctl is-enabled "$u" 2>/dev/null)"; done
  echo "== ports"
  ss -Htulpn | awk '$5 ~ /:(80|443|4443|8443)$/{n=split($5,p,":"); split($7,q,"\""); print $1, p[n], q[2]}' | sort -u
  echo "== after a reboot"
  for u in stunnel4 stunnel-ssh; do echo "$u $(systemctl is-active "$u" 2>/dev/null) $(systemctl is-enabled "$u" 2>/dev/null)"; done
  for a in $(pgrep -x 'stunnel4?'); do ps -o unit=,args= -p "$a"; done | sort -u
  echo "saved firewall: $(systemctl is-enabled netfilter-persistent 2>/dev/null || true) $(ls /etc/iptables/rules.v4 2>/dev/null)"
  echo
  if [ $bad = 0 ]; then echo "RESULT: Hiddify is OFF and will not start after a reboot"; else echo "RESULT: Hiddify is NOT fully off"; fi
  return $bad
}

off() {
  local before after u f
  mkdir -p "$BK/systemd" "$BK/cron.d"; chmod 700 "$BK"
  before=$(ours)
  # نسخة من الروابط قبل disable (disable بيشيل الرابط نفسه لأن الملف الأصلي جوه /opt/hiddify-manager)
  (cd "$SD" && for f in hiddify* wg-quick@hiddify* *.wants/hiddify* *.wants/wg-quick@hiddify*; do
     [ -e "$f" ] || [ -L "$f" ] || continue
     mkdir -p "$BK/systemd/$(dirname "$f")"; cp -a --remove-destination "$f" "$BK/systemd/$f"
   done)
  # الـ cron الأول، عشان مايشغّلش حاجة واحنا بنوقف
  for f in /etc/cron.d/hiddify*; do [ -e "$f" ] || [ -L "$f" ] || continue; mv -f "$f" "$BK/cron.d/"; done
  for u in $(units); do
    timeout 40 systemctl stop "$u" 2>/dev/null
    systemctl disable "$u" >/dev/null 2>&1
    systemctl reset-failed "$u" 2>/dev/null
  done
  systemctl daemon-reload
  if grep -qE '^[[:space:]]*hiddify[[:space:]]*$' /root/.bashrc 2>/dev/null; then
    [ -e "$BK/bashrc" ] || cp -a /root/.bashrc "$BK/bashrc"
    sed -i -E 's/^[[:space:]]*hiddify[[:space:]]*$/# hiddify/' /root/.bashrc
  fi
  status; u=$?
  after=$(ours)
  if [ "$before" = "$after" ]; then echo "SniTunnel services: unchanged"
  else echo "!! SniTunnel services changed:"; diff <(echo "$before") <(echo "$after") | grep '^[<>]'; u=1; fi
  echo "undo: bash /root/hiddify-off.sh --undo   (backup: $BK)"
  return $u
}

undo() {
  [ -d "$BK" ] || { echo "no backup at $BK"; exit 1; }
  cp -a --remove-destination "$BK/systemd/." "$SD/"
  for f in "$BK"/cron.d/*; do [ -e "$f" ] && cp -a "$f" /etc/cron.d/; done
  [ -e "$BK/bashrc" ] && sed -i -E 's/^# hiddify$/hiddify/' /root/.bashrc
  systemctl daemon-reload
  echo "Hiddify settings are back. Nothing was started."
  echo "!! After a reboot Hiddify reinstalls itself and can take ports 80 and 443 from SniTunnel."
}

case "${1:-}" in
  --status) status;;
  --undo) undo;;
  "") off;;
  *) sed -n '/^#   bash/p' "$0"; exit 2;;
esac
