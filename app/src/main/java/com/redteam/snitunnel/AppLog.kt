package com.redteam.snitunnel

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

enum class LogLevel(val letter: String) { INFO("I"), WARN("W"), ERROR("E") }

data class LogEntry(val time: Long, val level: LogLevel, val tag: String, val msg: String)

/**
 * سجل أحداث التطبيق: بيتحفظ في الذاكرة (آخر 600 سطر) وفي ملف filesDir/tunnel.log
 * عشان يفضل موجود حتى لو التطبيق/السيرفس اتقفل. آمن للاستخدام من أي Thread.
 * مهم: ما بنكتبش الباسورد في السجل أبداً.
 */
object AppLog {
    private const val MAX_ENTRIES = 600
    private const val MAX_FILE_BYTES = 256 * 1024L

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries

    private val lock = Any()
    @Volatile private var file: File? = null
    @Volatile private var appCtx: Context? = null
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val fullFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "applog-io").apply { isDaemon = true }
    }

    /** بيتنادى من MainActivity ومن الـ Service (آمن لو اتنادى أكتر من مرة) */
    fun init(ctx: Context) {
        synchronized(lock) {
            if (file != null) return
            val app = ctx.applicationContext
            appCtx = app
            val f = File(app.filesDir, "tunnel.log")
            file = f
            val loaded = readTail(f)
            if (loaded.isNotEmpty()) _entries.value = loaded
            if (f.length() > MAX_FILE_BYTES) rewrite(f, loaded)
        }
        // لو التطبيق وقع المرة اللي فاتت — نعرض السبب في السجل
        CrashCatcher.takeLast(ctx)?.let { (time, text) ->
            log(LogLevel.ERROR, "Crash", "التطبيق انهار في ${fullFmt.format(Date(time))} — $text")
        }
    }

    fun i(tag: String, msg: String) = log(LogLevel.INFO, tag, msg)
    fun w(tag: String, msg: String, t: Throwable? = null) = log(LogLevel.WARN, tag, withThrowable(msg, t))
    fun e(tag: String, msg: String, t: Throwable? = null) = log(LogLevel.ERROR, tag, withThrowable(msg, t))

    private fun withThrowable(msg: String, t: Throwable?) =
        if (t == null) msg else "$msg — ${t.describe()}"

    fun log(level: LogLevel, tag: String, msg: String) {
        val entry = LogEntry(System.currentTimeMillis(), level, tag, msg)
        synchronized(lock) {
            val cur = _entries.value
            _entries.value = if (cur.size >= MAX_ENTRIES) cur.drop(cur.size - MAX_ENTRIES + 1) + entry
            else cur + entry
        }
        val prio = when (level) {
            LogLevel.INFO -> Log.INFO; LogLevel.WARN -> Log.WARN; LogLevel.ERROR -> Log.ERROR
        }
        Log.println(prio, "SniTunnel/$tag", msg)
        persist(entry)
    }

    fun clear() {
        synchronized(lock) { _entries.value = emptyList() }
        io.execute { try { file?.writeText("") } catch (_: Exception) {} }
    }

    fun formatLine(e: LogEntry, withDate: Boolean = false): String {
        val ts = synchronized(timeFmt) {
            if (withDate) fullFmt.format(Date(e.time)) else timeFmt.format(Date(e.time))
        }
        return "$ts ${e.level.letter}/${e.tag}: ${e.msg}"
    }

    /**
     * نص كامل للنسخ/المشاركة: رأس فيه معلومات الجهاز والإحصائيات + السطور.
     * 2.98.1: [maxChars] — النص اللي بيتلصق في المحادثة بيتقطع عند 20000 حرف (التقرير اتقطع وراحت أحدث السطور)،
     * فبنشيل الأقدم لحد ما النص يدخل في الحد، والأحدث يفضل. [keep] = فلتر إضافي (الفئة/المستوى اللي مختارهم في شاشة السجل).
     */
    fun dump(onlyProblems: Boolean = false, maxLines: Int = MAX_ENTRIES, maxChars: Int = Int.MAX_VALUE,
             keep: (LogEntry) -> Boolean = { true }): String {
        val ctx = appCtx
        val ver = try {
            ctx?.packageManager?.getPackageInfo(ctx.packageName, 0)?.versionName
        } catch (_: Exception) { null } ?: "?"
        val now = System.currentTimeMillis()
        val head = buildString {
            appendLine("SniTunnel $ver | Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) | ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("وقت التصدير: " + synchronized(timeFmt) { fullFmt.format(Date(now)) })
            appendLine(VpnStateHolder.stats.value.summary(now))
            appendLine("—".repeat(32))
        }
        val picked = _entries.value
            .filter { (!onlyProblems || it.level != LogLevel.INFO) && keep(it) }
            .takeLast(maxLines)
            .map { formatLine(it, withDate = true) }
        if (maxChars == Int.MAX_VALUE) return head + picked.joinToString("\n")
        // من الأحدث للأقدم لحد ما الحد يخلص (100 حرف محجوزين لسطر «حُذف …»)
        var budget = maxChars - head.length - 100
        val out = ArrayDeque<String>()
        for (l in picked.asReversed()) {
            if (l.length + 1 > budget) break
            budget -= l.length + 1
            out.addFirst(l)
        }
        val dropped = picked.size - out.size
        val note = if (dropped > 0) "… (حُذفت أقدم $dropped من السطور حتى لا يُقطع النص عند لصقه)\n" else ""
        return head + note + out.joinToString("\n")
    }

    // ---------- تخزين ----------
    private fun persist(e: LogEntry) {
        val f = file ?: return
        io.execute {
            try {
                f.appendText(encode(e) + "\n")
                if (f.length() > MAX_FILE_BYTES) rewrite(f, _entries.value)
            } catch (_: Exception) {}
        }
    }

    private fun encode(e: LogEntry) =
        "${e.time}\t${e.level.letter}\t${e.tag}\t${e.msg.replace('\n', ' ').replace('\t', ' ')}"

    private fun readTail(f: File): List<LogEntry> = try {
        if (!f.exists()) emptyList() else f.readLines().takeLast(MAX_ENTRIES).mapNotNull { line ->
            val p = line.split("\t", limit = 4)
            if (p.size < 4) null else {
                val lvl = LogLevel.values().firstOrNull { it.letter == p[1] } ?: LogLevel.INFO
                val t = p[0].toLongOrNull() ?: return@mapNotNull null
                LogEntry(t, lvl, p[2], p[3])
            }
        }
    } catch (_: Exception) { emptyList() }

    private fun rewrite(f: File, list: List<LogEntry>) {
        try { f.writeText(list.takeLast(MAX_ENTRIES).joinToString("\n") { encode(it) } + "\n") } catch (_: Exception) {}
    }
}

/** وصف كامل للاستثناء بسلسلة الأسباب: Class: msg ← Class: msg */
fun Throwable.describe(): String {
    val parts = ArrayList<String>()
    var t: Throwable? = this
    var depth = 0
    while (t != null && depth < 4) {
        parts += "${t.javaClass.simpleName}: ${t.message ?: "-"}"
        val next = t.cause
        t = if (next === t) null else next
        depth++
    }
    return parts.joinToString(" ← ")
}

/** تفسير عربي مبسّط لأشهر الأسباب (أو null لو مش معروف) */
fun Throwable.hint(): String? {
    val sb = StringBuilder()
    var t: Throwable? = this
    var d = 0
    while (t != null && d < 5) {
        sb.append(t.javaClass.name).append(' ').append(t.message ?: "").append(' ')
        val n = t.cause
        t = if (n === t) null else n
        d++
    }
    val s = sb.toString().lowercase()
    return when {
        "port forwarding" in s -> "قبل الخادم مفتاح التطبيق، لكنه يمنع تمرير الاتصالات به"
        "host key" in s || "hostkey" in s -> "بصمة الخادم (Host Key) غير مطابقة"
        "dns=fail" in s -> "تعذّر حل اسم النطاق (DNS) — لا يوجد نت أو DNS محجوب"
        "tcp=fail" in s -> "تعذّر الوصول إلى Cloudflare على المنفذ 443 (الشبكة تحجبه أو لا يوجد إنترنت)"
        "tls=fail" in s -> "فشلت مصافحة TLS مع Cloudflare (الشبكة تتدخّل في الاتصال)"
        "tls=ok" in s && "لم يُفتح" in s ->
            "TCP وTLS سليمان لكن WebSocket معلّق — المشكلة عند Cloudflare أو الخادم"
        "app key refused" in s || "userauth" in s || "auth fail" in s || "exhausted available authentication" in s ->
            "وصل التطبيق إلى الخادم، لكن الخادم رفض تسجيل الدخول: كلمة المرور غير صحيحة، أو لا يقبل الخادم الدخول بها"
        "http 525" in s || "http 526" in s || "was '525" in s || "was '526" in s ->
            "تعذّر على Cloudflare التحقق من شهادة الخادم (525/526)"
        "http 522" in s || "http 521" in s || "http 523" in s || "was '522" in s || "was '521" in s ->
            "تعذّر على Cloudflare الوصول إلى الخادم (521/522) — الخدمة متوقفة أو المنفذ مغلق"
        "http 502" in s || "http 503" in s || "http 504" in s || "was '502" in s || "was '504" in s ->
            "الخادم الخلفي (websocat/Caddy) لا يردّ"
        "http 404" in s || "was '404" in s -> "مسار WebSocket خاطئ (يجب أن يكون /tun)"
        "http 400" in s || "was '400" in s -> "الخادم رفض طلب الـ WebSocket (400)"
        "unknownhost" in s || "unable to resolve" in s -> "تعذّر حل اسم النطاق (DNS)"
        "econnrefused" in s || "connection refused" in s -> "الخادم رفض الاتصال (الخدمة متوقفة أو المنفذ مغلق)"
        "enetunreach" in s || "network is unreachable" in s || "no route to host" in s -> "لا يوجد اتصال بالشبكة"
        "connection reset" in s || "econnreset" in s || "broken pipe" in s -> "انقطع الاتصال من الطرف الآخر (reset)"
        "sslhandshake" in s || ("ssl" in s && "handshake" in s) -> "فشلت مصافحة TLS"
        "sockettimeout" in s || "timed out" in s || "timeout" in s -> "انتهت المهلة (الشبكة بطيئة أو الاتصال محجوب)"
        else -> null
    }
}

/** رسالة للمستخدم في كارت الحالة: التفسير + نص الخطأ المختصر */
fun Throwable.userMessage(): String {
    val raw = describe().let { if (it.length > 160) it.take(160) + "…" else it }
    val h = hint()
    return if (h != null) "$h — $raw" else raw
}
