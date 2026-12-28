package com.redteam.snitunnel.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.net.UploadPacer
import com.redteam.snitunnel.tun2socks.TProxyService
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 2.99.64 (problems.md #126): ممر مؤقت وقت بحث مستكشف المسارات — **مش نفق**: مفيش خادم ولا تشفير، والتطبيقات بتخرج على شبكتها بعنوانها زي
 * ما هي (`keeper direct`)، بس رفعها بيعدّي من «منظّم الرفع» في الطريق. من غيره الرفع بيزحم الخط والعناوين بتتقاس أبطأ من حقيقتها.
 *
 * خدمة لوحدها عن [SshVpnService] عشان لو أي حاجة فيها فشلت البحث والاتصال مايتأثروش. من غير intent-filter: أندرويد مايشغّلهاش في Always-on.
 */
class PaceVpnService : VpnService() {
    companion object {
        private const val TAG = "PaceVpn"
        @Volatile private var self: PaceVpnService? = null
        @Volatile private var opened = CountDownLatch(1)
        @Volatile var isOpen = false
            private set
        /** البحث لسه محتاجه؟ (ممكن يتقفل قبل ما الخدمة تبدأ أصلاً) */
        @Volatile private var wanted = false
        private val lock = Any()

        fun open(ctx: Context): Boolean {
            synchronized(lock) { if (isOpen) return true; opened = CountDownLatch(1); wanted = true }
            return try {
                ctx.startService(Intent(ctx, PaceVpnService::class.java))
                opened.await(8, TimeUnit.SECONDS); isOpen
            } catch (e: Exception) { AppLog.w(TAG, "تعذّر فتح ممر تنظيم الرفع: ${e.message}"); false }
        }

        /** بيرجع بعد ما الممر يتقفل فعلاً: hev نسخة واحدة بس في العملية، والنفق الحقيقي محتاجه */
        fun shut() { wanted = false; self?.down() }
    }

    private var fd: ParcelFileDescriptor? = null
    private var direct: Process? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        self = this
        Thread({ up(); opened.countDown() }, "pace-vpn").start()
        return START_NOT_STICKY
    }

    private fun up() = synchronized(lock) {
        if (isOpen) return@synchronized
        if (!wanted) { clean(false); return@synchronized }
        try {
            if (TProxyService.TProxyIsRunning()) throw IllegalStateException("النفق يعمل")
            val d = UploadPacer.startDirect(this); direct = d
            val b = Builder().setSession("منظّم الرفع").setMtu(1500).addAddress("10.0.0.2", 32).addDnsServer(UploadPacer.HUNT_DNS)
            b.addRoute("0.0.0.0", 0)
            // الراوتر والطابعة والشاشة يفضلوا برّه
            if (Build.VERSION.SDK_INT >= 33) listOf("10.0.0.0" to 8, "172.16.0.0" to 12, "192.168.0.0" to 16, "169.254.0.0" to 16, "224.0.0.0" to 4)
                .forEach { (a, p) -> runCatching { b.excludeRoute(android.net.IpPrefix(java.net.InetAddress.getByName(a), p)) } }
            b.addDisallowedApplication(packageName)
            // تطبيقات البنوك وغيرها ممكن ترفض تفتح لو شافت VPN — تفضل زي ما هي
            val st = AppSettings(this)
            (st.bypassApps("wifi") + st.bypassApps("cell") + (if (st.perAppMode == "exclude") st.perAppList else emptySet())).forEach { runCatching { b.addDisallowedApplication(it) } }
            if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
            val f = b.establish() ?: throw IllegalStateException("لا يوجد إذن"); fd = f
            val cfg = File(filesDir, "pace.yml")
            cfg.writeText("tunnel:\n  mtu: 1500\nsocks5:\n  address: 127.0.0.1\n  port: ${UploadPacer.DIRECT_PORT}\n  udp: 'udp'\nmisc:\n  task-stack-size: 20480\n  log-level: warn\n")
            runCatching { TProxyService.TProxySetSndBuf(com.redteam.snitunnel.net.SpeedLimit.SNDBUF_BYTES) }
            if (!TProxyService.TProxyStartService(cfg.absolutePath, f.fd)) throw IllegalStateException("tun2socks رفض العمل")
            isOpen = true
        } catch (e: Exception) { AppLog.w(TAG, "ممر تنظيم الرفع لم يبدأ: ${e.message} — يستمر البحث دونه"); clean(false) }
    }

    private fun clean(hev: Boolean) {
        isOpen = false
        if (hev) runCatching { TProxyService.TProxyStopService() }
        runCatching { fd?.close() }; fd = null
        direct?.destroy(); direct = null
        self = null; stopSelf()
    }

    private fun down() = synchronized(lock) { clean(isOpen) }

    override fun onRevoke() { AppLog.i(TAG, "أغلق النظام ممر تنظيم الرفع"); down() }
    override fun onDestroy() { if (self === this) down(); super.onDestroy() }
}
