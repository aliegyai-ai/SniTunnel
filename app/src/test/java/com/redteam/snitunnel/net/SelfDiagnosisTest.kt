package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.SelfDiagnosis.Probe
import com.redteam.snitunnel.net.SelfDiagnosis.State
import com.redteam.snitunnel.net.SelfDiagnosis.To
import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.52 (problems.md #103): «التشخيص الذاتي» على جدول التوأم الحقيقي، وشبكات بتتقلّد فيها النتيجة بالحظ زي الحقيقي */
class SelfDiagnosisTest {
    private val table = Twin.parse(File("src/main/assets/twin.tsv").readText())
    private val own = "yt3.ggpht.com"
    private fun direct(m: String, sure: Double = 0.97) = Probe(To.SERVER, m, udp = !m.startsWith("r."), sure = sure)
    private val refs = List(2) { Probe(To.REFERENCE) }
    private val cf = Probe(To.CLOUDFLARE, "r.other", sure = 0.9)

    /** حارات زي اللي مستكشف المسارات بيجهّزها: أسماء كتير من نفس النوع، ومنافذ بديلة، وCloudflare */
    private val pool = List(6) { direct("r.yt") } + List(8) { direct("r.other") } + direct("r.same") + List(5) { direct("r.same.alt", 0.6) } +
        listOf("r.other+tiny2", "r.other+tiny", "r.other+slow", "r.other+std", "r.same+tiny2", "r.same+tiny", "r.same+slow", "r.same+std").map { direct(it) } +
        List(2) { direct("hy") } + List(4) { direct("hy.alt", 0.8) } + direct("awg", 0.85) + List(6) { cf }

    /** شبكة بنوع حجب (أو نوعين): كل محاولة بتعدّي أو لأ بنسب الجدول، وبتموت بالطريقة اللي النوع ده بيموّت بيها */
    private inner class Net(val ws: List<Twin.World>, val rnd: Random, val cfOpen: Boolean = false, val udpLive: Double = 1.0, val dead: Boolean = false, val down: Boolean = false) {
        fun ask(p: Probe): How = when {
            dead -> How.DEAD
            p.to == To.REFERENCE -> How.OK
            p.to == To.CLOUDFLARE -> if (!cfOpen) How.DEAD else if (down) How.CLOSED else How.OK
            down -> if (p.udp) How.DEAD else How.REFUSED
            p.udp && rnd.nextDouble() > udpLive -> How.DEAD
            else -> ws.sortedByDescending { w -> w.rules.any { it.startsWith("tcp_") } }.firstOrNull { w ->
                rnd.nextDouble() > ((table.p(w, p.method!!) * (table.runs + 1) - 0.5) / table.runs) }?.let { w -> when {
                    p.udp -> if ("udp_first_ok" in w.rules) How.STALLED else How.DEAD
                    w.rules.any { it.startsWith("tcp_") } -> How.DEAD
                    w.rules == setOf("sni_reset") -> How.RESET
                    else -> How.SILENT } } ?: How.OK
        }
    }

    /** نافذة [width] حارة شغّالة مع بعض لحد أول نجاح: (كام حارة بدأت قبله، الوقت بالثانية) — الميت 3 ثواني والناجح 0.4 */
    private fun hunt(net: Net, d: SelfDiagnosis, smart: Boolean, rnd: Random, width: Int = 8): Pair<Int, Double>? {
        refs.forEach { d.see(it, net.ask(it)) }
        val left = pool.shuffled(rnd).toMutableList(); val fly = ArrayList<Triple<Probe, How, Double>>(); var now = 0.0; var n = 0
        while (left.isNotEmpty() || fly.isNotEmpty()) {
            while (fly.size < width && left.isNotEmpty()) {
                val i = if (smart) d.values(left, fly.map { it.first }).let { v -> v.indices.maxByOrNull { v[it] }!! } else 0
                val p = left.removeAt(i); val how = net.ask(p); n++
                fly += Triple(p, how, now + (if (how == How.OK) 0.4 else if (how == How.RESET) 0.3 else 3.0)); now += 0.15
            }
            val x = fly.minByOrNull { it.third }!!; fly.remove(x); now = maxOf(now, x.third); d.see(x.first, x.second)
            if (x.second == How.OK) return n to now
        }
        return null
    }

    private fun solves(m: String, ws: List<Twin.World>) = ws.all { table.p(it, m) > 0.7 }
    /** ليها حل من حارات السباق نفسها. أشكال AmneziaWG بتدخل بعدين من «الترزي» بعد ما العادي يقع — مش من القايمة دي */
    private fun solvable(ws: List<Twin.World>) = pool.any { it.method != null && it.to == To.SERVER && solves(it.method!!, ws) }

    /** النوعين اللي بيتجرّبوا متشالين من معرفة التشخيص خالص (محجوبين عنه) — لازم يلاقي الطريق برضه، وأسرع من الترتيب العشوائي */
    @Test fun findsTheWayOnPairsItHasNeverSeen() {
        var a = 0.0; var b = 0.0; var worst = 0.0; var n = 0; var miss = 0; val late = ArrayList<String>()
        for ((i, x) in table.worlds.withIndex()) for (y in table.worlds.drop(i + 1)) {
            if (!solvable(listOf(x, y)) || SelfDiagnosis.group(x) == SelfDiagnosis.group(y) || (i + table.worlds.indexOf(y)) % 5 != 0) continue
            val known = table.without(x.id).without(y.id)
            repeat(4) { k ->
                val seed = i * 1000L + k
                val s = hunt(Net(listOf(x, y), Random(seed)), SelfDiagnosis(known, own), true, Random(seed))
                val r = hunt(Net(listOf(x, y), Random(seed)), SelfDiagnosis(known, own), false, Random(seed))
                if (s == null) { miss++; late += "✗${x.id}+${y.id}" } else { a += s.second; b += r?.second ?: 20.0; n++; worst = maxOf(worst, s.second); if (s.second > 4) late += "${x.id}+${y.id}" }
            }
        }
        println("أزواج متشالة: أول طريق في %.2f ثانية (عشوائي %.2f)، الأسوأ %.1f، مالقاش $miss من ${n + miss}، بعد 4 ثواني: %s".format(a / n, b / n, worst, late.groupingBy { it }.eachCount()))
        assertTrue(a < b); assertTrue(miss <= n / 50)
    }

    /** أول 8 حارات بيغطّوا كل نوع لوحده وكل نوعين ليهم حل */
    @Test fun openingSalvoCoversTheTable() {
        val d = SelfDiagnosis(table, own); val left = pool.toMutableList(); val first = ArrayList<Probe>()
        repeat(8) { val v = d.values(left, first); first += left.removeAt(v.indices.maxByOrNull { v[it] }!!) }
        println("الافتتاح: " + first.joinToString(" ") { it.method + if (it.to == To.CLOUDFLARE) "(cf)" else "" })
        val ms = first.filter { it.to == To.SERVER }.map { it.method!! }
        for (w in table.worlds) assertTrue(w.id, ms.any { table.p(w, it) > 0.6 })
        val bad = ArrayList<String>(); var all = 0
        for ((i, x) in table.worlds.withIndex()) for (y in table.worlds.drop(i + 1)) if (solvable(listOf(x, y))) { all++; if (ms.none { table.p(x, it) * table.p(y, it) > 0.6 }) bad += "${x.id}+${y.id}" }
        println("أزواج من غير غطا في أول 8: ${bad.size} من $all: $bad")
        assertTrue(bad.size <= all / 20)
    }

    @Test fun knowsWhatIsHappening() {
        fun run(net: Net) = SelfDiagnosis(table, own).also { d -> refs.forEach { d.see(it, net.ask(it)) }
            val left = pool.shuffled(net.rnd).toMutableList()
            // الافتتاح: 8 مع بعض (كل واحدة بتتختار على أساس إن اللي قبلها لسه ماردّش)، وبعدين واحدة واحدة
            val first = ArrayList<Probe>()
            repeat(8) { val v = d.values(left, first); first += left.removeAt(v.indices.maxByOrNull { v[it] }!!) }
            first.forEach { d.see(it, net.ask(it)) }
            repeat(8) { val v = d.values(left, emptyList()); val p = left.removeAt(v.indices.maxByOrNull { v[it] }!!); d.see(p, net.ask(p)) } }
        fun w(id: String) = table.worlds.first { it.id == id }
        assertEquals(State.NO_INTERNET, run(Net(emptyList(), Random(1), dead = true)).state)
        assertEquals(State.SERVER_DOWN, run(Net(emptyList(), Random(1), cfOpen = true, down = true)).state)
        assertEquals(State.OPEN, run(Net(emptyList(), Random(1), cfOpen = true)).state)
        val rules = mapOf("tcp_up" to "tcp_up", "udp_first" to "udp_up", "allow.L3.closed" to "sni_other", "family.L2" to "sni_drop", "name.L2.reset" to "sni_reset")
        var right = 0; var said = 0; val n = 20; val wrong = ArrayList<String>()
        for ((id, rule) in rules) repeat(n) { k ->
            val d = run(Net(listOf(w(id)), Random(k.toLong()))); val v = d.verdict()
            if (v == null || v.sets.none { rule in it }) wrong += "$id: ${v?.sets} — ${d.text().lines().drop(1)}"
            if (v != null) { said++; if (v.sets.any { rule in it }) right++; assertNotNull(Twin.belief(table, v)) }
        }
        println(wrong.take(8).joinToString("\n")); println("الحكم: قال $said من ${rules.size * n}، منهم صح $right")
        assertTrue(said >= rules.size * n * 0.8); assertTrue(right >= said * 0.9)
    }

    @Test fun flakyMorningIsNotCalledBlocked() {
        var called = 0
        repeat(20) { k -> val net = Net(listOf(table.worlds.first { it.id == "tcp_up" }), Random(k.toLong()), udpLive = 0.25); val d = SelfDiagnosis(table, own)
            refs.forEach { d.see(it, net.ask(it)) }
            for (p in pool.filter { it.udp } + pool.filter { it.method == "r.yt" }.take(3)) d.see(p, net.ask(p))
            if (d.verdict()?.sets?.all { "udp_up" in it } == true) called++ }
        println("صباح ضعيف اتقال عليه محجوب: $called من 20"); assertTrue(called <= 10)
    }

    @Test fun saysNothingBeforeItKnows() {
        val d = SelfDiagnosis(table, own); assertNull(d.verdict()); assertEquals("", d.text())
        d.see(direct("r.same"), How.LOCAL); assertEquals(State.UNKNOWN, d.state)
        assertTrue(d.line().startsWith("التشخيص الذاتي: "))
    }
}
