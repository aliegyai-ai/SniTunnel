package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Socket

private const val TAG = "SS"

/**
 * بيشغّل محرك Shadowsocks الحقيقي (sslocal من shadowsocks-rust) كعملية فرعية،
 * وبيوصّله بـ v2ray-plugin (برضو عملية فرعية) عشان يلف حركة Shadowsocks جوه TLS
 * حقيقي مع SNI قابل للتغيير. الاتنين اتبنوا من الكود المصدري الرسمي في CI
 * ومتحطّين في jniLibs باسم libsslocal.so / libv2rayplugin.so (نفس حيلة
 * libhev-socks5-tunnel.so) عشان أندرويد يدّيهم صلاحية تنفيذ تلقائي.
 *
 * sslocal بيفتح SOCKS5 محلي على نفس بورت التطبيق المعتاد (socksPort)، فبعد
 * ما يشتغل، TUN (hev-socks5-tunnel) هيشتغل عادي زي أي وضع تاني من غير أي
 * تغيير في باقي الكود.
 */
class ShadowsocksBridge(
    private val nativeLibDir: String,
    private val localPort: Int,
    private val serverIp: String,
    private val serverPort: Int,
    private val password: String,
    private val method: String,
    private val sni: String,
    private val certRaw: String
) {
    @Volatile private var process: Process? = null
    @Volatile var lastError: String? = null
        private set

    /** بيشغّل sslocal، وبيستنى لحد ما البورت المحلي يبقى جاهز يستقبل اتصالات (أو يرمي استثناء). */
    fun start(readyTimeoutMs: Int = 8000) {
        val sslocal = File(nativeLibDir, "libsslocal.so")
        val plugin = File(nativeLibDir, "libv2rayplugin.so")
        require(sslocal.exists()) { "libsslocal.so missing | المكوّن غير موجود في هذا الإصدار أو هذا المعالج. حدّث التطبيق." }
        require(plugin.exists()) { "libv2rayplugin.so missing | المكوّن غير موجود في هذا الإصدار أو هذا المعالج. حدّث التطبيق." }
        require(certRaw.isNotBlank()) {
            "لازم تجيب شهادة TLS السيرفر الأول (زر \"جيب شهادة TLS تلقائي\") — " +
            "v2ray-plugin الرسمي معندوش خيار لتجاهل التحقق من الشهادة"
        }

        // ملحوظة: "skip-cert-verify" مش خيار حقيقي في v2ray-plugin الرسمي (ده كان سبب
        // فشل كل الاتصالات بصمت بـ "tls: bad certificate") — الطريقة الصح هي certRaw
        // اللي بيحمل شهادة السيرفر الذاتية التوقيع نفسها عشان العميل يثق بيها تحديدًا.
        val args = mutableListOf(
            sslocal.absolutePath,
            "-b", "127.0.0.1:$localPort",
            "-s", "$serverIp:$serverPort",
            "-m", method,
            "-k", password,
            "--plugin", plugin.absolutePath,
            // mux=8: يلمّ كل اتصالات الموقع الواحد في قناة TLS واحدة بدل ما يفتح handshake
            // جديد لكل اتصال فرعي — ده اللي بيبطّئ النت جدًا من غيره (كل صورة/سكريبت = اتصال جديد كامل)
            "--plugin-opts", "tls;host=$sni;certRaw=$certRaw;mux=8"
        )
        // لو نسخة قديمة لسه ماسكة البورت، الجديدة هتقفل فوراً — نستنى لحد 3 ثواني يفضى
        fun portFree() = try {
            java.net.ServerSocket().use { it.reuseAddress = true; it.bind(java.net.InetSocketAddress("127.0.0.1", localPort)) }; true
        } catch (_: Exception) { false }
        val freeBy = System.currentTimeMillis() + 3000
        while (!portFree() && System.currentTimeMillis() < freeBy) Thread.sleep(150)
        AppLog.i(TAG, "تشغيل Shadowsocks → $serverIp:$serverPort (SNI=$sni, method=$method)")

        val pb = ProcessBuilder(args)
        pb.redirectErrorStream(true)
        pb.environment()["HOME"] = nativeLibDir // بعض البلجنز بتدوّر على مجلد شخصي
        val proc = pb.start()
        process = proc

        // نقرأ مخرجات العملية في ثريد منفصل ونسجّلها (مفيدة جدًا للتشخيص)
        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { line ->
                        if (line.isNotBlank()) {
                            AppLog.i(TAG, "sslocal: $line")
                            lastError = line
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        // نستنى البورت المحلي يفتح فعلاً
        val deadline = System.currentTimeMillis() + readyTimeoutMs
        var ready = false
        while (System.currentTimeMillis() < deadline) {
            try {
                Socket("127.0.0.1", localPort).close()
                ready = true
                break
            } catch (_: Exception) {
                if (!proc.isAlive) break
                Thread.sleep(150)
            }
        }
        if (!proc.isAlive) {
            throw java.io.IOException("sslocal وقفت فجأة — ${lastError ?: "بدون رسالة"}")
        }
        if (!ready) {
            stop()
            throw java.io.IOException("sslocal ماستجابتش خلال ${readyTimeoutMs}ms — ${lastError ?: "بدون رسالة"}")
        }
        AppLog.i(TAG, "sslocal جاهز على 127.0.0.1:$localPort")
    }

    fun isAlive(): Boolean = process?.isAlive == true

    /** إيقاف نضيف: نستنى العملية تقفل فعلاً (وتسيب البورت) قبل ما نرجع — زي GooseRelay */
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
