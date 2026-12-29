package com.redteam.snitunnel.net

import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.vpn.ConfigBuilder
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/** معمل «جلستان معاً» (lab/dual/run.py، problems.md #174): [DualBridge] الحقيقي بمحرّك Xray حقيقي وخوادم على نفس الجهاز */
object DualLab {
    @JvmStatic fun main(a: Array<String>) {
        val o = JSONObject(File(a[0]).readText()); val lib = o.getString("native"); val work = o.getString("work"); val pin = o.getString("pin"); val url = o.getString("ping")
        val uuid = o.getString("uuid")
        fun hy(port: Int) = ServerProfile(id = "h$port", name = "h$port", protocol = ProtocolType.HYSTERIA2, hyServer = "127.0.0.1", hyPort = port, hyPassword = "labpass", hySni = "a.test", hyPin = pin)
        fun vl(port: Int) = ServerProfile(id = "v$port", name = "v$port", protocol = ProtocolType.VLESS, vServer = "127.0.0.1", vPort = port, vUuid = uuid, vPath = "/v", vNetwork = "xhttp", vSecurity = "none", vHost = "b.test")
        var fails = 0
        fun check(n: String, ok: Boolean) { println((if (ok) "✓ " else "✗ ") + n + (if (ok) "" else "  ← ${DualBridge.view.value}")); if (!ok) fails++ }
        fun until(ms: Long, f: () -> Boolean): Boolean { val e = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < e) { if (f()) return true; Thread.sleep(100) }; return f() }
        class Eng(val c: TunnelConfig, val port: Int) : DualBridge.Engine {
            var h: XrayHyBridge? = null; var p: Process? = null
            override fun open() {
                if (c.hyServer.isNotBlank()) h = XrayHyBridge(lib, work, port, c.hyServer, c.hyPort, c.hyPassword, c.hySni, c.hyPin, c.hyObfs, c.hyHop, adBlock = false).also { b ->
                    // [XrayHyBridge.start] بيتأكد عبر gstatic، والمعمل من غير نت: نشغّل إعداده نفسه
                    p = run(b.configJson(), port) }
                else p = run(JSONObject().put("inbounds", org.json.JSONArray().put(JSONObject().put("listen", "127.0.0.1").put("port", port).put("protocol", "socks").put("settings", JSONObject().put("udp", true))))
                    .put("outbounds", org.json.JSONArray(XrayBridge(lib, work, c.vServer, c.vPort, c.xrayOuts, emptyList(), c.stream, 0, c.vMux).laneOutbounds("p", c.vServer, c.vPort))).toString(), port)
                Socket(ServerTester.socksProxy(port)).use { s -> val u = java.net.URL(url); s.soTimeout = 3000; s.connect(InetSocketAddress.createUnresolved(u.host, u.port), 3000)
                    s.getOutputStream().write("GET ${u.file} HTTP/1.0\r\n\r\n".toByteArray()); if (s.getInputStream().read() < 0) throw java.io.IOException("لا رد") }
            }
            override fun close() { p?.let { LocalPort.kill(it) } }
            override val alive get() = p?.isAlive == true
            private fun run(cfg: String, port: Int): Process { val f = File(work, "e$port.json"); f.writeText(cfg)
                val x = ProcessBuilder("$lib/libxray.so", "run", "-c", f.path).redirectErrorStream(true).redirectOutput(File(work, "e$port.log")).start(); until(5000) { Race.answers(port) }; return x }
        }
        fun get(port: Int, path: String = "/ok", ms: Int = 2500): String? = runCatching { val u = java.net.URL(url); Socket(ServerTester.socksProxy(port)).use { s -> s.soTimeout = ms; s.connect(InetSocketAddress.createUnresolved(u.host, u.port), ms)
            s.getOutputStream().write("GET $path HTTP/1.0\r\n\r\n".toByteArray()); val i = s.getInputStream(); val h = StringBuilder()
            while (!h.endsWith("\r\n\r\n")) { val c = i.read(); if (c < 0) error("انقطع"); h.append(c.toChar()) }
            val n = Regex("(?i)content-length: (\\d+)").find(h)!!.groupValues[1].toInt(); String(i.readNBytes(n)).also { check(it.length == n) } } }.getOrNull()?.takeIf { it.isNotEmpty() }
        fun ctl(cmd: String) { Socket("127.0.0.1", o.getInt("ctl")).use { it.getOutputStream().write((cmd + "\n").toByteArray()); it.getInputStream().read() } }
        fun v() = DualBridge.view.value
        val part = o.optString("part"); val t0 = System.currentTimeMillis()
        val (s1, s2, s3) = o.getJSONArray("ports").let { Triple(it.getInt(0), it.getInt(1), it.getInt(2)) }
        fun bridge(m: DualMode, a: ServerProfile, b: ServerProfile, strict: () -> Boolean, opened: MutableList<Int>): Pair<DualBridge, Int> { val port = Race.freePorts(1)[0]
            return DualBridge(lib, work, port, DualPlan(m, ConfigBuilder.build(a), ConfigBuilder.build(b), a.name, b.name), strict, { c, p -> opened += if (c.hyServer.isNotBlank()) c.hyPort else c.vPort; Eng(c, p) }, url, 4_000) to port }

        for ((kind, b2) in listOf("Hysteria2" to hy(s2), "XHTTP" to vl(s3)).filter { o.optString("only").isBlank() || it.first == o.optString("only") }) {
            val srv2 = if (kind == "XHTTP") "s3" else "s2"
            // 1) جنب بعض
            if (part in listOf("", "1", "2")) run { DualBridge.resetCounters(); val op = java.util.Collections.synchronizedList(ArrayList<Int>()); var strict = false; val (b, port) = bridge(DualMode.SIDE, hy(s1), b2, { strict }, op)
                b.start(); check("[$kind] جنب بعض: بدأ على الجلسة 1", v()?.active == 1 && get(port) != null)
                // اتصال طويل بدأ على الجلسة 1
                var slow: String? = null; val t = kotlin.concurrent.thread { slow = get(port, "/slow", 9000) }
                check("[$kind] انتقل إلى الجلسة 2", until(12_000) { v()?.active == 2 } && get(port) != null)
                t.join(); check("[$kind] الاتصال المفتوح وقت النقل كمّل لآخره", slow?.trim()?.endsWith("END") == true)
                check("[$kind] الجلسة 1 اتقفلت بعد المهلة", until(9_000) { v()?.one?.st == DualView.St.OFF })
                val x1 = v()!!.one.bytes; get(port, "/big", 8000); Thread.sleep(2500)
                check("[$kind] 5 ميجا اتعدّت على الجلسة 2 بس (${v()!!.two.bytes} و${v()!!.one.bytes - x1})", v()!!.two.bytes > 5_000_000 && v()!!.one.bytes == x1)
                if (part != "2") {
                ctl("stop $srv2"); check("[$kind] الجلسة 2 وقعت: رجع للجلسة 1", until(40_000) { get(port, ms = 1000); v()?.active == 1 } && until(5_000) { get(port) != null })
                ctl("start $srv2"); check("[$kind] رجعت: انتقل لها تاني", until(75_000) { v()?.active == 2 } && get(port) != null)
                }
                if (part != "1") {   // منع الرجوع وهو شغّال
                strict = true; check("[$kind] المفتاح قفل الجلسة 1", until(5_000) { v()?.one?.st == DualView.St.OFF }); val n1 = op.count { it == s1 }
                ctl("stop $srv2"); check("[$kind] منع الرجوع: النت وقف", until(40_000) { get(port, ms = 1000); v()?.active == 0 } && get(port) == null)
                Thread.sleep(8_000); check("[$kind] منع الرجوع: الجلسة 1 مااتفتحتش", op.count { it == s1 } == n1 && v()?.active == 0 && get(port) == null)
                ctl("start $srv2"); check("[$kind] منع الرجوع: رجع على الجلسة 2", until(75_000) { v()?.active == 2 } && get(port) != null && op.count { it == s1 } == n1)
                }
                b.stop(); check("[$kind] القفل: مفيش محرّك فاضل", until(4_000) { !Race.answers(port) } && v() == null) }
            // 2) منع الرجوع من الأول
            if (part in listOf("", "3")) run { val op = java.util.Collections.synchronizedList(ArrayList<Int>()); val (b, port) = bridge(DualMode.SIDE, hy(s1), b2, { true }, op)
                b.start(); check("[$kind] منع الرجوع من البداية: الجلسة 2 بس", v()?.active == 2 && get(port) != null && s1 !in op); b.stop()
                ctl("stop $srv2"); val (c, _) = bridge(DualMode.SIDE, hy(s1), b2, { true }, op)
                check("[$kind] منع الرجوع والجلسة 2 مقفولة: يفشل ومايفتحش الجلسة 1", runCatching { c.start() }.isFailure && s1 !in op); c.stop(); ctl("start $srv2") }
            // 3) واحدة جوه التانية
            if (part in listOf("", "4")) run { DualBridge.resetCounters(); val op = java.util.Collections.synchronizedList(ArrayList<Int>()); val (b, port) = bridge(DualMode.NESTED, hy(s1), b2, { true }, op)
                b.start(); check("[$kind] جوه بعض: شغّالة على الجلسة 2", v()?.active == 2 && get(port) != null && op == listOf(s1))
                check("[$kind] جوه بعض: 5 ميجا وصلت كاملة", get(port, "/big", 9000)?.length == 5_000_000)
                Thread.sleep(2500); check("[$kind] جوه بعض: العدّادين (${v()!!.one.bytes} و${v()!!.two.bytes})", v()!!.two.bytes > 5_000_000 && v()!!.one.bytes >= v()!!.two.bytes)
                ctl("stop $srv2"); check("[$kind] جوه بعض: الداخلية وقعت، كمّل على الجلسة 1", until(40_000) { get(port, ms = 1000); v()?.active == 1 } && get(port) != null); ctl("start $srv2")
                check("[$kind] جوه بعض: الداخلية رجعت", until(75_000) { v()?.active == 2 } && get(port) != null)
                ctl("stop s1"); check("[$kind] جوه بعض: الخارجية وقعت فالاتنين وقفوا", until(8_000) { get(port, ms = 1500) == null }); ctl("start s1")
                check("[$kind] جوه بعض: رجعوا بالترتيب", until(90_000) { v()?.active == 2 && get(port) != null }); b.stop() }
        }
        println(if (fails == 0) "ALL OK" else "FAILED $fails"); System.exit(if (fails == 0) 0 else 1)
    }
}
