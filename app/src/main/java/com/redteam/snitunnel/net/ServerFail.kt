package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.72: سبب فشل أي أداة سيرفر بكلام مفهوم بدل «فشل» أو «جرّب تاني».
 *
 * - [connect]: أسباب فشل الدخول (باسوورد، البورت محجوب، السيرفر رافض، الاسم مش بيتحل…).
 * - [exec]: أسباب فشل أمر على السيرفر من ناتجه وكود الخروج (apt مشغول، مساحة خلصت، مفيش نت على السيرفر…).
 * - [record]: بيكتب السبب في السجل (Logs) وبيحفظ آخر 20 خطأ عشان يظهروا في «تقرير شامل».
 */
object ServerFail {
    private const val PREF = "server_fail"
    private const val KEEP = 20

    data class Entry(val tool: String, val step: String, val reason: String, val at: Long)

    /** أسباب فشل الدخول للسيرفر */
    fun connect(e: Throwable, user: String = "root", triedKey: Boolean = false): String {
        val m = (e.message.orEmpty() + " " + (e.cause?.message.orEmpty())).trim()
        val l = m.lowercase()
        return when {
            e is net.schmizz.sshj.userauth.UserAuthException || "exhausted available authentication" in l ->
                if (user == "root")
                    (if (triedKey) "السيرفر رفض الدخول. لو لسه ماضفتش مفتاح اللوحة للسيرفر، اضغط \"نسخ أمر التجهيز\" والصقه في Termux مرة واحدة."
                     else "السيرفر مش بيسمح لـ root يدخل بالباسورد (PermitRootLogin without-password). استخدم الدخول بالمفتاح.")
                else "اسم المستخدم أو الباسورد غلط."
            "mismatch" in l -> m
            e is java.net.UnknownHostException || "unable to resolve" in l || "no address associated" in l ->
                "اسم السيرفر مش بيتحل — الدومين مكتوب غلط، أو DNS الشبكة دي حاجبه."
            "connection refused" in l || e is java.net.ConnectException && "refused" in l ->
                "السيرفر رفض الاتصال على بورت SSH — خدمة SSH واقفة أو الفايروول قافل البورت."
            "connection reset" in l || "broken pipe" in l || "eof" in l && "ssh" in l ->
                "الاتصال اتقطع في السكة (Connection reset) — الشبكة دي غالباً بتقطع SSH. جرّب من جوه النفق أو على واي فاي."
            "network is unreachable" in l || "no route to host" in l ->
                "مفيش طريق للسيرفر من الشبكة دي (No route) — النت واقع أو الـ IP محجوب."
            e is java.net.SocketTimeoutException || "timed out" in l || "timeout" in l ->
                "السيرفر ماردّش في المهلة — البورت محجوب على الشبكة دي أو السيرفر واقع."
            e is javax.net.ssl.SSLException || "handshake" in l ->
                "مصافحة TLS للجسر اتقطعت — الشبكة بتقفل الاسم (SNI) ده. جرّب طريقة SSH تانية."
            else -> of(e)
        }
    }

    /** سبب عام لأي استثناء (من غير ما نسيب «فشل» فاضية) */
    fun of(e: Throwable): String {
        val m = e.message.orEmpty()
        val l = m.lowercase()
        return when {
            "not connected" in l || "socket closed" in l || "session" in l && "closed" in l || "broken pipe" in l ->
                "الجلسة مع السيرفر اتقفلت في النص — افتح لوحة السيرفر واتصل تاني."
            e is java.net.SocketTimeoutException || "timed out" in l -> "السيرفر ماردّش في المهلة."
            e is java.io.FileNotFoundException -> "ملف مش موجود: ${m.take(120)}"
            else -> (e.javaClass.simpleName + (if (m.isNotBlank()) ": " + m.take(160) else "")).trim()
        }
    }

    /**
     * سبب فشل أمر من ناتجه وكوده. [r] = null لو الأمر نفسه ماتنفّذش ([e] بيشرح ليه).
     * بيرجّع null لو الأمر نجح (كود 0).
     */
    fun exec(r: ServerShell.Exec?, e: Throwable? = null, timeoutSec: Long = 25): String? {
        if (r == null) return e?.let { of(it) } ?: "الأمر ماتنفّذش."
        if (r.code == 0) return null
        if (r.code == null) return "الأمر ماخلصش في المهلة ($timeoutSec ثانية) — السيرفر بطيء أو الأمر واقف."
        return hint(r.out, r.code) ?: ("خرج بكود ${r.code}" + tail(r.out).let { if (it.isBlank()) "" else ": $it" })
    }

    /** السبب من نص الناتج نفسه (لو فيه علامة معروفة) — null لو مفيش */
    fun hint(out: String, code: Int? = null): String? {
        val o = out.lowercase()
        val notFound = Regex("""(?:^|\s)([\w./-]+): (?:command )?not found""").find(out)?.groupValues?.getOrNull(1)
        return when {
            "could not get lock" in o || "unable to acquire the dpkg frontend lock" in o || "dpkg was interrupted" in o ->
                "apt مشغول بعملية تانية (غالباً تحديث تلقائي) — استنى دقيقة وجرّب تاني."
            "temporary failure resolving" in o || "could not resolve host" in o ->
                "السيرفر مش قادر يحل أسماء المواقع (DNS) — النت على السيرفر نفسه فيه مشكلة."
            "unable to locate package" in o || "has no installation candidate" in o ->
                "الباكدج مش موجودة في مصادر apt — محتاج apt-get update الأول."
            "no space left on device" in o -> "مساحة السيرفر خلصت — امسح ملفات قديمة (journal أو /tmp)."
            "a password is required" in o || ("sudo:" in o && "password" in o) ->
                "المستخدم مش root ومحتاج sudo من غير باسورد — ادخل بحساب root."
            code == 127 || notFound != null -> "أمر مش موجود على السيرفر" + (notFound?.let { ": $it" } ?: "") + "."
            code == 126 || "permission denied" in o -> "مفيش صلاحية لتشغيل الأمر (Permission denied)."
            code == 137 || Regex("""\bkilled\b""").containsMatchIn(o) -> "العملية اتقتلت — غالباً رام السيرفر خلصت."
            "curl: (28)" in o || "curl: (7)" in o || "failed to connect" in o || "connection timed out" in o ->
                "السيرفر مش قادر يوصل للموقع اللي بينزّل منه (GitHub مثلاً)."
            "curl: (22)" in o || "404 not found" in o -> "الملف مش موجود على الرابط (404)."
            ("sha256" in o || "checksum" in o) && ("fail" in o || "mismatch" in o) ->
                "بصمة الملف اللي اتنزّل مش مطابقة — التثبيت اتلغى للأمان."
            "job for" in o && "failed" in o -> "الخدمة مش راضية تشتغل — افتح سجلّها من لوحة السيرفر."
            else -> null
        }
    }

    /** آخر سطرين مفيدين من الناتج */
    fun tail(out: String, n: Int = 2): String =
        out.lines().map { it.trim() }.filter { it.isNotBlank() }.takeLast(n).joinToString(" · ").take(180)

    /** بيكتب السبب في السجل ويحفظه للتقرير — بيرجّع نص جاهز للعرض «الخطوة: السبب» */
    fun record(ctx: Context?, tool: String, step: String, reason: String): String {
        AppLog.w(tool, "$step فشل — $reason")
        ctx?.let { c ->
            runCatching {
                synchronized(this) {
                    val sp = c.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    val a = runCatching { JSONArray(sp.getString("list", "[]")) }.getOrDefault(JSONArray())
                    val out = JSONArray().put(JSONObject().put("tool", tool).put("step", step).put("why", reason)
                        .put("at", System.currentTimeMillis()))
                    for (i in 0 until minOf(a.length(), KEEP - 1)) out.put(a.get(i))
                    sp.edit().putString("list", out.toString()).apply()
                }
            }
        }
        return "$step: $reason"
    }

    /** اختصار: لو الأمر فشل يسجّل السبب ويرجّعه، ولو نجح يرجّع null */
    fun check(ctx: Context?, tool: String, step: String, r: ServerShell.Exec?, e: Throwable? = null, timeoutSec: Long = 25): String? =
        exec(r, e, timeoutSec)?.let { record(ctx, tool, step, it) }

    fun recent(ctx: Context): List<Entry> = runCatching {
        val a = JSONArray(ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("list", "[]"))
        (0 until a.length()).map { i -> a.getJSONObject(i).let {
            Entry(it.optString("tool"), it.optString("step"), it.optString("why"), it.optLong("at")) } }
    }.getOrDefault(emptyList())
}
