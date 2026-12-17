package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Hysteria2: بيشغّل عميل hysteria (مبني جوه التطبيق كـ libhysteria.so) كعملية فرعية.
 * الاتصال QUIC على UDP (زي يوتيوب بالظبط) لسيرفرك، والعميل بيفتح SOCKS5 (TCP + UDP) على socksPort.
 *
 * الأمان: الشهادة على السيرفر self-signed، فبنثبّت بصمتها (pinSHA256) — أي سيرفر تاني بيترفض.
 * التطبيق مستثنى من الـ VPN، والعملية الفرعية بنفس الـ UID، فمش محتاجين protect.
 */
class HysteriaBridge(
    private val nativeLibDir: String,
    private val workDir: String,
    private val socksPort: Int,
    private val server: String,
    private val port: Int,
    private val password: String,
    private val sni: String,
    /** "AB:CD:…" أو hex من غير نقطتين — فاضي = من غير تحقق (للتجربة بس) */
    private val pin: String,
    private val obfs: String = "",
    /** تنقّل المنافذ: "20000-40000" — العميل بيغيّر المنفذ كل 20-60 ثانية (والسيرفر بيحوّل المدى ده لـ 443) */
    private val hop: String = "",
    /** 2.94: «حد السرعة» (كيلوبت/ثانية، 0 = بلا حد) ← bandwidth في الإعداد. ⚠ Hysteria بيستخدم Brutal لما bandwidth
     *  يتحدد (بيبعت بالسرعة دي بالظبط) — كويس طالما الحد أقل من سرعة الشبكة الفعلية، وده الغرض أصلاً. */
    private val limitDownKbps: Int = 0,
    private val limitUpKbps: Int = 0
) {
    companion object {
        private const val TAG = "HY2"

        /** رسالة خطأ بالعربي لو الإعداد ناقص، أو null لو تمام */
        fun validate(server: String, password: String, pin: String, hop: String = ""): String? = when {
            server.isBlank() -> "أدخل IP الخادم"
            password.isBlank() -> "أدخل كلمة مرور Hysteria2 — تظهر في آخر مخرجات hy2-setup.sh على الخادم"
            pin.isNotBlank() && normalizePin(pin).length != 64 -> "يجب أن تكون بصمة الشهادة SHA256 (64 حرف hex، بنقاط أو بدونها)"
            !validHop(hop) -> "يجب أن يكون مدى المنافذ مثل 20000-40000"
            else -> null
        }

        /** "20000-40000" أو "20000-30000,40000-45000" */
        fun validHop(h: String) = h.isBlank() || h.split(',').all { part ->
            val m = Regex("^\\s*(\\d{1,5})\\s*-\\s*(\\d{1,5})\\s*$").find(part) ?: return@all false
            val (a, b) = m.destructured; a.toInt() in 1..65535 && b.toInt() in 1..65535 && a.toInt() < b.toInt()
        }

        fun normalizePin(p: String) = p.replace(":", "").replace(" ", "").trim().lowercase()

        /** ترجمة أخطاء العميل الشائعة لخطوة واضحة */
        fun explain(raw: String): String {
            val r = raw.lowercase()
            return when {
                "no recent network activity" in r || "timeout" in r ->
                    "لم يردّ الخادم على UDP $raw — إما أن UDP محجوب على هذه الشبكة، أو أن hysteria-server متوقف (systemctl status hysteria-server)"
                "authentication" in r || "auth" in r && "fail" in r -> "كلمة المرور خاطئة — انسخها مجدداً من آخر مخرجات hy2-setup.sh"
                "certificate" in r || "pin" in r -> "بصمة الشهادة غير مطابقة — انسخها مجدداً من آخر مخرجات hy2-setup.sh (وإن أعدت التثبيت فقد تغيّرت البصمة)"
                else -> raw
            }
        }
    }

    @Volatile private var process: Process? = null
    @Volatile var lastError: String? = null
        private set

    fun isAlive(): Boolean = process?.isAlive == true

    private val tail = java.util.ArrayDeque<String>()
    private fun remember(line: String) = synchronized(tail) { tail.addLast(body(line)); while (tail.size > 10) tail.removeFirst() }
    private fun tailText(): String = synchronized(tail) { tail.joinToString(" | ") }

    /** "2026-12-13T08:39:53Z  INFO  client mode" → "INFO client mode" */
    private fun body(line: String) = line.replace(Regex("^\\d{4}-\\d{2}-\\d{2}T\\S+\\s+"), "").replace(Regex("\\s+"), " ").trim()

    fun diag(): String = "server=$server:$port${if (hop.isNotBlank()) " hop=$hop" else ""} sni=$sni pin=${if (pin.isBlank()) "-" else "yes"} alive=${isAlive()} err=${lastError ?: "-"}"

    /** إعداد العميل (YAML — القيم بتتكتب كنصوص JSON فمفيش مشاكل مع الرموز) */
    fun configYaml(): String {
        fun q(s: String) = JSONObject.quote(s)
        val p = normalizePin(pin)
        val sb = StringBuilder()
        val ports = if (hop.isBlank()) "$port" else "$port," + hop.replace(" ", "")
        sb.append("server: ").append(q("$server:$ports")).append('\n')
        sb.append("auth: ").append(q(password)).append('\n')
        sb.append("tls:\n")
        sb.append("  sni: ").append(q(sni)).append('\n')
        // الشهادة self-signed: التحقق العادي هيرفضها، فبنعدّيه ونعتمد على تثبيت البصمة
        sb.append("  insecure: true\n")
        if (p.length == 64) sb.append("  pinSHA256: ").append(q(p.chunked(2).joinToString(":").uppercase())).append('\n')
        if (obfs.isNotBlank()) {
            sb.append("obfs:\n  type: salamander\n  salamander:\n    password: ").append(q(obfs)).append('\n')
        }
        if (hop.isNotBlank()) sb.append("transport:\n  udp:\n    minHopInterval: 20s\n    maxHopInterval: 60s\n")
        // واحد بس ينفع (الفاضي = BBR للاتجاه ده). ⚠ Hysteria بيرفض أقل من 65536 بايت/ث (حوالي 0.53 ميغابت) —
        // فـ «0.5» بيتقرّب لـ 530 كيلوبت هنا (الفرق صغير، وإلا الاتصال كله هيفشل)
        fun bw(k: Int) = "${maxOf(k, 530)} kbps"
        if (limitDownKbps > 0 || limitUpKbps > 0) {
            sb.append("bandwidth:\n")
            if (limitUpKbps > 0) sb.append("  up: ").append(q(bw(limitUpKbps))).append('\n')
            if (limitDownKbps > 0) sb.append("  down: ").append(q(bw(limitDownKbps))).append('\n')
        }
        sb.append("socks5:\n  listen: ").append(q("127.0.0.1:$socksPort")).append('\n')
        return sb.toString()
    }

    private fun portFree(): Boolean = try {
        java.net.ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress("127.0.0.1", socksPort)) }; true
    } catch (_: Exception) { false }

    /** بيشغّل العميل ويستنى SOCKS يفتح (العميل بيتصل بالسيرفر الأول، ولو فشل بيقفل بـ FATAL) */
    fun start(readyTimeoutMs: Int = 15000) {
        val bin = File(nativeLibDir, "libhysteria.so")
        require(bin.exists()) { "libhysteria.so missing | مكوّن Hysteria2 غير موجود في هذه النسخة أو لهذا المعالج. حدّث التطبيق." }
        validate(server, password, pin, hop)?.let { throw IllegalArgumentException(it) }
        if (pin.isBlank()) AppLog.w(TAG, "بدون بصمة شهادة — الاتصال غير متحقَّق منه. أدخل البصمة من hy2-setup.sh")

        val dir = File(workDir.ifBlank { nativeLibDir }, "hysteria").apply { mkdirs() }
        val cfgFile = File(dir, "client_$socksPort.yaml")
        cfgFile.writeText(configYaml())

        val freeBy = System.currentTimeMillis() + 3000
        while (!portFree() && System.currentTimeMillis() < freeBy) Thread.sleep(150)
        if (!portFree()) throw IOException("المنفذ $socksPort ما زال مشغولاً بنسخة قديمة")
        synchronized(tail) { tail.clear() }
        lastError = null

        AppLog.i(TAG, "تشغيل hysteria → $server:$port (SNI $sni) على 127.0.0.1:$socksPort")
        val pb = ProcessBuilder(bin.absolutePath, "client", "-c", cfgFile.absolutePath, "--disable-update-check")
        pb.redirectErrorStream(true)
        pb.directory(dir)
        pb.environment()["HOME"] = dir.absolutePath
        pb.environment()["NO_COLOR"] = "1"
        pb.environment()["HYSTERIA_LOG_FORMAT"] = "console"
        val proc = pb.start()
        process = proc

        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { raw ->
                        val line = raw.replace(Regex("\u001B\\[[0-9;]*m"), "").trim()
                        if (line.isNotBlank()) {
                            AppLog.i(TAG, "hy: $line")
                            remember(line)
                            if (line.contains("FATAL") || line.contains("ERROR")) {
                                val err = Regex("\"error\":\\s*\"([^\"]+)\"").find(line)?.groupValues?.get(1) ?: body(line)
                                lastError = explain(err)
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }

        Thread {
            try {
                val code = proc.waitFor()
                Thread.sleep(200)
                if (process === proc) {
                    val killed = if (code == 137 || code == 9 || code == 143) " — غالباً أندرويد قفله" else ""
                    if (lastError == null) lastError = "hysteria وقف (exit=$code$killed)" + tailText().takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                    AppLog.w(TAG, "hysteria وقف (exit=$code$killed) — ${lastError}")
                }
            } catch (_: InterruptedException) {}
        }.apply { isDaemon = true; start() }

        val deadline = System.currentTimeMillis() + readyTimeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) break
            try {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", socksPort), 300) }
                Thread.sleep(500)
                if (!proc.isAlive) break
                AppLog.i(TAG, "hysteria جاهز على 127.0.0.1:$socksPort")
                return
            } catch (_: Exception) { Thread.sleep(150) }
        }
        Thread.sleep(300)
        val why = lastError ?: tailText().ifBlank { "بدون رسالة" }
        stop()
        throw IOException(if (!proc.isAlive) "Hysteria2 فشل — $why" else "لم تستجب Hysteria2 — $why")
    }

    /** إيقاف نضيف: نستنى العملية تقفل فعلاً (وتسيب المنفذ) */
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
