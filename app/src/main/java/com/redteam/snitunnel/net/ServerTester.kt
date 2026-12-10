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
        withTimeoutOrNull(TEST_TIMEOUT_MS + if (measureSpeed) 15_000 else 0) { realTest(p, measureSpeed) }
            ?: TestResult(false, TEST_TIMEOUT_MS, listOf(TestStep(false,
                "Timeout | انتهت المهلة (${TEST_TIMEOUT_MS / 1000} ثانية) دون اتصال")), "Timeout")
    }

    private fun realTest(p: ServerProfile, measureSpeed: Boolean): TestResult {
        val ctx = appContext ?: return TestResult(false, 0, listOf(TestStep(false, "App context unavailable")), "Error")
        val steps = mutableListOf<TestStep>()
        val store = com.redteam.snitunnel.profile.ProfileStore.get(ctx)
        val cfg = try { com.redteam.snitunnel.vpn.ConfigBuilder.build(p) { store.get(it) } }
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

            val latency = try { httpLatency(port) } catch (e: Exception) {
                steps += TestStep(false, "No traffic through tunnel | الاتصال تم لكن لم يمر أي طلب: ${e.describe()}")
                return TestResult(false, connectMs, steps, "Failed", via = mgr.activeSni ?: "")
            }
            steps += TestStep(true, "Latency · $latency ms")

            var mbps: Double? = null
            if (measureSpeed) {
                mbps = try { downloadMbps(port) } catch (_: Exception) { null }
                steps += if (mbps != null) TestStep(true, "Download · ${"%.1f".format(mbps)} Mbps")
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

    private fun socksProxy(port: Int) = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))

    /** زمن طلب صغير عبر النفق (أفضل من 2 محاولات) */
    private fun httpLatency(port: Int): Long {
        var best = Long.MAX_VALUE
        repeat(2) {
            val t = System.nanoTime()
            val c = java.net.URL("http://www.gstatic.com/generate_204").openConnection(socksProxy(port)) as java.net.HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 10_000; c.useCaches = false
            try {
                val code = c.responseCode
                if (code != 204 && code != 200) throw java.io.IOException("HTTP $code")
            } finally { c.disconnect() }
            best = minOf(best, (System.nanoTime() - t) / 1_000_000)
        }
        return best
    }

    /** تحميل لمدة أقصاها 8 ثواني وحساب السرعة */
    private fun downloadMbps(port: Int): Double {
        val c = java.net.URL("https://speed.cloudflare.com/__down?bytes=25000000").openConnection(socksProxy(port)) as java.net.HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        try {
            val inp = c.inputStream
            val buf = ByteArray(64 * 1024)
            var total = 0L
            val t0 = System.nanoTime()
            while (System.nanoTime() - t0 < 8_000_000_000L) {
                val n = inp.read(buf); if (n < 0) break
                total += n
            }
            val sec = (System.nanoTime() - t0) / 1e9
            return total * 8 / 1e6 / sec
        } finally { c.disconnect() }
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

    private fun testTcp(host: String, port: Int): TestResult {
        val t0 = System.nanoTime()
        Socket().use { s ->
            s.connect(InetSocketAddress(host.trim(), port), 8000)
        }
        val total = (System.nanoTime() - t0) / 1_000_000
        return TestResult(true, total, listOf(TestStep(true, "وصول $host:$port — ${total}ms")), "✅ وصول ${total}ms")
    }
}
