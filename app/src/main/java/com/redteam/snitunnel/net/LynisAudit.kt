package com.redteam.snitunnel.net

/**
 * فحص أمان السيرفر بـ Lynis — نفس فكرة التقاط الحركة (tcpdump): بنثبّت الأداة بـ apt،
 * ونشغّلها في الخلفية على السيرفر، ونتابعها، وبعدين نقرا التقرير ونعرض الدرجة وأهم التحذيرات بالعربي.
 *
 * Lynis بيقرا الإعدادات بس ومابيغيّرش حاجة على السيرفر. الفحص بياخد عادة من دقيقة لـ 3 دقايق.
 * الملفات في مجلد خاص بـ root (/root/.snt-lynis) مش في /tmp، عشان التقرير فيه تفاصيل عن السيرفر.
 */
object LynisAudit {
    private const val DIR = "/root/.snt-lynis"
    private const val REPORT = "$DIR/report.dat"
    private const val TMP = "$DIR/report.tmp"
    private const val LOGF = "$DIR/lynis.log"
    private const val OUT = "$DIR/out.txt"
    private const val PID = "$DIR/pid"
    private const val RUN = "$DIR/running"

    /** HAVE/MISSING + REPORT لو فيه تقرير محفوظ من قبل */
    fun checkCmd() = "command -v lynis >/dev/null 2>&1 && echo HAVE || echo MISSING; [ -s $REPORT ] && echo REPORT; true"

    /** بيجرّب يثبّت من غير update الأول (أسرع)، ولو فشل يعمل update ويجرّب تاني */
    fun installCmd() =
        "export DEBIAN_FRONTEND=noninteractive; " +
        "if ! command -v apt-get >/dev/null 2>&1; then echo NOAPT; exit 0; fi; " +
        "(apt-get install -y -qq lynis >/dev/null 2>&1 || { apt-get update -qq >/dev/null 2>&1 && apt-get install -y -qq lynis >/dev/null 2>&1; }) " +
        "&& echo OK || echo FAIL"

    /**
     * بيشغّل الفحص في الخلفية. التقرير بيتكتب في ملف مؤقت وبيتنقل لمكانه بس لما الفحص يخلص،
     * فلو الفحص اتقطع مايبقاش عندنا تقرير ناقص. ملف RUN بيقول إن فيه فحص شغّال.
     */
    fun startCmd() =
        "mkdir -p $DIR && chmod 700 $DIR; " +
        "P=\$(cat $PID 2>/dev/null); if [ -f $RUN ] && [ -n \"\$P\" ] && kill -0 \$P 2>/dev/null; then echo ALREADY; exit 0; fi; " +
        "rm -f $TMP $OUT $RUN; touch $RUN; " +
        "nohup sh -c 'timeout 900 lynis audit system --quick --no-colors --report-file $TMP --logfile $LOGF; " +
        "[ -s $TMP ] && mv -f $TMP $REPORT; rm -f $RUN' >$OUT 2>&1 </dev/null & " +
        "echo \$! > $PID; sleep 2; " +
        "if [ -f $RUN ] && kill -0 \$(cat $PID) 2>/dev/null; then echo STARTED; elif [ -s $REPORT ]; then echo STARTED; else echo FAILED; tail -n 15 $OUT; fi"

    /** RUNNING/DONE + آخر سطر عنوان في ناتج Lynis (عشان نعرف وصل لفين) */
    fun statusCmd() =
        "P=\$(cat $PID 2>/dev/null); if [ -f $RUN ] && [ -n \"\$P\" ] && kill -0 \$P 2>/dev/null; then echo RUNNING; else rm -f $RUN; echo DONE; fi; " +
        "grep -E '^\\[\\+\\] ' $OUT 2>/dev/null | tail -n 1"

    /** الأسطر اللي بنحتاجها بس من التقرير */
    fun readCmd() =
        "if [ -s $REPORT ]; then grep -E '^(hardening_index|lynis_version|lynis_tests_done|report_datetime_end|os_name|os_version|warning\\[\\]|suggestion\\[\\])=' $REPORT | head -n 400; " +
        "else echo NOREPORT; tail -n 15 $OUT 2>/dev/null; fi"

    // ───────────────────────── التحليل ─────────────────────────

    enum class Severity(val label: String, val rank: Int) { HIGH("خطير", 3), MEDIUM("متوسط", 2), LOW("بسيط", 1) }

    /** شرح اختبار معروف: المعنى، وطريقة الحل، وأمر التصليح لو التصليح آمن */
    data class Info(val ar: String, val fix: String, val sev: Severity, val fixCmd: String? = null)

    data class Item(val id: String, val text: String, val details: String, val warning: Boolean) {
        private val info: Info? get() = INFO[id]
        /** الشرح بالعربي لو الاختبار معروف */
        val arabic: String? get() = info?.ar
        val fix: String? get() = info?.fix
        /** التحذيرات (warnings) خطيرة إلا لو الجدول قال غير كده، والاقتراحات بسيطة إلا لو الجدول قال غير كده */
        val severity: Severity get() = info?.sev?.let { if (warning && it == Severity.LOW) Severity.MEDIUM else it } ?: if (warning) Severity.HIGH else Severity.LOW
        /** التغيير ده ممكن يقطع النفق → مفيش زرار تصليح، وبنحذّر */
        val tunnelRisk: Boolean get() = TUNNEL_SENSITIVE.any { details.contains(it, ignoreCase = true) || text.contains(it, ignoreCase = true) }
        /** أمر التصليح الآمن (لو موجود ومفيش خطر على النفق) */
        val safeFixCmd: String? get() = if (tunnelRisk) null else info?.fixCmd
    }

    data class Report(
        val score: Int?,
        val version: String,
        val date: String,
        val os: String,
        val tests: Int,
        val items: List<Item>
    ) {
        val warnings get() = items.filter { it.warning }
        fun count(s: Severity) = items.count { it.severity == s }

        /** ملخص نصي للتقرير الشامل (الإخفاء بيتعمل هناك) */
        fun summaryText(): String = buildString {
            appendLine("الدرجة: ${score ?: "?"} / 100 · آخر فحص: $date · Lynis $version")
            appendLine("خطير ${count(Severity.HIGH)} · متوسط ${count(Severity.MEDIUM)} · بسيط ${count(Severity.LOW)}")
            items.take(25).forEach { appendLine("  [${it.severity.label}] ${it.id} ${it.text}${if (it.details.isNotBlank()) " — " + it.details else ""}") }
            if (items.size > 25) appendLine("  … و${items.size - 25} أيضاً")
        }.trimEnd()
    }

    fun parse(text: String): Report? {
        val lines = text.lines()
        if (lines.none { it.startsWith("hardening_index=") || it.startsWith("warning[]=") || it.startsWith("suggestion[]=") }) return null
        fun v(k: String) = lines.firstOrNull { it.startsWith("$k=") }?.substringAfter('=')?.trim().orEmpty()
        fun items(k: String, w: Boolean) = lines.filter { it.startsWith("$k[]=") }.map { l ->
            val p = l.substringAfter('=').split('|')
            Item(p.getOrElse(0) { "" }.trim(), p.getOrElse(1) { "" }.trim(), p.getOrElse(2) { "" }.trim().let { if (it == "-") "" else it }, w)
        }.distinctBy { it.id + it.text + it.details }
        val all = items("warning", true) + items("suggestion", false)
        return Report(
            score = v("hardening_index").toIntOrNull(),
            version = v("lynis_version"),
            date = v("report_datetime_end").replace('T', ' ').take(16),
            os = listOf(v("os_name"), v("os_version")).filter { it.isNotBlank() }.joinToString(" "),
            tests = v("lynis_tests_done").toIntOrNull() ?: 0,
            // الأخطر الأول، وجوه نفس الدرجة: التحذيرات وبعدين اللي ليه شرح عربي
            items = all.sortedWith(compareByDescending<Item> { it.severity.rank }.thenByDescending { it.warning }.thenBy { if (it.arabic != null) 0 else 1 })
        )
    }

    /** معنى الدرجة بالكلام */
    fun scoreLabel(s: Int): String = when {
        s >= 80 -> "ممتازة"
        s >= 65 -> "جيدة"
        s >= 50 -> "متوسطة — مثل أغلب الخوادم الجديدة"
        else -> "ضعيفة — محتاجة شغل"
    }

    /**
     * أمر التصليح بيشتغل في الخلفية على السيرفر (nohup + setsid)، مش جوه جلسة SSH:
     * تحديث الحزم ممكن يعمل restart لـ nginx أو stunnel فاتصال اللوحة يقع — ولو التصليح كان جوه الجلسة
     * كان هيتقفل في النص ويسيب الحزم متكسّرة. NEEDRESTART_MODE=l = needrestart يعرض بس ومايعملش restart لوحده.
     * الأمر بيتكتب في ملف بـ heredoc (<<'…') عشان علامات التنصيص اللي فيه ماتتلخبطش.
     */
    fun fixStartCmd(cmd: String) =
        "mkdir -p $DIR && chmod 700 $DIR; rm -f $DIR/fix.rc $DIR/fix.out; cat > $DIR/fix.sh <<'SNT_EOF'\n" +
        "export DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=l\n" +
        "( $cmd ) >$DIR/fix.out 2>&1\n" +
        "echo \$? > $DIR/fix.rc\n" +
        "SNT_EOF\n" +
        "S=; command -v setsid >/dev/null 2>&1 && S=setsid; nohup \$S sh $DIR/fix.sh >/dev/null 2>&1 </dev/null & echo STARTED"

    /** RUNNING، أو RC <كود الخروج> + آخر 20 سطر */
    fun fixStatusCmd() =
        "if [ -f $DIR/fix.rc ]; then echo \"RC \$(cat $DIR/fix.rc)\"; tail -n 20 $DIR/fix.out 2>/dev/null; else echo RUNNING; fi"

    /**
     * إعدادات النفق محتاجها: لو Lynis اقترح يقفلها، نحذّر ومانحطّش زرار تصليح.
     * (forwarding/ip_forward لـ AmneziaWG وHysteria2، وrp_filter ممكن يقطع UDP)
     */
    private val TUNNEL_SENSITIVE = listOf("AllowTcpForwarding", "PermitTunnel", "GatewayPorts", "PermitRootLogin", "MaxSessions",
        "TCPKeepAlive", "ip_forward", "forwarding", "rp_filter")

    private val H = Severity.HIGH
    private val M = Severity.MEDIUM
    private val L = Severity.LOW
    private const val NOT_VPS = "غير مهم على خادم VPS — يمكنك تجاهله."

    /** شرح عربي لأشهر اختبارات Lynis (رقم الاختبار ← المعنى والحل) */
    private val INFO = mapOf(
        "PKGS-7392" to Info("توجد حزم عليها تحديثات أمنية لم تُنزَّل بعد.", "تحديث الحزم كلها. ممكن خدمة تعمل restart فالاتصال يقطع ثواني ويرجع.", H,
            "apt-get update -qq && apt-get -y -qq -o Dpkg::Options::=--force-confold -o Dpkg::Options::=--force-confdef upgrade"),
        "PKGS-7420" to Info("التحديثات الأمنية التلقائية غير مفعّلة.", "تثبيت unattended-upgrades وتفعيله، فتُنزَّل التحديثات الأمنية تلقائياً كل يوم.", M,
            "apt-get install -y -qq unattended-upgrades && dpkg-reconfigure -f noninteractive unattended-upgrades"),
        "PKGS-7346" to Info("توجد حزم أُزيلت وما زالت إعداداتها القديمة موجودة.", "مسح الإعدادات هذه القديمة (الحزم نفسها متشالة أصلاً).", L,
            "P=\$(dpkg -l | awk '/^rc/{print \$2}'); [ -z \"\$P\" ] || apt-get -y -qq purge \$P"),
        "PKGS-7370" to Info("لا يوجد debsums — وهو يتحقق من أن ملفات الحزم لم تتغيّر.", "تثبيت debsums.", L, "apt-get install -y -qq debsums"),
        "PKGS-7394" to Info("لا توجد أداة تعرض التحديثات الأمنية تلقائياً.", "تثبيت apt-show-versions.", L, "apt-get install -y -qq apt-show-versions"),
        "KRNL-5830" to Info("الخادم محتاج restart لكي التحديثات (kernel جديد) تشتغل.", "أعد تشغيل الخادم (reboot) في وقت لا تحتاج فيه الإنترنت (ستتوقف كل الطرق دقيقة أو دقيقتين).", M),
        "KRNL-5820" to Info("ملفات core dump غير ممنوعة — قد تكشف بيانات من الذاكرة إذا تعطّل برنامج.", "منع core dumps في limits.conf.", L,
            "grep -q '^\\* hard core 0' /etc/security/limits.conf || echo '* hard core 0' >> /etc/security/limits.conf"),
        "KRNL-6000" to Info("إعدادات الـ kernel (sysctl) ممكن تتشدّد.", "لا تغيّرها دفعة واحدة: بعض الإعدادات مثل forwarding يحتاجها النفق. اسأل أولاً عن كل إعداد.", M),
        "KRNL-5788" to Info("ملفات النواة (kernel) الحالية ناقصة أو غير متطابقة.", "غالباً تُصلَح بعد التحديث وإعادة التشغيل.", L),
        "NETW-3200" to Info("بروتوكولات شبكة غير مستخدمة (dccp/sctp/rds/tipc) متاحة.", "أغلقها في modprobe — النفق لا يستخدمها.", L,
            "for m in dccp sctp rds tipc; do grep -q \"install \$m /bin/true\" /etc/modprobe.d/snt-blacklist.conf 2>/dev/null || echo \"install \$m /bin/true\" >> /etc/modprobe.d/snt-blacklist.conf; done"),
        "NETW-2705" to Info("يوجد خادم DNS واحد فقط في الإعداد.", "الأفضل اثنان، لكنه على VPS عادةً ليس مشكلة.", L),
        "SSH-7408" to Info("إعدادات SSH ممكن تتشدّد أكثر.", "ليس كل اقتراح مناسباً: النفق يستخدم SSH. اسأل قبل أي تغيير.", M),
        "SSH-7440" to Info("SSH مفتوح لجميع المستخدمين.", "يمكنك تحديد من يحق له الدخول فقط (AllowUsers root tunnel) — اسأل أولاً.", L),
        "FIRE-4512" to Info("يبدو أن الجدار الناري (iptables) فارغ.", "تفعيل جدار ناري يحتاج تخطيطاً لكي لا يغلق منافذ النفق. اسأل أولاً.", H),
        "FIRE-4590" to Info("لا يوجد جدار ناري يعمل.", "تفعيل جدار ناري يحتاج تخطيطاً لكي لا يغلق منافذ النفق. اسأل أولاً.", H),
        "FIRE-4513" to Info("توجد قواعد جدار ناري لا تطابق أي شيء.", "راجع القواعد — غالباً قديمة.", L),
        "DEB-0880" to Info("لا يوجد fail2ban — وهو يحظر من يجرّب كلمات سر كثيرة على SSH.", "يحتاج إعداداً بحيث لا يحظر اتصالاتك أنت. اسأل أولاً.", M),
        "TOOL-5104" to Info("لا يوجد fail2ban.", "يحتاج إعداداً بحيث لا يحظر اتصالاتك أنت. اسأل أولاً.", M),
        "DEB-0280" to Info("لا يوجد libpam-tmpdir — وهو يمنح كل مستخدم مجلد /tmp خاصاً به.", "تثبيت libpam-tmpdir.", L, "apt-get install -y -qq libpam-tmpdir"),
        "DEB-0810" to Info("لا يوجد apt-listbugs.", "غير ضروري.", L),
        "DEB-0811" to Info("لا يوجد apt-listchanges.", "غير ضروري.", L),
        "DEB-0831" to Info("لا يوجد needrestart.", "غير ضروري — قد يعيد تشغيل خدمات النفق تلقائياً بعد التحديث.", L),
        "AUTH-9230" to Info("عدد مرات تشفير كلمات السر (rounds) قليل.", "ممكن يتزوّد في /etc/login.defs — تأثيره بسيط.", L),
        "AUTH-9262" to Info("لا يوجد مكتبة لفحص قوة كلمات السر.", "تثبيت libpam-pwquality — يؤثر على كلمات السر الجديدة فقط.", L, "apt-get install -y -qq libpam-pwquality"),
        "AUTH-9282" to Info("توجد حسابات بكلمة سر بلا تاريخ انتهاء.", "طبيعي لحساب root على VPS — غير ضروري.", L),
        "AUTH-9284" to Info("فيه حسابات مغلقة.", "راجعها إن لم تكن بحاجة إليها.", L),
        "AUTH-9286" to Info("مدة صلاحية كلمات السر غير محدّدة.", "غير ضروري إذا كان الدخول بالمفتاح.", L),
        "AUTH-9328" to Info("صلاحيات الملفات الجديدة الافتراضية (umask) ممكن تبقى أشد.", "تغيير umask قد يؤثر على السكربتات — غير ضروري.", L),
        "BOOT-5122" to Info("لا يوجد كلمة سر على GRUB.", NOT_VPS, L),
        "BOOT-5264" to Info("فيه خدمات systemd ممكن تتحمى أكثر.", "غير ضروري الآن — قد يؤثر على خدمات النفق.", L),
        "FILE-6310" to Info("مجلدات مثل /home و/tmp ليست على أقسام منفصلة.", NOT_VPS, L),
        "FILE-7524" to Info("فيه ملفات صلاحياتها أوسع من اللازم.", "راجع الملفات المذكورة في التفاصيل.", M),
        "FINT-4350" to Info("لا يوجد أداة لمراقبة تغيّر الملفات (مثل AIDE).", "غير ضروري الآن (ثقيلة قليلاً).", L),
        "HRDN-7222" to Info("أدوات البناء (مثل gcc) متاحة لكل المستخدمين.", "غير مهم إذا لم يوجد مستخدمون غيرك.", L),
        "HRDN-7230" to Info("لا يوجد أداة فحص برامج خبيثة.", "تثبيت rkhunter.", L, "apt-get install -y -qq rkhunter"),
        "LOGG-2146" to Info("تدوير السجلات (logrotate) فيه مشكلة.", "راجع /etc/logrotate.d.", L),
        "LOGG-2154" to Info("السجلات لا تُرسَل إلى خادم آخر.", "عادي لخادم واحد.", L),
        "LOGG-2190" to Info("توجد ملفات محذوفة ما زالت مفتوحة لدى برنامج.", "تُحلّ بإعادة تشغيل الخدمة أو الخادم.", L),
        "MAIL-8818" to Info("خدمة البريد تُعلن اسمها ونسختها.", "غير مهم إن لم تستخدم بريداً.", L),
        "NAME-4028" to Info("اسم النطاق الخاص بالخادم غير محدّد.", "غير مهم.", L),
        "NAME-4404" to Info("اسم الخادم غير موجود في /etc/hosts.", "غير مهم.", L),
        "PROC-3614" to Info("توجد عمليات تنتظر القرص الصلب كثيراً.", "راقب لو الخادم بطيء.", L),
        "SCHD-7704" to Info("فيه مهام مجدولة (cron).", "راجعها.", L),
        "SHLL-6220" to Info("جلسات shell بلا مهلة إغلاق.", "غير ضروري — قد يغلق جلسات لوحة الخادم.", L),
        "STRG-1840" to Info("منافذ USB غير مغلقة.", NOT_VPS, L),
        "STRG-1846" to Info("Firewire غير مغلق.", NOT_VPS, L),
        "USB-1000" to Info("تعريفات USB غير مغلقة.", NOT_VPS, L),
        "USB-3000" to Info("لا يوجد حماية لأجهزة USB.", NOT_VPS, L),
        "TIME-3104" to Info("مزامنة الوقت (NTP) لا تعمل أو لم يتأكد منها.", "مهمة: الشهادات وTLS محتاجين وقت مظبوط. تفعيل مزامنة systemd.", M,
            "timedatectl set-ntp true && timedatectl show -p NTPSynchronized"),
        "TOOL-5002" to Info("لا يوجد أداة إدارة إعدادات (مثل Ansible).", "عادي لخادم واحد.", L),
        "ACCT-9622" to Info("لا يوجد تسجيل للعمليات.", "غير ضروري.", L),
        "ACCT-9626" to Info("لا يوجد sysstat — وهو يسجّل استهلاك الخادم على مدار الوقت.", "تثبيت sysstat وتفعيله.", L,
            "apt-get install -y -qq sysstat && sed -i 's/^ENABLED=\"false\"/ENABLED=\"true\"/' /etc/default/sysstat && systemctl enable --now sysstat"),
        "ACCT-9628" to Info("لا يوجد auditd — وهو يسجّل الأحداث المهمة.", "غير ضروري الآن.", L),
        "BANN-7126" to Info("لا يوجد رسالة تحذير قبل الدخول.", "غير مهم.", L),
        "BANN-7130" to Info("لا يوجد رسالة تحذير قبل الدخول.", "غير مهم.", L),
        "HTTP-6640" to Info("nginx أو Apache ممكن يتحمى أكثر.", "اسأل أولاً — nginx يوزّع طرق النفق على 443.", L),
        "HTTP-6643" to Info("لا يوجد ModSecurity.", "لا حاجة إليه — لا يوجد موقع على الخادم.", L),
        "NGNX-2834" to Info("nginx يُعلن نسخته.", "ممكن تتخفي بـ server_tokens off — اسأل الأول.", L),
        "CRYP-7902" to Info("فيه شهادة SSL منتهية أو قربت تنتهي.", "جدّد الشهادة — إن كانت خاصة بالنفق فقد تتوقف الطرق.", H)
    )
}
