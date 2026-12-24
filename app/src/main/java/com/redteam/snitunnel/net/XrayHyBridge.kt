package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

/**
 * **Hysteria2 بمحرّك Xray** — المحرّك الوحيد لـ Hysteria2 من 2.99 (libhysteria.so اتشال — 9 ميجا).
 * Xray (مثبّت على v26.11.9 في build.yml) فيه عميل Hysteria2: `proxy/hysteria` (البروتوكول) +
 * `transport/internet/hysteria` (QUIC/HTTP3 + المصادقة + Brutal/BBR) + `finalmask` للتمويه (salamander) وتنقّل
 * المنافذ (udphop). 2.98 جرّبناه جنب الأصلي؛ في قياس المحرّكات على موبايل علي (2026-12-17، فودافون) طلع «مثل الأصلي
 * أو أفضل ✓» (سرعة 95%، معالج 1.04×، ذاكرة +5 ميجا)، ونجح في اختبار الاتصال الحقيقي في CI
 * (`.github/scripts/hy_xray_e2e.py`) ضد سيرفر Hysteria2 الرسمي ← علي وافق على شيل الأصلي.
 *
 * بيفتح SOCKS5 (TCP + UDP) على [socksPort] وhev-socks5-tunnel بيتوصل بيه. Xray بيفتح SOCKS على طول قبل ما يتصل
 * بالسيرفر — فبعد ما يفتح بنتأكد بطلب حقيقي عبره ([verify]).
 * الأمان: الشهادة على خادم علي self-signed، فبنثبّت بصمتها (pinnedPeerCertSha256) — Xray مافيهوش allowInsecure،
 * فالطريقة من غير بصمة بتتحقق من الشهادة بالطريقة العادية (لازم تبقى شهادة رسمية).
 */
class XrayHyBridge(
    private val nativeLibDir: String,
    private val workDir: String,
    private val socksPort: Int,
    private val server: String,
    private val port: Int,
    private val password: String,
    private val sni: String,
    /** بصمة SHA256 لشهادة السيرفر (self-signed) — Xray مابقاش فيه allowInsecure، فالبصمة لازمة */
    private val pin: String,
    private val obfs: String = "",
    /** «20000-40000» — تنقّل المنافذ زي المحرّك الأصلي (المنفذ الأساسي + المدى، كل 20–60 ثانية) */
    private val hop: String = "",
    private val limitDownKbps: Int = 0,
    private val limitUpKbps: Int = 0,
    /** 2.99.18: حاجب الإعلانات (نسخة الـ VPN بس) — [AdBlock] */
    private val adBlock: Boolean = false
) {
    companion object {
        private const val TAG = "HY2"

        // 2.99.7: سطور Xray العادية «اتصال قفله التطبيق» (read/write on closed pipe — write: broken pipe ناحية tun2socks)
        // كانت حوالي ثلث التقرير وبتاكل حد الـ 200 سطر — مابقتش بتتكتب، بتتعدّ بس وعددها في سطر الدقيقة
        private val quietCloses = java.util.concurrent.atomic.AtomicInteger()
        fun takeQuietCloses(): Int = quietCloses.getAndSet(0)
        internal fun isQuietClose(line: String) = line.contains("[Info]") &&
            (line.contains("read/write on closed pipe") || (line.contains("->127.0.0.1:") && line.contains("write: broken pipe")))
    }

    @Volatile private var process: Process? = null
    @Volatile var lastError: String? = null
        private set

    fun isAlive(): Boolean = process?.isAlive == true

    private val tail = java.util.ArrayDeque<String>()
    private fun remember(line: String) = synchronized(tail) { tail.addLast(line.take(200)); while (tail.size > 10) tail.removeFirst() }
    private fun tailText(): String = synchronized(tail) { tail.joinToString(" | ") }

    fun diag(): String = "alive=${isAlive()} lastError=${lastError ?: "-"}"

    /**
     * مخرج Hysteria2 لوحده. 2.99.52: [Race] بيستخدمه لحارة بوسيطها هي ([address]/[port]) ومن غير [hop] — المنفذ العشوائي
     * من المدى الحارة نفسها بتختاره، والنتيجة على الشبكة واحدة (اتصال QUIC واحد = منفذ واحد طول عمره)
     */
    internal fun outbound(tag: String = "proxy", address: String = server, port: Int = this.port, hop: String = this.hop): JSONObject {
        val pinHex = HysteriaBridge.normalizePin(pin)
        val tls = JSONObject().put("serverName", sni).put("alpn", JSONArray().put("h3"))
        if (pinHex.length == 64) tls.put("pinnedPeerCertSha256", pinHex)
        val stream = JSONObject()
            .put("network", "hysteria")
            .put("security", "tls")
            .put("tlsSettings", tls)
            .put("hysteriaSettings", JSONObject().put("version", 2).put("auth", password))
        // ترتيب الأقنعة مهم: **آخر واحد هو الأقرب للشبكة** (Xray بيعكس القايمة — finalmask.NewFinalMask) — udphop
        // بيفتح السوكيتات وبيغيّر المنفذ فلازم يبقى الأخير، وsalamander قبله. 2.98.2: كانوا بالعكس، فـ salamander + تنقّل
        // كان بيفشل فوراً بـ «incorrect index: 1 *udphop.Config» (اختبار CI الحقيقي كشفه — `xray run -test` مابيكشفوش)
        val udp = JSONArray()
        if (obfs.isNotBlank()) udp.put(JSONObject().put("type", "salamander").put("settings", JSONObject().put("password", obfs)))
        // 2.99.2: «تنقّل المنافذ» = بورت عشوائي من المدى **مع كل اتصال QUIC جديد** (perConnRemote)، ومفيش تنقّل وسط الاتصال.
        // التنقّل كل 20–60 ثانية كان بيقتل الاتصال على فودافون (بعد التنقّل الاتصال بيكمّل من بورت جديد من غير أول حزمة
        // فيها الاسم) ← دفعات «no recent network activity» كل حوالي 80 ثانية — اختفت لما علي شال التنقّل (problems.md #55)
        if (hop.isNotBlank()) udp.put(JSONObject().put("type", "udphop").put("settings", JSONObject()
            .put("mode", "perConnRemote")
            .put("remotePorts", "${this.port}," + hop.replace(" ", ""))))
        val fm = JSONObject()
        if (udp.length() > 0) fm.put("udp", udp)
        // 2.99.1: نفس قيم Hysteria الأصلي — إشارة كل 10 ثواني، والاتصال يتقفل بعد 30 ثانية من غير رد. Xray من غير
        // keepAlivePeriod مابيبعتش إشارات خالص (الكود عنده متعلّق) ← الاتصال كان بيموت بعد 30 ثانية سكوت وكل اللي عليه يقع
        // («timeout: no recent network activity» — تقرير علي 13:21)
        // 2.99.6: المهلة 120 ثانية (أقصى قيمة يقبلها Xray والخادم الرسمي) بدل 30 — وقت ما الهاتف نايم المعالج واقف ومفيش
        // إشارات، والخادم كان بيقفل الاتصال بعد 30 ثانية ← reset أول ما يصحى (problems.md #59). المهلة الفعلية = الأقل بين
        // الطرفين، فلازم الخادم كمان يبقى 120 (`quic.maxIdleTimeout` — server/hy2-setup.sh).
        // ⚠ مع «QUIC بشكل Chrome» (الافتراضي، ولازم على فودافون) Xray كان بيثبّت المهلة على 30 زي Chrome مهما كانت القيمة دي
        // (apernet/quic-go: chrome_parrot.go chromeMaxIdleTimeout).
        // 2.99.7 (علي: «نعم»): باتش native/xray/0001-quic-chrome-idle.patch — مع شكل Chrome القيمة الأكبر من 30 بتتاخد وكل
        // حاجة تانية زي Chrome. إعداد [HyQuic.longIdle] (شغّال افتراضياً): مقفول ← 30 بالظبط زي Chrome
        val qp = JSONObject().put("keepAlivePeriod", 10).put("maxIdleTimeout", if (HyQuic.longIdle) 120 else 30)
        // 2.99.2: تجربة — Xray افتراضياً بيقلّد QUIC بتاع Chrome (منه: معرّف اتصال صفري من ناحية الموبايل). إعداد [HyQuic]
        // بيقفله عشان نعرف هل هو سبب «stateless reset» كل حوالي 3 دقايق على فودافون (problems.md #55)
        if (!HyQuic.chromeParrot) qp.put("disableChromeParrot", true)
        // «حد السرعة»: Brutal بالسرعة دي — زي bandwidth في المحرّك الأصلي (أقل حد 65536 بايت/ث ← 530 كيلوبت).
        // 2.99.1: لو فيه حد رفع ← force-brutal. خادم علي مش محدد سرعة استقبال (بيرد Rx=0)، والأصلي في الحالة دي بيلتزم بحد
        // التطبيق، لكن Xray مع «brutal» بيرجع لـ BBR ويرفع بأقصى سرعة (fast.com رفع 53.8 ميجا والحد نص ميجا)
        if (limitUpKbps > 0) qp.put("congestion", "force-brutal").put("brutalUp", "${maxOf(limitUpKbps, 530)} kbps")
        else if (limitDownKbps > 0) qp.put("congestion", "brutal")
        if (limitDownKbps > 0) qp.put("brutalDown", "${maxOf(limitDownKbps, 530)} kbps")
        fm.put("quicParams", qp)
        stream.put("finalmask", fm)
        return JSONObject().put("tag", tag).put("protocol", "hysteria")
            .put("settings", JSONObject().put("version", 2).put("address", address).put("port", port))
            .put("streamSettings", stream)
    }

    /** إعداد Xray (JSON) — نفس الإعداد بيتختبر في CI بـ `xray run -test` (.github/xray-tests) */
    fun configJson(): String {
        // 2.99.3: وقت «حد السرعة» QUIC (UDP 443) من التطبيقات ممنوع — المتصفح بيرجع لـ TCP اللي الحد بيظبطه بدقة
        // (QUIC مالوش ضغط عكسي، فكان بيبعت بسرعة كاملة والزيادة بتقع جوه النفق، والعدّاد وfast.com بيحسبوها)
        val blockQuic = limitDownKbps > 0 || limitUpKbps > 0
        val inbound = JSONObject().put("tag", "socks-in").put("listen", "127.0.0.1").put("port", socksPort)
            .put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1"))
        val adRule = if (adBlock) AdBlock.rule() else null
        if (adRule != null) inbound.put("sniffing", AdBlock.sniffing())
        // 2.99.4: وقت حد الرفع مخزن استقبال صغير لمدخل SOCKS (SOL_SOCKET=1، SO_RCVBUF=8؛ الاتصالات بتورثه من سوكيت
        // الاستماع). أندرويد بيدي كل اتصال حوالي 6 ميجا، فالرفع اللي tun2socks بيكتبه كان بيتكوّم هنا بسرعة كاملة —
        // العدّاد زاد 32 ميجا في 25 ثانية والحد نص ميجا، والزيادة بتترمي لما التطبيق يقفل (problems.md #57)
        val small = limitUpKbps > 0 || UploadPacer.armed   // 2.99.64: و«منظّم الرفع» محتاجه من أول لحظة (#126)
        if (small) inbound.put("streamSettings", JSONObject().put("sockopt", JSONObject().put("customSockopt",
            JSONArray().put(JSONObject().put("network", "tcp").put("level", "1").put("opt", "8")
                .put("value", SpeedLimit.RCVBUF_BYTES.toString()).put("type", "int")))))
        val root = JSONObject()
            // 2.98.3: info مش warning — Xray بيكتب سبب فشل الاتصال بالسيرفر («failed to process outbound traffic > …»)
            // بمستوى Info، فبـ warning السبب ماكانش بيظهر أبداً (الرسالة كانت «Connection reset» بس).
            // access: none = من غير سطر لكل اتصال، وسطور Info العادية مابتدخلش السجل (الفلتر في start)
            // 2.99.18: مع حاجب الإعلانات سجل الاتصالات شغّال (عشان العدّ) وسطوره بتتفلتر في start
            .put("log", JSONObject().put("loglevel", "info").apply { if (adRule == null) put("access", "none") })
            .put("inbounds", JSONArray().put(inbound))
            .put("outbounds", JSONArray().put(outbound()).apply {
                if (blockQuic) put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
                if (adRule != null) put(AdBlock.outbound())
            })
        // 2.99.4: مخزن Xray الداخلي 4 كيلو صريح وقت حد الرفع (الافتراضي على arm64 — عشان CI على amd64 يبقى زي الموبايل)
        if (small) root.put("policy", JSONObject().put("levels", JSONObject().put("0", JSONObject().put("bufferSize", 4))))
        val rules = JSONArray()
        if (adRule != null) rules.put(adRule)   // 2.99.18: الإعلانات الأول
        if (blockQuic) rules.put(JSONObject().put("type", "field").put("network", "udp").put("port", "443").put("outboundTag", "block"))
        if (rules.length() > 0) root.put("routing", JSONObject().put("rules", rules))
        return root.toString(2)
    }

    private fun portFree(): Boolean = try {
        java.net.ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress("127.0.0.1", socksPort)) }; true
    } catch (_: Exception) { false }

    fun start(readyTimeoutMs: Int = 8000, verifyTimeoutMs: Int = 15000) {
        val bin = File(nativeLibDir, "libxray.so")
        require(bin.exists()) { "libxray.so missing | المكوّن غير موجود في هذا الإصدار أو هذا المعالج. حدّث التطبيق." }
        HysteriaBridge.validate(server, password, pin, hop)?.let { throw IllegalArgumentException(it) }
        // 2.99: من غير بصمة = تحقق عادي من الشهادة (Xray مافيهوش «من غير تحقق» زي الأصلي)
        if (pin.isBlank()) AppLog.w(TAG, "بدون بصمة شهادة — سيُتحقَّق من شهادة الخادم بالطريقة العادية (تنجح مع شهادة رسمية فقط). أدخل البصمة من hy2-setup.sh")
        val dir = File(workDir.ifBlank { nativeLibDir }, "hysteria-x").apply { mkdirs() }
        val cfgFile = File(dir, "xray-hy-$socksPort.json")
        cfgFile.writeText(configJson())

        val freeBy = System.currentTimeMillis() + 3000
        while (!portFree() && System.currentTimeMillis() < freeBy) Thread.sleep(150)
        if (!portFree()) throw IOException("المنفذ $socksPort ما زال مشغولاً بنسخة قديمة")
        synchronized(tail) { tail.clear() }
        lastError = null

        AppLog.i(TAG, "تشغيل Hysteria2 بمحرّك Xray → $server:$port (SNI $sni" +
            (if (hop.isNotBlank()) ", بورت عشوائي من $hop مع كل اتصال" else "") +
            (if (obfs.isNotBlank()) ", salamander" else "") +
            // 2.99.2: الحد الفعلي اللي اتطبّق (في Hysteria2 بيتحدد وقت بداية الاتصال بس)
            ", حد السرعة ↓ ${SpeedLimit.mbps(limitDownKbps)} ↑ ${SpeedLimit.mbps(limitUpKbps)}" +
            ", QUIC " + (if (HyQuic.chromeParrot) "بشكل Chrome" else "عادي") +
            ", مهلة " + (if (HyQuic.longIdle) "120" else "30") + " ثانية) على 127.0.0.1:$socksPort")
        val pb = ProcessBuilder(bin.absolutePath, "run", "-c", cfgFile.absolutePath)
        pb.redirectErrorStream(true)
        pb.environment()["XRAY_LOCATION_ASSET"] = dir.absolutePath
        pb.environment()["HOME"] = dir.absolutePath
        val proc = pb.start()
        process = proc

        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { line ->
                        // 2.99.18: سطور سجل الاتصالات — الحجب بيتعدّ، والباقي مايدخلش السجل (زي access: none قبل كده)
                        if (line.contains(" accepted ")) { AdBlock.onLogLine(line); return@forEach }
                        // سطور [Info] العادية (طلب جديد، فحص المنفذ…) كتير — بتدخل السجل بس لو فيها فشل أو خطأ
                        val routine = line.contains("[Info]") && !line.contains("fail", true) && !line.contains("error", true)
                        if (isQuietClose(line)) quietCloses.incrementAndGet()
                        else if (line.isNotBlank() && !routine) {
                            AppLog.i(TAG, "xray: $line")
                            remember(line)
                            if ((line.contains("failed", true) || line.contains("[Error]")) && !line.contains("deprecated", true))
                                lastError = errText(line)
                        }
                    }
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }

        val deadline = System.currentTimeMillis() + readyTimeoutMs
        var up = false
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) break
            try { Socket().use { it.connect(InetSocketAddress("127.0.0.1", socksPort), 300) }; up = true; break }
            catch (_: Exception) { Thread.sleep(150) }
        }
        if (!up) {
            val why = awaitError() ?: tailText().ifBlank { "بدون رسالة" }
            stop()
            throw IOException((if (!proc.isAlive) "Hysteria2 (Xray) توقف — " else "Hysteria2 (Xray) لم يستجب — ") + HysteriaBridge.explain(why))
        }
        // Xray بيفتح SOCKS قبل ما يكلّم السيرفر — طلب حقيقي هو اللي بيقول إن Hysteria2 اتصل فعلاً
        try {
            val ms = verify(verifyTimeoutMs)
            AppLog.i(TAG, "Hysteria2 جاهز — أول طلب عبره ${ms}ms")
        } catch (e: Exception) {
            // Xray بيكتب سبب الفشل بعد ما يقفل الطلب بلحظة — نستنى السطر بدل ما نكتفي بـ «Connection reset»
            val why = awaitError()?.let { x -> if (e.message.isNullOrBlank()) x else "$x (${e.message})" } ?: e.message ?: "?"
            AppLog.w(TAG, "فشل أول طلب عبر Xray: ${e.javaClass.simpleName}: ${e.message} — آخر سطور Xray: ${tailText().ifBlank { "لا شيء" }}")
            stop()
            throw IOException("Hysteria2 لم يصل للخادم — " + HysteriaBridge.explain(why), e)
        }
    }

    /** 2.98.1: من غير التاريخ ورقم الطلب، والآخر هو المهم (السبب الحقيقي في آخر السلسلة «… > … > السبب») */
    private fun errText(line: String): String {
        val t = line.replace(Regex("^\\d{4}/\\d{2}/\\d{2} [\\d:.]+ "), "").replace(Regex("^\\[(Warning|Error|Info)] (\\[\\d+] )?"), "")
        return if (t.length <= 300) t else "…" + t.takeLast(300)
    }

    /** 2.98.1: سطر الخطأ بتاع Xray بيوصل متأخر شوية عن قفل الطلب — نستنى لحد [ms] */
    private fun awaitError(ms: Long = 2000): String? {
        val until = System.currentTimeMillis() + ms
        while (lastError == null && System.currentTimeMillis() < until) Thread.sleep(100)
        return lastError
    }

    /** طلب HTTP صغير عبر SOCKS — بيرجّع الوقت بالملّي */
    fun verify(timeoutMs: Int = 15000): Long {
        val t0 = System.nanoTime()
        val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
        Socket(proxy).use { s ->
            s.soTimeout = timeoutMs
            s.connect(InetSocketAddress.createUnresolved("www.gstatic.com", 80), timeoutMs)
            s.getOutputStream().apply {
                write("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nConnection: close\r\n\r\n".toByteArray()); flush()
            }
            val line = BufferedReader(InputStreamReader(s.getInputStream())).readLine() ?: throw IOException("لا رد عبر النفق")
            if (!line.contains(" 204") && !line.contains(" 200")) throw IOException("رد غير متوقع: $line")
        }
        return (System.nanoTime() - t0) / 1_000_000
    }

    fun stop() {
        val p = process ?: return
        process = null
        try {
            p.destroy()
            val until = System.currentTimeMillis() + 3000
            while (p.isAlive && System.currentTimeMillis() < until) Thread.sleep(100)
            if (p.isAlive) p.destroyForcibly()
        } catch (_: Exception) {}
    }
}

/**
 * 2.99.2 (علي: «موافق»): إعداد تجريبي — اتصال QUIC بتاع Hysteria2 «بشكل Chrome» (افتراضي Xray) ولا عادي.
 * الهدف: نعرف هل تقليد Chrome هو سبب «stateless reset» اللي بييجي كل حوالي 3 دقايق على فودافون. لو اتغيّر وهو متصل
 * بـ Hysteria2، الخدمة بتعيد الاتصال لوحدها ([com.redteam.snitunnel.vpn.SshVpnService.reconfigureTunnel]).
 */
object HyQuic {
    @Volatile var chromeParrot: Boolean = true
        private set

    /** 2.99.7: مهلة 120 ثانية بدل 30 — الاتصال يعيش لما الهاتف ينام لحد دقيقتين (problems.md #59). محتاج الخادم 120 كمان */
    @Volatile var longIdle: Boolean = true
        private set

    private fun sp(ctx: android.content.Context) = ctx.getSharedPreferences("hy_quic", android.content.Context.MODE_PRIVATE)
    fun load(ctx: android.content.Context) {
        chromeParrot = sp(ctx).getBoolean("chrome", true)
        longIdle = sp(ctx).getBoolean("long_idle", true)
    }

    fun setLongIdle(ctx: android.content.Context, v: Boolean) {
        if (v == longIdle) return
        longIdle = v
        sp(ctx).edit().putBoolean("long_idle", v).apply()
        AppLog.i("HY2", "مهلة Hysteria2 أثناء نوم الهاتف: " + if (v) "120 ثانية" else "30 ثانية (مثل Chrome)")
        com.redteam.snitunnel.vpn.SshVpnService.reconfigureTunnel(ctx, onlyHysteria = true)
    }
    fun set(ctx: android.content.Context, v: Boolean) {
        if (v == chromeParrot) return
        chromeParrot = v
        sp(ctx).edit().putBoolean("chrome", v).apply()
        AppLog.i("HY2", "اتصال Hysteria2: " + if (v) "QUIC بشكل Chrome" else "QUIC عادي (تجربة)")
        com.redteam.snitunnel.vpn.SshVpnService.reconfigureTunnel(ctx, onlyHysteria = true)
    }
}
