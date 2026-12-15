package com.redteam.snitunnel.net

import android.content.Context
import android.util.Base64

/**
 * تثبيت وإزالة أدوات الصيّاد على السيرفر (2.70) — مابيتنفّذش غير من الكارت بعد ما المستخدم يوافق.
 *
 *  - Nmap وtcpdump وunzip من apt (المستودع الرسمي للتوزيعة).
 *  - Nuclei v3.11.1 من إصدار GitHub الرسمي، والملف بيتأكد بالـ SHA-256 المكتوب هنا قبل ما يتفك.
 *  - قوالب فحص الشهادات (nuclei-templates v10.5.4 — ssl/) جاية جوه التطبيق وبتترفع للسيرفر؛ Nuclei مابينزّلش قوالب من النت.
 */
object HunterServerTools {
    const val NUCLEI_VER = "3.11.1"
    private const val SUM_AMD64 = "ea63d4ae232808cd7c6bc00d0142428e231fab59dae01042246097d195835ab6"
    private const val SUM_ARM64 = "8044e3d9768ba0a744b2872c1a87e813006f013da97ca9f50f7661a4203bec07"
    private const val DIR = HunterTools.TOOLS_DIR
    private const val HDIR = "/root/.snt-hunter"

    fun statusCmd() = "command -v nmap >/dev/null 2>&1 && echo HAVE_NMAP; [ -x $DIR/nuclei ] && echo HAVE_NUCLEI; " +
        "command -v tcpdump >/dev/null 2>&1 && echo HAVE_TCPDUMP; ls $HDIR/tpl 2>/dev/null | grep -c yaml | sed 's/^/TPL /'; " +
        "du -sm $DIR 2>/dev/null | awk '{print \"SIZE\", \$1}'; true"

    data class Status(val nmap: Boolean, val nuclei: Boolean, val tcpdump: Boolean, val templates: Int, val sizeMb: Int)

    fun parseStatus(out: String) = Status(
        nmap = out.contains("HAVE_NMAP"), nuclei = out.contains("HAVE_NUCLEI"), tcpdump = out.contains("HAVE_TCPDUMP"),
        templates = Regex("TPL (\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
        sizeMb = Regex("SIZE (\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: 0)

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
        apt-get install -y nmap tcpdump unzip >/dev/null 2>&1 || { apt-get update >/dev/null 2>&1; apt-get install -y nmap tcpdump unzip >/dev/null 2>&1; } || { echo APTFAIL; exit 0; }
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

    /** إزالة: Nuclei والنتايج ونسخة Nmap — tcpdump وunzip بيفضلوا (صغيرين وممكن حاجة تانية تستخدمهم) */
    fun removeCmd() = "rm -rf $DIR $HDIR; DEBIAN_FRONTEND=noninteractive apt-get remove -y nmap >/dev/null 2>&1; echo OK"

    fun explain(out: String): String = when {
        out.contains("OK") -> "اتثبّت ✓"
        out.contains("NOAPT") -> "السيرفر مش Debian/Ubuntu (مفيش apt-get)."
        out.contains("NOARCH") -> "معالج السيرفر مش مدعوم (محتاج x86_64 أو aarch64)."
        out.contains("NOSPACE") -> "مفيش مساحة كفاية على السيرفر (محتاج 1 جيجا فاضية في /opt)."
        out.contains("APTFAIL") -> "تثبيت Nmap/tcpdump من apt فشل."
        out.contains("NODL") -> "تنزيل Nuclei من GitHub فشل — السيرفر مش واصل لـ github.com؟"
        out.contains("BADSUM") -> "ملف Nuclei اللي نزل بصمته مش مطابقة — اتمسح ومااتثبّتش (للأمان)."
        else -> "التثبيت ماكملش."
    }
}
