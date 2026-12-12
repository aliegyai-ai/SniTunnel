package com.redteam.snitunnel.net

import com.redteam.snitunnel.describe
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.security.PublicKey

/** خطوة واحدة في نتيجة الاختبار */
data class TestStep(val ok: Boolean, val text: String)

/** نتيجة اختبار سيرفر واحد (أو عنوان Cloudflare واحد) */
data class TestResult(
    val ok: Boolean,
    /** الوقت الكلي لحد آخر خطوة ناجحة */
    val totalMs: Long,
    val steps: List<TestStep>,
    /** ملخص سطر واحد للعرض في القوايم */
    val summary: String,
    /** زمن الاستجابة عبر النفق (ms) */
    val latencyMs: Long = 0,
    /** سرعة التحميل عبر النفق (Mbps) — لو اتقاست */
    val mbps: Double? = null,
    /** وصف قصير لطريقة الاتصال الفعلية */
    val via: String = ""
)

/**
 * اختبار السيرفر قبل الاتصال — أدق من "Ping" بتاع NPV:
 * بيعمل نفس خطوات الاتصال الحقيقي (وصول → TLS → Payload → SSH + مطابقة البصمة)
 * من غير تسجيل دخول، وبيقول بالظبط أنهي خطوة فشلت.
 *
 * التطبيق نفسه مستثنى من الـ VPN (addDisallowedApplication)، فالاختبار بيمشي
 * على الشبكة الحقيقية حتى لو النفق شغال — مش محتاجين protect هنا.
 */
object ServerTester {

    private const val TEST_TIMEOUT_MS = 45_000L

    /** مسار مكتبات التطبيق (فيه libdnsttclient.so) — بتتحدد من الواجهة */
    @Volatile var nativeLibDir: String = ""
    @Volatile var appContext: android.content.Context? = null

    private val noProtect = object : Protector {
        override fun protect(socket: Socket) = true
        override fun protect(socket: DatagramSocket) = true
    }

    /** عناوين Cloudflare معروفة للتجربة — أي واحد فيهم بيوصل لأي دومين ورا Cloudflare */
    val CF_IPS = listOf(
        "104.16.0.1", "104.17.0.1", "104.18.0.1", "104.19.0.1", "104.20.0.1",
        "104.21.0.1", "104.22.0.1", "104.24.0.1", "104.25.0.1", "104.26.0.1",
        "172.64.0.1", "172.65.0.1", "172.66.0.1", "172.67.0.1",
        "188.114.96.1", "188.114.97.1", "162.159.0.1", "141.101.64.1"
    )

    /** يختبر كل البروفايلات في نفس الوقت */
    suspend fun testAll(profiles: List<ServerProfile>): Map<String, TestResult> = coroutineScope {
        profiles.map { p -> async { p.id to test(p) } }.awaitAll().toMap()
    }

    /** يختبر عناوين Cloudflare كلها في نفس الوقت على نفس إعدادات البروفايل (كـ HTTP Proxy) */
    suspend fun scanCloudflare(p: ServerProfile, ips: List<String> = scanList(p)): List<Pair<String, TestResult>> =
        coroutineScope {
            ips.map { ip ->
                async {
                    val proxy = "$ip:${p.plPort}"
                    proxy to withContext(Dispatchers.IO) {
                        val proto = if (p.protocol.usesProxy) p.protocol else ProtocolType.SSH_PAYLOAD
                        testPayload(p.copy(protocol = proto, plProxy = proxy), withSsh = false)
                    }
                }
            }.awaitAll()
                .sortedWith(compareBy({ !it.second.ok }, { it.second.totalMs }))
        }

    /**
     * Test Server: نفس كود الاتصال الحقيقي بالظبط (ConfigBuilder + TunnelManager) على بورت SOCKS حر،
     * وبعدين طلب حقيقي عبر النفق لقياس زمن الاستجابة، واختيارياً السرعة، وبعدها بيقفل.
     */
    suspend fun test(p: ServerProfile, measureSpeed: Boolean = false): TestResult = withContext(Dispatchers.IO) {
        withTimeoutOrNull(TEST_TIMEOUT_MS + (if (measureSpeed) 15_000 else 0) + (if (p.protocol.isGoose) 25_000 else 0)) { realTest(p, measureSpeed) }
            ?: TestResult(false, TEST_TIMEOUT_MS, listOf(TestStep(false,
                "Timeout | انتهت المهلة (${TEST_TIMEOUT_MS / 1000} ثانية) دون اتصال")), "Timeout")
    }

    private fun realTest(p: ServerProfile, measureSpeed: Boolean): TestResult {
        val ctx = appContext ?: return TestResult(false, 0, listOf(TestStep(false, "App context unavailable")), "Error")
        val steps = mutableListOf<TestStep>()
        val store = com.redteam.snitunnel.profile.ProfileStore.get(ctx)
        val cfg = try { AddressBook.applyAuto(ctx, com.redteam.snitunnel.vpn.ConfigBuilder.build(p) { store.get(it) }
            .let { if (p.protocol.isDnstt) it.copy(dnsttScanned = ResolverScanner.best(ctx)) else it }) }
            catch (e: Exception) { return fail(steps, e) }
        val port = java.net.ServerSocket(0).use { it.localPort }
        val mgr = com.redteam.snitunnel.vpn.TunnelManager(
            protector = noProtect, nativeLibDir = nativeLibDir,
            networkDns = { NetDns.servers(ctx) }, workDir = ctx.cacheDir.absolutePath, socksPort = port
        )
        val t0 = System.nanoTime()
        try {
            try { mgr.connect(cfg) } catch (e: Exception) { return fail(steps, e) }
            val connectMs = (System.nanoTime() - t0) / 1_000_000
            steps += TestStep(true, "Connected · ${mgr.activeSni ?: ""} · $connectMs ms")

            // طلب HTTPS حقيقي بالاسم جوه النفق (TLS كامل + ترجمة الاسم زي ما الموبايل بيعمل) —
            // بورت 80 كان بينجح وسيرفرات مابتعدّيش HTTPS فعلاً، فالتصفّح الحقيقي كان بيقع
            val latency = try { httpsLatency(port) } catch (e: Exception) {
                steps += TestStep(false, "No real traffic | النفق فتح بس صفحة HTTPS حقيقية مامرّتش — التصفّح مش هيشتغل: ${e.describe()}" +
                    (mgr.lastWarning?.let { "\n$it" } ?: ""))
                return TestResult(false, connectMs, steps, "Failed", via = mgr.activeSni ?: "")
            }
            steps += TestStep(true, "HTTPS · $latency ms")

            var mbps: Double? = null
            if (measureSpeed) {
                mbps = try { downloadMbps(port) } catch (_: Exception) { null }
                steps += if (mbps != null) TestStep(true, "Download · ${String.format(java.util.Locale.US, "%.1f", mbps)} Mbps")
                         else TestStep(false, "Speed test failed | تعذّر قياس السرعة")
            }
            return TestResult(true, latency, steps, "Online · $latency ms", latency, mbps, mgr.activeSni ?: "")
        } finally {
            try { mgr.disconnect() } catch (_: Exception) {}
        }
    }

    private fun fail(steps: MutableList<TestStep>, e: Exception): TestResult {
        steps += TestStep(false, e.describe())
        return TestResult(false, 0, steps, "Failed")
    }

    internal fun socksProxy(port: Int) = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))

    /** طلب HTTPS حقيقي بالاسم عبر النفق (socks5h): مصافحة TLS كاملة + طلب 204 — زي التصفّح الحقيقي */
    private fun httpsLatency(port: Int): Long {
        var best = Long.MAX_VALUE; var lastErr: Exception? = null
        repeat(2) {
            try {
                val t = System.nanoTime()
                Socket(socksProxy(port)).use { raw ->
                    raw.soTimeout = 12_000
                    raw.connect(InetSocketAddress.createUnresolved("www.gstatic.com", 443), 12_000)
                    val ssl = (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory)
                        .createSocket(raw, "www.gstatic.com", 443, true) as javax.net.ssl.SSLSocket
                    ssl.soTimeout = 12_000
                    ssl.startHandshake()
                    ssl.outputStream.apply {
                        write("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nConnection: close\r\n\r\n".toByteArray()); flush()
                    }
                    val line = ssl.inputStream.bufferedReader().readLine() ?: throw java.io.IOException("empty response")
                    if (!line.contains(" 204") && !line.contains(" 200")) throw java.io.IOException(line)
                }
                best = minOf(best, (System.nanoTime() - t) / 1_000_000)
            } catch (e: Exception) { lastErr = e }
        }
        if (best == Long.MAX_VALUE) throw (lastErr ?: java.io.IOException("فشل"))
        return best
    }

    /** زمن طلب صغير عبر النفق (أفضل من محاولتين) — Socket مباشر عبر SOCKS */
    private fun httpLatency(port: Int): Long {
        var best = Long.MAX_VALUE
        repeat(2) {
            val t = System.nanoTime()
            Socket(socksProxy(port)).use { s ->
                s.soTimeout = 10_000
                s.connect(InetSocketAddress.createUnresolved("www.gstatic.com", 80), 10_000)
                s.getOutputStream().apply {
                    write("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nConnection: close\r\n\r\n".toByteArray()); flush()
                }
                val line = java.io.BufferedReader(java.io.InputStreamReader(s.getInputStream())).readLine()
                    ?: throw java.io.IOException("empty response")
                if (!line.contains(" 204") && !line.contains(" 200")) throw java.io.IOException(line)
            }
            best = minOf(best, (System.nanoTime() - t) / 1_000_000)
        }
        return best
    }

    /** تحميل لمدة أقصاها 8 ثواني وحساب السرعة */
    private fun downloadMbps(port: Int): Double = downloadMbpsVia(socksProxy(port))

    /** تحميل عبر بروكسي معيّن (أو Proxy.NO_PROXY = مباشر) لمدة أقصاها [seconds] */
    internal fun downloadMbpsVia(proxy: java.net.Proxy, seconds: Int = 8): Double {
        val c = java.net.URL("https://speed.cloudflare.com/__down?bytes=25000000").openConnection(proxy) as java.net.HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        try {
            val inp = c.inputStream
            val buf = ByteArray(64 * 1024)
            var total = 0L
            val t0 = System.nanoTime()
            while (System.nanoTime() - t0 < seconds * 1_000_000_000L) {
                val n = inp.read(buf); if (n < 0) break
                total += n
            }
            val sec = (System.nanoTime() - t0) / 1e9
            return total * 8 / 1e6 / sec
        } finally { c.disconnect() }
    }


    /** SSHJ بيتصل بالجسر المحلي، يقرا بصمة السيرفر ويقارنها — من غير تسجيل دخول */
    private fun sshProbe(host: String, port: Int, expectedFp: String, sslFactory: javax.net.SocketFactory? = null,
                         timeoutMs: Int = 15000): Pair<Boolean, String> {
        val client = SSHClient(DefaultConfig())
        client.connectTimeout = timeoutMs
        client.timeout = timeoutMs
        if (sslFactory != null) client.socketFactory = sslFactory
        var captured: String? = null
        client.addHostKeyVerifier(object : HostKeyVerifier {
            override fun verify(hostname: String?, port: Int, key: PublicKey): Boolean {
                captured = HostKeyFetcher.fingerprint(key)
                return true
            }
            override fun findExistingAlgorithms(hostname: String?, port: Int): MutableList<String> = mutableListOf()
        })
        try {
            client.connect(host, port)
        } finally {
            try { client.disconnect() } catch (_: Exception) {}
        }
        val fp = captured ?: return false to "السيرفر ما بعتش بصمة"
        val exp = expectedFp.trim()
        return when {
            exp.isEmpty() -> true to "SSH شغال — البصمة: $fp (خانة Host Key فاضية)"
            fp == exp -> true to "SSH شغال — البصمة مطابقة"
            else -> false to "SSH رد، لكن البصمة مختلفة! ($fp) — ممكن يكون سيرفر تاني أو اعتراض"
        }
    }

    /**
     * withSsh=false بيستخدم في مسح عناوين Cloudflare: بنتأكد من الوصول + رد الـ payload بس،
     * عشان ما نفتحش عشرات جلسات SSH في نفس اللحظة (sshd بيرفض الزيادة بـ MaxStartups).
     */
    private fun testPayload(p: ServerProfile, withSsh: Boolean = true): TestResult {
        val isTls = p.protocol.usesTls
        val useProxy = p.protocol.usesProxy
        val usePayload = p.protocol.usesPayload
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000
        val bridge = PayloadSshBridge(
            host = p.plHost.trim(), port = p.plPort,
            proxy = if (useProxy) p.plProxy.trim() else "",
            useProxy = useProxy, usePayload = usePayload,
            useTls = isTls, sni = p.plSni.trim(), tlsVersion = p.plTlsVersion,
            payload = p.plPayload,
            proxyUser = if (p.plProxyAuth) p.plProxyUser.trim() else "",
            proxyPass = if (p.plProxyAuth) p.plProxyPass.trim() else "",
            protector = noProtect
        )
        val steps = mutableListOf<TestStep>()
        val localPort = if (withSsh) bridge.start() else 0
        try {
            val (sshOk, sshText) = if (!withSsh) {
                bridge.probe(); true to ""
            } else try {
                sshProbe("127.0.0.1", localPort, p.hostKeyFingerprint)
            } catch (e: Exception) {
                false to "SSH فشل: ${e.describe()}"
            }
            val total = ms()

            val addr = bridge.connectedAddr
            if (addr != null) steps += TestStep(true, "وصول $addr — ${bridge.tcpMs}ms")
            else steps += TestStep(false, "مفيش وصول: ${bridge.lastError ?: "?"}")

            if (isTls && addr != null) {
                steps += if (bridge.tlsMs >= 0) TestStep(true, "TLS (SNI=${p.plSni}) — ${bridge.tlsMs}ms")
                else TestStep(false, "TLS فشل: ${bridge.lastError ?: "?"}")
            }
            val status = bridge.lastStatus
            val viaProxy = useProxy && p.plProxy.isNotBlank()
            val expectsHttp = usePayload || viaProxy
            if (addr != null && (!isTls || bridge.tlsMs >= 0 || viaProxy)) {
                val accepted = !expectsHttp || (status != null && status.split(" ").getOrNull(1)?.toIntOrNull()
                    ?.let { it == 101 || it in 200..299 } == true)
                if (expectsHttp) steps += when {
                    status == null -> TestStep(false, "${if (usePayload) "Payload" else "Proxy CONNECT"}: مفيش رد — ${bridge.lastError ?: "?"}")
                    accepted -> TestStep(true, "${if (usePayload) "Payload" else "Proxy CONNECT"} — $status — ${bridge.respMs}ms")
                    else -> TestStep(false, "${if (usePayload) "Payload" else "Proxy"} اترفض — $status")
                }
                if (accepted && withSsh) steps += TestStep(sshOk, sshText)
            }
            val ok = steps.isNotEmpty() && steps.all { it.ok }
            val summary = if (ok) "✅ ${total}ms${addr?.let { " عبر $it" } ?: ""}"
                else "❌ " + (steps.firstOrNull { !it.ok }?.text ?: "فشل")
            return TestResult(ok, total, steps, summary)
        } finally {
            bridge.stop()
        }
    }

    private fun testSni(p: ServerProfile): TestResult {
        val sni = p.sniList.split(",").map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "www.microsoft.com"
        val t0 = System.nanoTime()
        val (ok, text) = try {
            sshProbe(p.serverIp.trim(), p.port, p.hostKeyFingerprint, SniSSLSocketFactory(sni, trustAll = true))
        } catch (e: Exception) { false to "فشل: ${e.describe()}" }
        val total = (System.nanoTime() - t0) / 1_000_000
        return TestResult(ok, total, listOf(TestStep(ok, "SNI=$sni → $text")),
            if (ok) "✅ ${total}ms" else "❌ $text")
    }

    private fun testWs(p: ServerProfile): TestResult {
        val t0 = System.nanoTime()
        val bridge = WsSshBridge(p.wsUrl, noProtect, p.wsIpOverride, p.wsCustomDns, p.wsFragmentTls)
        val port = bridge.start()
        try {
            val (ok, text) = try {
                sshProbe("127.0.0.1", port, p.hostKeyFingerprint)
            } catch (e: Exception) { false to "فشل: ${e.describe()} | ${bridge.diag()}" }
            val total = (System.nanoTime() - t0) / 1_000_000
            return TestResult(ok, total, listOf(TestStep(ok, text)), if (ok) "✅ ${total}ms" else "❌ $text")
        } finally {
            bridge.stop()
        }
    }

    private fun testDnstt(p: ServerProfile): TestResult {
        val t0 = System.nanoTime()
        val tries = DnsttBridge.candidates(p.dnsttMode, p.dnsttResolver,
            appContext?.let { NetDns.servers(it) } ?: emptyList())
        val steps = mutableListOf<TestStep>()
        // بنختبر لحد 3 resolvers بس عشان الاختبار مايطولش
        for ((mode, resolver) in tries.take(3)) {
            val bridge = DnsttBridge(nativeLibDir, mode, resolver, p.dnsttNameserver, p.dnsttPubkey)
            try {
                val port = try { bridge.start() } catch (e: Exception) {
                    steps += TestStep(false, "dnstt-client: ${e.describe()}")
                    return TestResult(false, 0, steps, "❌ ${steps.last().text}")
                }
                val (ok, text) = try {
                    sshProbe("127.0.0.1", port, p.hostKeyFingerprint, timeoutMs = 12000)
                } catch (e: Exception) {
                    false to "مافيش رد عبر DNS (محجوب على الشبكة دي؟)"
                }
                steps += TestStep(ok, "$mode $resolver — $text")
                if (ok) {
                    val total = (System.nanoTime() - t0) / 1_000_000
                    return TestResult(true, total, steps, "✅ ${total}ms (DNSTT $mode $resolver)")
                }
            } finally {
                bridge.stop()
            }
        }
        val total = (System.nanoTime() - t0) / 1_000_000
        return TestResult(false, total, steps, "❌ DNSTT مااشتغلش مع ${steps.size} resolver")
    }

    /**
     * مسح عناوين Cloudflare لـ VLESS: بنبعت طلب WebSocket نفسه (Host + Path) لكل IP
     * ونستنى 101 — من غير ما نشغّل xray لكل عنوان.
     */
    /** قايمة الفحص: العناوين الاحتياطية + القايمة الافتراضية + عناوين Cloudflare */
    fun scanList(p: ServerProfile): List<String> =
        (AddressPool.parse(p.backupAddresses) +
            (appContext?.let { com.redteam.snitunnel.AppSettings(it).workingAddresses.take(15) } ?: emptyList()) +
            AddressPool.DEFAULT_HOSTS + CF_IPS).distinct()

    suspend fun scanCloudflareVless(p: ServerProfile, ips: List<String> = scanList(p)): List<Pair<String, TestResult>> =
        coroutineScope {
            val tls = p.vSecurity.equals("tls", true)
            val req = "GET ${p.vPath.ifBlank { "/" }} HTTP/1.1[crlf]Host: ${p.vHost}[crlf]Upgrade: websocket[crlf]" +
                "Connection: Upgrade[crlf]Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==[crlf]Sec-WebSocket-Version: 13[crlf][crlf]"
            ips.map { ip ->
                async {
                    ip to withContext(Dispatchers.IO) {
                        val probe = p.copy(
                            protocol = if (tls) ProtocolType.SSH_TLS_PAYLOAD else ProtocolType.SSH_PAYLOAD_DIRECT,
                            plHost = ip, plPort = p.vPort, plPayload = req, plSni = p.vSni.ifBlank { p.vHost }
                        )
                        testPayload(probe, withSsh = false)
                    }
                }
            }.awaitAll().sortedWith(compareBy({ !it.second.ok }, { it.second.totalMs }))
        }

    /** فحص عناوين Cloudflare لأي نقل Xray (ws/httpupgrade/xhttp/grpc) بالفحص المناسب لنوعه */
    suspend fun scanCloudflareXray(p: ServerProfile, ips: List<String> = scanList(p), port: Int = p.vPort): List<Pair<String, TestResult>> =
        coroutineScope {
            val probe = AddressPool.probeFor(p.vNetwork.ifBlank { "ws" }, p.vSecurity.lowercase(), p.vHost,
                if (p.vNetwork == "grpc") p.vServiceName else p.vPath, p.vSni.ifBlank { p.vHost })
            ips.map { ip ->
                async(Dispatchers.IO) {
                    val ms = AddressPool.check(ip, port, 6000, probe)
                    ip to if (ms != null) TestResult(true, ms, listOf(TestStep(true, "$ip:$port — ${ms}ms")), "✅ ${ms}ms")
                        else TestResult(false, 0, listOf(TestStep(false, "$ip:$port")), "❌")
                }
            }.awaitAll().sortedWith(compareBy({ !it.second.ok }, { it.second.totalMs }))
        }

    /** نفس الفحص على كل بورتات Cloudflare لعنوان السيرفر الحالي */
    suspend fun scanPortsXray(p: ServerProfile, ports: List<Int>): List<Pair<Int, TestResult>> = coroutineScope {
        ports.map { port ->
            async { port to (scanCloudflareXray(p, listOf(p.vServer), port).firstOrNull()?.second
                ?: TestResult(false, 0, emptyList(), "❌")) }
        }.awaitAll().sortedWith(compareBy({ !it.second.ok }, { it.second.totalMs }))
    }

    private fun testTcp(host: String, port: Int): TestResult {
        val t0 = System.nanoTime()
        Socket().use { s ->
            s.connect(InetSocketAddress(host.trim(), port), 8000)
        }
        val total = (System.nanoTime() - t0) / 1_000_000
        return TestResult(true, total, listOf(TestStep(true, "وصول $host:$port — ${total}ms")), "✅ وصول ${total}ms")
    }
}
