package com.redteam.snitunnel.net.payload

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.random.Random

/**
 * المطوّر الجيني: بيبدأ من مجموعة بايلودات (المحفوظة للشبكة + القوالب)، ويجرّبها،
 * ويخلّط بين أنجحها ويعمل فيها تعديلات صغيرة، جيل ورا جيل.
 * الأحسن بيتعاد اختباره كل جيل، فالدرجة بتعكس الثبات مش ضربة حظ.
 */
class Evolver(private val cfg: Config = Config(), private val rnd: Random = Random.Default) {

    data class Config(
        val population: Int = 10,
        val generations: Int = 4,
        val elites: Int = 3,
        val concurrency: Int = 3,
        /** لو ولا بايلود وصل SSH، مايكمّلش تطوير (Auto Setup: الطريق مقفول، فالتطوير مضيعة وقت) */
        val requireSuccess: Boolean = false
    )

    /** نتيجة تجربة واحدة بشكل مبسّط (عشان الاختبار يقدر يعمل تجارب وهمية) */
    data class Trial(val outcome: Outcome, val ms: Long)

    class Scored(val payload: String) {
        val trials = ArrayList<Trial>()
        val okRate: Double get() = if (trials.isEmpty()) 0.0 else trials.count { it.outcome == Outcome.REACHED_SSH }.toDouble() / trials.size
        val avgMs: Long get() = trials.filter { it.outcome == Outcome.REACHED_SSH }.map { it.ms }.average().let { if (it.isNaN()) 0L else it.toLong() }
        /** الدرجة: النجاح أهم حاجة، وبعده الثبات والسرعة، وعقوبة صغيرة على الطول */
        val score: Double get() {
            if (trials.isEmpty()) return 0.0
            val pts = trials.map { pointsOf(it.outcome) }.average()
            val speed = if (okRate > 0) (avgMs / 50.0).coerceAtMost(150.0) else 0.0
            return pts - speed - payload.length / 100.0
        }
        override fun toString() = "Scored(ok=${"%.2f".format(okRate)}, ms=$avgMs, score=${"%.1f".format(score)}, n=${trials.size})"
    }

    data class Generation(val index: Int, val best: List<Scored>, val tried: Int)

    suspend fun evolve(
        seeds: List<String>,
        onGeneration: (Generation) -> Unit = {},
        eval: suspend (String) -> Trial
    ): List<Scored> = coroutineScope {
        val sem = Semaphore(cfg.concurrency.coerceIn(1, 6))
        val pool = LinkedHashMap<String, Scored>()   // كل الذي اتجرّب
        var tried = 0

        suspend fun test(list: List<String>) {
            list.map { p ->
                async(Dispatchers.IO) { sem.withPermit {
                    val t = runCatching { eval(p) }.getOrElse { Trial(Outcome.ERROR, 0) }
                    synchronized(pool) { pool.getOrPut(p) { Scored(p) }.trials += t; tried++ }
                } }
            }.awaitAll()
        }

        // الجيل 0: البذور
        val start = seeds.filter { it.isNotBlank() && isValid(it) }.distinct().take(cfg.population.coerceAtLeast(4) * 2)
        if (start.isEmpty()) return@coroutineScope emptyList()
        test(start)
        onGeneration(Generation(0, ranked(pool).take(cfg.elites), tried))

        for (g in 1..cfg.generations) {
            val ranked = ranked(pool)
            val parents = ranked.filter { it.score > 0 }.take(cfg.population)
            if (parents.isEmpty()) break   // ولا شيء نجحت ولا حتى قربت — لا يوجد شيء نطوّرها
            if (cfg.requireSuccess && parents.none { it.okRate > 0 }) break
            // الأحسن بيتعاد اختباره (ثبات)
            val elites = parents.take(cfg.elites)
            // أولاد جداد: تزاوج + تعديلات
            val children = LinkedHashSet<String>()
            var guard = 0
            while (children.size < cfg.population && guard++ < cfg.population * 20) {
                val a = tournament(parents); val b = tournament(parents)
                var child = if (a !== b && rnd.nextDouble() < 0.6) crossover(a.payload, b.payload) else a.payload
                repeat(1 + rnd.nextInt(2)) { child = mutate(child) }
                if (isValid(child) && child !in pool) children += child
            }
            test(elites.map { it.payload } + children.toList())
            onGeneration(Generation(g, ranked(pool).take(cfg.elites), tried))
        }
        ranked(pool)
    }

    private fun ranked(pool: Map<String, Scored>) = synchronized(pool) { pool.values.sortedByDescending { it.score } }

    private fun tournament(list: List<Scored>): Scored {
        val k = minOf(3, list.size)
        return (0 until k).map { list[rnd.nextInt(list.size)] }.maxByOrNull { it.score }!!
    }

    // ───────────────────────── بنية البايلود ─────────────────────────

    /** طلب واحد: سطر الطلب + هيدرز. الفاصل اللي قبله (تقسيم/انتظار) محفوظ */
    data class Block(val method: String, val path: String, val proto: String, val headers: List<Pair<String, String>>, val sepBefore: String)

    companion object {
        private const val EOL = "[crlf]"
        private const val END = "[crlf][crlf]"
        private val SEP = Regex("""\[(?:split|instant_split|delay_split|split_delay|split_instant|delay=\d+)]""")
        private val REQ = Regex("""^([A-Za-z][A-Za-z_-]*) (\S+) (\S+)$""")

        fun pointsOf(o: Outcome) = when (o) {
            Outcome.REACHED_SSH -> 1000.0
            Outcome.HTTP_OK -> 300.0
            Outcome.REJECTED -> 40.0
            Outcome.CF_ERROR -> 30.0
            Outcome.CARRIER_PAGE -> 10.0
            Outcome.TIMEOUT, Outcome.RESET -> 5.0
            else -> 0.0
        }

        /** يفك البايلود لطلبات. null لو مش بالشكل القياسي ([crlf] بين السطور) — ساعتها مابنعدّلش فيه */
        fun parse(p: String): List<Block>? {
            val blocks = ArrayList<Block>()
            var sep = ""
            var last = 0
            val chunks = ArrayList<Pair<String, String>>()   // (sepBefore, text)
            for (m in SEP.findAll(p)) { chunks += sep to p.substring(last, m.range.first); sep = m.value; last = m.range.last + 1 }
            chunks += sep to p.substring(last)
            for ((s, text) in chunks) {
                if (text.isEmpty()) continue
                if (!text.endsWith(END)) return null
                val lines = text.removeSuffix(END).split(EOL)
                val rm = REQ.find(lines.first()) ?: return null
                val hs = lines.drop(1).map { l ->
                    val i = l.indexOf(':'); if (i <= 0) return null
                    l.substring(0, i) to l.substring(i + 1).trim()
                }
                blocks += Block(rm.groupValues[1], rm.groupValues[2], rm.groupValues[3], hs, s)
            }
            return blocks.takeIf { it.isNotEmpty() }
        }

        fun render(bs: List<Block>): String = bs.mapIndexed { i, b ->
            (if (i == 0) "" else b.sepBefore.ifEmpty { "[split]" }) +
                "${b.method} ${b.path} ${b.proto}" +
                b.headers.joinToString("") { "$EOL${it.first}: ${it.second}" } + END
        }.joinToString("")

        /** شروط البايلود المقبول: آخر طلب فيه Host، والرموز معروفة */
        fun isValid(p: String): Boolean {
            if (PayloadScript.unknownTokens(p).isNotEmpty()) return false
            val bs = parse(p) ?: return p.isNotBlank()   // شكل غير قياسي: نقبله مثل ما هو (بذرة)
            return bs.last().headers.any { it.first.equals("host", true) }
        }

        val HEADER_POOL = listOf(
            "Connection" to "Upgrade", "Connection" to "Keep-Alive", "User-Agent" to "[ua]",
            "Cache-Control" to "no-cache", "Pragma" to "no-cache", "Accept" to "*/*",
            "Sec-WebSocket-Version" to "13", "Sec-WebSocket-Key" to "[rand=22]=="
        )
        val PATHS = listOf("/", "/?ed=2048", "/ws", "/ssh", "/index.html")
        val SEPS = listOf("[split]", "[instant_split]", "[delay=100]", "[delay=300]", "[delay=800]")
        val FRONT = Block("GET", "/cdn-cgi/trace", "HTTP/1.1", listOf("Host" to "[host]"), "")
    }

    /** تعديل صغير واحد عشوائي — لو البايلود مش قياسي بيرجع زي ما هو */
    fun mutate(p: String): String {
        val bs = parse(p)?.toMutableList() ?: return p
        val li = bs.lastIndex
        val bi = rnd.nextInt(bs.size)
        val b = bs[bi]
        val essential: (String) -> Boolean = { n -> n.equals("host", true) || (bi == li && n.equals("upgrade", true)) }
        when (rnd.nextInt(9)) {
            0 -> { // حالة حروف اسم ترويسة
                if (b.headers.isNotEmpty()) {
                    val hi = rnd.nextInt(b.headers.size); val (n, v) = b.headers[hi]
                    val nn = listOf(n.lowercase(), n.uppercase(), n.replaceFirstChar { it.uppercase() }).random(rnd)
                    bs[bi] = b.copy(headers = b.headers.toMutableList().also { it[hi] = nn to v })
                }
            }
            1 -> { // إضافة ترويسة
                val cand = HEADER_POOL.filter { (n, _) -> b.headers.none { it.first.equals(n, true) } }
                if (cand.isNotEmpty()) {
                    val h = cand.random(rnd)
                    val at = rnd.nextInt(b.headers.size + 1)
                    bs[bi] = b.copy(headers = b.headers.toMutableList().also { it.add(at, h) })
                }
            }
            2 -> { // حذف ترويسة مش أساسي
                val idx = b.headers.indices.filter { !essential(b.headers[it].first) }
                if (idx.isNotEmpty()) bs[bi] = b.copy(headers = b.headers.toMutableList().also { it.removeAt(idx.random(rnd)) })
            }
            3 -> { // تبديل ترتيب هيدرين
                if (b.headers.size >= 2) {
                    val h = b.headers.toMutableList(); val i = rnd.nextInt(h.size); val j = rnd.nextInt(h.size)
                    val t = h[i]; h[i] = h[j]; h[j] = t; bs[bi] = b.copy(headers = h)
                }
            }
            4 -> bs[bi] = b.copy(path = PATHS.random(rnd))
            5 -> { // الفاصل/الانتظار بين الطلبات
                if (bs.size > 1) { val k = 1 + rnd.nextInt(bs.size - 1); bs[k] = bs[k].copy(sepBefore = SEPS.random(rnd)) }
            }
            6 -> { // إضافة/شيل طلب في الأول
                if (bs.size > 1 && rnd.nextBoolean()) { bs.removeAt(0); bs[0] = bs[0].copy(sepBefore = "") }
                else if (bs.size < 3) { bs.add(0, FRONT); bs[1] = bs[1].copy(sepBefore = SEPS.random(rnd)) }
            }
            7 -> { // طريقة طلب مش أخير
                if (bi != li) bs[bi] = b.copy(method = listOf("GET", "POST", "HEAD", "OPTIONS").random(rnd))
            }
            8 -> { // شكل كلمة websocket في الأخير
                val last = bs[li]
                val hi = last.headers.indexOfFirst { it.first.equals("upgrade", true) }
                if (hi >= 0) bs[li] = last.copy(headers = last.headers.toMutableList().also {
                    it[hi] = it[hi].first to listOf("websocket", "WebSocket", "Websocket").random(rnd)
                })
            }
        }
        return render(bs)
    }

    /** تزاوج: الطلبات الأولانية من واحد، والطلب الأخير هيدرزه خليط من الاتنين */
    fun crossover(a: String, b: String): String {
        val pa = parse(a) ?: return a
        val pb = parse(b) ?: return a
        val front = if (rnd.nextBoolean()) pa.dropLast(1) else pb.dropLast(1)
        val la = pa.last(); val lb = pb.last()
        val names = (la.headers.map { it.first.lowercase() } + lb.headers.map { it.first.lowercase() }).distinct()
        val merged = names.mapNotNull { n ->
            val ha = la.headers.firstOrNull { it.first.equals(n, true) }
            val hb = lb.headers.firstOrNull { it.first.equals(n, true) }
            val mustKeep = n == "host" || n == "upgrade"
            when {
                ha != null && hb != null -> if (rnd.nextBoolean()) ha else hb
                mustKeep -> ha ?: hb
                else -> if (rnd.nextBoolean()) (ha ?: hb) else null
            }
        }
        val base = if (rnd.nextBoolean()) la else lb
        val last = base.copy(headers = merged, sepBefore = if (front.isEmpty()) "" else base.sepBefore.ifEmpty { "[split]" })
        val all = (front + last).toMutableList()
        if (all.isNotEmpty()) all[0] = all[0].copy(sepBefore = "")
        return render(all)
    }
}