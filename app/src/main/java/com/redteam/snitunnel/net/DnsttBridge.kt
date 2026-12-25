package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * SSH-DNSTT: بيشغّل dnstt-client (مبني جوه التطبيق كـ libdnsttclient.so) كعملية فرعية.
 * dnstt-client بيفتح منفذ TCP محلي، وكل اللي يدخله بيتبعت متخبّي جوه استعلامات DNS
 * للـ resolver (UDP أو DoH أو DoT) → السيرفر بتاعنا (dnstt-server على منفذ 53) → SSH.
 *
 * التطبيق نفسه مستثنى من الـ VPN، والعملية الفرعية بنفس الـ UID، فمش محتاجين protect.
 *
 * 2.99.74: رجع بعد ما اتشال في 2.67.0 — برنامجه بيتبني من جديد بأحدث Go (الثغرات القديمة اتصفّت).
 */
class DnsttBridge(
    private val nativeLibDir: String,
    /** UDP أو DoH أو DoT */
    private val mode: String,
    /** UDP: 8.8.8.8:53 — DoH: https://dns.google/dns-query — DoT: dns.google:853 */
    private val resolver: String,
    /** الدومين المفوّض، زي t.snitunnel.site */
    private val nameserver: String,
    /** المفتاح العام بتاع السيرفر (64 حرف hex) */
    private val pubkey: String
) {
    companion object {
        private const val TAG = "DNSTT"
        /** قيمة خاصة في خانة Resolver = استخدم DNS الشبكة الحالية */
        const val AUTO = "auto"
        /** 2.99.77 (#146): DNS الشبكة الحالية أولاً — على بيانات فودافون هو DNS فودافون نفسها */
        const val NETWORK = "network"

        /** عناوين DNS للشبكة الفعلية (من غير الـ VPN) بصيغة ip:53 */
        fun networkDns(ctx: android.content.Context): List<String> = runCatching {
            val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
            val net = com.redteam.snitunnel.NetworkMemory.physical(ctx) ?: cm.activeNetwork
            net?.let { cm.getLinkProperties(it) }?.dnsServers.orEmpty()
                .filter { it.address.size == 4 }.mapNotNull { it.hostAddress }.map { "$it:53" }
        }.getOrDefault(emptyList())

        val DOH_FALLBACKS = listOf(
            "https://dns.google/dns-query",
            "https://cloudflare-dns.com/dns-query",
            "https://dns.quad9.net/dns-query"
        )

        /**
         * قايمة المحاولات بالترتيب (mode, resolver): اختيار المستخدم الأول، وبعده
         * أحسن resolvers لقاها الباحث على الشبكة دي، وبعده DNS الشبكة ثم Google وCloudflare، وبعده DoH — من غير تكرار.
         */
        fun candidates(mode: String, resolver: String, networkDns: List<String>, scanned: List<String> = emptyList()): List<Pair<String, String>> {
            val out = mutableListOf<Pair<String, String>>()
            val r = resolver.trim()
            val network = r.equals(NETWORK, true)
            val auto = network || r.isEmpty() || r.equals(AUTO, true)
            if (!auto) out += mode to r
            if (network) networkDns.forEach { out += "UDP" to it }
            scanned.forEach { out += "UDP" to it }
            networkDns.forEach { out += "UDP" to it }
            if (auto) { out += "UDP" to "8.8.8.8:53"; out += "UDP" to "1.1.1.1:53" }
            DOH_FALLBACKS.forEach { out += "DoH" to it }
            return out.distinct()
        }
    }

    @Volatile private var process: Process? = null
    @Volatile var lastError: String? = null
        private set

    fun isAlive(): Boolean = process?.isAlive == true

    fun diag(): String = "mode=$mode resolver=$resolver ns=$nameserver alive=${isAlive()} err=${lastError ?: "-"}"

    /** بيشغّل العميل ويستنى المنفذ المحلي يفتح — بيرجّع رقم المنفذ */
    fun start(readyTimeoutMs: Int = 8000): Int {
        val bin = File(nativeLibDir, "libdnsttclient.so")
        require(bin.exists()) { "libdnsttclient.so missing | المكوّن غير موجود في هذا الإصدار أو هذا المعالج. حدّث التطبيق." }
        require(nameserver.isNotBlank()) { "Nameserver is empty | حقل Nameserver فارغ (مثال: t.example.com)" }
        val key = pubkey.trim()
        require(key.matches(Regex("[0-9a-fA-F]{64}"))) { "يجب أن يكون المفتاح العام 64 حرفاً/رقماً بنظام hex" }

        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val modeFlag = when (mode.uppercase()) {
            "DOH" -> "-doh"
            "DOT" -> "-dot"
            else -> "-udp"
        }
        val args = listOf(
            bin.absolutePath, modeFlag, resolver.trim(),
            "-pubkey", key,
            nameserver.trim(), "127.0.0.1:$port"
        )
        AppLog.i(TAG, "تشغيل dnstt-client ($modeFlag ${resolver.trim()}) → ${nameserver.trim()}")

        val pb = ProcessBuilder(args)
        pb.redirectErrorStream(true)
        pb.environment()["HOME"] = nativeLibDir
        val proc = pb.start()
        process = proc

        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { line ->
                        if (line.isNotBlank()) {
                            AppLog.i(TAG, "dnstt: $line")
                            lastError = line
                        }
                    }
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }

        val deadline = System.currentTimeMillis() + readyTimeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) }
                AppLog.i(TAG, "dnstt-client جاهز على 127.0.0.1:$port")
                return port
            } catch (_: Exception) {
                if (!proc.isAlive) break
                Thread.sleep(150)
            }
        }
        val why = lastError ?: "بدون رسالة"
        stop()
        throw IOException(if (!proc.isAlive) "dnstt-client وقف فجأة — $why" else "لم يستجب dnstt-client — $why")
    }

    /** إيقاف نضيف: نستنى العملية تقفل فعلاً (وتسيب المنفذ) قبل ما نرجع — زي GooseRelay */
    fun stop() {
        val p = process ?: return
        process = null
        try {
            p.destroy()
            val until = System.currentTimeMillis() + 3000
            while (p.isAlive && System.currentTimeMillis() < until) Thread.sleep(100)
        } catch (_: Exception) {}
    }
}
