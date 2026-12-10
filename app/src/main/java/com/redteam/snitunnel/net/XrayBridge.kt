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
    private val uuid: String,
    private val wsHost: String,
    private val wsPath: String,
    private val tls: Boolean,
    private val sni: String,
    private val localPort: Int
) {
    private companion object { const val TAG = "XRAY" }

    @Volatile private var process: Process? = null
    @Volatile var lastError: String? = null
        private set
    @Volatile var connectedIp: String? = null
        private set

    fun isAlive(): Boolean = process?.isAlive == true

    fun diag(): String =
        "addr=$address:$port ip=${connectedIp ?: "-"} host=$wsHost path=$wsPath tls=$tls alive=${isAlive()} err=${lastError ?: "-"}"

    /** بيجرّب كل IPs العنوان (IPv4 الأول) ويرجّع أول واحد بيتصل على البورت */
    private fun pickReachableIp(): String {
        val addrs = InetAddress.getAllByName(address.trim()).sortedBy { if (it.address.size == 4) 0 else 1 }
        AppLog.i(TAG, "عناوين $address: ${addrs.joinToString { it.hostAddress ?: "?" }}")
        var last: Exception? = null
        for (a in addrs) {
            try {
                val t = System.nanoTime()
                Socket().use { it.connect(InetSocketAddress(a, port), 6000) }
                AppLog.i(TAG, "وصول ${a.hostAddress}:$port في ${(System.nanoTime() - t) / 1_000_000}ms")
                return a.hostAddress!!
            } catch (e: Exception) {
                AppLog.w(TAG, "${a.hostAddress}:$port مش بيوصل — بجرّب اللي بعده")
                last = e
            }
        }
        throw IOException("مفيش ولا عنوان من عناوين $address بيوصل على بورت $port — جرّب عنوان Cloudflare تاني", last)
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
        val outbound = JSONObject()
            .put("tag", "proxy")
            .put("protocol", "vless")
            .put("settings", JSONObject().put("vnext", JSONArray().put(JSONObject()
                .put("address", ip)
                .put("port", port)
                .put("users", JSONArray().put(JSONObject().put("id", uuid.trim()).put("encryption", "none"))))))
            .put("streamSettings", stream)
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
        require(uuid.trim().matches(Regex("[0-9a-fA-F-]{32,36}"))) { "الـ UUID شكله غلط" }
        require(address.isNotBlank()) { "خانة Address فاضية" }

        val ip = pickReachableIp()
        connectedIp = ip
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
        try { process?.destroy() } catch (_: Exception) {}
        process = null
    }
}
