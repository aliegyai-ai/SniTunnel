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
 * dnstt-client بيفتح بورت TCP محلي، وكل اللي يدخله بيتبعت متخبّي جوه استعلامات DNS
 * للـ resolver (UDP أو DoH أو DoT) → السيرفر بتاعنا (dnstt-server على بورت 53) → SSH.
 *
 * التطبيق نفسه مستثنى من الـ VPN، والعملية الفرعية بنفس الـ UID، فمش محتاجين protect.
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
    private val pubkey: String,
    /** محرّك النفق: "dnstt" (الأصلي) أو "vaydns" (المحسّن) */
    private val engine: String = ENGINE_DNSTT
) {
    companion object {
        private const val TAG = "DNSTT"
        const val ENGINE_DNSTT = "dnstt"
        const val ENGINE_VAYDNS = "vaydns"
        /** قيمة خاصة في خانة Resolver = استخدم DNS الشبكة الحالية */
        const val AUTO = "auto"

        val DOH_FALLBACKS = listOf(
            "https://dns.google/dns-query",
            "https://cloudflare-dns.com/dns-query",
            "https://dns.quad9.net/dns-query"
        )

        /**
         * قايمة المحاولات بالترتيب (mode, resolver): اختيار المستخدم الأول، وبعده
         * DNS الشبكة، وبعده DoH احتياطي — من غير تكرار.
         */
        fun candidates(mode: String, resolver: String, networkDns: List<String>, engine: String = ENGINE_DNSTT): List<Pair<String, String>> {
            val out = mutableListOf<Pair<String, String>>()
            val r = resolver.trim()
            val auto = r.isEmpty() || r.equals(AUTO, true)
            if (engine.equals(ENGINE_VAYDNS, true)) {
                // VayDNS: DoH أولاً (اتصال واحد مشفّر — مايضغطش على شبكة الموبايل)، وبعده UDP
                if (!auto) out += mode to r
                DOH_FALLBACKS.forEach { out += "DoH" to it }
                out += "UDP" to "8.8.8.8:53"; out += "UDP" to "1.1.1.1:53"
                networkDns.forEach { out += "UDP" to it }
                return out.distinct()
            }
            // DNSTT — Auto: Google UDP أولاً (أثبت أنه يعمل على بيانات الهاتف)، ثم DNS الشبكة
            if (auto) { out += "UDP" to "8.8.8.8:53"; out += "UDP" to "1.1.1.1:53" }
            else out += mode to r
            networkDns.forEach { out += "UDP" to it }
            DOH_FALLBACKS.forEach { out += "DoH" to it }
            return out.distinct()
        }
    }

    @Volatile private var process: Process? = null
    @Volatile var lastError: String? = null
        private set

    fun isAlive(): Boolean = process?.isAlive == true

    fun diag(): String = "engine=$engine mode=$mode resolver=$resolver ns=$nameserver alive=${isAlive()} err=${lastError ?: "-"}"

    /** بيشغّل العميل ويستنى البورت المحلي يفتح — بيرجّع رقم البورت */
    fun start(readyTimeoutMs: Int = 8000): Int {
        val isVay = engine.equals(ENGINE_VAYDNS, true)
        val libName = if (isVay) "libvaydnsclient.so" else "libdnsttclient.so"
        val bin = File(nativeLibDir, libName)
        require(bin.exists()) { "$libName missing | المكوّن غير موجود في هذا الإصدار أو هذا المعالج. حدّث التطبيق." }
        require(nameserver.isNotBlank()) { "Nameserver is empty | حقل Nameserver فارغ (مثال: t.example.com)" }
        val key = pubkey.trim()
        require(key.matches(Regex("[0-9a-fA-F]{64}"))) { "الـ Public Key لازم يكون 64 حرف/رقم hex" }

        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val modeFlag = when (mode.uppercase()) {
            "DOH" -> "-doh"
            "DOT" -> "-dot"
            else -> "-udp"
        }
        // VayDNS بيستخدم أعلام بالاسم (-domain/-listen)، أما dnstt فأرجومنتات بالترتيب
        // في وضع UDP: منفذ واحد ثابت زي dnstt — الوضع الافتراضي (منفذ جديد لكل طلب × 100)
        // بيملا جدول اتصالات شبكة الموبايل ويقطع النت كله.
        val args = if (isVay) listOf(
            bin.absolutePath, modeFlag, resolver.trim(),
            "-pubkey", key,
            "-domain", nameserver.trim(),
            "-listen", "127.0.0.1:$port"
        ) + (if (modeFlag == "-udp") listOf("-udp-shared-socket") else emptyList()) else listOf(
            bin.absolutePath, modeFlag, resolver.trim(),
            "-pubkey", key,
            nameserver.trim(), "127.0.0.1:$port"
        )
        AppLog.i(TAG, "تشغيل ${if (isVay) "vaydns" else "dnstt"}-client ($modeFlag ${resolver.trim()}) → ${nameserver.trim()}")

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
        val name = if (isVay) "vaydns-client" else "dnstt-client"
        stop()
        throw IOException(if (!proc.isAlive) "$name وقف فجأة — $why" else "$name ماستجابش — $why")
    }

    fun stop() {
        try { process?.destroy() } catch (_: Exception) {}
        process = null
    }
}
