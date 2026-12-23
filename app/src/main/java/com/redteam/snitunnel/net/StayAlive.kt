package com.redteam.snitunnel.net

import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 2.99.59 — «الاتصال ما يموتش» (علي: «الاتصال بيموت لما بسيبه فترة، عاوزه شغّال على طول»، problems.md #120).
 *
 * الهاتف صحي، أو الشبكة غابت ورجعت، أو الاتصال سكت: نعيده من الأول ولا نستنى؟ كان فحص واحد بيتعمل **والشبكة لسه مارجعتش** فبيفشل،
 * فالاتصال بيتقطع ويتعاد من الصفر وكل اللي مفتوح بيضيع. هنا: مانسألش من غير شبكة، والمحرّك ياخد وقته ([patience]) بعد ما ترجع،
 * ومانعيدش إلا لو فضل ساكت **والشبكة موجودة**.
 *
 * الوقت بيتعدّ والهاتف صاحي بس (uptimeMillis): صحيان ثانيتين كل شوية مايتجمعش ويبقى حكم. منطق صافي، بيتختبر من غير أندرويد.
 */
class Comeback(private val patience: Long) {
    enum class Act { WAIT, ASK, RESTART }
    companion object {
        /** التنزيل المتوازي بيرجّع طرقه لوحده واللي مفتوح بيكمّل ← ياخد وقته */
        const val PARALLEL_MS = 20_000L
        /** طريق واحد: الإعادة نفسها أسرع من الانتظار */
        const val SINGLE_MS = 5_000L
        private const val GAP_MAX = 15_000L
    }

    private var since = -1L; private var next = 0L; private var asked = 0; private var gap = 2_000L
    /** النت غايب دلوقتي (مفيش شبكة، أو الراوتر من غير إنترنت) — للعرض */
    var noNet = false; private set

    /** كل ثانية: [net] = فيه شبكة. [Act.ASK] = افحص النفق دلوقتي، وفشله بيتقال لـ [silent] */
    fun step(now: Long, net: Boolean): Act {
        if (!net) { since = -1; next = 0; asked = 0; gap = 2_000L; noNet = true; return Act.WAIT }
        if (now < next) return Act.WAIT
        if (since < 0) { since = now; asked = 0 }
        if (asked >= 2 && now - since >= patience) return Act.RESTART
        asked++
        return Act.ASK
    }

    /** النفق مارَدّش. [line] = الإنترنت نفسه شغّال من غير النفق؟ لأ ← الاتصال مالوش ذنب، والصبر بيبدأ من الأول لما يرجع */
    fun silent(now: Long, line: Boolean) {
        noNet = !line
        if (line) { next = now + 1_000; return }
        since = -1; next = now + gap; gap = (gap * 2).coerceAtMost(GAP_MAX)
    }
}

/**
 * وقعنا من الأربع طرق على طريق واحد ← نرجع لهم لما يبقوا جاهزين والخط هادي. كل محاولة بتبعّد اللي بعدها (نقل على الفاضي = قطع على الفاضي)،
 * ولو الأربعة ثبتوا أو الشبكة اتغيّرت نبدأ من الأول.
 */
class TeamReturn {
    companion object { const val FIRST = 60_000L; const val MAX = 1_800_000L; private const val STEADY = 600_000L }
    private var gap = FIRST; private var at = 0L; private var teamAt = 0L
    /** نازلين من إمتى على طريق واحد؟ أول فحص بعد دقيقة */
    fun due(now: Long, single: Boolean): Boolean {
        if (!single) {
            if (teamAt == 0L) teamAt = now else if (now - teamAt > STEADY) gap = FIRST
            at = 0; return false
        }
        teamAt = 0
        if (at == 0L) { at = now + gap; return false }
        if (now < at) return false
        gap = (gap * 2).coerceAtMost(MAX); at = now + gap
        return true
    }
    fun reset() { gap = FIRST; at = 0; teamAt = 0 }
}

/**
 * أندرويد بيخبّي اسم الواي فاي عن أي تطبيق والشاشة مقفولة. فلو الواي فاي قطع ورجع لوحده كان بيبان «شبكة من غير اسم»، والأربع طرق المحفوظة
 * باسم الشبكة مابتتلاقيش. الراوتر نفسه مش مخبّي: عنوانه وعنوان الـ DNS بتاعه. [v6] (عنوانه الداخلي في IPv6) مشتق من رقم الجهاز، فمابيتكررش.
 */
data class Router(val key: String, val v4: String, val v6: String, val at: Long) {
    companion object {
        /** الشبكة المحفوظة اللي ليها نفس الراوتر (الأحدث لو كذا واحدة). null = راوتر مانعرفوش */
        fun find(known: List<Router>, v4: String, v6: String): Router? = known.sortedByDescending { it.at }.firstOrNull {
            if (it.v6.isNotEmpty() && v6.isNotEmpty()) it.v6 == v6 else it.v4.isNotEmpty() && it.v4 == v4
        }
        fun save(known: List<Router>, r: Router): List<Router> = (listOf(r) + known.filter { it.key != r.key }).take(8)
        fun parse(s: String?): List<Router> = s.orEmpty().split('\n').mapNotNull { l ->
            l.split('\t').takeIf { it.size == 4 }?.let { Router(it[0], it[1], it[2], it[3].toLongOrNull() ?: return@let null) } }
        fun text(l: List<Router>) = l.joinToString("\n") { "${it.key.replace('\t', ' ')}\t${it.v4}\t${it.v6}\t${it.at}" }
    }
}

/** الإنترنت نفسه شغّال على الواي فاي من غير النفق؟ (التطبيق مستثنى من الـ VPN، فالاتصال ده بيطلع مباشر) */
object Line {
    private val HOSTS = listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")
    fun up(ms: Int = 2_500, hosts: List<String> = HOSTS, port: Int = 443): Boolean {
        val ok = AtomicBoolean(); val done = CountDownLatch(hosts.size); val any = CountDownLatch(1)
        hosts.forEach { h -> Thread({
            try { Socket().use { it.connect(InetSocketAddress(h, port), ms); ok.set(true); any.countDown() } } catch (_: Exception) {}
            done.countDown(); if (done.count == 0L) any.countDown()
        }, "line").apply { isDaemon = true; start() } }
        any.await(ms + 300L, TimeUnit.MILLISECONDS)
        return ok.get()
    }
}
