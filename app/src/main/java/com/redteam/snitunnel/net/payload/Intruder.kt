package com.redteam.snitunnel.net.payload

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Intruder: تعلّم أماكن في البايلود بين علامتين § … §، وتختار لكل مكان قايمة قيم،
 * والورشة بتجرّب التركيبات على سيرفرك وترتّب النتايج.
 *
 *  - واحد واحد (Sniper): كل مكان لوحده بكل قيمه، والباقي على قيمته الأصلية.
 *  - كل التركيبات (Cluster): كل القيم مع كل القيم (بحد أقصى).
 */
object Intruder {
    const val MARK = '§'
    const val DEFAULT_MAX = 200

    data class Position(val index: Int, val original: String)

    /** النص متقسّم: pieces[i] قبل المكان i، وآخر قطعة بعد آخر مكان */
    data class Template(val pieces: List<String>, val positions: List<Position>) {
        fun render(values: List<String>): String = buildString {
            for (i in positions.indices) { append(pieces[i]); append(values[i]) }
            append(pieces.last())
        }
        val original: String get() = render(positions.map { it.original })
    }

    enum class Mode(val label: String) { SNIPER("واحد واحد"), CLUSTER("كل التركيبات") }

    data class Attempt(val n: Int, val values: List<String>, val payload: String, val changed: String)

    /** null + رسالة لو العلامات مش متقفلة */
    fun parse(text: String): Pair<Template?, String?> {
        val parts = text.split(MARK)
        if (parts.size == 1) return null to "علّم مكان واحد على الأقل بين § و §"
        if (parts.size % 2 == 0) return null to "توجد علامة § غير مغلقة — كل موضع يحتاج علامتين"
        val pieces = ArrayList<String>(); val pos = ArrayList<Position>()
        parts.forEachIndexed { i, p -> if (i % 2 == 0) pieces += p else pos += Position(pos.size, p) }
        return Template(pieces, pos) to null
    }

    /** يحط علامتين حوالين الجزء المتحدد من النص (أو مكان فاضي لو مفيش تحديد) */
    fun wrap(text: String, start: Int, end: Int): String {
        val a = start.coerceIn(0, text.length); val b = end.coerceIn(a, text.length)
        return text.substring(0, a) + MARK + text.substring(a, b) + MARK + text.substring(b)
    }

    /** يشيل كل العلامات (يرجّع البايلود الأصلي) */
    fun strip(text: String) = text.replace(MARK.toString(), "")

    fun count(t: Template, lists: List<List<String>>, mode: Mode): Long = when (mode) {
        Mode.SNIPER -> t.positions.indices.sumOf { (lists.getOrNull(it)?.size ?: 0).toLong() }
        Mode.CLUSTER -> t.positions.indices.fold(1L) { acc, i -> acc * (lists.getOrNull(i)?.size ?: 1).coerceAtLeast(1) }
    }

    /** يبني المحاولات (من غير تكرار نفس البايلود) */
    fun build(t: Template, lists: List<List<String>>, mode: Mode, max: Int = DEFAULT_MAX): List<Attempt> {
        val seen = HashSet<String>(); val out = ArrayList<Attempt>()
        fun add(values: List<String>, changed: String) {
            if (out.size >= max) return
            val p = t.render(values)
            if (seen.add(p)) out += Attempt(out.size + 1, values, p, changed)
        }
        val defaults = t.positions.map { it.original }
        when (mode) {
            Mode.SNIPER -> for (i in t.positions.indices) {
                for (v in lists.getOrNull(i).orEmpty()) {
                    val vals = defaults.toMutableList(); vals[i] = v
                    add(vals, "§${i + 1}=${v.ifEmpty { "(فارغ)" }}")
                }
            }
            Mode.CLUSTER -> {
                val ls = t.positions.indices.map { i -> lists.getOrNull(i).orEmpty().ifEmpty { listOf(defaults[i]) } }
                val idx = IntArray(ls.size)
                while (out.size < max) {
                    val vals = ls.indices.map { ls[it][idx[it]] }
                    add(vals, vals.mapIndexed { i, v -> "§${i + 1}=${v.ifEmpty { "(فارغ)" }}" }.joinToString(" "))
                    var k = ls.size - 1
                    while (k >= 0) { idx[k]++; if (idx[k] < ls[k].size) break; idx[k] = 0; k-- }
                    if (k < 0) break
                }
            }
        }
        return out
    }

    /** ترتيب النتيجة: الأحسن الأول، والأسرع لو متساويين */
    fun score(r: EngineResult): Int {
        val base = when (r.outcome) {
            Outcome.REACHED_SSH -> 1000
            Outcome.HTTP_OK -> 600
            Outcome.REJECTED -> 200
            Outcome.CF_ERROR -> 150
            Outcome.CARRIER_PAGE -> 60
            Outcome.TIMEOUT, Outcome.RESET -> 20
            Outcome.TLS_FAIL, Outcome.TCP_FAIL, Outcome.DNS_FAIL -> 10
            Outcome.ERROR -> 0
        }
        return base - (r.totalMs / 100).toInt().coerceAtMost(99)
    }

    /**
     * يشغّل المحاولات بعدد متوازي محدود. runner بيعمل المحاولة الحقيقية (أو وهمية في الاختبار).
     * بيقف لو الـ coroutine اتلغت.
     */
    suspend fun run(
        attempts: List<Attempt>, concurrency: Int,
        runner: suspend (Attempt) -> EngineResult,
        onResult: (Attempt, EngineResult) -> Unit
    ) = coroutineScope {
        val sem = Semaphore(concurrency.coerceIn(1, 6))
        attempts.map { a ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    if (!isActive) return@withPermit
                    val r = runner(a)
                    if (isActive) onResult(a, r)
                }
            }
        }.awaitAll()
    }

    // ───────────────────────── قوايم القيم الجاهزة ─────────────────────────

    data class WordList(val id: String, val name: String, val desc: String, val values: List<String>)

    val LISTS = listOf(
        WordList("methods", "طريقة الطلب", "GET / POST / CONNECT …",
            listOf("GET", "POST", "PUT", "PATCH", "OPTIONS", "HEAD", "CONNECT", "PROPFIND", "PURGE")),
        WordList("paths", "المسار", "/ و /ws و /?ed=2048 …",
            listOf("/", "/ws", "/ssh", "/?ed=2048", "/cdn-cgi/trace", "/index.html", "//", "/%2F", "/api/v1")),
        WordList("proto", "إصدار HTTP", "HTTP/1.1 و HTTP/1.0",
            listOf("HTTP/1.1", "HTTP/1.0")),
        WordList("eol", "نهاية السطر", "[crlf] أو [lf] …",
            listOf("[crlf]", "[lf]", "[lfcr]")),
        WordList("hostcase", "حالة كلمة Host", "Host / host / HOST …",
            listOf("Host", "host", "HOST", "hOsT", "HoSt")),
        WordList("upgrade", "قيمة Upgrade", "websocket بأشكال مختلفة",
            listOf("websocket", "WebSocket", "Websocket", "WEBSOCKET", "websocket, h2c")),
        WordList("connection", "قيمة Connection", "Upgrade / Keep-Alive …",
            listOf("Upgrade", "Keep-Alive", "Upgrade, Keep-Alive", "keep-alive, Upgrade", "close")),
        WordList("ua", "User-Agent", "متصفح / curl / okhttp …",
            listOf("[ua]", "curl/8.7.1", "okhttp/4.12.0", "Dalvik/2.1.0 (Linux; U; Android 14)", "Mozilla/5.0")),
        WordList("split", "التقسيم والانتظار", "[split] و [delay=N] …",
            listOf("[split]", "[instant_split]", "[delay=100]", "[delay=300]", "[delay=800]", "[delay_split]")),
        WordList("extra", "ترويسة إضافي", "سطر زيادة (أو ولا شيء)",
            listOf("", "Cache-Control: no-cache[crlf]", "Pragma: no-cache[crlf]", "Accept: */*[crlf]",
                "Sec-WebSocket-Version: 13[crlf]", "Sec-WebSocket-Key: [rand=22]==[crlf]", "X-Forwarded-For: 1.1.1.1[crlf]"))
    )

    fun parseCustom(text: String): List<String> = text.split('\n').map { it.trimEnd('\r') }.filter { it.isNotEmpty() }.distinct()
}
