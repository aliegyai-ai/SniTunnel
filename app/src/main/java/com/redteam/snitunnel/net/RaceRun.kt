package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.net.SelfDiagnosis.Probe
import com.redteam.snitunnel.net.SelfDiagnosis.State
import com.redteam.snitunnel.net.SelfDiagnosis.To
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * نتايج بتوصل من كوروتينات كتير وواحد بيستناها **بمهلة**. مش `withTimeoutOrNull { channel.receive() }`: لو النتيجة وصلت في نفس لحظة
 * انتهاء المهلة، الكوروتين بيترمي وهي معاه ← الحارة تتحسب «شغّالة» للأبد والسباق مايخلصش (problems.md #103). هنا اللي ممكن
 * يضيع هو «الجرس» بس، والنتيجة نفسها في الطابور لحد ما تتقرا.
 */
internal class Mailbox<T : Any> {
    private val items = java.util.concurrent.ConcurrentLinkedQueue<T>()
    private val bell = Channel<Unit>(Channel.CONFLATED)
    fun put(x: T) { items.add(x); bell.trySend(Unit) }
    /** أول نتيجة، أو null لو ماجاش حاجة في [ms] */
    suspend fun take(ms: Long): T? = items.poll() ?: run { withTimeoutOrNull(ms) { bell.receive() }; items.poll() }
}

/**
 * 2.99.52: سباق واحد من أوله لآخره — نافذة حارات شغّالة مع بعض ([WIDTH_CELL] على الداتا)، كل ما واحدة تخلص تدخل اللي بعدها فوراً
 * (بدل دفعات من 2 بتستنى أبطأ واحدة 24 ثانية). **مين يدخل** = أعلى قيمة من [SelfDiagnosis.values]: أول دفعة بتغطّي كل أنواع
 * الحجب مع بعض، وبعدها كل نتيجة بتغيّر الاختيار. البدايات متفرّقة (150 ملّي بحظ) عشان مانبانش زي فحص.
 * [byValue] = false: الترتيب من [Item.weight] بس (دواير البحث: أسماء وعناوين الجدول مايعرفهاش).
 */
internal class RaceRun(private val diag: SelfDiagnosis, private val gentle: Boolean, private val byValue: Boolean = true) {
    /** [family] = نوع الطريق (كفاية واحد مؤكد من كل نوع). [weight] = كلام التاريخ والعقل عن الطريقة دي على الشبكة دي (1 = عادي) */
    class Item(val id: String, val profile: ServerProfile, val probe: Probe, val family: String, val slowMs: Long = 0, val weight: Double = 1.0)

    interface Host {
        /** يقف دلوقتي؟ (اتصل، أو كفاية كده) — بتستنى جوّاها لو الـ VPN بيتصل */
        suspend fun stop(): Boolean
        /** الحارة لسه مطلوبة؟ (نوعها ماتلقاش، وماتجرّبتش) */
        fun wanted(i: Item): Boolean
        /** مفيش حاجة تانية تجري: تستاهل تأكيد احتياطي جنب اللي بيتأكد دلوقتي (عنوان تاني من نفس النوع)؟ */
        fun second(i: Item): Boolean = false
        fun started(i: Item)
        fun seen(i: Item, s: Shot)
        /** عدّى الطلب الصغير — اختبار حقيقي على [port] والحارة لسه مفتوحة. true = شغّالة، والمستخدم يقدر يتصل بيها. null = واحدة زيها بتتأكد دلوقتي، ترجع الطابور */
        suspend fun test(i: Item, port: Int): Boolean?
        /** بعدها التأكيد الطويل بمحرّك لوحده، والسباق مكمّل على الأنواع التانية. false = وقعت */
        suspend fun keep(i: Item): Boolean
        fun bytes(n: Long)
        /** لسه فيه حارات جديدة ممكن توصل في [run]؟ */
        fun pending(): Boolean = false
    }

    enum class End { DONE, STOPPED, NO_INTERNET }

    private val sessions = java.util.concurrent.CopyOnWriteArrayList<Race.Session>(); private val where = ConcurrentHashMap<String, Race.Session>()
    private val left = LinkedHashMap<String, Item>(); private val flying = LinkedHashMap<String, Item>()
    private var counted = 0L
    @Volatile private var bestMs = 0L
    private val kept = AtomicInteger()
    private val won get() = kept.get() > 0
    /** ردّت رد حقيقي ووقعت في التأكيد ← بنرجع لها كل شوية لحد الوقت ده: الشبكة بتقفل الطريق دقيقة أو اتنين وتفتحه، فهي أقرب أمل من أي حاجة جديدة */
    private val fell = ConcurrentHashMap<String, Long>()
    private var done = 0
    private val failed = ArrayList<Item>()

    /** اللي ماجاش دورهم */
    val rest: List<Item> get() = left.values.toList()

    /** [more] = حارات بتوصل والسباق شغّال (عناوين Cloudflare جديدة) — السباق بيستناها طول ما [Host.pending]. [refs] = اسأل مواقع معروفة كمان: فيه إنترنت أصلاً؟ */
    suspend fun run(items: List<Item>, host: Host, more: Channel<Item>? = null, refs: Boolean = false): End = try {
        coroutineScope {
            val shots = Mailbox<Pair<Item?, Shot>>()
            val tests = Channel<Item?>(Channel.UNLIMITED); val late = Channel<Item>(Channel.UNLIMITED)
            // وقوف في النص: المحرّكات تتقفل الأول، عشان اللي مستني رد من منفذه يرجع فوراً
            launch { try { awaitCancellation() } finally { sessions.toList().forEach { it.close() } } }
            add(items)
            if (refs) REFERENCES.forEach { ip -> launch { shots.put(null to reference(ip)) } }
            var nextAt = 0L; var end = End.DONE; var moreOpen: Boolean; var testing = 0; var waiting = 0; var deadAt = 0L; var again = false
            while (true) {
                if (host.stop()) { end = End.STOPPED; break }
                moreOpen = host.pending()   // قبل ما نفضّي القناة — عشان آخر واحدة ماتضيعش
                if (more != null) add(ArrayList<Item>().also { l -> while (true) l += more.tryReceive().getOrNull() ?: break })
                while (true) { val r = tests.tryReceive(); if (r.isFailure) break; testing--; r.getOrNull()?.let { left[it.id] = it } }
                while (true) { val i = late.tryReceive().getOrNull() ?: break; waiting--; left[i.id] = i }
                val now = LaneStats.now()
                val width = if (won) WIDTH_AFTER else if (gentle) WIDTH_CELL else WIDTH_WIFI
                val next = if (flying.size < width && now >= nextAt) pick(host, again) else null
                if (next != null) {
                    left.remove(next.id); flying[next.id] = next; host.started(next)
                    nextAt = now + 100 + Random.nextLong(100)
                    launch { shots.put(next to shot(next)) }
                }
                count(host)
                if (next == null && now >= nextAt && flying.isEmpty() && testing == 0 && !moreOpen) {
                    // ولا واحدة عدّت: الشبكة ممكن تكون بتوقّع نص المحاولات — فرصة تانية لأحسن حارة من كل شكل
                    if (byValue && !again && !won && diag.state != State.NO_INTERNET) {
                        again = true; failed.distinctBy { it.probe }.forEach { left[it.id] = it }; continue
                    }
                    if (waiting == 0) break
                }
                // كل حاجة ساكتة حتى المواقع المعروفة: مفيش إنترنت — بلاش نكمّل القايمة على الفاضي
                if (refs && !won && diag.state == State.NO_INTERNET) { if (deadAt == 0L) deadAt = now; if (now - deadAt > 1500) { end = End.NO_INTERNET; break } } else deadAt = 0L
                val (i, s) = shots.take(if (nextAt > now) (nextAt - now).coerceAtMost(200) else 200) ?: continue
                if (i == null) { diag.see(Probe(To.REFERENCE), s.how); continue }
                flying.remove(i.id); done++
                diag.see(i.probe, s.how); host.seen(i, s)
                if (!s.ok) {
                    val till = fell[i.id]
                    if (till == null) { if (s.how != How.LOCAL) failed += i }
                    else if (LaneStats.now() < till) { waiting++; launch { delay(COMEBACK_MS); late.trySend(i) } }
                    continue
                }
                if (bestMs == 0L || s.ms < bestMs) bestMs = s.ms
                testing++
                launch {
                    val lane = where.getValue(i.id); var back: Item? = null
                    try {
                        val ok = host.test(i, lane.port(i.id))
                        if (ok == null) back = i
                        // التأكيد بنفس مفتاح AmneziaWG — الحارة تقفل الأول
                        else if (!ok || i.profile.protocol.isAwg) lane.release(i.id)
                        if (ok == true) {
                            kept.incrementAndGet()
                            if (!host.keep(i)) {
                                kept.decrementAndGet()
                                if (!i.profile.protocol.isAwg && fell.putIfAbsent(i.id, LaneStats.now() + COMEBACK_FOR) == null) back = i
                            }
                        }
                    } finally { tests.trySend(back) }
                }
            }
            coroutineContext.cancelChildren()
            end
        }
    } finally {
        count(host)
        withContext(NonCancellable + Dispatchers.IO) { sessions.forEach { it.close() } }
    }

    private suspend fun add(items: List<Item>) {
        if (items.isEmpty()) return
        val s = Race.open(items.filter { !where.containsKey(it.id) }.ifEmpty { return }.map { RaceLane(it.id, it.profile, it.slowMs) })
        sessions += s
        items.forEach { if (s.port(it.id) > 0) { where[it.id] = s; left[it.id] = it } }
    }

    /** المتأخر عن أسرع نجاح بكتير مالوش لازمة نستناه 6 ثواني — بس مش أقل من ثانيتين (إعادة إرسال واحدة على شبكة بطيئة) */
    private suspend fun shot(i: Item): Shot {
        val quiet = if (bestMs == 0L) 3000L else (5 * bestMs).coerceIn(2000, 3000)
        return runCatching { where.getValue(i.id).shot(i.id, 2 * quiet, quiet) }.getOrElse {
            if (it is CancellationException) throw it
            AppLog.w("RACE", "حارة ${i.id}", it); Shot(false, 0, How.LOCAL, 0) }
    }

    private fun pick(host: Host, all: Boolean): Item? {
        // نسختين AmneziaWG بنفس المفتاح مايشتغلوش مع بعض
        val awgOut = flying.values.any { it.profile.protocol.isAwg }
        left.values.firstOrNull { fell.containsKey(it.id) && host.wanted(it) }?.let { return it }
        var can = left.values.filter { host.wanted(it) && !(it.profile.protocol.isAwg && (awgOut || Race.awgBusy(it.profile))) }
        if (can.isEmpty() && flying.isEmpty() && !host.pending()) can = left.values.filter(host::second)
        if (can.isEmpty()) return null
        if (!byValue) return can.maxByOrNull { it.weight }
        val v = diag.values(can.map { it.probe }, flying.values.map { it.probe })
        val k = can.indices.maxByOrNull { v[it] * can[it].weight } ?: return null
        return can[k].takeIf { all || done < FLOOR_AFTER || v[k] >= FLOOR }
    }

    private fun count(host: Host) { val b = sessions.sumOf { it.bytes() }; if (b > counted) { host.bytes(b - counted); counted = b } }

    companion object {
        const val WIDTH_CELL = 8
        const val WIDTH_WIFI = 16
        /** بعد أول نجاح: هدوء — بندوّر على أنواع تانية بس */
        const val WIDTH_AFTER = 4
        /** بعد كام نتيجة نسيب الحارات اللي التشخيص شايف فرصتها أقل من [FLOOR] (بترجع في الفرصة التانية لو مفيش حاجة عدّت) */
        private const val FLOOR_AFTER = 12
        private const val FLOOR = 0.02
        /** فرص اللي وقعت: كل 10 ثواني لحد دقيقتين ونص (كانت دقيقة ونص — وقفل دقيقتين كان بيعدّيها بثواني). والباقي بيتجرّب في الأثناء */
        private const val COMEBACK_FOR = 150_000L
        private const val COMEBACK_MS = 10_000L
        private val REFERENCES = listOf("8.8.8.8", "1.1.1.1")

        /** موقع معروف بيرد على TCP؟ (3 حزم صغيرة) */
        suspend fun reference(ip: String): Shot = withContext(Dispatchers.IO) {
            val t0 = LaneStats.now()
            try { Socket().use { it.connect(InetSocketAddress(ip, 443), 2500) }; Shot(true, LaneStats.now() - t0, How.OK, 200) }
            catch (e: Exception) { Shot(false, LaneStats.now() - t0, if (e.message?.contains("unreachable", true) == true) How.NO_ROUTE else How.DEAD, 120) }
        }

        suspend fun internet(): Boolean = coroutineScope { REFERENCES.map { ip -> async { reference(ip).ok } }.any { it.await() } }
    }
}
