package com.redteam.snitunnel.net.payload

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * مترجم البايلود — الجسر الحقيقي والورشة بيستخدموه هما الاتنين، فاللي ينجح في الورشة يشتغل في النفق.
 *
 * بيحوّل نص البايلود (بالرموز) لحتت، وكل حتة ليها وقت انتظار قبلها.
 *
 * الرموز:
 *  - نص:      [crlf] [cr] [lf] [lfcr] [crlf*2] [host] [port] [host_port] [ssh] [sni] [ua] [protocol] [method]
 *  - جاهزة:   [netData] [raw] [realData] = CONNECT [host_port] [protocol]
 *             [real_raw] = CONNECT [host_port] [protocol][crlf][crlf]
 *  - تقسيم:   [split] (200ms) · [delay_split] (1000ms) · [instant_split] (0ms) · [delay=N] (N ms، لحد 10000)
 *  - متغيّرة: [rotate=a|b|c] (أو a;b;c) بتبدّل القيمة في كل اتصال · [rand] / [rand=N] حروف عشوائية
 */
object PayloadScript {
    const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
    const val PROTOCOL = "HTTP/1.1"
    const val SPLIT_MS = 200L
    const val DELAY_SPLIT_MS = 1000L
    const val MAX_DELAY_MS = 10_000L

    /** حتة بتتبعت لوحدها، بعد ما نستنى delayBeforeMs */
    class Segment(val bytes: ByteArray, val delayBeforeMs: Long) {
        val text: String get() = String(bytes, Charsets.ISO_8859_1)
        override fun toString() = "Segment(${bytes.size}B, wait=${delayBeforeMs}ms)"
    }

    class Compiled(val segments: List<Segment>) {
        /** النص كامل (من غير التقسيم) — للعرض وعدّ الطلبات */
        val text: String get() = segments.joinToString("") { it.text }
        val totalBytes: Int get() = segments.sumOf { it.bytes.size }
    }

    data class Env(val host: String, val port: Int, val sni: String = host)

    /** الرموز المعروفة (للأزرار والمدقق) — الاسم ← الشرح */
    val KNOWN: LinkedHashMap<String, String> = linkedMapOf(
        "[crlf]" to "سطر جديد (\\r\\n)",
        "[host]" to "اسم الخادم",
        "[port]" to "المنفذ",
        "[host_port]" to "host:port",
        "[sni]" to "الـ SNI",
        "[ua]" to "User-Agent متصفح",
        "[protocol]" to "HTTP/1.1",
        "[split]" to "تقسيم (200ms)",
        "[delay=500]" to "تقسيم بانتظار تحدده",
        "[instant_split]" to "تقسيم من غير انتظار",
        "[delay_split]" to "تقسيم (1000ms)",
        "[rotate=a|b]" to "قيمة تتبدّل مع كل اتصال",
        "[rand=8]" to "حروف عشوائية",
        "[netData]" to "CONNECT [host_port] [protocol]",
        "[real_raw]" to "CONNECT … ومعاه سطرين فاضيين",
        "[method]" to "CONNECT",
        "[cr]" to "\\r",
        "[lf]" to "\\n",
        "[lfcr]" to "\\n\\r",
        "[crlf*2]" to "سطرين جداد",
        "[ssh]" to "host:port",
        "[raw]" to "مثل [netData]",
        "[realData]" to "مثل [netData]"
    )

    private val SIMPLE_NAMES = setOf(
        "crlf", "cr", "lf", "lfcr", "crlf*2", "host", "port", "host_port", "ssh", "sni", "ua", "protocol", "method",
        "netdata", "raw", "realdata", "real_raw", "split", "delay_split", "instant_split", "split_delay", "split_instant", "rand"
    )
    private val PARAM_NAMES = setOf("delay", "rotate", "rand")

    /** أي رمز بين قوسين مربعين، وممكن يكون معاه =قيمة */
    val TOKEN = Regex("""\[([A-Za-z_][A-Za-z0-9_*]*)(?:=([^\]\[]*))?]""")

    /** رموز مش معروفة في النص (للمدقق) */
    fun unknownTokens(payload: String): List<String> = TOKEN.findAll(payload).mapNotNull { m ->
        val name = m.groupValues[1].lowercase()
        val hasValue = m.groups[2] != null
        val ok = if (hasValue) name in PARAM_NAMES else name in SIMPLE_NAMES
        if (ok) null else m.value
    }.distinct().toList()

    // عدّاد لكل نص بايلود عشان [rotate] يلف بالترتيب من اتصال للتاني
    private val rotateCounters = ConcurrentHashMap<String, AtomicInteger>()

    /** فاصل داخلي بين الحتت (مستحيل يكون جوه طلب HTTP) */
    private const val B0 = '\u0000'
    private val BOUNDARY = Regex("$B0(\\d+)$B0")

    /**
     * @param transform بيتطبّق على النص كله بعد ترجمة الرموز وقبل التقسيم (مثلاً إضافة Proxy-Authorization بعد أول سطر)
     * @param rotateIndex لو null بيلف تلقائياً مع كل استدعاء لنفس البايلود
     */
    fun compile(
        payload: String,
        env: Env,
        transform: (String) -> String = { it },
        rotateIndex: Int? = null,
        random: Random = Random.Default
    ): Compiled {
        val idx = rotateIndex ?: rotateCounters.getOrPut(payload) { AtomicInteger(0) }.getAndIncrement()
        val hp = "${env.host}:${env.port}"
        val sni = env.sni.ifBlank { env.host }
        var rotateSeen = 0
        val expanded = TOKEN.replace(payload) { m ->
            val name = m.groupValues[1].lowercase()
            val value = m.groups[2]?.value
            if (value != null) when (name) {
                "delay" -> boundary(value.trim().toLongOrNull()?.coerceIn(0, MAX_DELAY_MS) ?: SPLIT_MS)
                "rotate" -> {
                    val opts = value.split('|', ';').map { it.trim() }.filter { it.isNotEmpty() }
                    rotateSeen++
                    if (opts.isEmpty()) "" else opts[Math.floorMod(idx, opts.size)]
                }
                "rand" -> randText(value.trim().toIntOrNull()?.coerceIn(1, 64) ?: 8, random)
                else -> m.value
            } else when (name) {
                "crlf" -> "\r\n"
                "crlf*2" -> "\r\n\r\n"
                "cr" -> "\r"
                "lf" -> "\n"
                "lfcr" -> "\n\r"
                "host" -> env.host
                "port" -> env.port.toString()
                "host_port", "ssh" -> hp
                "sni" -> sni
                "ua" -> UA
                "protocol" -> PROTOCOL
                "method" -> "CONNECT"
                "netdata", "raw", "realdata" -> "CONNECT $hp $PROTOCOL"
                "real_raw" -> "CONNECT $hp $PROTOCOL\r\n\r\n"
                "split" -> boundary(SPLIT_MS)
                "delay_split", "split_delay" -> boundary(DELAY_SPLIT_MS)
                "instant_split", "split_instant" -> boundary(0)
                "rand" -> randText(8, random)
                else -> m.value   // رمز مش معروف: بيتبعت مثل ما هو (والمدقق بينبّه)
            }
        }
        val text = transform(expanded)

        // تقسيم: الانتظار بيتحسب للحتة اللي بعده، والحتت الفاضية بتتشال وانتظارها بيتجمع
        val segments = ArrayList<Segment>()
        var pendingDelay = 0L
        var last = 0
        fun add(piece: String) {
            if (piece.isEmpty()) return
            segments += Segment(piece.toByteArray(Charsets.ISO_8859_1), if (segments.isEmpty()) 0 else pendingDelay)
            pendingDelay = 0
        }
        for (m in BOUNDARY.findAll(text)) {
            add(text.substring(last, m.range.first))
            pendingDelay += m.groupValues[1].toLong()
            last = m.range.last + 1
        }
        add(text.substring(last))
        return Compiled(segments)
    }

    private fun boundary(ms: Long) = "$B0$ms$B0"

    private const val ALNUM = "abcdefghijklmnopqrstuvwxyz0123456789"
    private fun randText(n: Int, r: Random) = buildString(n) { repeat(n) { append(ALNUM[r.nextInt(ALNUM.length)]) } }

    /** عدد طلبات HTTP في النص (عشان نعرف نستنى كام رد) */
    private val REQUEST_LINE = Regex("""(?:^|\r\n\r\n|\n\n)([A-Za-z][A-Za-z_-]*) (\S+) HTTP/\d(?:\.\d)?\r?\n""")
    fun countRequests(text: String): Int = REQUEST_LINE.findAll(text).count().coerceAtLeast(1)

    /** للعرض: ⏎ مكان \r\n وخط عند كل تقسيم مع زمن انتظاره */
    fun preview(c: Compiled): String = c.segments.joinToString("\n") { s ->
        val head = if (s.delayBeforeMs > 0) "──── انتظار ${s.delayBeforeMs}ms ────\n" else ""
        head + s.text.replace("\r\n", "⏎\n").replace("\r", "␍")
    }
}
