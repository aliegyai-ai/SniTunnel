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
            if (items.size > 25) appendLine("  … و${items.size - 25} كمان")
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
        s >= 65 -> "كويسة"
        s >= 50 -> "متوسطة — زي أغلب السيرفرات الجديدة"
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
    private const val NOT_VPS = "مش مهم على سيرفر VPS — ممكن تتجاهله."

    /** شرح عربي لأشهر اختبارات Lynis (رقم الاختبار ← المعنى والحل) */
    private val INFO = mapOf(
        "PKGS-7392" to Info("فيه حزم عليها تحديثات أمنية لسه مانزلتش.", "تحديث الحزم كلها. ممكن خدمة تعمل restart فالاتصال يقطع ثواني ويرجع.", H,
            "apt-get update -qq && apt-get -y -qq -o Dpkg::Options::=--force-confold -o Dpkg::Options::=--force-confdef upgrade"),
        "PKGS-7420" to Info("التحديثات الأمنية التلقائية مش متفعّلة.", "تثبيت unattended-upgrades وتفعيله، فالتحديثات الأمنية تنزل لوحدها كل يوم.", M,
            "apt-get install -y -qq unattended-upgrades && dpkg-reconfigure -f noninteractive unattended-upgrades"),
        "PKGS-7346" to Info("فيه حزم اتشالت وإعداداتها القديمة لسه موجودة.", "مسح الإعدادات القديمة دي (الحزم نفسها متشالة أصلاً).", L,
            "P=\$(dpkg -l | awk '/^rc/{print \$2}'); [ -z \"\$P\" ] || apt-get -y -qq purge \$P"),
        "PKGS-7370" to Info("مفيش debsums — بيتأكد إن ملفات الحزم ماتغيّرتش.", "تثبيت debsums.", L, "apt-get install -y -qq debsums"),
        "PKGS-7394" to Info("مفيش أداة بتعرض التحديثات الأمنية لوحدها.", "تثبيت apt-show-versions.", L, "apt-get install -y -qq apt-show-versions"),
        "KRNL-5830" to Info("السيرفر محتاج restart عشان التحديثات (kernel جديد) تشتغل.", "اعمل reboot للسيرفر في وقت مش محتاج فيه النت (كل الطرق هتقف دقيقة أو اتنين).", M),
        "KRNL-5820" to Info("ملفات core dump مش ممنوعة — ممكن تكشف بيانات من الذاكرة لو برنامج وقع.", "منع core dumps في limits.conf.", L,
            "grep -q '^\\* hard core 0' /etc/security/limits.conf || echo '* hard core 0' >> /etc/security/limits.conf"),
        "KRNL-6000" to Info("إعدادات الـ kernel (sysctl) ممكن تتشدّد.", "ماتغيّرهاش مرة واحدة: فيه إعدادات زي forwarding النفق محتاجها. اسأل الأول عن كل إعداد.", M),
        "KRNL-5788" to Info("ملفات الـ kernel الحالي ناقصة أو مش متطابقة.", "غالباً بتتصلّح بعد التحديث والـ reboot.", L),
        "NETW-3200" to Info("بروتوكولات شبكة مش مستخدمة (dccp/sctp/rds/tipc) متاحة.", "قفلها في modprobe — النفق مابيستخدمهاش.", L,
            "for m in dccp sctp rds tipc; do grep -q \"install \$m /bin/true\" /etc/modprobe.d/snt-blacklist.conf 2>/dev/null || echo \"install \$m /bin/true\" >> /etc/modprobe.d/snt-blacklist.conf; done"),
        "NETW-2705" to Info("فيه سيرفر DNS واحد بس في الإعداد.", "الأفضل اتنين، بس على VPS عادة مش مشكلة.", L),
        "SSH-7408" to Info("إعدادات SSH ممكن تتشدّد أكتر.", "مش كل اقتراح ينفع: النفق بيستخدم SSH. اسأل قبل أي تغيير.", M),
        "SSH-7440" to Info("SSH مفتوح لكل المستخدمين.", "ممكن تحدد مين بس يدخل (AllowUsers root tunnel) — اسأل الأول.", L),
        "FIRE-4512" to Info("الجدار الناري (iptables) شكله فاضي.", "تفعيل جدار ناري محتاج تخطيط عشان مايقفلش بورتات النفق. اسأل الأول.", H),
        "FIRE-4590" to Info("مفيش جدار ناري شغّال.", "تفعيل جدار ناري محتاج تخطيط عشان مايقفلش بورتات النفق. اسأل الأول.", H),
        "FIRE-4513" to Info("فيه قواعد جدار ناري مابتتطابقش مع أي حاجة.", "راجع القواعد — غالباً قديمة.", L),
        "DEB-0880" to Info("مفيش fail2ban — بيحظر اللي بيجرّب كلمات سر كتير على SSH.", "محتاج إعداد بحيث مايحظرش اتصالاتك انت. اسأل الأول.", M),
        "TOOL-5104" to Info("مفيش fail2ban.", "محتاج إعداد بحيث مايحظرش اتصالاتك انت. اسأل الأول.", M),
        "DEB-0280" to Info("مفيش libpam-tmpdir — بيدّي كل مستخدم /tmp خاص بيه.", "تثبيت libpam-tmpdir.", L, "apt-get install -y -qq libpam-tmpdir"),
        "DEB-0810" to Info("مفيش apt-listbugs.", "مش ضروري.", L),
        "DEB-0811" to Info("مفيش apt-listchanges.", "مش ضروري.", L),
        "DEB-0831" to Info("مفيش needrestart.", "مش ضروري — ممكن يعيد تشغيل خدمات النفق لوحده بعد التحديث.", L),
        "AUTH-9230" to Info("عدد مرات تشفير كلمات السر (rounds) قليل.", "ممكن يتزوّد في /etc/login.defs — تأثيره بسيط.", L),
        "AUTH-9262" to Info("مفيش مكتبة لفحص قوة كلمات السر.", "تثبيت libpam-pwquality — بتأثر على كلمات السر الجديدة بس.", L, "apt-get install -y -qq libpam-pwquality"),
        "AUTH-9282" to Info("فيه حسابات بكلمة سر مالهاش تاريخ انتهاء.", "عادي لحساب root على VPS — مش ضروري.", L),
        "AUTH-9284" to Info("فيه حسابات مقفولة.", "راجعها لو مش محتاجها.", L),
        "AUTH-9286" to Info("مدة صلاحية كلمات السر مش متحددة.", "مش ضروري لو الدخول بالمفتاح.", L),
        "AUTH-9328" to Info("صلاحيات الملفات الجديدة الافتراضية (umask) ممكن تبقى أشد.", "تغيير umask ممكن يأثر على سكربتات — مش ضروري.", L),
        "BOOT-5122" to Info("مفيش كلمة سر على GRUB.", NOT_VPS, L),
        "BOOT-5264" to Info("فيه خدمات systemd ممكن تتحمى أكتر.", "مش ضروري دلوقتي — ممكن يأثر على خدمات النفق.", L),
        "FILE-6310" to Info("مجلدات زي /home و/tmp مش على أقسام منفصلة.", NOT_VPS, L),
        "FILE-7524" to Info("فيه ملفات صلاحياتها أوسع من اللازم.", "راجع الملفات المذكورة في التفاصيل.", M),
        "FINT-4350" to Info("مفيش أداة لمراقبة تغيّر الملفات (زي AIDE).", "مش ضروري دلوقتي (تقيلة شوية).", L),
        "HRDN-7222" to Info("أدوات البناء (زي gcc) متاحة لكل المستخدمين.", "مش مهم لو مفيش مستخدمين غيرك.", L),
        "HRDN-7230" to Info("مفيش أداة فحص برامج خبيثة.", "تثبيت rkhunter.", L, "apt-get install -y -qq rkhunter"),
        "LOGG-2146" to Info("تدوير السجلات (logrotate) فيه مشكلة.", "راجع /etc/logrotate.d.", L),
        "LOGG-2154" to Info("السجلات مش بتتبعت لسيرفر تاني.", "عادي لسيرفر واحد.", L),
        "LOGG-2190" to Info("فيه ملفات متمسوحة لسه مفتوحة عند برنامج.", "بتتحل بـ restart للخدمة أو السيرفر.", L),
        "MAIL-8818" to Info("خدمة البريد بتعلن عن اسمها ونسختها.", "مش مهم لو مش بتستخدم بريد.", L),
        "NAME-4028" to Info("اسم الدومين بتاع السيرفر مش متحدد.", "مش مهم.", L),
        "NAME-4404" to Info("اسم السيرفر مش موجود في /etc/hosts.", "مش مهم.", L),
        "PROC-3614" to Info("فيه عمليات بتستنى الهارد كتير.", "راقب لو السيرفر بطيء.", L),
        "SCHD-7704" to Info("فيه مهام مجدولة (cron).", "راجعها.", L),
        "SHLL-6220" to Info("جلسات الـ shell مالهاش مهلة قفل.", "مش ضروري — ممكن يقفل جلسات لوحة السيرفر.", L),
        "STRG-1840" to Info("منافذ USB مش مقفولة.", NOT_VPS, L),
        "STRG-1846" to Info("Firewire مش مقفول.", NOT_VPS, L),
        "USB-1000" to Info("تعريفات USB مش مقفولة.", NOT_VPS, L),
        "USB-3000" to Info("مفيش حماية لأجهزة USB.", NOT_VPS, L),
        "TIME-3104" to Info("مزامنة الوقت (NTP) مش شغّالة أو مش متأكد منها.", "مهمة: الشهادات وTLS محتاجين وقت مظبوط. تفعيل مزامنة systemd.", M,
            "timedatectl set-ntp true && timedatectl show -p NTPSynchronized"),
        "TOOL-5002" to Info("مفيش أداة إدارة إعدادات (زي Ansible).", "عادي لسيرفر واحد.", L),
        "ACCT-9622" to Info("مفيش تسجيل للعمليات.", "مش ضروري.", L),
        "ACCT-9626" to Info("مفيش sysstat — بيسجّل استهلاك السيرفر على مدار الوقت.", "تثبيت sysstat وتفعيله.", L,
            "apt-get install -y -qq sysstat && sed -i 's/^ENABLED=\"false\"/ENABLED=\"true\"/' /etc/default/sysstat && systemctl enable --now sysstat"),
        "ACCT-9628" to Info("مفيش auditd — بيسجّل الأحداث المهمة.", "مش ضروري دلوقتي.", L),
        "BANN-7126" to Info("مفيش رسالة تحذير قبل الدخول.", "مش مهم.", L),
        "BANN-7130" to Info("مفيش رسالة تحذير قبل الدخول.", "مش مهم.", L),
        "HTTP-6640" to Info("nginx أو Apache ممكن يتحمى أكتر.", "اسأل الأول — nginx بيوزّع طرق النفق على 443.", L),
        "HTTP-6643" to Info("مفيش ModSecurity.", "مش محتاجه — مفيش موقع على السيرفر.", L),
        "NGNX-2834" to Info("nginx بيعلن عن نسخته.", "ممكن تتخفي بـ server_tokens off — اسأل الأول.", L),
        "CRYP-7902" to Info("فيه شهادة SSL منتهية أو قربت تنتهي.", "جدّد الشهادة — لو بتاعة النفق ممكن الطرق تقف.", H)
    )
}
