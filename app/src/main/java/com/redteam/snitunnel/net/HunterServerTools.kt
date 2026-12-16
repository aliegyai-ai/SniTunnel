package com.redteam.snitunnel.net

import android.content.Context
import android.util.Base64

/**
 * تثبيت وإزالة أدوات الصيّاد على السيرفر (2.70) — مابيتنفّذش غير من الكارت بعد ما المستخدم يوافق.
 *
 *  - Nmap وtcpdump وunzip من apt (المستودع الرسمي للتوزيعة).
 *  - Nuclei v3.11.1 من إصدار GitHub الرسمي، والملف بيتأكد بالـ SHA-256 المكتوب هنا قبل ما يتفك.
 *  - قوالب فحص الشهادات (nuclei-templates v10.5.4 — ssl/) جاية جوه التطبيق وبتترفع للسيرفر؛ Nuclei مابينزّلش قوالب من النت.
 *  - 2.71: iperf3 من apt، وRealiTLScanner v0.2.3 (x86_64 بس) مبني من مصدره في GitHub Actions وجاي جوه التطبيق
 *    (assets/rts) — بيترفع للسيرفر ويتأكد ببصمته قبل ما يتحط في /opt/snt-tools.
 */
object HunterServerTools {
    const val NUCLEI_VER = "3.11.1"
    private const val SUM_AMD64 = "ea63d4ae232808cd7c6bc00d0142428e231fab59dae01042246097d195835ab6"
    private const val SUM_ARM64 = "8044e3d9768ba0a744b2872c1a87e813006f013da97ca9f50f7661a4203bec07"
    private const val DIR = HunterTools.TOOLS_DIR
    private const val HDIR = "/root/.snt-hunter"

    fun statusCmd() = "command -v nmap >/dev/null 2>&1 && echo HAVE_NMAP; [ -x $DIR/nuclei ] && echo HAVE_NUCLEI; " +
        "command -v tcpdump >/dev/null 2>&1 && echo HAVE_TCPDUMP; command -v iperf3 >/dev/null 2>&1 && echo HAVE_IPERF; " +
        "[ -x $DIR/RealiTLScanner ] && echo HAVE_RTS; uname -m | sed 's/^/ARCH /'; ls $HDIR/tpl 2>/dev/null | grep -c yaml | sed 's/^/TPL /'; " +
        "du -sm $DIR 2>/dev/null | awk '{print \"SIZE\", \$1}'; true"

    data class Status(val nmap: Boolean, val nuclei: Boolean, val tcpdump: Boolean, val templates: Int, val sizeMb: Int,
                      val iperf: Boolean = false, val rts: Boolean = false, val arch: String = "")

    fun parseStatus(out: String) = Status(
        nmap = out.contains("HAVE_NMAP"), nuclei = out.contains("HAVE_NUCLEI"), tcpdump = out.contains("HAVE_TCPDUMP"),
        templates = Regex("TPL (\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
        sizeMb = Regex("SIZE (\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
        iperf = out.contains("HAVE_IPERF"), rts = out.contains("HAVE_RTS"),
        arch = Regex("ARCH (\\S+)").find(out)?.groupValues?.get(1).orEmpty())

    /** النتيجة: OK أو NOAPT أو NOARCH أو NOSPACE أو NODL أو BADSUM أو APTFAIL */
    fun installCmd() = """
        command -v apt-get >/dev/null 2>&1 || { echo NOAPT; exit 0; }
        case "${'$'}(uname -m)" in
          x86_64) Z=nuclei_${NUCLEI_VER}_linux_amd64.zip; S=$SUM_AMD64 ;;
          aarch64) Z=nuclei_${NUCLEI_VER}_linux_arm64.zip; S=$SUM_ARM64 ;;
          *) echo NOARCH; exit 0 ;;
        esac
        mkdir -p $DIR $HDIR/tpl
        FREE=${'$'}(df -Pm $DIR | awk 'NR==2{print ${'$'}4}')
        [ "${'$'}{FREE:-0}" -ge 1024 ] || { echo NOSPACE; exit 0; }
        export DEBIAN_FRONTEND=noninteractive
        apt-get install -y nmap tcpdump unzip iperf3 >/dev/null 2>&1 || { apt-get update >/dev/null 2>&1; apt-get install -y nmap tcpdump unzip iperf3 >/dev/null 2>&1; } || { echo APTFAIL; exit 0; }
        cd $DIR
        U=https://github.com/projectdiscovery/nuclei/releases/download/v$NUCLEI_VER/${'$'}Z
        rm -f n.zip
        curl -fsSL --max-time 300 -o n.zip "${'$'}U" 2>/dev/null || wget -q -T 300 -O n.zip "${'$'}U" 2>/dev/null || { rm -f n.zip; echo NODL; exit 0; }
        echo "${'$'}S  n.zip" | sha256sum -c - >/dev/null 2>&1 || { rm -f n.zip; echo BADSUM; exit 0; }
        unzip -o -q n.zip nuclei && rm -f n.zip && chmod 755 nuclei && chown root:root nuclei
        echo OK
    """.trimIndent()

    /** أمر لكل قالب: بيكتبه في مجلد القوالب على السيرفر */
    fun templateCmds(ctx: Context): List<String> {
        val names = ctx.assets.list("nuclei").orEmpty().filter { it.endsWith(".yaml") }
        return listOf("rm -rf $HDIR/tpl; mkdir -p $HDIR/tpl") + names.map { n ->
            val b64 = ctx.assets.open("nuclei/$n").use { Base64.encodeToString(it.readBytes(), Base64.NO_WRAP) }
            "printf '%s' '$b64' | base64 -d > $HDIR/tpl/$n"
        }
    }

    // ---------- 2.71: RealiTLScanner ----------

    const val RTS_VER = "0.2.3"
    private const val RTS_TMP = "/tmp/snt-rts.gz"

    /** أداة البناء في أندرويد بتفك ملفات .gz في assets وتشيل الامتداد — فالملف ممكن يبقى rts-amd64 أو rts-amd64.gz */
    private fun rtsAsset(ctx: Context): String? = runCatching { ctx.assets.list("rts").orEmpty() }.getOrDefault(emptyArray())
        .let { l -> listOf("rts-amd64.gz", "rts-amd64").firstOrNull { it in l } }

    fun hasRtsAsset(ctx: Context) = rtsAsset(ctx) != null

    /** بيرفع RealiTLScanner (x86_64 بس) ويتأكد من بصمته. النتيجة: OK أو NOARCH أو NOASSET أو UPFAIL أو BADSUM */
    fun installRts(ctx: Context, sh: ServerShell): String {
        if (!hasRtsAsset(ctx)) return "NOASSET"
        val arch = sh.exec("uname -m", 10).out.trim()
        if (arch != "x86_64") return "NOARCH"
        val name = rtsAsset(ctx) ?: return "NOASSET"
        val raw = ctx.assets.open("rts/$name").use { it.readBytes() }
        val gz = if (name.endsWith(".gz")) raw else java.io.ByteArrayOutputStream().also { b ->
            java.util.zip.GZIPOutputStream(b).use { it.write(raw) } }.toByteArray()
        val sum = ctx.assets.open("rts/rts-amd64.sha256").bufferedReader().use { it.readText() }.trim().take(64)
        if (!sum.matches(Regex("[0-9a-f]{64}"))) return "NOASSET"
        if (!sh.putFile(RTS_TMP, gz)) return "UPFAIL"
        val out = sh.execRoot("mkdir -p $DIR && gunzip -c $RTS_TMP > $DIR/RealiTLScanner.new && rm -f $RTS_TMP && " +
            "echo '$sum  $DIR/RealiTLScanner.new' | sha256sum -c - >/dev/null 2>&1 && chmod 755 $DIR/RealiTLScanner.new && " +
            "mv $DIR/RealiTLScanner.new $DIR/RealiTLScanner && echo OK || { rm -f $DIR/RealiTLScanner.new $RTS_TMP; echo BADSUM; }", 60).out
        return if (out.contains("OK")) "OK" else "BADSUM"
    }

    /**
     * بيمسح نطاق /24 بتاع السيرفر نفسه (بطء: خيطين ومهلة 5 ثواني، 5 دقايق بالكتير) ويرجّع أسماء الشهادات
     * اللي بتدعم TLS 1.3 + h2 (تنفع لـ Reality). الـ IP بيتحسب على السيرفر ومابيتحفظش.
     */
    fun rtsScanCmd() = """
        IP=${'$'}(hostname -I | tr ' ' '\n' | grep -E '^[0-9]+\.' | grep -vE '^(10|127)\.|^192\.168\.|^172\.(1[6-9]|2[0-9]|3[01])\.' | head -1)
        [ -n "${'$'}IP" ] || { echo NOIP; exit 0; }
        [ -x $DIR/RealiTLScanner ] || { echo NORTS; exit 0; }
        mkdir -p $HDIR && cd $HDIR && rm -f reality.csv
        NET=${'$'}(echo ${'$'}IP | awk -F. '{print ${'$'}1"."${'$'}2"."${'$'}3".0/24"}')
        timeout 300 nice -n 10 $DIR/RealiTLScanner -addr "${'$'}NET" -port 443 -thread 2 -timeout 5 -out reality.csv >/dev/null 2>&1
        echo '#RTS'; tail -n +2 reality.csv 2>/dev/null | cut -d, -f9 | grep -v '^\*' | sort | uniq -c | sort -rn | head -30
    """.trimIndent()

    /** أسماء الشهادات من ناتج [rtsScanCmd] (الأكتر تكرار الأول) */
    fun parseRts(out: String): List<String> = out.substringAfter("#RTS", "").lines()
        .mapNotNull { it.trim().split(Regex("\\s+")).getOrNull(1) }
        .filter { it.contains('.') && it.matches(Regex("[A-Za-z0-9.-]+")) }.distinct()

    /** إزالة: Nuclei والنتايج ونسخة Nmap — tcpdump وunzip بيفضلوا (صغيرين وممكن حاجة تانية تستخدمهم) */
    fun removeCmd() = "rm -rf $DIR $HDIR; DEBIAN_FRONTEND=noninteractive apt-get remove -y nmap iperf3 >/dev/null 2>&1; echo OK"

    fun explain(out: String): String = when {
        out.contains("OK") -> "تم التثبيت ✓"
        out.contains("NOAPT") -> "الخادم ليس Debian/Ubuntu (لا يوجد apt-get)."
        out.contains("NOASSET") -> "RealiTLScanner غير موجود في هذه النسخة من التطبيق."
        out.contains("UPFAIL") -> "لم يكتمل رفع RealiTLScanner إلى الخادم — أعد المحاولة."
        out.contains("NOARCH") -> "معالج الخادم غير مدعوم (يتطلب x86_64 أو aarch64)."
        out.contains("NOSPACE") -> "لا توجد مساحة كافية على الخادم (يتطلب 1 جيجابايت فارغة في /opt)."
        out.contains("APTFAIL") -> "تثبيت Nmap/tcpdump من apt فشل" + (ServerFail.hint(out)?.let { " — $it" } ?: ": ${ServerFail.tail(out)}")
        out.contains("NODL") -> "تنزيل Nuclei من GitHub فشل — " + (ServerFail.hint(out) ?: "الخادم لا يصل إلى github.com؟")
        out.contains("BADSUM") -> "بصمة ملف Nuclei المنزَّل غير مطابقة — حُذف ولم يُثبَّت (للأمان)."
        out.isBlank() -> "لا يوجد ردّ من الخادم — أُغلقت الجلسة أو لم ينتهِ الأمر في المهلة."
        else -> "لم يكتمل التثبيت — " + (ServerFail.hint(out) ?: ServerFail.tail(out))
    }
}
