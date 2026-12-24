package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.AwgConf
import com.redteam.snitunnel.profile.AwgShapes
import com.redteam.snitunnel.profile.ServerProfile
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit

/**
 * AmneziaWG: بيشغّل libawg.so (المحرّك الرسمي amneziawg-go جوه netstack) كعملية فرعية.
 * النفق بيتعمل جوه العملية نفسها (من غير TUN تاني)، وبيفتح SOCKS5 (TCP + UDP) على socksPort —
 * فالتطبيق بيوصّله بـ hev-socks5-tunnel زي Hysteria2 بالظبط.
 *
 * التطبيق مستثنى من الـ VPN، فحزم UDP للسيرفر بتطلع من الشبكة العادية مش من جوه النفق.
 */
/** نتيجة «قياس الشكل» ([AwgBridge.tailor]). [profile] = نفس الطريقة بالشكل اللي عدّى، و null = ولا شكل عدّى */
class AwgTailorResult(val profile: ServerProfile?, val handshakeMs: Long?, val dnsMs: Long?, val message: String)

/** نتيجة اختبار سريع (مصافحة + DNS) */
class AwgProbeResult(val ok: Boolean, val handshakeMs: Long?, val dnsMs: Long?, val message: String)

class AwgBridge(
    private val nativeLibDir: String,
    private val workDir: String,
    private val socksPort: Int,
    /** ملف .conf كامل (من AwgConf.build) */
    private val conf: String,
    private val endpoint: String,
    private val handshakeTimeoutSec: Int = 12,
    /** 2.99.3: «حد السرعة» جوه المحرّك (كيلوبت/ث، 0 = بلا حد) — awgsocks -down/-up، ووقت الحد QUIC ممنوع (-noquic) */
    private val limitDownKbps: Int = 0,
    private val limitUpKbps: Int = 0
) {
    companion object {
        private const val TAG = "AWG"
        const val BIN = "libawg.so"

        /** ترجمة أخطاء المحرّك لخطوة واضحة */
        fun explain(raw: String): String {
            val r = raw.lowercase()
            return when {
                "no handshake" in r ->
                    "الخادم لم يرد على المصافحة — إمّا أن UDP محجوب على هذه الشبكة، أو أن الخدمة متوقفة على الخادم " +
                        "(systemctl status awg-quick@awg0)، أو أن قيم التمويه (Jc/S/H) لا تطابق الخادم"
                "تعذّر حلّ اسم" in r -> "تعذّر تحويل اسم الخادم إلى IP — استخدم IP مباشرة في Endpoint"
                "privatekey" in r || "publickey" in r || "presharedkey" in r -> "أحد المفاتيح غير صحيح — انسخه مرة أخرى من ملف awg-client.conf"
                "rejected" in r || "رفض الإعداد" in r -> "المحرّك رفض الإعداد: $raw"
                "address already in use" in r -> "المنفذ $raw مشغول بنسخة قديمة — أعد المحاولة"
                else -> raw
            }
        }

        /**
         * اختبار سريع من غير VPN: مصافحة + استعلام DNS جوه النفق، وبعدين العملية بتقفل.
         * بيستخدمه المختبر لمقارنة حزم التمويه.
         */
        fun probe(nativeLibDir: String, workDir: String, conf: String, timeoutSec: Int = 8): AwgProbeResult {
            val text = try { runOnce(nativeLibDir, workDir, conf, "-test", timeoutSec) } catch (e: Exception) {
                return AwgProbeResult(false, null, null, e.message ?: e.javaClass.simpleName)
            }
            val test = text.lineSequence().firstOrNull { it.startsWith("TEST ") }
            return when {
                test?.startsWith("TEST ok") == true ->
                    AwgProbeResult(true, num(test, "handshake_ms"), num(test, "dns_ms"), "المصافحة نجحت و DNS يعمل داخل النفق")
                test?.startsWith("TEST partial") == true ->
                    AwgProbeResult(true, num(test, "handshake_ms"), null, "المصافحة نجحت لكن DNS لم يرد داخل النفق — راجع خانة DNS")
                else -> AwgProbeResult(false, null, null, why(text))
            }
        }

        /**
         * 2.99.52 — «الترزي» (problems.md #102): أنهي شكل حزم بيعدّي على الشبكة دي؟ كل الأشكال في تشغيلة واحدة وبمصافحة واحدة
         * (الأشكال بنفس المفتاح ماينفعش تتجرّب مع بعض). بيقيس: كام حزمة بتعدّي من المنفذ الواحد، وأكبر حجم بيعدّي.
         * [timeoutSec] = أقصى مدة لو مفيش أي رد.
         */
        fun tailor(nativeLibDir: String, workDir: String, p: ServerProfile, timeoutSec: Int = 6): AwgTailorResult {
            val text = try { runOnce(nativeLibDir, workDir, AwgConf.build(AwgShapes.plain(p)), "-shapes", timeoutSec) } catch (e: Exception) {
                return AwgTailorResult(null, null, null, e.message ?: e.javaClass.simpleName)
            }
            val s = text.lineSequence().firstOrNull { it.startsWith("SHAPE ") } ?: return AwgTailorResult(null, null, null, why(text))
            val q = AwgShapes.with(p, num(s, "cut")?.toInt() ?: 0, num(s, "mtu")?.toInt() ?: p.awgMtu, num(s, "i1") != 0L)
            return AwgTailorResult(q, num(s, "handshake_ms"), num(s, "dns_ms"), "شكل الحزم الذي يعبر: ${AwgShapes.label(q).ifEmpty { "العادي" }}")
        }

        private fun num(line: String, key: String) = Regex("\\b$key=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull()

        private fun why(text: String) = text.lineSequence().firstOrNull { it.startsWith("FATAL ") }?.let { explain(it.removePrefix("FATAL ")) }
            ?: text.trim().takeLast(200).ifBlank { "لم يصل أي رد من المحرّك" }

        /** بيشغّل المحرّك في وضع اختبار ([mode]) لحد ما يقفل لوحده، وبيرجّع كل اللي كتبه */
        private fun runOnce(nativeLibDir: String, workDir: String, conf: String, mode: String, timeoutSec: Int): String {
            val bin = File(nativeLibDir, BIN)
            if (!bin.exists()) throw IOException("مكوّن AmneziaWG غير موجود في هذه النسخة — حدّث التطبيق")
            val f = writeConf(workDir, "probe_${System.nanoTime()}", conf)
            var proc: Process? = null
            try {
                proc = ProcessBuilder(bin.absolutePath, "-c", f.absolutePath, mode, "-timeout", timeoutSec.toString())
                    .redirectErrorStream(true).directory(f.parentFile).start()
                val out = StringBuffer()
                val reader = Thread {
                    try { proc.inputStream.bufferedReader().forEachLine { out.append(it).append('\n') } } catch (_: Exception) {}
                }.apply { isDaemon = true; start() }
                proc.waitFor(timeoutSec + 10L, TimeUnit.SECONDS)
                proc.destroyForcibly()
                reader.join(1000)
                return out.toString()
            } finally {
                proc?.destroyForcibly()   // لو الصيّاد وقف في النص
                f.delete()
            }
        }

        /** الملف فيه المفتاح السري: بنكتبه بصلاحية للتطبيق بس، وبيتمسح أول ما المحرّك يقراه */
        private fun writeConf(workDir: String, name: String, conf: String): File {
            val dir = File(workDir, "awg").apply { mkdirs() }
            val f = File(dir, "$name.conf")
            f.writeText(conf)
            f.setReadable(false, false); f.setReadable(true, true)
            f.setWritable(false, false); f.setWritable(true, true)
            return f
        }
    }

    @Volatile private var process: Process? = null
    @Volatile var lastError: String? = null
        private set
    @Volatile var handshakeMs: Long = 0
        private set
    @Volatile private var readyOk = false

    fun isAlive(): Boolean = process?.isAlive == true

    private val tail = java.util.ArrayDeque<String>()
    private fun remember(line: String) = synchronized(tail) { tail.addLast(line); while (tail.size > 10) tail.removeFirst() }
    private fun tailText(): String = synchronized(tail) { tail.joinToString(" | ") }

    fun diag(): String = "endpoint=$endpoint alive=${isAlive()} handshake=${handshakeMs}ms err=${lastError ?: "-"}"

    private fun portFree(): Boolean = try {
        java.net.ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress("127.0.0.1", socksPort)) }; true
    } catch (_: Exception) { false }

    /** بيشغّل المحرّك ويستنى سطر READY (يعني المصافحة نجحت والـ SOCKS فتح) */
    fun start() {
        val bin = File(nativeLibDir, BIN)
        require(bin.exists()) { "libawg.so missing | مكوّن AmneziaWG غير موجود في هذه النسخة أو هذا المعالج — حدّث التطبيق" }

        val freeBy = System.currentTimeMillis() + 3000
        while (!portFree() && System.currentTimeMillis() < freeBy) Thread.sleep(150)
        if (!portFree()) throw IOException("المنفذ $socksPort ما زال مشغولاً بنسخة قديمة")
        synchronized(tail) { tail.clear() }
        lastError = null
        readyOk = false

        val cfgFile = writeConf(workDir.ifBlank { nativeLibDir }, "client_$socksPort", conf)
        val limited = limitDownKbps > 0 || limitUpKbps > 0
        AppLog.i(TAG, "تشغيل AmneziaWG → $endpoint على 127.0.0.1:$socksPort" +
            (if (limited) " (حد السرعة ↓ ${SpeedLimit.mbps(limitDownKbps)} ↑ ${SpeedLimit.mbps(limitUpKbps)}، QUIC ممنوع)" else ""))
        val args = mutableListOf(bin.absolutePath, "-c", cfgFile.absolutePath,
            "-listen", "127.0.0.1:$socksPort", "-timeout", handshakeTimeoutSec.toString())
        if (UploadPacer.armed) args += "-smallin"
        if (limited) args += listOf("-down", limitDownKbps.toString(), "-up", limitUpKbps.toString(), "-noquic")
        val pb = ProcessBuilder(args)
        pb.redirectErrorStream(true)
        pb.directory(cfgFile.parentFile)
        val proc = pb.start()
        process = proc

        val ready = java.util.concurrent.CountDownLatch(1)
        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { raw ->
                        val line = raw.trim()
                        if (line.isBlank()) return@forEach
                        AppLog.i(TAG, "awg: $line")
                        remember(line)
                        when {
                            line.startsWith("READY") -> {
                                handshakeMs = Regex("handshake_ms=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                                readyOk = true
                                ready.countDown()
                            }
                            line.startsWith("FATAL ") -> lastError = explain(line.removePrefix("FATAL "))
                        }
                    }
                }
            } catch (_: Exception) {}
            ready.countDown()
        }.apply { isDaemon = true; start() }

        Thread {
            try {
                val code = proc.waitFor()
                Thread.sleep(200)
                if (process === proc) {
                    val killed = if (code == 137 || code == 9 || code == 143) " — غالباً أندرويد أوقفه" else ""
                    if (lastError == null) lastError = "المحرّك توقف (exit=$code$killed)" +
                        tailText().takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                    AppLog.w(TAG, "AmneziaWG توقف (exit=$code$killed) — $lastError")
                }
            } catch (_: InterruptedException) {}
        }.apply { isDaemon = true; start() }

        ready.await(handshakeTimeoutSec + 8L, TimeUnit.SECONDS)
        // المحرّك قرا الملف خلاص — نمسحه عشان المفتاح السري مايفضلش على الجهاز
        cfgFile.delete()
        if (proc.isAlive && readyOk) {
            AppLog.i(TAG, "AmneziaWG جاهز (مصافحة ${handshakeMs}ms) على 127.0.0.1:$socksPort")
            return
        }
        Thread.sleep(200)
        val why = lastError ?: tailText().ifBlank { "بدون رسالة" }
        stop()
        throw IOException("AmneziaWG فشل — $why")
    }

    /** إيقاف نضيف: نستنى العملية تقفل فعلاً (وتسيب المنفذ) */
    fun stop() {
        val p = process ?: return
        process = null
        try {
            p.destroy()
            val until = System.currentTimeMillis() + 3000
            while (p.isAlive && System.currentTimeMillis() < until) Thread.sleep(100)
            if (p.isAlive) p.destroyForcibly()
        } catch (_: Exception) {}
    }
}
