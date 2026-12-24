package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 2.99.25 — «الجلسة الدائمة» (problems.md #77، docs/keeper-design.md).
 * بيشغّل libkeeper.so (native/keeper) كعملية فرعية بين hev والمحرّك:
 *
 *   hev ⇄ keeper (socksPort) ⇄ المحرّك (Xray / Hysteria2 / AmneziaWG على منفذ داخلي) ⇄ keeper الخادم (127.0.0.1:7443)
 *
 * لما المحرّك يقع أو يتغيّر أو الهاتف ينام، keeper مابيقفلش اتصالات التطبيقات: بيستنى حامل جديد ويكمّل
 * من آخر بايت (الخادم ماسك الجلسة 15 دقيقة). المحرّك والعنوان بيتقروا من ملف المسار قبل كل حامل —
 * التطبيق بيكتبه مع كل محرّك ([writeRoute]).
 */
class KeeperBridge(
    private val nativeLibDir: String,
    private val workDir: String,
    private val socksPort: Int,
    /** QUIC (UDP 443) من التطبيقات يترمي فترجع لـ TCP المحمي */
    private val noQuic: Boolean = true
) {
    companion object {
        private const val TAG = "Keeper"
        const val BIN = "libkeeper.so"
        /** منفذ keeper على الخادم (server/keeper-setup.sh) */
        const val SERVER_PORT = 7443

        fun routeFile(workDir: String) = File(workDir, "keeper_route")

        /**
         * المحرّك الحالي: SOCKS بتاعه + عنوان keeper الخادم زي المحرّك بيشوفه.
         * Xray وHysteria2 ← 127.0.0.1 على الخادم. AmneziaWG ← عنوان الخادم جوه النفق (أول عنوان في الشبكة: x.y.z.1).
         */
        fun writeRoute(workDir: String, engineSocksPort: Int, awgConf: String?) {
            val target = awgServerAddr(awgConf)?.let { "$it:$SERVER_PORT" } ?: "127.0.0.1:$SERVER_PORT"
            val f = routeFile(workDir)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText("127.0.0.1:$engineSocksPort $target\n")
            if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
        }

        /** "Address = 10.66.66.2/32" ← "10.66.66.1" (نفس ترتيب server/awg-setup.sh) */
        fun awgServerAddr(conf: String?): String? {
            if (conf.isNullOrBlank()) return null
            val a = Regex("(?m)^\\s*Address\\s*=\\s*(\\d+)\\.(\\d+)\\.(\\d+)\\.\\d+").find(conf) ?: return null
            val (x, y, z) = a.destructured
            return "$x.$y.$z.1"
        }
    }

    @Volatile private var process: Process? = null
    /** 2.99.66 (#129): [stop] اتنادى — المحرّك مايبدأش بعدها حتى لو [start] لسه في النص */
    @Volatile private var over = false
    @Volatile var carrierUp = false
        private set
    @Volatile private var downSince = System.currentTimeMillis()
    @Volatile var carriers = 0
        private set
    private var firstCarrier = CountDownLatch(1)

    fun isAlive(): Boolean = process?.isAlive == true

    /** مفيش حامل من قد إيه (0 = فيه) */
    fun carrierDownMs(): Long = if (carrierUp) 0 else System.currentTimeMillis() - downSince

    fun start() {
        val bin = File(nativeLibDir, BIN)
        if (!bin.exists()) throw IOException("libkeeper.so missing | مكوّن الجلسة الدائمة غير موجود في هذه النسخة")
        carrierUp = false; downSince = System.currentTimeMillis(); carriers = 0
        firstCarrier = CountDownLatch(1)
        val args = mutableListOf(bin.absolutePath, "client", "-listen", "127.0.0.1:$socksPort",
            "-route", routeFile(workDir).absolutePath)
        if (noQuic) args += "-noquic"
        val pb = ProcessBuilder(args).redirectErrorStream(true).directory(File(workDir))
        val proc = LocalPort.launch(socksPort, { over }) { pb.start() }
        process = proc
        if (over) { stop(); throw InterruptedException("cancelled") }
        val ready = CountDownLatch(1)
        val latch = firstCarrier
        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { raw ->
                        val line = raw.trim()
                        when {
                            line == "READY" -> ready.countDown()
                            line.startsWith("CARRIER up") -> {
                                carrierUp = true; carriers++
                                com.redteam.snitunnel.VpnStateHolder.held.value = false
                                latch.countDown()
                            }
                            line.startsWith("CARRIER down") -> {
                                if (carrierUp) {
                                    downSince = System.currentTimeMillis()
                                    com.redteam.snitunnel.VpnStateHolder.held.value = true   // كان شغّال ووقع
                                }
                                carrierUp = false
                            }
                            line.isNotBlank() -> AppLog.i(TAG, line.removePrefix("keeper ").substringAfter(' ').substringAfter(' '))
                        }
                    }
                }
            } catch (_: Exception) {}
            ready.countDown()
        }.apply { isDaemon = true; start() }
        ready.await(5, TimeUnit.SECONDS)
        if (!proc.isAlive) { stop(); throw IOException("الجلسة الدائمة: keeper توقف عند التشغيل") }
        AppLog.i(TAG, "الجلسة الدائمة تعمل على 127.0.0.1:$socksPort")
    }

    /** يستنى أول حامل (يعني keeper الخادم بيرد عبر المحرّك) */
    fun awaitCarrier(ms: Long): Boolean = firstCarrier.await(ms, TimeUnit.MILLISECONDS) && carrierUp

    fun stop() {
        com.redteam.snitunnel.VpnStateHolder.held.value = false
        over = true
        val p = process ?: return
        process = null
        LocalPort.kill(p)
    }
}
