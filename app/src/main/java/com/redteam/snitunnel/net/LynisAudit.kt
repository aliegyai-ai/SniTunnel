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

    data class Item(val id: String, val text: String, val details: String) {
        /** الشرح بالعربي لو الاختبار معروف، وإلا النص الإنجليزي زي ما هو */
        val arabic: String? get() = AR[id]
        /** تحذير خاص: التغيير ده ممكن يقطع النفق */
        val tunnelRisk: Boolean get() = TUNNEL_SENSITIVE.any { details.contains(it, ignoreCase = true) }
    }

    data class Report(
        val score: Int?,
        val version: String,
        val date: String,
        val os: String,
        val tests: Int,
        val warnings: List<Item>,
        val suggestions: List<Item>
    )

    fun parse(text: String): Report? {
        val lines = text.lines()
        if (lines.none { it.startsWith("hardening_index=") || it.startsWith("warning[]=") || it.startsWith("suggestion[]=") }) return null
        fun v(k: String) = lines.firstOrNull { it.startsWith("$k=") }?.substringAfter('=')?.trim().orEmpty()
        fun items(k: String) = lines.filter { it.startsWith("$k[]=") }.map { l ->
            val p = l.substringAfter('=').split('|')
            Item(p.getOrElse(0) { "" }.trim(), p.getOrElse(1) { "" }.trim(), p.getOrElse(2) { "" }.trim().let { if (it == "-") "" else it })
        }.distinctBy { it.id + it.text + it.details }
        return Report(
            score = v("hardening_index").toIntOrNull(),
            version = v("lynis_version"),
            date = v("report_datetime_end").replace('T', ' ').take(16),
            os = listOf(v("os_name"), v("os_version")).filter { it.isNotBlank() }.joinToString(" "),
            tests = v("lynis_tests_done").toIntOrNull() ?: 0,
            warnings = items("warning"),
            // الاقتراحات اللي ليها شرح عربي الأول (دي الأهم والمعروفة)
            suggestions = items("suggestion").sortedBy { if (it.arabic != null) 0 else 1 }
        )
    }

    /** معنى الدرجة بالكلام */
    fun scoreLabel(s: Int): String = when {
        s >= 80 -> "ممتازة"
        s >= 65 -> "كويسة"
        s >= 50 -> "متوسطة — زي أغلب السيرفرات الجديدة"
        else -> "ضعيفة — محتاجة شغل"
    }

    /** إعدادات SSH اللي النفق محتاجها: لو Lynis اقترح يقفلها، نحذّر */
    private val TUNNEL_SENSITIVE = listOf("AllowTcpForwarding", "PermitTunnel", "GatewayPorts", "PermitRootLogin", "MaxSessions", "TCPKeepAlive")

    /** شرح عربي لأشهر اختبارات Lynis (رقم الاختبار ← المعنى) */
    private val AR = mapOf(
        "SSH-7408" to "إعدادات SSH ممكن تتشدّد أكتر. خد بالك: مش كل اقتراح ينفع، لأن النفق بيستخدم SSH.",
        "SSH-7440" to "SSH مفتوح لكل المستخدمين — ممكن تحدد مين بس يدخل (AllowUsers).",
        "AUTH-9230" to "عدد مرات تشفير كلمات السر (rounds) قليل — ممكن يتزوّد.",
        "AUTH-9262" to "مفيش مكتبة لفحص قوة كلمات السر (زي libpam-pwquality).",
        "AUTH-9282" to "فيه حسابات بكلمة سر مالهاش تاريخ انتهاء.",
        "AUTH-9284" to "فيه حسابات مقفولة — راجعها لو مش محتاجها.",
        "AUTH-9286" to "مدة صلاحية كلمات السر مش متحددة (أقل وأقصى عمر).",
        "AUTH-9328" to "صلاحيات الملفات الجديدة الافتراضية (umask) ممكن تبقى أشد.",
        "BOOT-5122" to "مفيش كلمة سر على GRUB (مهمة لو حد عنده وصول فعلي للجهاز — على VPS مش مهمة أوي).",
        "BOOT-5264" to "فيه خدمات systemd ممكن تتحمى أكتر (systemd-analyze security).",
        "DEB-0280" to "مفيش libpam-tmpdir — بيدّي كل مستخدم مجلد /tmp خاص بيه.",
        "DEB-0810" to "مفيش apt-listbugs — بيعرض المشاكل المعروفة قبل تحديث الحزم.",
        "DEB-0811" to "مفيش apt-listchanges — بيعرض التغييرات قبل التحديث.",
        "DEB-0831" to "مفيش needrestart — بيقول أي خدمات محتاجة restart بعد التحديث.",
        "DEB-0880" to "مفيش fail2ban — بيحظر اللي بيجرّب كلمات سر كتير على SSH.",
        "FILE-6310" to "مجلدات زي /home أو /tmp أو /var مش على أقسام منفصلة (عادي في VPS).",
        "FILE-7524" to "فيه ملفات صلاحياتها أوسع من اللازم.",
        "FINT-4350" to "مفيش أداة لمراقبة تغيّر الملفات (زي AIDE).",
        "FIRE-4512" to "الجدار الناري (iptables) شكله فاضي أو مش متفعّل.",
        "FIRE-4513" to "فيه قواعد جدار ناري مابتتطابقش مع أي حاجة.",
        "FIRE-4590" to "مفيش جدار ناري شغّال.",
        "HRDN-7222" to "أدوات البناء (زي gcc) متاحة لكل المستخدمين — الأفضل تبقى لـ root بس.",
        "HRDN-7230" to "مفيش أداة فحص برامج خبيثة (زي rkhunter أو chkrootkit).",
        "KRNL-5788" to "ملفات الـ kernel الحالي ناقصة أو مش متطابقة.",
        "KRNL-5820" to "ملفات core dump مش ممنوعة — ممكن تكشف بيانات من الذاكرة.",
        "KRNL-5830" to "السيرفر محتاج restart عشان التحديثات (kernel جديد) تشتغل.",
        "KRNL-6000" to "إعدادات الـ kernel (sysctl) ممكن تتشدّد — زي منع redirects وتسجيل الحزم الغريبة.",
        "LOGG-2146" to "تدوير السجلات (logrotate) فيه مشكلة.",
        "LOGG-2154" to "السجلات مش بتتبعت لسيرفر تاني (عادي لسيرفر واحد).",
        "LOGG-2190" to "فيه ملفات متمسوحة لسه مفتوحة عند برنامج.",
        "MAIL-8818" to "خدمة البريد بتعلن عن نفسها (اسمها ونسختها) — الأفضل تخفيها.",
        "NAME-4028" to "اسم الدومين (domain name) بتاع السيرفر مش متحدد.",
        "NAME-4404" to "اسم السيرفر مش موجود في /etc/hosts.",
        "NETW-2705" to "فيه سيرفر DNS واحد بس في الإعداد — الأفضل اتنين.",
        "NETW-3200" to "بروتوكولات شبكة مش مستخدمة (dccp/sctp/rds/tipc) ممكن تتقفل.",
        "PKGS-7346" to "فيه حزم اتشالت وإعداداتها لسه موجودة (ممكن تتنضّف).",
        "PKGS-7370" to "مفيش debsums — بيتأكد إن ملفات الحزم ماتغيّرتش.",
        "PKGS-7392" to "فيه حزم محتاجة تحديث أمني — شغّل: apt update && apt upgrade.",
        "PKGS-7394" to "مفيش أداة بتعرض التحديثات الأمنية لوحدها.",
        "PKGS-7420" to "التحديثات الأمنية التلقائية مش متفعّلة (unattended-upgrades).",
        "PROC-3614" to "فيه عمليات بتستنى قراءة/كتابة على الهارد كتير.",
        "SCHD-7704" to "فيه مهام مجدولة (cron) — راجعها.",
        "SHLL-6220" to "مفيش مهلة لقفل جلسات الـ shell اللي مفتوحة من غير استخدام (TMOUT).",
        "STRG-1840" to "منافذ USB مش مقفولة (مش مهمة على VPS).",
        "STRG-1846" to "Firewire مش مقفول (مش مهم على VPS).",
        "TIME-3104" to "مزامنة الوقت (NTP) مش شغّالة أو مش متأكد منها.",
        "TOOL-5002" to "مفيش أداة إدارة إعدادات (زي Ansible) — عادي لسيرفر واحد.",
        "TOOL-5104" to "مفيش fail2ban — بيحظر اللي بيجرّب كلمات سر كتير.",
        "USB-1000" to "تعريفات USB مش مقفولة (مش مهمة على VPS).",
        "USB-3000" to "مفيش حماية لأجهزة USB (مش مهمة على VPS).",
        "ACCT-9622" to "مفيش تسجيل للعمليات (process accounting).",
        "ACCT-9626" to "مفيش sysstat — بيسجّل استهلاك السيرفر على مدار الوقت.",
        "ACCT-9628" to "مفيش auditd — بيسجّل الأحداث المهمة على السيرفر.",
        "BANN-7126" to "مفيش رسالة تحذير قانونية قبل الدخول (مش مهمة).",
        "BANN-7130" to "مفيش رسالة تحذير قانونية قبل الدخول (مش مهمة).",
        "HTTP-6640" to "nginx أو Apache ممكن يتحمى أكتر.",
        "HTTP-6643" to "مفيش ModSecurity (جدار حماية لمواقع الويب).",
        "NGNX-2834" to "nginx بيعلن عن نسخته — ممكن تتخفي (server_tokens off).",
        "CRYP-7902" to "فيه شهادة SSL منتهية أو قربت تنتهي."
    )
}
