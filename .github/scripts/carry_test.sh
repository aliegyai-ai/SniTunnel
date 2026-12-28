#!/usr/bin/env bash
# 2.99.91 (problems.md #171): setup-reality.sh وsetup-xhttp.sh بيكتبوا إعداد Xray من جديد، والدالة carry لازم ترجّع كل اللي سكربتات
# تانية حطّته (الجلسة الدائمة، WARP…) من غير ما تغيّر ترتيب قواعد التوجيه. وXray الحقيقي لازم يقبل الناتج.
#   bash carry_test.sh <xray-linux>
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd); X=$1; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
die() { echo "::error::$*"; cat "$T/new.json" 2>/dev/null; exit 1; }
U1=11111111-1111-1111-1111-111111111111; U2=22222222-2222-2222-2222-222222222222
vl() { echo "\"protocol\":\"vless\",\"settings\":{\"clients\":[{\"id\":\"$1\"}],\"decryption\":\"none\"}"; }
OLD='{"log":{"loglevel":"warning"},"inbounds":[{"tag":"reality-0","listen":"127.0.0.1","port":10443,'"$(vl $U1)"'},{"tag":"reality-1","listen":"127.0.0.1","port":10444,'"$(vl $U1)"'},
 {"tag":"keeper-out","listen":"127.0.0.1","port":7444,"protocol":"socks","settings":{"udp":true}}],
 "outbounds":[{"protocol":"freedom","tag":"direct"},{"protocol":"blackhole","tag":"block"},{"protocol":"freedom","tag":"keeper","settings":{"finalRules":[{"action":"allow"}]}},{"protocol":"freedom","tag":"warp"}],
 "routing":{"rules":[{"type":"field","inboundTag":["keeper-out"],"outboundTag":"keeper","ruleTag":"keeper"},{"type":"field","ip":["127.0.0.0/8"],"outboundTag":"block"},{"type":"field","network":"tcp,udp","outboundTag":"warp","ruleTag":"warp-or-direct"}]}}'
NEW='{"log":{"loglevel":"warning"},"inbounds":[{"tag":"reality-0","listen":"127.0.0.1","port":10443,'"$(vl $U2)"'}],
 "outbounds":[{"protocol":"freedom","tag":"direct"},{"protocol":"blackhole","tag":"block"}],"routing":{"rules":[{"type":"field","ip":["127.0.0.0/8"],"outboundTag":"block"}]}}'
check() {   # check <السكربت> <أول اسم مداخله> <الجديد>
  awk '/^carry\(\) \{/,/^}$/' "$ROOT/server/$1" > "$T/carry.sh"; [ -s "$T/carry.sh" ] || die "$1: مالقيتش carry"
  echo "$OLD" > "$T/old.json"; echo "$3" > "$T/new.json"
  bash -c "source $T/carry.sh; carry $T/old.json $T/new.json $2" || die "$1: carry فشلت"
  "$X" run -test -c "$T/new.json" >/dev/null || die "$1: Xray رفض الناتج"
  python3 - "$T/new.json" "$2" <<'PY' || die "$1: الناتج غلط"
import json, sys
c = json.load(open(sys.argv[1])); own = sys.argv[2]
tags = [i.get("tag") for i in c["inbounds"]]
assert "keeper-out" in tags, tags
assert not any(t in ("reality-1",) for t in tags) or own != "reality-", tags     # مدخل قديم بتاع السكربت نفسه اتشال
assert [o["tag"] for o in c["outbounds"]][:2] == ["direct", "block"] and {"keeper", "warp"} <= {o["tag"] for o in c["outbounds"]}
rules = [r.get("ruleTag") or r.get("outboundTag") for r in c["routing"]["rules"]]
assert rules == ["keeper", "block", "warp-or-direct"], rules
PY
  echo "✓ $1: الجلسة الدائمة وWARP فضلوا، والترتيب زي ما هو"
}
check setup-reality.sh reality- "$NEW"
check setup-xhttp.sh xhttp-in '{"log":{"loglevel":"warning"},"inbounds":[{"tag":"xhttp-in","listen":"127.0.0.1","port":10880,'"$(vl $U2)"'}],"outbounds":[{"protocol":"freedom","tag":"direct"},{"protocol":"blackhole","tag":"block"}],"routing":{"rules":[{"type":"field","ip":["127.0.0.0/8"],"outboundTag":"block"}]}}'
# القديم مش مقروء: الجديد زي ما هو
echo "{" > "$T/old.json"; echo "$NEW" > "$T/new.json"; awk '/^carry\(\) \{/,/^}$/' "$ROOT/server/setup-reality.sh" > "$T/carry.sh"
bash -c "source $T/carry.sh; carry $T/old.json $T/new.json reality-" >/dev/null; python3 -c "import json,sys; c=json.load(open('$T/new.json')); assert [i['tag'] for i in c['inbounds']]==['reality-0']" || die "القديم البايظ غيّر الجديد"
echo "✓ إعداد قديم بايظ: الجديد اتكتب زي ما هو"
