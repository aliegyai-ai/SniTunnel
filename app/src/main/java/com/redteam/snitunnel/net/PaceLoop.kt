package com.redteam.snitunnel.net

import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** زمن الرد دلوقتي، من برّه النفق (التطبيق نفسه مستثنى من الـ VPN). بيتبعت سؤال كل [PaceLoop.STEP] ومش بنستنى اللي قبله */
abstract class RttProbe : AutoCloseable {
    private val out = ConcurrentHashMap<Int, Long>()
    private val got = ArrayDeque<Pair<Long, Int>>()
    private val seq = AtomicInteger()
    protected fun now() = System.nanoTime() / 1_000_000

    protected abstract fun send(id: Int)

    open fun ask() {
        val id = seq.incrementAndGet(); val t = now()
        out.entries.removeIf { t - it.value > LOST }
        if (out.size > 24) return
        out[id] = t; send(id)
    }

    /** اللي اتبعت قبله ولسه ماردش يبقى ضاع: بيتشال، عشان حزمة واحدة ضايعة ماتبانش كإنها تأخير */
    protected fun reply(id: Int) {
        val t = now(); val s = out.remove(id) ?: return
        answered = true
        out.keys.removeIf { it < id }
        synchronized(got) { got += t to (t - s).toInt(); while (got.size > 12) got.removeFirst() }
    }

    /** رد واحد على الأقل وصل */
    @Volatile var answered = false
        private set
    protected fun drop(id: Int) { out.remove(id) }

    /** أقل رد في آخر 700 مللي ثانية، أو عمر أقدم سؤال لسه مستني لو أكبر. -1 = مفيش معلومة */
    open fun current(): Int {
        if (!answered) return -1   // ولا رد من الأول: مش تأخير، ده مفيش قياس
        val t = now(); val r = synchronized(got) { got.filter { t - it.first < 700 }.minOfOrNull { it.second } }
        val w = out.values.minOrNull()?.let { (t - it).toInt() } ?: 0
        return if (r == null) (if (w > 300) w else -1) else if (w > maxOf(r, 400)) w else r
    }

    open fun clear() { out.clear(); synchronized(got) { got.clear() } }
    override fun close() = Unit
    private companion object { const val LOST = 6000L }
}

/** زمن فتح اتصال TCP (بديل ping لو الشبكة قافلاه) */
class TcpRtt(private val host: String, private val port: Int = 443, private val bind: (Socket) -> Unit = {}) : RttProbe() {
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "pace-tcp").apply { isDaemon = true } }
    override fun send(id: Int) {
        runCatching { pool.execute {
            Socket().use { s -> try { bind(s); s.connect(InetSocketAddress(host, port), 6000); reply(id) } catch (_: Exception) { drop(id) } }
        } }
    }
    override fun close() { pool.shutdownNow() }
}

/** الأول، ولو مارجّعش ولا رد بعد [tries] سؤال يبقى الشبكة قافلاه ← التاني */
class EitherRtt(first: () -> RttProbe, private val second: () -> RttProbe, private val tries: Int = 12) : RttProbe() {
    private var p = runCatching(first).getOrNull(); private var swapped = p == null
    private var asked = 0
    init { if (p == null) p = second() }
    override fun send(id: Int) = Unit
    override fun ask() {
        if (p?.answered != true && !swapped && ++asked > tries) { p?.close(); p = second(); swapped = true }
        p?.ask()
    }
    override fun current() = p?.current() ?: -1
    override fun clear() { p?.clear() }
    override fun close() { p?.close() }
}

/**
 * حلقة «منظّم الرفع»: بتقرا العدّادات وزمن الرد كل ربع ثانية، و[PaceBrain] يقرر السرعة. والرفع ساكت؟ بتبص على العدّاد مرة في الثانية بس،
 * من غير أي سؤال على الشبكة.
 */
class PaceLoop(
    private val brain: PaceBrain,
    private val probe: RttProbe,
    /** بايت/ثانية، 0 = من غير */
    private val set: (Long) -> Unit,
    /** [رفع التطبيقات، كام مرة استنى، التنزيل] */
    private val read: () -> LongArray?,
    /** اللي خرج من الهاتف كله، -1 = مش معروف */
    private val wire: () -> Long,
    private val seen: (PaceBrain, Boolean) -> Unit = { _, _ -> }
) {
    @Volatile private var run = true
    /** توقيف مؤقت (قياس «قبل») */
    @Volatile var hold = false
    private var last = -1L
    private val th = thread(name = "pace", isDaemon = true) { try { loop() } catch (_: InterruptedException) {} catch (_: Exception) {}; runCatching { set(0) }; probe.close() }

    private fun loop() {
        // زمن الخط قبل ما أي رفع يبدأ
        var quiet = System.nanoTime() / 1_000_000 + 1500; var active = true; var prevUp = 0L; var prevAt = 0L
        while (run) {
            val s = read(); val t = System.nanoTime() / 1_000_000
            if (s != null) {
                if (active) {
                    probe.ask()
                    // وقت قياس «قبل» العقل مابيشوفش الكوم اللي إحنا سايبينه بإيدينا
                    val want = if (hold) 0L else brain.tick(PaceBrain.In(t, wire(), s[0], s[1], s[2], probe.current())).toLong()
                    if (want != last) { set(want); last = want }
                    if (brain.busy() || brain.state == PaceBrain.St.DRAIN) quiet = t + 5000
                    seen(brain, true)
                    if (t > quiet) { active = false; probe.clear(); prevUp = s[0]; prevAt = t; seen(brain, false) }
                } else if (t > prevAt) {
                    if ((s[0] - prevUp) * 1000.0 / (t - prevAt) > PaceBrain.ACTIVE / 2) { active = true; quiet = t + 5000 }
                    prevUp = s[0]; prevAt = t
                }
            }
            Thread.sleep(if (active) STEP else 1000)
        }
    }

    fun stop() { run = false; th.interrupt(); runCatching { th.join(500) } }
    companion object { const val STEP = 250L }
}
