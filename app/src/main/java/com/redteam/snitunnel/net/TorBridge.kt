package com.redteam.snitunnel.net

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.redteam.snitunnel.AppLog
import org.torproject.jni.TorService
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 2.99.75 (#145): Tor عبر Snowflake — ملاذ أخير لا يعتمد على خادم المستخدم.
 * Snowflake (مكتبة IPtProxy) يفتح منفذاً محلياً، وTor (tor-android) يتصل عبره ويفتح SOCKS5 على [socksPort].
 * لا UDP في Tor: الأسماء تُحل عبر mapdns في hev، وتنتقل التطبيقات من QUIC إلى TCP وحدها.
 * التطبيق مستثنى من الـ VPN، فاتصالات المكتبتين لا ترجع إلى النفق.
 */
class TorBridge(private val socksPort: Int) {

    @Volatile private var controller: IPtProxy.Controller? = null
    @Volatile private var connection: ServiceConnection? = null
    @Volatile private var service: TorService? = null
    @Volatile private var stopped = false
    @Volatile private var progress = 0
    @Volatile private var ptLog: File? = null

    /** يعود بعد اكتمال الإقلاع (100%) أو يرمي خطأً */
    fun start(cancelled: () -> Boolean) {
        val ctx = app ?: throw IllegalStateException("التطبيق غير جاهز")
        synchronized(lock) {
            check(owner == null || owner === this) { "Tor يعمل في اتصال آخر — أوقفه أولاً" }
            owner = this
        }
        val pt = sharedController(ctx)
        controller = pt
        ptLog = File(pt.stateDir(), IPtProxy.IPtProxy.LogFileName)
        pt.start(IPtProxy.IPtProxy.Snowflake, "")
        val ptPort = pt.port(IPtProxy.IPtProxy.Snowflake)

        val torrc = TorService.getTorrc(ctx)
        torrc.parentFile?.mkdirs()
        torrc.writeText(buildString {
            appendLine("SocksPort 127.0.0.1:$socksPort")
            appendLine("UseBridges 1")
            appendLine("ClientTransportPlugin snowflake socks5 127.0.0.1:$ptPort")
            VIA_CDN.forEach { appendLine("Bridge $it") }
        })

        val bound = CountDownLatch(1)
        val c = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = (binder as? TorService.LocalBinder)?.service
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) { service = null }
        }
        connection = c
        check(ctx.bindService(Intent(ctx, TorService::class.java), c, Context.BIND_AUTO_CREATE)) { "تعذّر تشغيل خدمة Tor" }
        check(bound.await(15, TimeUnit.SECONDS)) { "خدمة Tor لم تستجب" }

        val deadline = System.currentTimeMillis() + BOOT_MS
        val switchAt = System.currentTimeMillis() + SWITCH_MS
        var switched = false
        var last = -1
        while (System.currentTimeMillis() < deadline) {
            if (stopped || cancelled()) throw InterruptedException("cancelled")
            val svc = service ?: throw IllegalStateException("توقفت خدمة Tor")
            // قبل جاهزية منفذ التحكم لا توجد إجابة
            val phase = if (svc.torControlConnection != null) svc.getInfo("status/bootstrap-phase") else null
            progress = phase?.substringAfter("PROGRESS=", "")?.substringBefore(' ')?.toIntOrNull() ?: progress
            if (progress != last) { last = progress; AppLog.i(TAG, "Tor: $progress%") }
            if (progress >= 100) return
            // 2.99.76 (#145): عالق عند المصافحة ← الوساطة عبر ذاكرة AMP من Google، من دون إعادة تشغيل Tor
            val control = svc.torControlConnection
            if (!switched && progress <= 10 && control != null && System.currentTimeMillis() > switchAt) {
                switched = true
                AppLog.w(TAG, "Tor: لم يتقدّم — التحويل إلى الوساطة عبر Google. آخر سجل Snowflake: ${ptTail(8)}")
                runCatching {
                    control.setConf("DisableNetwork", "1")
                    control.setConf(VIA_AMP.map { "Bridge $it" })
                    control.setConf("DisableNetwork", "0")
                }.onFailure { AppLog.w(TAG, "Tor: تعذّر تبديل الجسور: ${it.message}") }
            }
            Thread.sleep(1000)
        }
        AppLog.w(TAG, "Tor: فشل. آخر سجل Snowflake: ${ptTail(15)}")
        throw IllegalStateException("لم يكتمل اتصال Tor (توقف عند $progress%) — قد يكون Snowflake محجوباً على هذه الشبكة · ${ptTail(1)}")
    }

    private fun ptTail(n: Int): String = runCatching { ptLog?.readLines()?.takeLast(n)?.joinToString(" | ") { it.take(200) } }.getOrNull().orEmpty()

    fun isAlive() = !stopped && service != null

    fun diag() = "tor=$progress%"

    fun stop() {
        stopped = true
        val ctx = app
        connection?.let { c -> runCatching { ctx?.unbindService(c) } }
        connection = null
        service = null
        runCatching { controller?.stop(IPtProxy.IPtProxy.Snowflake) }
        controller = null
        synchronized(lock) { if (owner === this) owner = null }
    }

    companion object {
        private const val TAG = "TOR"
        /** الإقلاع عبر Snowflake بطيء في أول مرة */
        const val BOOT_MS = 240_000L
        private const val SWITCH_MS = 90_000L
        private val lock = Any()
        private var owner: TorBridge? = null
        @Volatile private var app: Context? = null

        private var shared: IPtProxy.Controller? = null
        /**
         * 2.99.78 (#145): متحكّم واحد طول عمر العملية — newController الثانية ترجع null (المكتبة لا تسجّل وسائلها مرتين).
         * المسح قبل الإنشاء لأنه هو الذي يفتح ملف السجل، ولا يُمسح بين الاتصالات.
         */
        @Synchronized
        private fun sharedController(ctx: Context): IPtProxy.Controller {
            shared?.let { return it }
            val stateDir = File(ctx.cacheDir, "pt").apply { mkdirs() }
            File(stateDir, IPtProxy.IPtProxy.LogFileName).delete()
            val pt: IPtProxy.Controller? = IPtProxy.IPtProxy.newController(stateDir.absolutePath,
                true, false, "INFO", null)   // 2.99.76: السجل مفعّل (العناوين محجوبة فيه) لمعرفة سبب الفشل
            return (pt ?: throw IllegalStateException("تعذّر تشغيل Snowflake — أغلق التطبيق وافتحه")).also { shared = it }
        }
        fun init(ctx: Context) { app = ctx.applicationContext }

        /** جسور Snowflake العامة المدمجة في Orbot (builtin-bridges.json) */
        private const val COMMON = "url=https://1098762253.rsc.cdn77.org/ fronts=app.datapacket.com,www.datapacket.com " +
            "ice=stun:stun.epygi.com:3478,stun:stun.uls.co.za:3478,stun:stun.voipgate.com:3478,stun:stun.mixvoip.com:3478," +
            "stun:stun.telnyx.com:3478,stun:stun.hot-chilli.net:3478,stun:stun.m-online.net:3478 utls-imitate=hellorandomizedalpn"
        private val VIA_CDN = listOf(
            "snowflake 192.0.2.3:80 2B280B23E1107BB62ABFC40DDCC8824814F80A72 fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 $COMMON",
            "snowflake 192.0.2.4:80 8838024498816A039FCBBAB14E6F40A0843051FA fingerprint=8838024498816A039FCBBAB14E6F40A0843051FA $COMMON"
        )

        private const val AMP = "url=https://snowflake-broker.torproject.net/ ampcache=https://cdn.ampproject.org/ front=www.google.com " +
            "ice=stun:stun.l.google.com:19302,stun:stun.antisip.com:3478,stun:stun.epygi.com:3478,stun:stun.voipgate.com:3478 " +
            "utls-imitate=hellorandomizedalpn"
        /** عناوين وهمية مختلفة كي يعاملها Tor كجسور جديدة */
        private val VIA_AMP = listOf(
            "snowflake 192.0.2.5:80 2B280B23E1107BB62ABFC40DDCC8824814F80A72 fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 $AMP",
            "snowflake 192.0.2.6:80 8838024498816A039FCBBAB14E6F40A0843051FA fingerprint=8838024498816A039FCBBAB14E6F40A0843051FA $AMP"
        )
    }
}
