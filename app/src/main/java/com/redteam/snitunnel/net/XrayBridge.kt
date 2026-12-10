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
class XrayBridge(
    private val nativeLibDir: String,
    private val workDir: String,
    private val address: String,
    private val port: Int,
    private val uuid: String,            // لـ VLESS (أو الباسورد لـ Trojan)
    private val proto: String,           // "vless" أو "trojan"
    private val extraAddresses: List<String>,  // عناوين احتياطية تتجرّب بالتوازي
    private val wsHost: String,
    private val wsPath: String,
    private val tls: Boolean,
    private val sni: String,
    private val localPort: Int,
    private val mux: Boolean = true,
    private val payload: String = ""   // لو فيه payload بيتبعت قبل اتصال Xray (زي ssh80)
) {
    private companion object { const val TAG = "XRAY" }

    @Volatile private var process: Process? = null
    @Volatile var lastError: String? = null
        private set
    @Volatile var connectedIp: String? = null
        private set

    fun isAlive(): Boolean = process?.isAlive == true

    // ── وسيط TCP محلي: 127.0.0.1:relayPort → ip:port ──
    @Volatile private var relayServer: java.net.ServerSocket? = null
    @Volatile private var relayPort: Int = 0
    @Volatile private var relayTarget: InetSocketAddress? = null

    private fun startRelay(ip: String) {
        val target = InetSocketAddress(InetAddress.getByName(ip), port)
        relayTarget = target
        val ss = java.net.ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
        relayServer = ss
        relayPort = ss.localPort
        Thread({
            while (!ss.isClosed) {
                val c = try { ss.accept() } catch (_: Exception) { break }
                Thread({ relayOne(c, target) }, "xray-relay").apply { isDaemon = true }.start()
            }
        }, "xray-relay-accept").apply { isDaemon = true }.start()
        AppLog.i(TAG, "وسيط محلي 127.0.0.1:$relayPort → $ip:$port")
    }

    private fun relayOne(c: Socket, target: InetSocketAddress) {
        val r = Socket()
        try {
            c.tcpNoDelay = true
            r.tcpNoDelay = true
            r.connect(target, 8000)
            if (payload.isNotBlank()) sendPayloadAndConsume(r)
            val t = Thread({ pipe(r.getInputStream(), c.getOutputStream()); runCatching { c.shutdownOutput() } },
                "xray-relay-down").apply { isDaemon = true; start() }
            pipe(c.getInputStream(), r.getOutputStream()); runCatching { r.shutdownOutput() }
            t.join()
        } catch (e: Exception) {
            AppLog.w(TAG, "وسيط: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            runCatching { c.close() }; runCatching { r.close() }
        }
    }

    /** بيبعت الـ payload (بعد استبدال الرموز) ويبلع أول رد HTTP (لحد \r\n\r\n) قبل ما يبدأ Xray */
    private fun sendPayloadAndConsume(r: Socket) {
        val body = payload
            .replace("[crlf]", "\r\n").replace("[cr]", "\r").replace("[lf]", "\n")
            .replace("[host_port]", "$wsHost:$port").replace("[host]", wsHost)
            .replace("[sni]", sni.ifBlank { wsHost }).replace("[port]", port.toString())
        r.getOutputStream().apply { write(body.toByteArray(Charsets.ISO_8859_1)); flush() }
        // نبلع أول رد (رؤوس HTTP) لحد السطر الفاضي
        val inp = r.getInputStream()
        val buf = StringBuilder()
        val b = ByteArray(1)
        val t0 = System.nanoTime()
        while ((System.nanoTime() - t0) < 10_000_000_000L) {
            val n = inp.read(b); if (n < 0) break
            buf.append(b[0].toInt().toChar())
            if (buf.length >= 4 && buf.endsWith("\r\n\r\n")) break
            if (buf.length > 8192) break
        }
        AppLog.i(TAG, "payload rد: ${buf.toString().lineSequence().firstOrNull()?.take(40)}")
    }

    private fun pipe(i: java.io.InputStream, o: java.io.OutputStream) {
        val buf = ByteArray(32 * 1024)
        try {
            while (true) {
                val n = i.read(buf); if (n < 0) break
                o.write(buf, 0, n); o.flush()
            }
        } catch (_: Exception) {}
    }

    fun diag(): String =
        "addr=$address:$port ip=${connectedIp ?: "-"} relay=$relayPort host=$wsHost path=$wsPath tls=$tls alive=${isAlive()} err=${lastError ?: "-"}"

    /** بيجرّب كل IPs العنوان (IPv4 الأول) ويرجّع أول واحد بيتصل على البورت */
    private fun pickReachableIp(): String {
        // كل العناوين (الأساسي + الاحتياطي) ونحلّ كل واحد لـ IPs بتاعته
        val hosts = (listOf(address) + extraAddresses).map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val ips = LinkedHashSet<String>()
        for (h in hosts) {
            try {
                InetAddress.getAllByName(h).sortedBy { if (it.address.size == 4) 0 else 1 }
                    .forEach { it.hostAddress?.let { ip -> ips.add(ip) } }
            } catch (_: Exception) { AppLog.w(TAG, "تعذّر حلّ $h") }
        }
        if (ips.isEmpty()) throw IOException("مفيش ولا عنوان اتحلّ — اتأكد من خانة Address")
        AppLog.i(TAG, "بجرّب ${ips.size} IP بالتوازي على بورت $port")

        // نجرّبهم كلهم في نفس الوقت، وأول واحد يتصل ناخده
        val winner = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val latch = java.util.concurrent.CountDownLatch(1)
        val threads = ips.map { ip ->
            Thread {
                try {
                    val t = System.nanoTime()
                    Socket().use { it.connect(InetSocketAddress(InetAddress.getByName(ip), port), 6000) }
                    if (winner.compareAndSet(null, ip)) {
                        AppLog.i(TAG, "أسرع وصول: $ip:$port في ${(System.nanoTime() - t) / 1_000_000}ms")
                        latch.countDown()
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
        }
        latch.await(7, java.util.concurrent.TimeUnit.SECONDS)
        threads.forEach { runCatching { it.interrupt() } }
        return winner.get()
            ?: throw IOException("مفيش ولا عنوان من العناوين دي بيوصل على بورت $port — جرّب «فحص العناوين» على شبكة تانية")
    }

    private fun buildConfig(ip: String): String {
        val stream = JSONObject()
            .put("network", "ws")
            .put("security", if (tls) "tls" else "none")
            .put("wsSettings", JSONObject().put("path", wsPath.ifBlank { "/" }).put("host", wsHost))
        if (tls) {
            stream.put("tlsSettings", JSONObject()
                .put("serverName", sni.ifBlank { wsHost })
                .put("fingerprint", "chrome")
                .put("alpn", JSONArray().put("http/1.1")))
        }
        // settings مسطّحة (Xray الجديد شال vnext). العنوان 127.0.0.1 = الوسيط المحلي،
        // وهو اللي بيطلع لـ Cloudflare — عشان Xray بيرفض بروتوكول من غير TLS على عنوان عام.
        val settings = JSONObject().put("address", "127.0.0.1").put("port", relayPort)
        if (proto == "trojan") settings.put("password", uuid.trim())
        else settings.put("id", uuid.trim()).put("encryption", "none")
        val outbound = JSONObject()
            .put("tag", "proxy")
            .put("protocol", proto)
            .put("settings", settings)
            .put("streamSettings", stream)
        if (mux) outbound.put("mux", JSONObject().put("enabled", true).put("concurrency", 8))
        val inbound = JSONObject()
            .put("tag", "socks-in")
            .put("listen", "127.0.0.1")
            .put("port", localPort)
            .put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1"))
        return JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("inbounds", JSONArray().put(inbound))
            .put("outbounds", JSONArray().put(outbound))
            .toString(2)
    }

    fun start(readyTimeoutMs: Int = 8000) {
        val bin = File(nativeLibDir, "libxray.so")
        require(bin.exists()) { "libxray.so مش موجود — لازم تحديث التطبيق" }
        if (proto == "vless") require(uuid.trim().matches(Regex("[0-9a-fA-F-]{32,36}"))) { "الـ UUID شكله غلط" }
        else require(uuid.trim().isNotBlank()) { "الباسورد مطلوب" }
        require(address.isNotBlank()) { "خانة Address فاضية" }

        val ip = pickReachableIp()
        connectedIp = ip
        startRelay(ip)
        val cfgFile = File(workDir, "xray-$localPort.json")
        cfgFile.writeText(buildConfig(ip))

        AppLog.i(TAG, "تشغيل xray → $ip:$port ws host=$wsHost path=$wsPath tls=$tls")
        val pb = ProcessBuilder(bin.absolutePath, "run", "-c", cfgFile.absolutePath)
        pb.redirectErrorStream(true)
        pb.environment()["XRAY_LOCATION_ASSET"] = workDir
        pb.environment()["HOME"] = workDir
        val proc = pb.start()
        process = proc

        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { line ->
                        if (line.isNotBlank()) {
                            AppLog.i(TAG, "xray: $line")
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
        val why = lastError ?: "بدون رسالة"
        stop()
        throw IOException(if (!proc.isAlive) "xray وقف فجأة — $why" else "xray ماستجابش — $why")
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
                ?: throw IOException("النفق ماردّش (VLESS مش شغال — اتأكد من UUID والـ Host والـ Path)")
            if (!line.contains(" 204") && !line.contains(" 200")) throw IOException("رد غير متوقع: $line")
        }
        return (System.nanoTime() - t0) / 1_000_000
    }

    fun stop() {
        process?.let { p ->
            try {
                p.destroy()
                if (!p.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)) p.destroyForcibly()
            } catch (_: Exception) {}
        }
        process = null
        try { relayServer?.close() } catch (_: Exception) {}
        relayServer = null
    }
}
