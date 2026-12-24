package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * معمل «السرب» (lab/swarm/run.py، problems.md #132): [TeamBridge] الحقيقي بمحرّكات Xray وkeeper حقيقية (نسخة لينكس) جوه شبكة وهمية.
 * مش اختبار وحدة: بيتشغّل بإيدك. «موبايل» بينزّل ملف واحد على طول، وكل ثانية بنكتب السرب عمل إيه.
 */
object SwarmLab {
    @JvmStatic fun main(a: Array<String>) {
        val o = JSONObject(a[0]); val sec = o.getInt("sec"); val rates = o.getJSONArray("rates"); val port = Race.freePorts(1)[0]
        val lanes = (0 until rates.length()).map { i -> rates.getDouble(i).let { r ->
            val p = ServerProfile(name = "w$i", protocol = ProtocolType.VLESS, vServer = "10.8.0.${i + 1}", vPort = 80, vUuid = o.getString("id"), vPath = "/vless", vHost = "lab", vMux = false)
            TeamLane(WifiWay("w$i", WifiHunterPlan.CF, p.vServer, 80, p.vServer), if (r > 0) r else 9.0, p, guest = r in 0.01..0.999)
        } }
        val t = TeamBridge(o.getString("native"), o.getString("work"), port, lanes, adBlock = false, pingUrl = "http://10.8.0.250:8000/ok",
            sources = listOf(WifiSource("lab", "10.8.0.250", 8000, tls = false) { "/z/$it" }), parallel = o.optBoolean("parallel", true), swarm = o.getBoolean("swarm"), swarmBest = o.optInt("best"), line = o.optDouble("line", 0.0))
        t.start()
        val t0 = System.nanoTime(); fun at() = (System.nanoTime() - t0) / 1e9
        val got = AtomicLong(); val stop = AtomicBoolean(); val from = o.optInt("from", 0); val until = o.optInt("until", sec); val cuts = AtomicLong()
        val marks = ArrayList<Pair<Double, Long>>()
        thread(isDaemon = true) { while (!stop.get()) {
            if (at() < from || at() > until) { Thread.sleep(100); continue }
            try { open(port).use { s ->
                s.getOutputStream().write("GET /z/9000000000 HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); val b = ByteArray(65536); val i = s.getInputStream()
                while (!stop.get() && at() <= until) { val n = i.read(b); if (n < 0) break; got.addAndGet(n.toLong()) }
            } } catch (_: Exception) { Thread.sleep(300) }
            if (!stop.get() && at() <= until) cuts.incrementAndGet()
        } }
        if (o.optBoolean("build")) t.build()
        val log = org.json.JSONArray(); var gap = 0.0; var last = 0L; var lastAt = at(); var before = ""
        while (at() < sec) {
            Thread.sleep(100); val n = got.get(); val x = at()
            if (n != last) { if (last > 0) gap = maxOf(gap, x - lastAt); last = n; lastAt = x }
            if (marks.isEmpty() || x - marks.last().first >= 1) marks += x to n
            TeamBridge.view.value?.swarm?.let { v -> val s = "${v.size}${if (v.trying > 0) "→${v.trying}" else ""} ${v.text()}"; if (s != before) { before = s; log.put("%.0f ث: %s".format(java.util.Locale.US, x, s)) } }
        }
        fun mbps(f: Double, u: Double): Double { val p = marks.first { it.first >= f }; val q = marks.last { it.first <= u }; return Math.round((q.second - p.second) * 0.8 / (q.first - p.first) / 1e4) / 10.0 }
        // صفحة: 16 ملف × 30 كيلو مع بعض، والتنزيل شغّال
        val pages = List(4) { val p0 = System.nanoTime(); (1..16).map { thread { runCatching { open(port).use { s ->
            s.soTimeout = 20_000; s.getOutputStream().write("GET /z/30000 HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".toByteArray()); var m = 0; val b = ByteArray(65536)
            while (m < 30_000) { val n = s.getInputStream().read(b); if (n < 0) break; m += n } } } } }.forEach { it.join() }; (System.nanoTime() - p0) / 1e9 }.sorted()
        val v = TeamBridge.view.value
        println("RESULT " + JSONObject().put("first", mbps(1.0, 6.0)).put("last", mbps(sec - 20.0, sec - 0.5)).put("page", Math.round(pages[2] * 100) / 100.0).put("gap", Math.round(gap * 100) / 100.0).put("cuts", cuts.get())
            .put("each5", org.json.JSONArray((0 until sec / 5).map { k -> runCatching { mbps(k * 5.0, k * 5.0 + 5) }.getOrDefault(0.0) }))
            .put("lanes", v?.lanes?.size ?: 0).put("size", v?.swarm?.size ?: 0).put("log", log).put("diag", t.diag().take(400)))
        stop.set(true); t.stop(); Thread.sleep(300); System.exit(0)
    }

    private fun open(port: Int) = Socket(ServerTester.socksProxy(port)).apply { connect(InetSocketAddress.createUnresolved("10.8.0.250", 8000), 15_000) }
}
