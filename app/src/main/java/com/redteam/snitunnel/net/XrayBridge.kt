package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * VLESS عبر Xray-core (مبني جوه التطبيق كـ libxray.so):
 * بيكتب config وبيشغّل xray كعملية فرعية بيفتح SOCKS5 محلي (TCP + UDP)،
 * وhev-socks5-tunnel بيوصل له مباشرة — من غير SSH خالص، فالسرعة أعلى بكتير.
 *
 * العنوان (Address) ممكن يكون دومين زي www.payfort.com أو IP Cloudflare:
 * بنحلّه هنا في Kotlin ونجرّب كل IP لحد ما واحد يتصل، وبعدين نديه لـ xray كـ IP
 * (عشان مانعتمدش على DNS جوه Go على أندرويد). الـ Host (snitunnel.site) بيتبعت في طلب الـ WebSocket.
 *
 * التطبيق مستثنى من الـ VPN، وxray بنفس الـ UID، فمش محتاجين protect.
 */
/** مخرج Xray واحد (بروتوكول + سر + مسار) */
data class XrayOut(
    val proto: String, val secret: String, val path: String,
    /** VLESS flow (xtls-rprx-vision) */
    val flow: String = "",
    /** VMess cipher */
    val cipher: String = "auto"
) {
    val tag get() = "proxy-$proto"
}

/** نقل وتأمين الاتصال: ws | tcp | grpc | httpupgrade | xhttp  +  none | tls | reality */
data class XrayStream(
    val network: String = "ws",
    val security: String = "none",
    val host: String = "",
    val sni: String = "",
    val serviceName: String = "",
    val fingerprint: String = "chrome",
    val alpn: String = "",
    val pbk: String = "",
    val sid: String = "",
    val spx: String = "",
    val xhttpMode: String = "auto"
) {
    val tls get() = security != "none"
}

class XrayBridge(
    private val nativeLibDir: String,
    private val workDir: String,
    private val address: String,
    private val port: Int,
    /** مخرج واحد = بروتوكول عادي. أكتر من واحد = Auto: Xray يقيس الكل ويستخدم الأسرع ويتنقل تلقائياً */
    private val outs: List<XrayOut>,
    private val extraAddresses: List<String>,
    private val stream: XrayStream,
    private val localPort: Int,
    private val mux: Boolean = true,
    private val blockQuic: Boolean = false,
    /** توزيع الاتصالات على أكتر من عنوان ناجح */
    private val multi: Boolean = false,
    /** Fragment: Xray بيقسّم الـ ClientHello (TLS وReality) */
    private val fragment: Boolean = false,
    /** SNI بحروف مختلطة (أو لو مفعّل للكل من تقنيات TLS) */
    private val sniMixed: Boolean = false,
    /** 2.99.36: شكل التقسيم (فاضي = الإعداد العام) */
    private val fragMode: String = "",
    /** 2.99.36: ECH (TLS بس، مش Reality) */
    private val ech: Boolean = false,
    /** 2.94: النسخة بتاعة الـ VPN بس بتلتزم بـ «حد السرعة» ([SpeedLimit]) — مستكشف المسارات وأدوات القياس لأ */
    private val limited: Boolean = false
) {
    companion object {
        const val TAG = "XRAY"
        const val SS_METHOD = "2022-blake3-aes-128-gcm"
        const val FRAG_TAG = "frag"
    }
    /**
     * 2.99.8: XHTTP على HTTP/3 — Xray بيكلّم عنوان Cloudflare مباشرة بـ QUIC (UDP) بشكل Chrome، من غير الوسيط المحلي
     * (الوسيط TCP بس). Cloudflare بيكمّل للخادم على HTTP/2 أو 1.1، فالخادم مش محتاج تغيير.
     */
    private val h3 get() = stream.network == "xhttp" && stream.tls &&
        stream.alpn.split(',').map { it.trim() }.filter { it.isNotEmpty() } == listOf("h3")

    /**
     * التقسيم ليه معنى بس مع TLS على TCP (من غير TLS مفيش SNI يتقري، وعلى QUIC مفيش TCP يتقسم).
     * 2.99.51 (problems.md #101): وReality كمان — أول رسالة فيه TLS عادية فيها الاسم. كان متساب، فأي تقسيم عليه ماكانش بيعمل حاجة.
     */
    private val fragOn get() = fragment && (stream.security == "tls" || stream.security == "reality") && !h3
    private val wsPath get() = outs.firstOrNull()?.path ?: "/"
    private val wsHost get() = stream.host
    private val tls get() = stream.tls
    private val sni get() = stream.sni

    @Volatile private var process: Process? = null
    /** 2.99.66 (#129): [stop] اتنادى — المحرّك مايبدأش بعدها حتى لو [start] لسه في النص */
    @Volatile private var over = false
    @Volatile var lastError: String? = null
        private set
    @Volatile var connectedIp: String? = null
        private set

    fun isAlive(): Boolean = process?.isAlive == true

    // ── وسيط TCP محلي: 127.0.0.1:relayPort → ip:port ──
    @Volatile private var relayServer: java.net.ServerSocket? = null
    @Volatile private var relayPort: Int = 0
    @Volatile private var relayTarget: InetSocketAddress? = null

    /** عناوين الوسيط: واحد عادةً، أو لحد 3 في وضع التوزيع */
    @Volatile private var relayTargets: List<InetSocketAddress> = emptyList()
    private val badUntil = java.util.concurrent.ConcurrentHashMap<InetSocketAddress, Long>()
    /** 2.99.11: اتصالات الوسيط المفتوحة لعنوان Cloudflare — وضع التوفير بيقفل اتصالات المسار القديم بعد التنقّل */
    private val upstreams: MutableSet<Socket> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var saverToken = 0
    private val saverOn get() = saverToken != 0
    private val rr = java.util.concurrent.atomic.AtomicInteger(0)

    private fun startRelay(ips: List<String>) {
        relayTargets = ips.map { InetSocketAddress(InetAddress.getByName(it), port) }
        relayTarget = relayTargets.first()
        // 2.99.4: وقت حد الرفع مخزن استقبال صغير — الوسيط بيقرا بالحد، فمن غيره أندرويد (حوالي 6 ميجا لكل اتصال) كان
        // بيكوّم الرفع هنا (problems.md #57). لازم قبل bind عشان الاتصالات المقبولة تورثه
        val ss = java.net.ServerSocket().apply {
            if (smallIn) runCatching { receiveBufferSize = SpeedLimit.RCVBUF_BYTES }
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 128)
        }
        relayServer = ss
        relayPort = ss.localPort
        Thread({
            while (!ss.isClosed) {
                val c = try { ss.accept() } catch (_: Exception) { break }
                Thread({ relayOne(c) }, "xray-relay").apply { isDaemon = true }.start()
            }
        }, "xray-relay-accept").apply { isDaemon = true }.start()
        AppLog.i(TAG, "وسيط محلي 127.0.0.1:$relayPort → ${ips.joinToString()} :$port")
    }

    /**
     * يوصّل لعنوان بالدور، ولو فشل يعلّمه سيّئ دقيقة ويجرّب اللي بعده.
     * 2.93 (problems.md #48): المستبعد بيتأخّر لآخر القايمة بس — **لو كل العناوين مستبعدة بتتجرّب برضه**. قبل كده لو
     * العنوانين فشلوا مع بعض (لحظة ضعف في الشبكة) الوسيط كان بيرفض كل اتصال دقيقة كاملة من غير ما يجرّب
     * («no relay target» — تقرير فودافون 2026-12-17 06:28: فيسبوك وواتساب واقفين والحالة «متصل»).
     */
    private fun connectTarget(): Socket {
        val n = relayTargets.size
        val start = rr.getAndIncrement()
        val now = System.currentTimeMillis()
        val order = (0 until n).map { relayTargets[(start + it).mod(n)] }
        // 2.99.16: عنوان موقعه مقفول في وضع التوفير بيتأخّر لآخر القايمة (كان بيتجرّب كل دقيقة ويأخّر فتح المواقع)
        val (fresh, benched) = order.partition { n == 1 || ((badUntil[it] ?: 0) <= now && !(saverOn && it.address?.hostAddress?.let { ip -> CfSaver.blocked(ip) } == true)) }
        var last: Exception? = null
        for (t in fresh + benched.sortedBy { badUntil[it] ?: 0 }) {
            val r = Socket()
            try {
                r.tcpNoDelay = true
                val t0 = System.nanoTime()
                try { r.connect(t, if (t in fresh) 8000 else 5000) }
                catch (e: java.net.SocketTimeoutException) { t.address?.hostAddress?.let { CfIps.bad(it) }; throw e }
                t.address?.hostAddress?.let { CfIps.ok(it, (System.nanoTime() - t0) / 1_000_000) }
                failStreak.set(0)
                badUntil.remove(t)
                return r
            } catch (e: Exception) {
                runCatching { r.close() }
                if (n > 1 && t in fresh) { badUntil[t] = System.currentTimeMillis() + 60_000; AppLog.w(TAG, "عنوان ${t.address.hostAddress} فشل — مؤخَّر دقيقة") }
                last = e
            }
        }
        if (failStreak.incrementAndGet() >= 3) repick()
        throw last ?: java.io.IOException("no relay target")
    }

    // ── 2.93: حالة الوسيط — للاكتشاف السريع ولسجل مختصر (بدل سطر لكل اتصال فاشل) ──
    private val relayFails = java.util.concurrent.atomic.AtomicInteger(0)
    private val xrayDialFails = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var lastRelayErr = ""
    @Volatile private var failingSince = 0L
    @Volatile private var lastSummaryAt = 0L

    /** الوسيط بيفشل في كل اتصال من قد إيه (0 = آخر اتصال نجح) — الخدمة بتعمل فحص صحة لو وصل 20 ثانية */
    fun relayStuckMs(): Long = failingSince.let { if (it == 0L) 0L else System.currentTimeMillis() - it }

    private fun relayOk() {
        val since = failingSince
        if (since != 0L || relayFails.get() > 0) {
            val gone = if (since == 0L) 0L else (System.currentTimeMillis() - since) / 1000
            failingSince = 0L
            summary(" — ثم عاد يعمل" + if (gone > 0) " (بعد $gone ثانية)" else "", force = true)
        }
    }

    private fun relayFail(msg: String) {
        relayFails.incrementAndGet()
        lastRelayErr = msg
        if (failingSince == 0L) failingSince = System.currentTimeMillis()
        summary("", force = false)
    }

    /** سطر واحد كل 10 ثواني بالكتير: «فشل N اتصالاً … — آخر خطأ» (أول فشل بيتسجّل على طول) */
    private fun summary(tail: String, force: Boolean) {
        val now = System.currentTimeMillis()
        synchronized(relayFails) {
            if (!force && now - lastSummaryAt < 10_000) return
            lastSummaryAt = now
        }
        val r = relayFails.getAndSet(0)
        val x = xrayDialFails.getAndSet(0)
        if (r == 0 && x == 0 && tail.isEmpty()) return
        AppLog.w(TAG, "وسيط: فشل $r اتصالاً" + (if (x > 0) " ($x محاولة من xray)" else "") +
            (if (lastRelayErr.isNotEmpty()) " — آخر خطأ: $lastRelayErr" else "") + tail)
    }

    // 2.71: لو الوسيط فشل 3 مرات متتالية (العنوان وقع بعد ما الاتصال اشتغل)، بيدوّر على عنوان تاني شغّال ويتنقل له
    private val failStreak = java.util.concurrent.atomic.AtomicInteger(0)
    private val repicking = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun repick() {
        // Reality بيروح لـ IP السيرفر نفسه — مفيش عنوان تاني يتنقل له (ومابنكتبش IP السيرفر في السجل)
        if (stream.security == "reality") return
        // 2.99.52: + اللي البحث العميق ([CfDeep]) عارف إنهم بيوصلوا للخادم على الشبكة دي دلوقتي
        val ctx = ServerTester.appContext.takeIf { saverOn }
        val net = ctx?.let { com.redteam.snitunnel.NetworkMemory.current(it).first }.orEmpty()
        val spares = if (ctx == null) emptyList() else runCatching { CfDeep.spares(ctx, net, port = port).map { it.ip } }.getOrDefault(emptyList())
        if (extraAddresses.isEmpty() && spares.isEmpty()) return
        if (!repicking.compareAndSet(false, true)) return
        Thread({
            try {
                val dead = relayTargets.mapNotNull { it.address?.hostAddress }.toSet()
                val entries = (spares + address + extraAddresses)
                    .map { e -> e.trim().let { if (it.count { ch -> ch == ':' } == 1) it.substringBefore(':') else it } }
                    .filter { it.isNotBlank() }.distinct()
                val ips = entries.flatMap { h ->
                    runCatching { InetAddress.getAllByName(h).filter { it.address.size == 4 }.mapNotNull { it.hostAddress } }.getOrDefault(emptyList())
                }.distinct().filter { it !in dead }
                if (ctx != null) dead.forEach { CfDeep.closed(ctx, net, it) }
                AppLog.w(TAG, "فشل الوسيط ${failStreak.get()} مرات متتالية على ${dead.joinToString()} — جارٍ البحث عن عنوان آخر (${ips.size} متاح)")
                if (ips.isEmpty()) return@Thread
                val probe = AddressPool.probeFor(stream.network, stream.security, wsHost, wsPath, sni)
                val pick = (AddressPool.fastest(ips, port, 6000, probe) ?: AddressPool.fastest(ips, port))?.substringBeforeLast(':')
                if (pick == null) { AppLog.w(TAG, "لا يوجد عنوان آخر يردّ الآن — سيبقى على القديم"); return@Thread }
                val t = InetSocketAddress(InetAddress.getByName(pick), port)
                relayTargets = listOf(t) + relayTargets.filter { it != t }
                relayTarget = t
                badUntil.clear(); rr.set(0); failStreak.set(0)
                connectedIp = pick
                if (saverOn) CfSaver.switchedTo(pick)
                AppLog.i(TAG, "✅ نُقل الوسيط إلى عنوان يعمل: $pick:$port")
            } catch (e: Exception) {
                AppLog.w(TAG, "لم يكتمل تغيير العنوان: ${e.message}")
            } finally { repicking.set(false) }
        }, "xray-relay-repick").apply { isDaemon = true }.start()
    }

    private fun relayOne(c: Socket) {
        var r: Socket? = null
        var rec: CfSaver.ConnRec? = null
        try {
            c.tcpNoDelay = true
            val up = try { connectTarget() } catch (e: Exception) {
                relayFail("${e.javaClass.simpleName}: ${e.message}"); runCatching { c.close() }; return
            }
            relayOk()
            r = up
            upstreams += up
            if (saverOn) CfSaver.onConnect()   // 2.99.17: سياق أحداث القفل
            // 2.99.43 (#93): حجم ومدة الاتصال الواحد
            rec = if (saverOn) CfSaver.connStart(up.inetAddress?.hostAddress) else null
            // 2.99.11: عدّاد وضع التوفير لكل عنوان (نسخة الـ VPN بس)
            val cnt = if (limited) up.inetAddress?.hostAddress else null
            // 2.99.13: أولوية التفاعلي — الاتصال اللي يعدّي 2 ميجا (فيديو/تحميل) بياخد نص حد وضع التوفير
            val pacer = if (cnt != null && saverOn) BulkPacer() else null
            val rc = rec
            val t = Thread({ pipe(up.getInputStream(), c.getOutputStream(), if (limited) SpeedLimit.Dir.DOWN else null, cnt, pacer, rc); runCatching { c.shutdownOutput() } },
                "xray-relay-down").apply { isDaemon = true; start() }
            pipe(c.getInputStream(), up.getOutputStream(), if (limited) SpeedLimit.Dir.UP else null, cnt, rec = rc); runCatching { up.shutdownOutput() }
            t.join()
        } catch (e: Exception) {
            AppLog.w(TAG, "وسيط: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            runCatching { c.close() }; runCatching { r?.close() }
            r?.let { upstreams -= it }
            CfSaver.connEnd(rec)
        }
    }

    private fun pipe(i: java.io.InputStream, o: java.io.OutputStream, dir: SpeedLimit.Dir? = null, cnt: String? = null,
                     pacer: BulkPacer? = null, rec: CfSaver.ConnRec? = null) {
        val buf = ByteArray(32 * 1024)
        try {
            while (true) {
                val n = i.read(buf, 0, SpeedLimit.chunk(dir, buf.size)); if (n < 0) break
                if (cnt != null && saverOn) CfSaver.add(cnt, n)
                rec?.bytes?.addAndGet(n.toLong())   // الاتجاهين على نفس العدّاد
                pacer?.after(n)
                SpeedLimit.take(dir, n)
                o.write(buf, 0, n); o.flush()
            }
        } catch (_: Exception) {}
    }

    /**
     * 2.99.13 — تنظيم سرعة اتصال واحد بعد ما يعدّي [CfPolicy.BULK_AFTER] على [CfSaver.bulkKbps] (problems.md #64).
     * الحد العام ([SpeedLimit]) مشترك؛ ده فوقه لكل اتصال، فالرسايل والتصفح يفضلوا سريعين والفيديو ياخد الباقي.
     * من غير Mux في وضع التوفير، كل اتصال تطبيق = اتصال وسيط لوحده، فالقياس صح.
     */
    private class BulkPacer {
        private var total = 0L
        private var t0 = 0L
        private var b0 = 0L
        fun after(n: Int) {
            total += n
            if (total < CfPolicy.BULK_AFTER) return
            val k = CfSaver.bulkKbps()
            val now = System.nanoTime()
            if (k <= 0) { t0 = 0; return }
            if (t0 == 0L || now - t0 > 10_000_000_000L) { t0 = now; b0 = total; return }   // نافذة 10 ثواني
            val should = (total - b0) * 8.0 / (k * 1000.0) * 1e9
            val ahead = should - (now - t0)
            if (ahead > 5e6) runCatching { Thread.sleep((ahead / 1e6).toLong().coerceAtMost(2_000)) }
        }
    }

    fun diag(): String =
        "addr=$address:$port ip=${connectedIp ?: "-"} relay=$relayPort host=$wsHost path=$wsPath net=${stream.network} sec=${stream.security} alive=${isAlive()} err=${lastError ?: "-"}"

    /** بيجرّب كل IPs العنوان (IPv4 الأول) ويرجّع أول واحد بيتصل على المنفذ */
    private fun pickReachableIp(): String {
        // Reality بيتصل بـ IP السيرفر مباشرة — العناوين الاحتياطية (غالباً Cloudflare) مالهاش معنى هنا
        val entries = (if (stream.security == "reality") listOf(address) else listOf(address) + extraAddresses)
            .map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val probe = AddressPool.probeFor(stream.network, stream.security, wsHost, wsPath, sni)
        if (probe == null) {
            return AddressPool.fastest(entries, port)?.substringBeforeLast(':')
                ?: throw IOException("No reachable address on port $port | لا يمكن الوصول إلى $address على المنفذ $port من هذه الشبكة.")
        }
        // نختار أسرع عنوان يوصل فعلاً للسيرفر، مش أسرع اتصال TCP وخلاص. 2.99.92 (#172): على مراحل، ومعاها عناوين Cloudflare اللي
        // اشتغلت على الشبكة دي (أي عنوان Cloudflare بيوصل لخادمك) — لو الأساسي نفسه على Cloudflare
        val extra = if (entries.any { e -> AddressPool.isCloudflare(e) } || runCatching { java.net.InetAddress.getAllByName(address).any { AddressPool.isCloudflare(it.hostAddress ?: "") } }.getOrDefault(false))
            CfIps.goodNow(BackupPlan.MAX_LIST) else emptyList()
        AddressPool.staged(entries, port, probe, extra)?.let {
            AppLog.i(TAG, "عنوان متحقَّق منه (${stream.network}): $it")
            return it.substringBeforeLast(':')
        }
        AppLog.w(TAG, "لم يصل أي عنوان إلى الخادم بفحص ${stream.network} — تجربة أسرع اتصال TCP")
        if (tls) throw IOException("No address reaches the server over TLS on port $port | لا يوجد عنوان يصل إلى الخادم عبر TLS على المنفذ $port. جرّب المنفذ 80 أو Scan Addresses.")
        return AddressPool.fastest(entries, port)?.substringBeforeLast(':')
            ?: throw IOException("No reachable address on port $port | لا يوجد عنوان يمكن الوصول إليه على المنفذ $port. استخدم Scan Addresses على هذه الشبكة.")
    }

    private fun streamSettings(o: XrayOut): JSONObject {
        val st = stream
        val path = o.path.ifBlank { "/" }
        val s = JSONObject().put("network", st.network).put("security", st.security)
        when (st.network) {
            "ws" -> s.put("wsSettings", JSONObject().put("path", path).put("host", st.host))
            "httpupgrade" -> s.put("httpupgradeSettings", JSONObject().put("path", path).put("host", st.host))
            "xhttp" -> s.put("xhttpSettings", JSONObject().put("path", path).put("host", st.host).put("mode", st.xhttpMode.ifBlank { "auto" }))
            "grpc" -> s.put("grpcSettings", JSONObject().put("serviceName", st.serviceName)
                .apply { if (st.host.isNotBlank()) put("authority", st.host) })
        }
        val serverName0 = st.sni.ifBlank { st.host }
        val serverName = if (st.security == "tls" && !h3 && (sniMixed || TlsTricks.mixedSniAll)) TlsTricks.mixCase(serverName0) else serverName0
        when (st.security) {
            "tls" -> {
                val alpn = st.alpn.ifBlank {
                    when (st.network) { "grpc" -> "h2"; "xhttp" -> "h2,http/1.1"; "tcp" -> ""; else -> "http/1.1" }
                }.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                s.put("tlsSettings", JSONObject()
                    .put("serverName", serverName)
                    .put("fingerprint", st.fingerprint.ifBlank { "chrome" })
                    .apply { if (alpn.isNotEmpty()) put("alpn", JSONArray(alpn)) }
                    // 2.99.36: ECH — Xray بيسأل DoH عن سجل HTTPS بتاع الاسم (Cloudflare بيرجّع إعداد cloudflare-ech.com)
                    .apply { if (ech) put("echConfigList", TlsTricks.ECH_DOH) })
            }
            "reality" -> s.put("realitySettings", JSONObject()
                .put("serverName", serverName)
                .put("fingerprint", st.fingerprint.ifBlank { "chrome" })
                .put("publicKey", st.pbk)
                .put("shortId", st.sid)
                .put("spiderX", st.spx))
        }
        if (h3) s.put("finalmask", JSONObject().put("quicParams", h3QuicParams()))
        return s
    }

    /** المكان اللي Xray بيكلّمه في وضع HTTP/3 (بيتحدد في [start]) */
    @Volatile private var h3Ip: String = ""

    /**
     * 2.99.8: نفس إعدادات QUIC بتاعة Hysteria2 ([HyQuic]): إشارة كل 10 ثواني، ومهلة 120 ثانية (نوم الهاتف — باتش quic-go)
     * أو 30 زي Chrome لو الإعداد مقفول، وشكل Chrome (الافتراضي). «حد السرعة»: الرفع بـ force-brutal (Xray بيدعمه على h3)؛
     * التنزيل مالوش طريقة هنا — Cloudflare بيبعت بسرعته (سطر في السجل)
     */
    private fun h3QuicParams(): JSONObject {
        val qp = JSONObject().put("keepAlivePeriod", 10).put("maxIdleTimeout", if (HyQuic.longIdle) 120 else 30)
        if (!HyQuic.chromeParrot) qp.put("disableChromeParrot", true)
        val up = if (limited) SpeedLimit.appliedUpKbps() else 0
        if (up > 0) qp.put("congestion", "force-brutal").put("brutalUp", "${maxOf(up, 530)} kbps")
        return qp
    }

    /** المخرج بيروح بـ UDP للعنوان مباشرة (HTTP/3) مش للوسيط */
    internal val overUdp get() = h3

    /** 2.99.52: مخرج الطريقة دي لحارة في [Race] — نفس الشكل بالظبط، بس الوسيط بتاع الحارة، ومخرج تقسيم خاص بيها لو محتاجاه */
    internal fun laneOutbounds(tag: String, host: String, port: Int): List<JSONObject> {
        val frag = "$FRAG_TAG.$tag"
        return listOfNotNull(outbound(outs.first(), tag, host, port, frag), if (fragOn) fragOutbound(frag) else null)
    }

    // العنوان 127.0.0.1 = الوسيط المحلي اللي بيطلع للسيرفر/Cloudflare. 2.99.8: HTTP/3 بيروح للعنوان مباشرة (UDP)
    private fun outbound(o: XrayOut): JSONObject =
        if (h3) outbound(o, o.tag, h3Ip, port, FRAG_TAG) else outbound(o, o.tag, "127.0.0.1", relayPort, FRAG_TAG)

    private fun outbound(o: XrayOut, tag: String, host: String, port: Int, fragTag: String): JSONObject {
        val settings = JSONObject().put("address", host).put("port", port)
        when (o.proto) {
            "trojan" -> settings.put("password", o.secret.trim())
            "shadowsocks" -> settings.put("method", SS_METHOD).put("password", o.secret.trim())
                .put("uot", true).put("UoTVersion", 2)
            "vmess" -> settings.put("id", o.secret.trim()).put("security", o.cipher.ifBlank { "auto" })
            else -> {
                settings.put("id", o.secret.trim()).put("encryption", "none")
                if (o.flow.isNotBlank()) settings.put("flow", o.flow)
            }
        }
        val ob = JSONObject().put("tag", tag).put("protocol", o.proto)
            .put("settings", settings).put("streamSettings", streamSettings(o))
        // Mux مايشتغلش مع flow (Vision) وبيتعارض مع gRPC/XHTTP اللي بيعملوا multiplexing لوحدهم
        // 2.99.13: من غير Mux في وضع التوفير — كل اتصال تطبيق لوحده، فالتوزيع بين المسارات بيحصل من غير قطع
        // (الجديد على المسار الجديد والقديم بيخلص لوحده)، وأولوية التفاعلي بتقيس كل اتصال لوحده (problems.md #64)
        val muxOk = mux && !saverOn && o.proto != "shadowsocks" && o.flow.isBlank() && stream.network !in setOf("grpc", "xhttp")
        if (muxOk) ob.put("mux", JSONObject().put("enabled", true).put("concurrency", 8))
        if (fragOn) (ob.getJSONObject("streamSettings")).put("sockopt", JSONObject().put("dialerProxy", fragTag))
        if (smallSndBuf) ob.getJSONObject("streamSettings").let { st ->
            st.put("sockopt", (st.optJSONObject("sockopt") ?: JSONObject()).put("customSockopt", sndBufOpt()))
        }
        return ob
    }

    private fun fragOutbound(tag: String) = JSONObject().put("tag", tag).put("protocol", "freedom")
        .put("settings", JSONObject().put("fragment", TlsTricks.fragFor(fragMode)))
        .apply { if (smallSndBuf) put("streamSettings", JSONObject().put("sockopt", JSONObject().put("customSockopt", sndBufOpt()))) }

    /**
     * 2.99.3: وقت حد الرفع — مخزن إرسال صغير لاتصالات Xray للوسيط. من غيره أندرويد بيكبّر المخزن لحد 4 ميجا لكل اتصال،
     * فالتطبيقات بترفع بسرعة كاملة في المخزن (fast.com والعدّاد بيقولوا 30-40 ميجا والحد نص ميجا) والوسيط بيطلّعها بالحد.
     * SOL_SOCKET=1 وSO_SNDBUF=7 (لينكس وأندرويد)؛ النواة بتضاعف القيمة.
     */
    private val smallSndBuf get() = limited && SpeedLimit.appliedUpKbps() > 0
    /** 2.99.64: مخازن الدخول بس — «منظّم الرفع» محتاجها صغيرة من أول لحظة، وإلا 4 ميجا بتتخزّن قبل ما يبدأ (#126) */
    private val smallIn get() = limited && (SpeedLimit.appliedUpKbps() > 0 || UploadPacer.armed)
    private fun sndBufOpt() = JSONArray().put(JSONObject().put("network", "tcp").put("level", "1").put("opt", "7")
        .put("value", SpeedLimit.SNDBUF_BYTES.toString()).put("type", "int"))
    /** 2.99.4: مخزن استقبال صغير لمدخل SOCKS (SO_RCVBUF=8) — Xray بيطبّقه على سوكيت الاستماع والاتصالات بتورثه */
    private fun rcvBufOpt() = JSONArray().put(JSONObject().put("network", "tcp").put("level", "1").put("opt", "8")
        .put("value", SpeedLimit.RCVBUF_BYTES.toString()).put("type", "int"))

    /** يطلّع الـ config كنص بعد ما تتحدد منفذ الوسيط (للتست) */
    internal fun configForTest(relay: Int): String { relayPort = relay; return buildConfig() }

    private fun buildConfig(): String {
        // 2.99.18: حاجب الإعلانات — نسخة الـ VPN بس (مستكشف المسارات والاختبارات مابتحجبش)
        val adRule = if (limited) AdBlock.rule() else null
        val inbound = JSONObject()
            .put("tag", "socks-in")
            .put("listen", "127.0.0.1")
            .put("port", localPort)
            .put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1"))
            // 2.99.4: الرفع اللي tun2socks بيكتبه مايتكوّمش هنا وقت الحد (أندرويد بيدي كل اتصال حوالي 6 ميجا — problems.md #57)
            .apply { if (smallIn) put("streamSettings", JSONObject().put("sockopt", JSONObject().put("customSockopt", rcvBufOpt()))) }
            .apply { if (adRule != null) put("sniffing", AdBlock.sniffing()) }
        val outbounds = JSONArray().apply {
            outs.forEach { put(outbound(it)) }
            if (blockQuic) put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
            if (adRule != null) put(AdBlock.outbound())
            // مخرج التقسيم: كل مخارج البروكسي بتطلع من خلاله (dialerProxy) فأول رسالة TLS تتقسم
            if (fragOn) put(fragOutbound(FRAG_TAG))
        }
        val root = JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("inbounds", JSONArray().put(inbound))
            .put("outbounds", outbounds)
        // 2.99.4: مخزن Xray الداخلي لكل اتصال 4 كيلو صريح وقت حد الرفع — ده الافتراضي على arm64 أصلاً، وكتبناه عشان
        // اختبار CI (amd64 افتراضيه 512 كيلو) يبقى زي الموبايل
        if (smallIn) root.put("policy", JSONObject().put("levels", JSONObject().put("0", JSONObject().put("bufferSize", 4))))
        val rules = JSONArray()
        if (adRule != null) rules.put(adRule)   // 2.99.18: الإعلانات أول قاعدة
        if (blockQuic) rules.put(JSONObject().put("type", "field").put("network", "udp").put("port", "443").put("outboundTag", "block"))
        if (outs.size == 1 && rules.length() > 0) root.put("routing", JSONObject().put("rules", rules))
        if (outs.size > 1) {
            // Auto: Xray بيقيس كل المخارج كل 30 ثانية ويوجّه للأسرع، ولو واحد وقع بيتنقل للتاني من غير قطع
            root.put("observatory", JSONObject()
                .put("subjectSelector", JSONArray().put("proxy-"))
                .put("probeURL", "http://www.gstatic.com/generate_204")
                .put("probeInterval", "30s")
                .put("enableConcurrency", true))
            root.put("routing", JSONObject()
                .put("balancers", JSONArray().put(JSONObject()
                    .put("tag", "auto")
                    .put("selector", JSONArray().put("proxy-"))
                    .put("strategy", JSONObject().put("type", "leastPing"))
                    .put("fallbackTag", outs.first().tag)))
                .put("rules", rules.put(JSONObject()
                    .put("type", "field")
                    .put("inboundTag", JSONArray().put("socks-in"))
                    .put("balancerTag", "auto"))))
        }
        return root.toString(2)
    }

    fun start(readyTimeoutMs: Int = 8000) {
        val bin = File(nativeLibDir, "libxray.so")
        require(bin.exists()) { "libxray.so missing | المكوّن غير موجود في هذا الإصدار أو هذا المعالج. حدّث التطبيق." }
        require(outs.isNotEmpty()) { "No protocol configured | لا يوجد بروتوكول مُعدّ" }
        outs.forEach { o ->
            when (o.proto) {
                "vless", "vmess" -> require(o.secret.trim().matches(Regex("[0-9a-fA-F-]{32,36}"))) {
                    "Invalid UUID | معرّف UUID غير صالح. اختر Server Profile صحيحاً." }
                else -> require(o.secret.isNotBlank()) {
                    "Missing ${o.proto} password | كلمة مرور ${o.proto} غير موجودة. اختر Server Profile." }
            }
        }
        require(address.isNotBlank()) { "Address is empty | حقل Address فارغ" }

        // 2.99.8: في HTTP/3 فحص TCP مش شرط (ممكن TCP لـ Cloudflare يبقى متقيّد وUDP شغّال) — QUIC هو اللي بيحكم تحت
        val ip = if (h3) runCatching { pickReachableIp() }.getOrNull() else pickReachableIp()
        if (h3) {
            // 2.99.8: من غير وسيط — Xray بيكلّم العنوان مباشرة على UDP. قبلها نتأكد إن العنوان بيرد على QUIC من الشبكة دي
            h3Ip = pickQuicIp(ip)
            connectedIp = h3Ip
            if (limited && SpeedLimit.isActive() && SpeedLimit.appliedDownKbps() > 0)
                AppLog.w(TAG, "حد التنزيل لا يعمل على XHTTP عبر HTTP/3 (Cloudflare يرسل بسرعته) — حد الرفع فقط")
            return startXray(readyTimeoutMs)
        }
        val ipv: String = ip!!
        val ips = if (multi && stream.security != "reality") {
            val entries = (listOf(address) + extraAddresses).map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val probe = AddressPool.probeFor(stream.network, stream.security, wsHost, wsPath, sni)
            (listOf(ipv) + AddressPool.ranked(entries, port, 3, 6000, probe).map { it.substringBeforeLast(':') })
                .distinct().take(3)
        } else listOf(ipv)
        connectedIp = ips.joinToString("+")
        if (limited && stream.security != "reality") engageSaver(ips)
        startRelay(ips)
        startXray(readyTimeoutMs)
    }

    /**
     * 2.99.11 — وضع التوفير (problems.md #63): لو العنوان من Cloudflare وعلى الداتا، [CfSaver] بيعدّ استهلاك كل عنوان
     * وبيطلب التنقّل عند 80% من الحصة. قبل [startRelay] عشان حد الرفع يبقى محسوب في مخزن المدخل.
     */
    private fun engageSaver(ips: List<String>) {
        val first = ips.first()
        // 2.99.16: عنوان ← كل الأسماء اللي بيجي منها (اسمين بيشتركوا في عنوان = موقع واحد عند وضع التوفير)
        val names = LinkedHashMap<String, MutableSet<String>>()
        (listOf(address) + extraAddresses).map { e -> e.trim().let { if (it.count { ch -> ch == ':' } == 1) it.substringBefore(':') else it } }
            .filter { it.isNotBlank() }.distinct().forEach { h ->
                runCatching { InetAddress.getAllByName(h).filter { it.address.size == 4 }.mapNotNull { it.hostAddress } }
                    .getOrDefault(emptyList()).forEach { names.getOrPut(it) { mutableSetOf() } += h }
            }
        ips.forEach { names.getOrPut(it) { mutableSetOf() } }
        names.getOrPut(first) { mutableSetOf() }
        saverToken = CfSaver.engage(first, names, saverMover)
    }

    /** 2.99.12: إيدين [CfSaver] في الوسيط — فحص عنوان بالطريقة، ونقل الاتصالات الجديدة، وقفل اتصالات عنوان */
    private val saverMover = object : CfSaver.Mover {
        override fun probe(cands: List<String>): String? {
            if (cands.isEmpty()) return null
            val pr = AddressPool.probeFor(stream.network, stream.security, wsHost, wsPath, sni)
            return (if (pr != null) AddressPool.fastest(cands, port, 6000, pr) else AddressPool.fastest(cands, port))?.substringBeforeLast(':')
        }

        override fun moveTo(ips: List<String>, old: Collection<String>, dropOld: Boolean) {
            if (ips.isEmpty()) return
            val ts = ips.map { InetSocketAddress(InetAddress.getByName(it), port) }
            relayTargets = ts
            relayTarget = ts.first()
            badUntil.clear(); rr.set(0); failStreak.set(0)
            connectedIp = ips.joinToString("+")
            val n = if (dropOld) closeTo(old) else 0
            AppLog.i(TAG, "وضع التوفير: الاتصالات الجديدة إلى ${ips.joinToString("+")} بدل ${old.joinToString("+")}" + if (dropOld) " (أُغلق $n اتصال قديم)" else "")
        }

        override fun drop(ips: Collection<String>) { closeTo(ips) }

        override fun exclude(ips: Collection<String>) {
            val keep = relayTargets.filter { it.address?.hostAddress !in ips }
            if (keep.isEmpty() || keep.size == relayTargets.size) return
            relayTargets = keep
            if (relayTarget?.address?.hostAddress in ips) relayTarget = keep.first()
            connectedIp = keep.mapNotNull { it.address?.hostAddress }.joinToString("+")
            AppLog.i(TAG, "وضع التوفير: أُخرج ${ips.joinToString("+")} من الوسيط — الباقي ${connectedIp}")
        }
    }

    private fun closeTo(ips: Collection<String>): Int {
        val olds = upstreams.filter { it.inetAddress?.hostAddress in ips }
        olds.forEach { runCatching { it.close() } }
        return olds.size
    }

    /**
     * 2.99.8: أول عنوان بيرد على QUIC (حزمة بإصدار مجهول ← الخادم الحقيقي بيرد بـ Version Negotiation — زي طبيب الشبكة):
     * العنوان اللي اتختار بفحص TCP الأول، وبعده لحد 5 من أسرع العناوين التانية
     */
    private fun pickQuicIp(first: String?): String {
        val entries = (listOf(address) + extraAddresses).map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val probe = AddressPool.probeFor(stream.network, stream.security, wsHost, wsPath, sni)
        val ranked = if (first == null) emptyList() else runCatching { AddressPool.ranked(entries, port, 5, 6000, probe) }
            .getOrDefault(emptyList()).map { it.substringBeforeLast(':') }
        // وآخر حاجة: العناوين نفسها (IPv4) من غير فحص TCP
        val raw = entries.map { e -> e.let { if (it.count { ch -> ch == ':' } == 1) it.substringBefore(':') else it } }
            .flatMap { h -> runCatching { InetAddress.getAllByName(h).filter { it.address.size == 4 }.mapNotNull { it.hostAddress } }.getOrDefault(emptyList()) }
        val order = (listOfNotNull(first) + ranked + raw).distinct().take(8)
        // 2.99.52: الفحص ده من غير اسم، وفودافون بترميه حتى لو QUIC باسمنا بيعدّي — فهو للاختيار بين العناوين، مش حكم
        if (order.size == 1) return order.first()
        for (ip in order) {
            if (quicAnswers(ip, port)) {
                AppLog.i(TAG, "HTTP/3: العنوان $ip يردّ على QUIC (UDP $port)")
                return ip
            }
            AppLog.w(TAG, "HTTP/3: العنوان $ip لا يردّ على QUIC (UDP $port)")
        }
        AppLog.w(TAG, "HTTP/3: لا يردّ أي عنوان على الفحص — يجرّب ${order.firstOrNull()} باسم الموقع نفسه")
        return order.firstOrNull() ?: throw IOException("No address answers QUIC on UDP $port | لا يوجد عنوان Cloudflare يردّ على QUIC (UDP $port) من هذه الشبكة — قد يكون UDP محجوباً.")
    }

    private fun quicAnswers(ip: String, port: Int): Boolean = runCatching {
        val p = ByteArray(1200)
        p[0] = 0xC3.toByte()
        byteArrayOf(0x1a, 0x2a, 0x3a, 0x4a).copyInto(p, 1)
        p[5] = 8; for (i in 0 until 8) p[6 + i] = (0x40 + i).toByte()
        p[14] = 0
        java.net.DatagramSocket().use { ds ->
            ds.soTimeout = 2500
            val addr = InetAddress.getByName(ip)
            repeat(2) {
                ds.send(java.net.DatagramPacket(p, p.size, addr, port))
                try {
                    val buf = ByteArray(1500); val r = java.net.DatagramPacket(buf, buf.size)
                    ds.receive(r)
                    if (r.length >= 7 && (buf[0].toInt() and 0x80) != 0 && buf[1] == 0.toByte() && buf[2] == 0.toByte() &&
                        buf[3] == 0.toByte() && buf[4] == 0.toByte()) return@runCatching true
                } catch (_: java.net.SocketTimeoutException) {}
            }
        }
        false
    }.getOrDefault(false)

    private fun startXray(readyTimeoutMs: Int) {
        val bin = File(nativeLibDir, "libxray.so")
        val cfgFile = File(workDir, "xray-$localPort.json")
        cfgFile.writeText(buildConfig())

        if (stream.security == "reality") require(stream.pbk.isNotBlank()) { "Reality public key is empty | مفتاح Reality العام (Public Key) فارغ" }
        AppLog.i(TAG, "تشغيل xray → ${connectedIp ?: "-"}:$port host=$wsHost net=${stream.network} sec=${stream.security}" +
            (if (h3) " (HTTP/3 على UDP مباشرة، QUIC " + (if (HyQuic.chromeParrot) "بشكل Chrome" else "عادي") +
                ", مهلة " + (if (HyQuic.longIdle) "120" else "30") + " ثانية)" else "") +
            " outs=${outs.joinToString { it.proto + it.path }}")
        val pb = ProcessBuilder(bin.absolutePath, "run", "-c", cfgFile.absolutePath)
        pb.redirectErrorStream(true)
        pb.environment()["XRAY_LOCATION_ASSET"] = workDir
        pb.environment()["HOME"] = workDir
        // 2.99.66 (#129): من غير الفحص ده المحرّك القديم كان بيرد مكان الجديد، ونقول «xray جاهز» وهو مش هو
        val proc = LocalPort.launch(localPort, { over }) { pb.start() }
        process = proc
        if (over) { stop(); throw InterruptedException("cancelled") }

        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { line ->
                        if (line.isNotBlank()) {
                            // 2.93: «failed to dial to 127.0.0.1:<الوسيط>» = صدى لفشل الوسيط نفسه — بيتعدّ في سطر الوسيط المختصر بدل سطر لكل واحد
                            if (relayPort != 0 && line.contains("failed to dial to 127.0.0.1:$relayPort")) xrayDialFails.incrementAndGet()
                            else if (AdBlock.onLogLine(line)) Unit   // 2.99.18: طلب إعلان اتحجب — بيتعدّ ومايدخلش السجل
                            else AppLog.i(TAG, "xray: $line")
                            if (line.contains("failed", true) || line.contains("error", true)) lastError = line
                        }
                    }
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }

        val deadline = System.currentTimeMillis() + readyTimeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", localPort), 300) }
                AppLog.i(TAG, "xray جاهز — SOCKS على 127.0.0.1:$localPort")
                return
            } catch (_: Exception) {
                if (!proc.isAlive) break
                Thread.sleep(150)
            }
        }
        val why = lastError ?: "no message"
        stop()
        throw IOException(if (!proc.isAlive) "Xray exited | توقف Xray بشكل مفاجئ — $why" else "Xray not responding | لم يستجب Xray — $why")
    }

    /** بيتأكد إن النفق شغال فعلاً: طلب HTTP صغير من خلال SOCKS بتاع xray — بيرجّع الوقت بالملّي */
    fun verify(timeoutMs: Int = 15000): Long {
        val t0 = System.nanoTime()
        val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", localPort))
        Socket(proxy).use { s ->
            s.soTimeout = timeoutMs
            s.connect(InetSocketAddress.createUnresolved("www.gstatic.com", 80), timeoutMs)
            s.getOutputStream().write("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nConnection: close\r\n\r\n".toByteArray())
            s.getOutputStream().flush()
            val line = BufferedReader(InputStreamReader(s.getInputStream())).readLine()
                ?: throw IOException("No response through tunnel | لم يصل رد عبر النفق. تحقق من بيانات Server Profile والمسار (Path).")
            if (!line.contains(" 204") && !line.contains(" 200")) throw IOException("Unexpected response | رد غير متوقع: $line")
        }
        return (System.nanoTime() - t0) / 1_000_000
    }

    fun stop() {
        over = true
        process?.let { LocalPort.kill(it) }
        process = null
        if (saverOn) { CfSaver.disengage(saverToken); saverToken = 0 }
        try { relayServer?.close() } catch (_: Exception) {}
        relayServer = null
    }
}
