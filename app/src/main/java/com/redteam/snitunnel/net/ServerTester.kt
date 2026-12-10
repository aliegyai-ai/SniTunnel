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
    val summary: String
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

    suspend fun test(p: ServerProfile): TestResult = withContext(Dispatchers.IO) {
        withTimeoutOrNull(TEST_TIMEOUT_MS) {
            try {
                when (p.protocol) {
                    ProtocolType.SSH_SNI -> testSni(p)
                    ProtocolType.SSH_DNSTT -> testDnstt(p)
                    ProtocolType.VLESS, ProtocolType.TROJAN -> testVless(p)
                    ProtocolType.SMART -> testSmart(p)
                    ProtocolType.SSH_WS -> testWs(p)
                    ProtocolType.SHADOWSOCKS -> testTcp(p.ssServer, p.ssPort)
                    else -> if (p.protocol.isSshFamily) testPayload(p) else
                        TestResult(false, 0, listOf(TestStep(false, "البروتوكول ده لسه مش مفعّل")), "غير مدعوم")
                }
            } catch (e: Exception) {
                TestResult(false, 0, listOf(TestStep(false, e.describe())), "فشل: ${e.describe()}")
            }
        } ?: TestResult(false, TEST_TIMEOUT_MS, listOf(TestStep(false, "الاختبار خد أكتر من ${TEST_TIMEOUT_MS / 1000} ثانية")), "مهلة")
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

    private fun testVless(p: ServerProfile): TestResult {
        val ctx = appContext ?: return TestResult(false, 0, listOf(TestStep(false, "مفيش context")), "❌")
        val port = java.net.ServerSocket(0).use { it.localPort }
        val trojan = p.protocol == ProtocolType.TROJAN
        val path = if (trojan) p.vTrojanPath else p.vPath
        val bridge = XrayBridge(nativeLibDir, ctx.cacheDir.absolutePath, p.vServer, p.vPort,
            if (trojan) p.vPassword else p.vUuid, if (trojan) "trojan" else "vless",
            AddressPool.parse(p.backupAddresses),
            p.vHost, path, p.vSecurity.equals("tls", true), p.vSni, port, p.vMux, p.vPayload)
        val steps = mutableListOf<TestStep>()
        val t0 = System.nanoTime()
        try {
            try { bridge.start() } catch (e: Exception) {
                steps += TestStep(false, e.describe())
                return TestResult(false, 0, steps, "❌ ${e.describe()}")
            }
            steps += TestStep(true, "وصول ${bridge.connectedIp}:${p.vPort} — xray شغال")
            val ms = try { bridge.verify() } catch (e: Exception) {
                steps += TestStep(false, e.describe())
                return TestResult(false, 0, steps, "❌ ${e.describe()}")
            }
            steps += TestStep(true, "${if (trojan) "Trojan" else "VLESS"} شغال — طلب عبر النفق خد ${ms}ms")
            val total = (System.nanoTime() - t0) / 1_000_000
            return TestResult(true, total, steps, "✅ ${total}ms عبر ${bridge.connectedIp}")
        } finally {
            bridge.stop()
        }
    }

    /**
     * مسح عناوين Cloudflare لـ VLESS: بنبعت طلب WebSocket نفسه (Host + Path) لكل IP
     * ونستنى 101 — من غير ما نشغّل xray لكل عنوان.
     */
    /** قايمة الفحص: العناوين الاحتياطية + القايمة الافتراضية + عناوين Cloudflare */
    fun scanList(p: ServerProfile): List<String> =
        (AddressPool.parse(p.backupAddresses) + AddressPool.DEFAULT_HOSTS + CF_IPS).distinct()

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

    /** الوضع الذكي: نجرّب VLESS الأول، لو فشل نجرّب Trojan */
    private fun testSmart(p: ServerProfile): TestResult {
        val steps = mutableListOf<TestStep>()
        if (p.vUuid.isNotBlank()) {
            val v = testVless(p.copy(protocol = ProtocolType.VLESS))
            steps += TestStep(v.ok, "VLESS: ${v.summary}")
            if (v.ok) return TestResult(true, v.totalMs, steps, "✅ VLESS شغال — ${v.totalMs}ms")
        }
        if (p.vPassword.isNotBlank()) {
            val t = testVless(p.copy(protocol = ProtocolType.TROJAN))
            steps += TestStep(t.ok, "Trojan: ${t.summary}")
            if (t.ok) return TestResult(true, t.totalMs, steps, "✅ Trojan شغال — ${t.totalMs}ms")
        }
        return TestResult(false, 0, steps, "❌ لا VLESS ولا Trojan اشتغلوا")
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
