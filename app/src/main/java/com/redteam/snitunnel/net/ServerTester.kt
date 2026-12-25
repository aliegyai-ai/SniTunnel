package com.redteam.snitunnel.net

import com.redteam.snitunnel.describe
import com.redteam.snitunnel.hint
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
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
     * Test Server: نفس كود الاتصال الحقيقي بالظبط (ConfigBuilder + TunnelManager) على منفذ SOCKS حر،
     * وبعدين طلب حقيقي عبر النفق لقياس زمن الاستجابة، واختيارياً السرعة، وبعدها بيقفل.
     */
    suspend fun test(p: ServerProfile, measureSpeed: Boolean = false): TestResult = withContext(Dispatchers.IO) {
        withTimeoutOrNull(TEST_TIMEOUT_MS + (if (measureSpeed) 15_000 else 0) + (if (p.protocol.isGoose) 25_000 else 0) + (if (p.protocol.isTor) TorBridge.BOOT_MS else 0)) { realTest(p, measureSpeed) }
            ?: TestResult(false, TEST_TIMEOUT_MS, listOf(TestStep(false,
                "Timeout | انتهت المهلة (${TEST_TIMEOUT_MS / 1000} ثانية) دون اتصال")), "Timeout")
    }

    private fun realTest(p: ServerProfile, measureSpeed: Boolean): TestResult {
        val ctx = appContext ?: return TestResult(false, 0, listOf(TestStep(false, "App context unavailable")), "Error")
        val steps = mutableListOf<TestStep>()
        val store = com.redteam.snitunnel.profile.ProfileStore.get(ctx)
        val cfg = try { AddressBook.applyAuto(ctx, com.redteam.snitunnel.vpn.ConfigBuilder.build(p) { store.get(it) }) }
            catch (e: Exception) { return fail(steps, e) }
        val port = java.net.ServerSocket(0).use { it.localPort }
        val mgr = com.redteam.snitunnel.vpn.TunnelManager(
            protector = noProtect, nativeLibDir = nativeLibDir, networkDns = { DnsttBridge.networkDns(ctx) },
            workDir = ctx.cacheDir.absolutePath, socksPort = port, trial = true
        )
        val t0 = System.nanoTime()
        try {
            try { mgr.connect(cfg) } catch (e: Exception) { return fail(steps, e) }
            val connectMs = (System.nanoTime() - t0) / 1_000_000
            steps += TestStep(true, "Connected · ${mgr.activeSni ?: ""} · $connectMs ms")

            // طلب HTTPS حقيقي بالاسم جوه النفق (TLS كامل + ترجمة الاسم زي ما الموبايل بيعمل) —
            // منفذ 80 كان بينجح وسيرفرات مابتعدّيش HTTPS فعلاً، فالتصفّح الحقيقي كان بيقع
            val latency = try { httpsLatency(port) } catch (e: Exception) {
                steps += TestStep(false, "No real traffic | فُتح النفق لكن صفحة HTTPS حقيقية لم تمرّ — لن يعمل التصفّح: ${e.describe()}" +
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

    // ───────────── 2.99.24: الاختبار الخفيف (problems.md #76) ─────────────

    /** نتيجة الاختبار الخفيف: زمن الاستجابة، والسرعة من تنزيل حجم ثابت صغير، واللي اتصرف فعلاً */
    data class LightResult(val ok: Boolean, val latencyMs: Long, val mbps: Double?, val bytes: Long, val note: String)

    /**
     * اختبار خفيف من غير ما يصرف الباقة على الفاضي: نفق تجريبي للخادم، طلب HTTPS حقيقي (زمن الاستجابة)،
     * وتنزيل [bytes] بالظبط (افتراضي 2 ميجا) من speed.cloudflare.com — مش 25 ميجا لمدة 8 ثواني زي اختبار السرعة.
     */
    suspend fun lightTest(p: ServerProfile, bytes: Int = 2_000_000): LightResult = withContext(Dispatchers.IO) {
        withTimeoutOrNull(45_000) { realLight(p, bytes) } ?: LightResult(false, 0, null, 0, "انتهت المهلة (45 ثانية)")
    }

    private fun realLight(p: ServerProfile, bytes: Int): LightResult {
        val ctx = appContext ?: return LightResult(false, 0, null, 0, "سياق التطبيق غير متاح")
        val store = com.redteam.snitunnel.profile.ProfileStore.get(ctx)
        val cfg = try { AddressBook.applyAuto(ctx, com.redteam.snitunnel.vpn.ConfigBuilder.build(p) { store.get(it) }) }
            catch (e: Exception) { return LightResult(false, 0, null, 0, e.describe()) }
        val port = java.net.ServerSocket(0).use { it.localPort }
        val mgr = com.redteam.snitunnel.vpn.TunnelManager(protector = noProtect, nativeLibDir = nativeLibDir, networkDns = { DnsttBridge.networkDns(ctx) },
            workDir = ctx.cacheDir.absolutePath, socksPort = port, trial = true)
        try {
            try { mgr.connect(cfg) } catch (e: Exception) { return LightResult(false, 0, null, 0, "لم يتصل: ${e.describe()}") }
            val latency = try { httpsLatency(port) } catch (e: Exception) {
                return LightResult(false, 0, null, 0, "اتصل لكن صفحة HTTPS لم تمرّ: ${e.describe()}") }
            val t0 = System.nanoTime()
            val got = try { downloadVia(port, bytes) } catch (e: Exception) {
                return LightResult(false, latency, null, 0, "زمن الاستجابة نجح، والتنزيل فشل: ${e.describe()}") }
            val sec = (System.nanoTime() - t0) / 1e9
            val mbps = if (sec > 0) got * 8 / 1e6 / sec else null
            return LightResult(got >= bytes * 0.9, latency, mbps, got, "")
        } finally {
            try { mgr.disconnect() } catch (_: Exception) {}
        }
    }

    // ───────────── 2.72: النجاح الحقيقي (تأكيد 90 ثانية) ─────────────

    /** تقدّم التأكيد للعرض */
    data class VerifyProgress(val sec: Int, val of: Int, val sitesOk: Int, val sitesTried: Int, val bytes: Long, val line: String)

    data class VerifyResult(val ok: Boolean, val reason: String, val sec: Int, val sitesOk: Int, val distinctOk: Int,
                            val bytes: Long, val exitIpOk: Boolean?)

    /**
     * مواقع مختلفة على شبكات توزيع مختلفة (ويكيبيديا، Cloudflare، GitHub، مايكروسوفت، DuckDuckGo) —
     * عمداً مفيش فيها يوتيوب ولا جوجل ولا فودافون (اللي ممكن تبقى مجانية أو مفتوحة لوحدها على الشبكة).
     */
    private val VERIFY_SITES = listOf(
        "www.wikipedia.org" to "/", "www.cloudflare.com" to "/cdn-cgi/trace", "api.github.com" to "/zen",
        "www.bing.com" to "/robots.txt", "duckduckgo.com" to "/robots.txt")
    /** 5 نقاط على مدار [seconds]: كل نقطة = موقع + تنزيل 200 كيلو */
    private const val VERIFY_CHUNK = 200_000

    /**
     * «النجاح الحقيقي»: بيفتح النفق بالإعداد ده ويفضل شغّال [seconds] ثانية. كل ~22 ثانية بيفتح موقع مختلف (HTTPS كامل)
     * وبينزّل 200 كيلو عبر النفق. وكمان بيتأكد إن الطلبات بتطلع من عنوان غير عنوان الموبايل المباشر (يعني عدّت فعلاً من السيرفر).
     *
     * ينجح لو: النفق فضل عايش للآخر، وكل التنزيلات كملت، و4 مواقع من 5 على الأقل فتحت (منهم 3 مختلفين).
     * بيقف بدري لو نقطتين فشلوا. الاستهلاك حوالي 1–1.3 ميجا.
     */
    suspend fun verify(p: ServerProfile, seconds: Int = 90, onProgress: (VerifyProgress) -> Unit = {}): VerifyResult =
        withContext(Dispatchers.IO) {
            // 2.99.52: التأكيد شغل بيستنى على السوكت، فالإلغاء لوحده مابيوقفوش — كان بيكمّل تنزيل لحد 90 ثانية بعد «إيقاف»
            val tunnel = java.util.concurrent.atomic.AtomicReference<com.redteam.snitunnel.vpn.TunnelManager>()
            val off = java.util.concurrent.atomic.AtomicBoolean()
            val guard = launch { try { kotlinx.coroutines.awaitCancellation() } finally { if (!off.getAndSet(true)) runCatching { tunnel.get()?.disconnect() } } }
            try {
                withTimeoutOrNull((seconds + 75) * 1000L) { realVerify(p, seconds, tunnel, off, onProgress) }
                    ?: VerifyResult(false, "لم ينتهِ التأكيد في المهلة", seconds, 0, 0, 0, null)
            } finally { off.set(true); guard.cancel() }
        }

    private fun realVerify(p: ServerProfile, seconds: Int, tunnel: java.util.concurrent.atomic.AtomicReference<com.redteam.snitunnel.vpn.TunnelManager>,
                           off: java.util.concurrent.atomic.AtomicBoolean, onProgress: (VerifyProgress) -> Unit): VerifyResult {
        val ctx = appContext ?: return VerifyResult(false, "App context unavailable", 0, 0, 0, 0, null)
        val store = com.redteam.snitunnel.profile.ProfileStore.get(ctx)
        val cfg = try { AddressBook.applyAuto(ctx, com.redteam.snitunnel.vpn.ConfigBuilder.build(p) { store.get(it) }) }
            catch (e: Exception) { return VerifyResult(false, "الإعداد نفسه فيه مشكلة: ${e.describe()}", 0, 0, 0, 0, null) }
        val port = java.net.ServerSocket(0).use { it.localPort }
        val mgr = com.redteam.snitunnel.vpn.TunnelManager(
            protector = noProtect, nativeLibDir = nativeLibDir, networkDns = { DnsttBridge.networkDns(ctx) },
            workDir = ctx.cacheDir.absolutePath, socksPort = port, trial = true)
        tunnel.set(mgr)
        var bytes = 0L; var sitesOk = 0; var tried = 0; var badPoints = 0
        val okHosts = HashSet<String>()
        val t0 = System.currentTimeMillis()
        fun sec() = ((System.currentTimeMillis() - t0) / 1000).toInt()
        fun tick(line: String) = onProgress(VerifyProgress(minOf(sec(), seconds), seconds, sitesOk, tried, bytes, line))
        try {
            try { mgr.connect(cfg) } catch (e: Exception) {
                return VerifyResult(false, "لم يُفتح النفق مجدداً: ${e.describe()}", 0, 0, 0, 0, null)
            }
            // عنوان الخروج المباشر (من غير النفق) — للمقارنة بس، ولو فشل بنكمّل من غيره
            val directIp = runCatching { traceIp(java.net.Proxy.NO_PROXY) }.getOrNull()
            var exitIpOk: Boolean? = null
            val points = 5
            var retry = false
            for (i in 0 until points) {
                if (off.get()) return VerifyResult(false, "أُلغي التأكيد", sec(), sitesOk, okHosts.size, bytes, exitIpOk)
                // نستنى لحد ميعاد النقطة دي، والنفق لازم يفضل عايش طول الوقت.
                // 2.99.52: لو اللي قبلها وقعت، دي إعادة فوراً — العنوان اللي اتقفل بيتعرف في 40 ثانية بدل دقيقة ونص
                val at = if (retry) 0 else (seconds.toLong() * 1000 * i / (points - 1)).coerceAtMost(seconds * 1000L - 2000)
                while (System.currentTimeMillis() - t0 < at && !off.get()) {
                    if (!mgr.isConnected()) return VerifyResult(false, "النفق انقطع بعد ${sec()} ثانية", sec(), sitesOk, okHosts.size, bytes, exitIpOk)
                    Thread.sleep(500)
                }
                tick("نقطة ${i + 1} من $points")
                // ١) موقع مختلف كل مرة
                val (host, path) = VERIFY_SITES[i % VERIFY_SITES.size]
                tried++
                val site = runCatching { fetchVia(port, host, path, 64 * 1024) }
                site.getOrNull()?.let { (b, body) ->
                    sitesOk++; okHosts += host; bytes += b
                    if (host == "www.cloudflare.com") {
                        val ip = Regex("""(?m)^ip=(\S+)""").find(body)?.groupValues?.get(1)
                        if (ip != null && directIp != null) exitIpOk = ip != directIp
                    }
                }
                // ٢) تنزيل 200 كيلو (محاولة تانية لو الأولى اتقطعت)
                // 2.99.52: كامل في الأول والآخر (التنزيل الطويل اللي بيتقطع)، و64 كيلو في النص — 40% أقل
                val size = if (i == 0 || i == points - 1) VERIFY_CHUNK else 64_000
                var got = runCatching { downloadVia(port, size) }.getOrDefault(0L)
                if (got < size * 0.95 && (got > 0 || site.isSuccess)) got = maxOf(got, runCatching { downloadVia(port, size) }.getOrDefault(0L))
                bytes += got
                val pointOk = site.isSuccess && got >= size * 0.95
                retry = !pointOk
                if (!pointOk) badPoints++
                tick(if (pointOk) "✓ $host + ${got / 1000} كيلو" else "✗ " + (if (site.isFailure) "لم يُفتح $host" else "التنزيل وقف عند ${got / 1000} كيلو"))
                if (exitIpOk == false)
                    return VerifyResult(false, "الطلبات تخرج من عنوان الجوال نفسه — ولا تمرّ عبر الخادم", sec(), sitesOk, okHosts.size, bytes, false)
                if (badPoints >= 2) {
                    val why = when {
                        got in 1 until (size * 0.95).toLong() -> "يتوقف التنزيل في المنتصف (${got / 1000} كيلوبايت) — الشبكة تقطع الاتصالات الطويلة"
                        site.isFailure -> "لا تُفتح المواقع عبر النفق (${host}: ${site.exceptionOrNull()?.describe()?.take(60)})"
                        else -> "لا يمرّ التنزيل عبر النفق"
                    }
                    return VerifyResult(false, "$why — وقف بعد ${sec()} ثانية", sec(), sitesOk, okHosts.size, bytes, exitIpOk)
                }
            }
            if (!mgr.isConnected()) return VerifyResult(false, "النفق انقطع في آخر التأكيد", sec(), sitesOk, okHosts.size, bytes, exitIpOk)
            val ok = badPoints == 0 || (badPoints == 1 && sitesOk >= 4 && okHosts.size >= 3)
            return VerifyResult(ok, if (ok) "يعمل بجد: $sitesOk مواقع و${bytes / 1000} كيلو في ${sec()} ثانية"
                else "فشلت نقطة من 5 والمواقع التي فُتحت أقل من المطلوب", sec(), sitesOk, okHosts.size, bytes, exitIpOk)
        } finally {
            try { mgr.disconnect() } catch (_: Exception) {}
        }
    }

    /** طلب HTTPS حقيقي بالاسم عبر النفق — بيرجّع (البايتات اللي اتقرت، أول [max] من الرد) */
    private fun fetchVia(port: Int, host: String, path: String, max: Int): Pair<Long, String> {
        Socket(socksProxy(port)).use { raw ->
            raw.soTimeout = 10_000
            raw.connect(InetSocketAddress.createUnresolved(host, 443), 10_000)
            val ssl = (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory)
                .createSocket(raw, host, 443, true) as javax.net.ssl.SSLSocket
            ssl.soTimeout = 10_000
            ssl.startHandshake()
            ssl.outputStream.apply {
                write("GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0 SniTunnel-verify\r\nAccept: */*\r\nConnection: close\r\n\r\n".toByteArray()); flush()
            }
            val inp = ssl.inputStream
            val buf = ByteArray(16 * 1024); val sb = StringBuilder(); var total = 0L
            while (total < max) {
                val n = inp.read(buf); if (n < 0) break
                total += n
                if (sb.length < 8192) sb.append(String(buf, 0, minOf(n, 8192 - sb.length), Charsets.ISO_8859_1))
            }
            val first = sb.lineSequence().firstOrNull().orEmpty()
            if (!first.startsWith("HTTP/")) throw java.io.IOException("ردّ ليس HTTP")
            return total to sb.toString()
        }
    }

    /** تنزيل [bytes] بالظبط من Cloudflare عبر النفق — بيرجّع اللي وصل فعلاً */
    private fun downloadVia(port: Int, bytes: Int): Long {
        val c = java.net.URL("https://speed.cloudflare.com/__down?bytes=$bytes").openConnection(socksProxy(port)) as java.net.HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        try {
            val inp = c.inputStream
            val buf = ByteArray(32 * 1024); var total = 0L
            while (true) { val n = inp.read(buf); if (n < 0) break; total += n }
            return total
        } finally { c.disconnect() }
    }

    /** عنوان الخروج كما يشوفه Cloudflare (ip= من /cdn-cgi/trace) */
    private fun traceIp(proxy: java.net.Proxy): String? {
        val c = java.net.URL("https://www.cloudflare.com/cdn-cgi/trace").openConnection(proxy) as java.net.HttpURLConnection
        c.connectTimeout = 8_000; c.readTimeout = 8_000
        try {
            return c.inputStream.bufferedReader().readText().lineSequence().firstOrNull { it.startsWith("ip=") }?.removePrefix("ip=")?.trim()
        } finally { c.disconnect() }
    }

    private fun fail(steps: MutableList<TestStep>, e: Exception): TestResult {
        steps += TestStep(false, (e.hint()?.let { "$it\n" } ?: "") + e.describe())   // 2.99.55: السبب بالعربي الأول
        return TestResult(false, 0, steps, "Failed")
    }

    internal fun socksProxy(port: Int) = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))

    /** طلب HTTPS حقيقي بالاسم عبر النفق (socks5h): مصافحة TLS كاملة + طلب 204 — زي التصفّح الحقيقي */
    internal fun httpsLatency(port: Int, tries: Int = 2, timeoutMs: Int = 12_000): Long {
        var best = Long.MAX_VALUE; var lastErr: Exception? = null
        repeat(tries) {
            try {
                val t = System.nanoTime()
                Socket(socksProxy(port)).use { raw ->
                    raw.soTimeout = timeoutMs
                    raw.connect(InetSocketAddress.createUnresolved("www.gstatic.com", 443), timeoutMs)
                    val ssl = (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory)
                        .createSocket(raw, "www.gstatic.com", 443, true) as javax.net.ssl.SSLSocket
                    ssl.soTimeout = timeoutMs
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
        val fp = captured ?: return false to "لم يرسل الخادم بصمة"
        val exp = expectedFp.trim()
        return when {
            exp.isEmpty() -> true to "SSH يعمل — البصمة: $fp (خانة Host Key فارغة)"
            fp == exp -> true to "SSH شغال — البصمة مطابقة"
            else -> false to "ردّ SSH لكن البصمة مختلفة! ($fp) — قد يكون خادماً آخر أو اعتراضاً"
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
            else steps += TestStep(false, "لا يوجد وصول: ${bridge.lastError ?: "?"}")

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
                    status == null -> TestStep(false, "${if (usePayload) "Payload" else "Proxy CONNECT"}: لا يوجد رد — ${bridge.lastError ?: "?"}")
                    accepted -> TestStep(true, "${if (usePayload) "Payload" else "Proxy CONNECT"} — $status — ${bridge.respMs}ms")
                    else -> TestStep(false, "${if (usePayload) "Payload" else "Proxy"} رُفض — $status")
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

    /** نفس الفحص على كل منافذ Cloudflare لعنوان السيرفر الحالي */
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
