package com.redteam.snitunnel.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import java.net.DatagramSocket
import java.net.Socket
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.MainActivity
import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.TunnelStats
import com.redteam.snitunnel.net.Protector
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import org.json.JSONObject
import com.redteam.snitunnel.describe
import com.redteam.snitunnel.hint
import com.redteam.snitunnel.tun2socks.TProxyService
import com.redteam.snitunnel.userMessage
import java.io.File
import kotlin.concurrent.thread

class SshVpnService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "com.redteam.snitunnel.CONNECT"
        /**
         * 2.99.52: مين طلب الاتصال ده. [BY_USER] داس على الطريقة دي بعينها ← «أسرع طريق» على الواي فاي مايتقدّمش عليها.
         * [BY_HUNTER] طريقة لسه رادّة حالاً، و[BY_WIFI] أسرع طريق ← نبدأ بيها **زي ما هي** (اسم Reality بتاعها هو اللي نجح، مش أول اسم في الترتيب)
         */
        const val EXTRA_BY = "by"
        const val BY_USER = "user"
        const val BY_HUNTER = "hunter"
        const val BY_WIFI = "wifi"
        const val ACTION_DISCONNECT = "com.redteam.snitunnel.DISCONNECT"
        const val ACTION_SWITCH = "com.redteam.snitunnel.SWITCH"
        /**
         * 2.99.2: إعداد اتغيّر ومحتاج إعادة اتصال عشان يتطبّق. شكل QUIC (Hysteria2 بس — [onlyHysteria]).
         * 2.99.3: «حد السرعة» لأي طريقة — منع QUIC ومخزن Xray وحد AmneziaWG وBrutal بيتحددوا وقت بداية الاتصال.
         */
        const val ACTION_HY_RECONFIGURE = "com.redteam.snitunnel.HY_RECONFIGURE"
        /** 2.99.41: قوائم «خارج التمويه» اتغيّرت ← تتطبّق فوراً من غير قطع النفق */
        const val ACTION_REAPPLY_APPS = "com.redteam.snitunnel.REAPPLY_APPS"
        /** 2.99.41: زرار الإشعار «اكشف التطبيق الحالي» — بيكشف (أو يرجّع للتمويه) آخر تطبيق كان قدامك */
        const val ACTION_EXPOSE_FG = "com.redteam.snitunnel.EXPOSE_FG"

        /** بيتنادى من الإعدادات — مابيعملش حاجة لو مش متصل (الإعداد الجديد بيتطبّق مع الاتصال الجاي) */
        fun reconfigureTunnel(ctx: android.content.Context, onlyHysteria: Boolean) {
            if (com.redteam.snitunnel.VpnStateHolder.status.value != com.redteam.snitunnel.VpnStatus.CONNECTED) return
            try {
                ctx.startService(Intent(ctx, SshVpnService::class.java).setAction(ACTION_HY_RECONFIGURE)
                    .putExtra("onlyHysteria", onlyHysteria))
            } catch (_: Exception) {}
        }
        private const val TAG = "Service"
        private const val NO_LINE = "الإنترنت مقطوع من المصدر"
        /** الواي فاي وقع وبيانات الجوال شايلة: نستناه قد إيه قبل ما نعيد الاتصال على بيانات الجوال نفسها */
        private const val RIDE_MS = 30_000L
        private const val NOTIF_CHANNEL = "sni_tunnel_vpn"
        private const val NOTIF_ID = 1001
        // 8500 كانت كبيرة جدًا وغير واقعية لأي شبكة حقيقية (موبايل داتا/واي فاي) —
        // بتخلّي الحزم الكبيرة تتضرب بصمت (MTU black-hole) فيوصل بس حاجات صغيرة
        // ("متصل" بس من غير تصفّح حقيقي). 1400 رقم آمن معتمد في أغلب تطبيقات الـ VPN.
        private const val MTU = 1400
        private const val MAPDNS_ADDR = "198.18.0.2"
        private const val UDPGW_DNS_ADDR = "8.8.8.8"
        /** AdGuard DNS — بيحجب الإعلانات والتتبع، فبيوفّر الأنبوبة في وضع Lite */
        private const val LITE_DNS = "94.140.14.14"
        /** 2.99.25: «الجلسة الدائمة» شغّالة ← المحرّك على المنفذ ده، وkeeper على 1080 (اللي hev بيكلّمه) */
        private const val KEEPER_ENGINE_PORT = 1090
        private const val HEV_PORT = 1080
        /** كل IPv4 ماعدا 10/8 و172.16/12 و192.168/16 و169.254/16 و224/3 */
        private val PUBLIC_V4 = listOf(
            "0.0.0.0" to 5, "8.0.0.0" to 7, "11.0.0.0" to 8, "12.0.0.0" to 6, "16.0.0.0" to 4, "32.0.0.0" to 3, "64.0.0.0" to 2, "128.0.0.0" to 3, "160.0.0.0" to 5, "168.0.0.0" to 8, "169.0.0.0" to 9, "169.128.0.0" to 10, "169.192.0.0" to 11, "169.224.0.0" to 12, "169.240.0.0" to 13, "169.248.0.0" to 14, "169.252.0.0" to 15, "169.255.0.0" to 16, "170.0.0.0" to 7, "172.0.0.0" to 12, "172.32.0.0" to 11, "172.64.0.0" to 10, "172.128.0.0" to 9, "173.0.0.0" to 8, "174.0.0.0" to 7, "176.0.0.0" to 4, "192.0.0.0" to 9, "192.128.0.0" to 11, "192.160.0.0" to 13, "192.169.0.0" to 16, "192.170.0.0" to 15, "192.172.0.0" to 14, "192.176.0.0" to 12, "192.192.0.0" to 10, "193.0.0.0" to 8, "194.0.0.0" to 7, "196.0.0.0" to 6, "200.0.0.0" to 5, "208.0.0.0" to 4
        )
    }

    private var tunFd: ParcelFileDescriptor? = null
    // 2.99.25: «الجلسة الدائمة» (keeper — problems.md #77، docs/keeper-design.md)
    @Volatile private var useKeeper = false          // الإعداد وقت بداية الاتصال
    @Volatile private var keeper: com.redteam.snitunnel.net.KeeperBridge? = null
    @Volatile private var keeperActive = false       // hev بيكلّم keeper (مش المحرّك مباشرة)
    private var keeperRestartAt = 0L
    private var keeperCheckAt = 0L
    /** للذاكرة لكل شبكة: السيرفر المتصل فعلاً والشبكة اللي اتصل عليها */
    @Volatile private var memProfileId: String = ""
    @Volatile private var memNet: String = "none"
    // 2.72 (#2 و#3): التركيبة الشغّالة فعلاً (إعدادها الكامل) وإمتى وصلت — لعمر التركيبات والنقل والاحتياطي
    @Volatile private var curCombo: ServerProfile? = null
    @Volatile private var comboSince = 0L
    @Volatile private var standbyBusy = false
    @Volatile private var standbyNextAt = 0L
    /** تركيبات فشلت كاحتياطي — مابتتجرّبش تاني لحد الوقت ده */
    private val standbySkip = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var lastTx = 0L
    private var lastRx = 0L
    private var lastSampleAt = 0L
    /** الشبكة الحقيقية اتغيرت (واي فاي ↔ داتا) → إعادة اتصال فورية */
    @Volatile private var netChanged = false
    /** المفتاح دلوقتي ("none" = مفيش شبكة)، وآخر شبكة حقيقية */
    @Volatile private var netKey: String? = null
    @Volatile private var lastNet: String? = null
    /** 2.99.59 (#120): الشبكة نفسها غابت ورجعت — مش شبكة جديدة، فمفيش داعي نعيد من الأول */
    @Volatile private var netBack = false
    /** النظام هو اللي شغّلنا (قفل التطبيق ورجّعه، أو Always-on): مفيش حد قدام الشاشة، فمابنستسلمش من أول فشل */
    @Volatile private var revived = false
    /** الواي فاي ده الإنترنت المباشر شغّال عليه؟ (لو عمره ما رد، مانقدرش نقول «النت مقطوع») */
    @Volatile private var lineSeen = ""
    /** طلب تبديل السيرفر من الإشعار */
    @Volatile private var switchRequested = false
    /** 2.99.2: إعداد اتغيّر ([ACTION_HY_RECONFIGURE]) — 1 = Hysteria2 بس، 2 = أي طريقة */
    @Volatile private var hyReconfigure = 0
    private var lastNotifText = ""
    @Volatile private var mtu: Int = MTU

    /** المسارات: كل IPv4 (ما عدا الشبكة المحلية لو مطلوب) + IPv6 مقفول جوه النفق لو مطلوب */
    private fun applyRoutes(b: Builder, st: com.redteam.snitunnel.AppSettings) {
        if (st.bypassLan && Build.VERSION.SDK_INT >= 33) {
            b.addRoute("0.0.0.0", 0)
            listOf("10.0.0.0" to 8, "172.16.0.0" to 12, "192.168.0.0" to 16, "169.254.0.0" to 16, "224.0.0.0" to 4)
                .forEach { (a, p) -> try { b.excludeRoute(android.net.IpPrefix(java.net.InetAddress.getByName(a), p)) } catch (_: Exception) {} }
        } else if (st.bypassLan) {
            // أندرويد أقدم من 13: كل IPv4 العامة ماعدا النطاقات المحلية
            PUBLIC_V4.forEach { (a, p) -> b.addRoute(a, p) }
        } else {
            b.addRoute("0.0.0.0", 0)
        }
        if (st.blockIpv6) {
            // IPv6 بيدخل الواجهة ومابيطلعش (hev مش معمول له IPv6) — فالتطبيقات ترجع لـ IPv4 جوه النفق
            try { b.addAddress("fd00:5e7:7e1::2", 128); b.addRoute("::", 0) } catch (_: Exception) {}
        }
    }

    /** إعداد واجهة TUN (المسارات + DNS + التطبيقات) — بيتبني وقت الاتصال، و2.99.41 من تاني لما «خارج التمويه» تتغيّر */
    private fun tunBuilder(manager: TunnelManager, cfg: TunnelConfig, st: com.redteam.snitunnel.AppSettings): Builder {
        val builder = Builder()
            .setSession("SNI Tunnel")
            .setMtu(mtu)
            .addAddress("10.0.0.2", 32)
        applyRoutes(builder, st)
        // DNS: لو udpgw DNS شغال → DNS حقيقي بيعدّي جوه udpgw ويتحل على السيرفر،
        // وإلا بيتجاوب محلياً من hev (mapdns) وأسماء المواقع بتتحل على السيرفر
        val customDns = st.vpnDns.split(",", " ").map { it.trim() }.filter { it.isNotBlank() }
            .ifEmpty { if (cfg.lite) listOf(LITE_DNS) else emptyList() }
        if (customDns.isNotEmpty() && (manager.dnsViaUdpgw || manager.usesXray || manager.usesHysteria || manager.usesAwg || manager.usesMany)) {
            // DNS مخصص — بيعدّي جوه النفق (UDP عبر udpgw أو xray)
            customDns.forEach { d -> try { builder.addDnsServer(d) } catch (_: Exception) {} }
        } else if (manager.dnsViaUdpgw) builder.addDnsServer(UDPGW_DNS_ADDR) else builder.addDnsServer(MAPDNS_ADDR)
        applyPerApp(builder, st)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        return builder
    }

    @Volatile private var tunCfg: TunnelConfig? = null
    /** نوع الشبكة اللي واجهة TUN اتبنت بقايمته ("cell" / "wifi") */
    @Volatile private var tunType = ""
    private val tunLock = Any()

    /**
     * 2.99.41 (problems.md #91): «خارج التمويه» من غير قطع — المحرّك (Xray/Hysteria2/…) والجلسة مع الخادم زي ما هم،
     * وبنبني واجهة TUN جديدة بالقايمة الجديدة ونشغّل tun2socks عليها ونقفل القديمة. أندرويد بيحوّل التطبيقات على الواجهة الجديدة
     * على طول؛ الاتصالات المفتوحة جوه التطبيقات بتتعاد (ثانية تقريباً) لكن مفيش اتصال جديد بالخادم.
     */
    private fun reapplyApps(why: String) = thread(name = "reapply-apps") {
        synchronized(tunLock) {
            val tm = tunnelManager; val cfg = tunCfg; val old = tunFd
            if (!shouldRun || !nativeRunning || tm == null || cfg == null || old == null || VpnStatus.CONNECTED != VpnStateHolder.status.value) {
                AppLog.i(TAG, "خارج التمويه: لا يوجد اتصال قائم الآن — تُطبَّق القائمة عند الاتصال ($why)")
                return@synchronized
            }
            try {
                val fd = tunBuilder(tm, cfg, com.redteam.snitunnel.AppSettings(this)).establish()
                    ?: throw IllegalStateException("فشل إنشاء واجهة TUN جديدة")
                val port = if (keeperActive) HEV_PORT else tm.socksPort
                val path = writeTproxyConfig(port, tm.udpOverUdpgw, !tm.dnsViaUdpgw)
                sampleTraffic()
                try { TProxyService.TProxyStopService() } catch (_: Throwable) {}
                nativeRunning = false
                tunFd = fd
                var ok = TProxyService.TProxyStartService(path, fd.fd)
                if (!ok) { Thread.sleep(300); ok = TProxyService.TProxyStartService(path, fd.fd) }
                try { old.close() } catch (_: Exception) {}
                if (!ok) { AppLog.e(TAG, "خارج التمويه: فشل تشغيل tun2socks على الواجهة الجديدة — إعادة اتصال"); return@synchronized }
                nativeRunning = true
                AppLog.i(TAG, "خارج التمويه: طُبِّقت القائمة دون قطع النفق ($why)")
            } catch (e: Exception) {
                AppLog.w(TAG, "خارج التمويه: تعذّر التطبيق الآن — تُطبَّق من الاتصال التالي", e)
            }
        }
    }

    /** 2.99.41: زرار الإشعار — آخر تطبيق كان قدامك يتكشف، ولو مكشوف أصلاً يرجع للتمويه */
    private fun exposeForeground() = thread(name = "expose-fg") {
        val pkg = com.redteam.snitunnel.ui.screens.CamoApps.foreground(this)
        val main = android.os.Handler(mainLooper)
        fun toast(t: String) = main.post { android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show() }
        if (pkg == null) {
            toast(if (com.redteam.snitunnel.ui.screens.CamoApps.hasUsage(this)) "لم أعرف التطبيق الذي كان أمامك — افتحه ثم اضغط الزر مرة أخرى"
                else "يحتاج الزر صلاحية «الوصول إلى بيانات الاستخدام» — امنحها من صفحة «خارج التمويه»")
            return@thread
        }
        val st = com.redteam.snitunnel.AppSettings(this)
        val type = com.redteam.snitunnel.ui.screens.CamoApps.type(this)
        val cur = st.bypassApps(type)
        val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        val expose = pkg !in cur
        st.setBypassApps(type, if (expose) cur + pkg else cur - pkg)
        toast(if (expose) "كُشف «$label»: يخرج الآن بعنوانك الحقيقي" else "عاد «$label» إلى التمويه: يمرّ عبر النفق")
        AppLog.i(TAG, "من الإشعار: ${if (expose) "كُشف" else "عاد إلى التمويه"} $label")
        reapplyApps("من الإشعار")
    }

    private fun applyPerApp(b: Builder, st: com.redteam.snitunnel.AppSettings) {
        val list = st.perAppList
        when {
            st.perAppMode == "include" && list.isNotEmpty() ->
                list.forEach { pkg -> try { b.addAllowedApplication(pkg) } catch (_: Exception) {} }
            else -> {
                try { b.addDisallowedApplication(packageName) } catch (_: Exception) {}
                // 2.99.64: تطبيق مستثنى بيرفع كتير بيدخل من هنا عشان رفعه يتنظّم، ويخرج مباشر بعنوانه الحقيقي
                val through = com.redteam.snitunnel.net.UploadPacer.through
                if (st.perAppMode == "exclude")
                    (list - through).forEach { pkg -> try { b.addDisallowedApplication(pkg) } catch (_: Exception) {} }
                // 2.99.34: «خارج التمويه» — قايمة نوع الشبكة الحالية (داتا / واي فاي)
                val type = if (com.redteam.snitunnel.NetworkMemory.current(this).first.startsWith("wifi")) "wifi" else "cell"
                tunType = type
                val bypass = st.bypassApps(type) - packageName - through - (if (st.perAppMode == "exclude") list else emptySet())
                bypass.forEach { pkg -> try { b.addDisallowedApplication(pkg) } catch (_: Exception) {} }
                if (bypass.isNotEmpty()) com.redteam.snitunnel.AppLog.i("VPN", "خارج التمويه (${if (type == "wifi") "واي فاي" else "بيانات الجوال"}): ${bypass.size} تطبيقاً خارج النفق")
            }
        }
    }
    @Volatile private var tunnelManager: TunnelManager? = null
    /**
     * 2.99.66 (problems.md #129): خيط الاتصال. قطع ووصل بسرعة = عامل قديم لسه بيخلّص وعامل جديد بدأ، والاتنين بيقروا [wanted].
     * القديم كان بيشوفها رجعت true (بتاعة الجديد) فيكمّل يحاول ويمسك المنفذ. دلوقتي كل عامل بيسأل عن نفسه: [shouldRun].
     */
    private class Worker(private val job: () -> Unit) : Thread("tunnel-worker") { override fun run() = job() }
    @Volatile private var worker: Worker? = null
    /** المحاولة اللي لسه بتتفتح: القطع لازم يقفلها هي كمان، مش [tunnelManager] بس */
    @Volatile private var opening: TunnelManager? = null
    @Volatile private var nativeRunning = false
    @Volatile private var wanted = false
    /** الاتصال مطلوب؟ ولعامل اتلغى: false دايماً، حتى لو فيه اتصال جديد بعده */
    private val shouldRun: Boolean get() = wanted && Thread.currentThread().let { it !is Worker || it === worker }

    /** سيرفرات DNS بتاعة الشبكة الحالية (IPv4، بصيغة ip:53) — لـ DNSTT «تلقائي» */
    /** محاولة اتصال جديدة، والقطع يعرف يقفلها من أول لحظة */
    private fun newManager(): TunnelManager {
        val m = TunnelManager(protector = serviceProtector, nativeLibDir = applicationInfo.nativeLibraryDir,
            workDir = cacheDir.absolutePath, socksPort = enginePort(), speedLimited = true)
        synchronized(this) { if (!shouldRun) throw InterruptedException(); opening = m }
        return m
    }

    /** الاتصال نجح ← هو ده الشغّال. false = المستخدم قطع قبلها، واتقفل */
    private fun adopt(m: TunnelManager): Boolean {
        synchronized(this) { if (shouldRun) { opening = null; tunnelManager = m; return true } }
        try { m.disconnect() } catch (_: Exception) {}
        return false
    }
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    // 2.99.20 (problems.md #70): أي انقطاع لحد الوقت ده سببه نوم الهاتف — مايتحسبش على التركيبة
    @Volatile private var napUntil = 0L
    /** خيار «منع نوم الهاتف أثناء الاتصال» (مقفول افتراضياً — بيصرف بطارية) */
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    /** VpnService.protect() بنوعيه، عشان WsSshBridge/SimpleDns يستخدموه برضه */
    private val serviceProtector = object : Protector {
        override fun protect(socket: Socket): Boolean = this@SshVpnService.protect(socket)
        override fun protect(socket: DatagramSocket): Boolean = this@SshVpnService.protect(socket)
    }

    override fun onCreate() {
        com.redteam.snitunnel.forceLatinDigits()
        super.onCreate()
        AppLog.init(this)
        com.redteam.snitunnel.net.ServerTester.appContext = applicationContext   // 2.99.52: عناوين CfDeep لنقل الوسيط حتى لو مستكشف المسارات مااتفتحش
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AppLog.init(this)
        // تشغيل من النظام (Always-on VPN) أو بعد إعادة تشغيل الخدمة: نتصل بالسيرفر النشط
        if (intent == null || intent.action == null || intent.action == SERVICE_INTERFACE) {
            if (worker != null && shouldRun) return keep()
            // 2.99.59 (#120): intent == null = النظام قفل التطبيق ورجّعه ([START_STICKY]) — نتصل بس لو كنا متصلين
            if (intent == null && !com.redteam.snitunnel.AppSettings(this).wasConnected) { stopSelf(); return START_NOT_STICKY }
            val active = com.redteam.snitunnel.profile.ProfileStore.get(this).active
            if (active == null) { AppLog.w(TAG, "Always-on: no active server | لا يوجد خادم نشط"); return START_NOT_STICKY }
            if (intent == null) AppLog.w(TAG, "أغلق النظام التطبيق وهو متصل${com.redteam.snitunnel.AppHealth.lastExit(this)?.let { " ($it)" } ?: ""} — يعود الاتصال وحده")
            else AppLog.i(TAG, "تشغيل من النظام (Always-on VPN)")
            revived = true
            return onStartCommand(Intent(this, SshVpnService::class.java).apply {
                action = ACTION_CONNECT; putExtra("profileJson", active.toJson().toString())
            }, flags, startId)
        }
        when (intent.action) {
            ACTION_SWITCH -> {
                if (worker != null && shouldRun) { switchRequested = true; AppLog.i(TAG, "طلب تبديل الخادم من الإشعار") }
                return keep()
            }
            ACTION_HY_RECONFIGURE -> {
                if (worker != null && shouldRun)
                    hyReconfigure = maxOf(hyReconfigure, if (intent.getBooleanExtra("onlyHysteria", true)) 1 else 2)
                return keep()
            }
            ACTION_REAPPLY_APPS -> {
                if (worker != null && shouldRun) reapplyApps("تغيّرت القائمة")
                return keep()
            }
            ACTION_EXPOSE_FG -> {
                if (worker != null && shouldRun) exposeForeground()
                return keep()
            }
            ACTION_DISCONNECT -> {
                AppLog.i(TAG, "المستخدم طلب قطع الاتصال")
                com.redteam.snitunnel.AppSettings(this).wasConnected = false
                stopTunnel()
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val profileJson = intent.getStringExtra("profileJson")
                val profile = profileJson?.let { ServerProfile.fromJson(JSONObject(it)) }
                if (profile == null) {
                    AppLog.e(TAG, "طلب اتصال من غير بروفايل")
                    return START_NOT_STICKY
                }
                if (!profile.protocol.implemented) {
                    AppLog.w(TAG, "بروتوكول ${profile.protocol.label} غير مفعّل بعد")
                    setState(VpnStatus.ERROR, "${profile.protocol.label} is not available yet | هذا البروتوكول غير متاح حالياً")
                    return START_NOT_STICKY
                }
                val cfg = buildCfg(profile)
                // ملحوظة: الباسورد عمره ما بيتسجّل
                logTarget(profile, cfg)
                com.redteam.snitunnel.AppSettings(this).wasConnected = true
                try { startForegroundSafe() } catch (e: Exception) {   // أندرويد 12+ ممكن يرفض من الخلفية
                    AppLog.e(TAG, "رفض أندرويد تشغيل الاتصال من الخلفية — افتح التطبيق واضغط اتصال", e)
                    stopSelf(); return START_NOT_STICKY
                }
                if (worker == null) {
                    startedBy = intent.getStringExtra(EXTRA_BY).orEmpty()
                    pickedId = if (startedBy == BY_WIFI) com.redteam.snitunnel.profile.ProfileStore.get(this).activeId.value ?: profile.id else profile.id
                }
                startTunnel(cfg, profile)
            }
        }
        return keep()
    }

    /** 2.99.59 (#120): طول ما فيه اتصال مطلوب، لو النظام قفل التطبيق يرجّعه لوحده. (آخر أمر هو اللي بيتحسب، فكلهم لازم يقولوا كده) */
    private fun keep() = if (worker != null && shouldRun) START_STICKY else START_NOT_STICKY


    private fun buildCfg(profile: ServerProfile): TunnelConfig {
        val store = com.redteam.snitunnel.profile.ProfileStore.get(this)
        val cfg0 = ConfigBuilder.build(profile) { id -> store.get(id) }
        val lm = com.redteam.snitunnel.AppSettings(this).liteMode
        val cfg = cfg0.copy(lite = lm == "always",
            multiAddr = com.redteam.snitunnel.AppSettings(this).multiAddress)
        // "تلقائي": أحسن عناوين الدفتر للشبكة الحالية
        return com.redteam.snitunnel.net.AddressBook.applyAuto(this, cfg)
    }

    private fun logTarget(profile: ServerProfile, cfg: TunnelConfig) {
        val target = when (cfg.transport) {
            TransportMode.WEBSOCKET_CDN -> cfg.wsUrl
            TransportMode.HTTP_PAYLOAD -> "${cfg.plHost}:${cfg.plPort}" +
                (if (cfg.plProxy.isNotBlank()) " via proxy ${cfg.plProxy}" else "") +
                " payload=${cfg.plUsePayload} udpgw=${cfg.udpgwPort}" +
                " tls=${cfg.plTls}${if (cfg.plTls) " SNI=${cfg.plSni}" else ""}"
            TransportMode.VLESS, TransportMode.TROJAN -> "${cfg.vProto} ${cfg.vServer}:${cfg.vPort} host=${cfg.vHost} path=${cfg.vPath} tls=${cfg.vTls} mux=${cfg.vMux}"
            TransportMode.XRAY -> "XRAY ${cfg.vProto} ${cfg.vServer}:${cfg.vPort} tls=${cfg.vTls} mux=${cfg.vMux}" +
                (if (cfg.sshFallback != null) " +ssh-fallback" else "")
            TransportMode.SMART -> "SMART ${cfg.vServer}:${cfg.vPort} (vless+trojan${if (cfg.hostKeyFingerprint.isNotBlank()) "+ssh80" else ""}) mux=${cfg.vMux}"
            TransportMode.DIRECT_SNI -> "${cfg.serverIp}:${cfg.port} SNIs=${cfg.sniList.joinToString(",")}"
            TransportMode.HYSTERIA -> "HYSTERIA2 ${cfg.hyServer}:${cfg.hyPort} SNI=${cfg.hySni} pin=${if (cfg.hyPin.isBlank()) "-" else "yes"}"
            TransportMode.AMNEZIAWG -> "AMNEZIAWG ${cfg.awgEndpoint}"
        }
        AppLog.i(TAG, "—— طلب اتصال: ${profile.name} (${cfg.transport}) → $target (user=${cfg.username})")
    }

    /** يتصل بالسيرفر المطلوب، ولو فشل ومفعّل «البديل التلقائي» يجرّب أنجح سيرفرين على الشبكة دي */
    /** 2.99.54 «ثبّت» (problems.md #110): الطريقة اللي المستخدم ثبّتها — null = تلقائي. بتتقري كل مرة (ممكن يغيّرها وهو بيتصل) */
    // 2.99.94 (#174): «جلستان معاً» زي المثبّتة: مفيش بدايل ولا تبديل ولا مستكشف مسارات
    private fun pinned() = com.redteam.snitunnel.profile.ProfileStore.get(this).let { if (dualOn()) it.get(com.redteam.snitunnel.AppSettings(this).dualTwo) ?: it.active else it.pinned }

    private fun dualOn() = com.redteam.snitunnel.AppSettings(this).dualMode != com.redteam.snitunnel.net.DualMode.OFF

    /** إعداد الجلستين زي ما المستخدم حفظهم. ناقص أو غلط ← خطأ واضح، مش رجوع ساكت لطريقة تانية */
    private fun dualCfg(net: String): TunnelConfig {
        val st = com.redteam.snitunnel.AppSettings(this); val store = com.redteam.snitunnel.profile.ProfileStore.get(this)
        val mode = st.dualMode; val a = store.get(st.dualOne); val b = store.get(st.dualTwo)
        com.redteam.snitunnel.net.DualRules.problem(mode, a, b)?.let { throw IllegalArgumentException("جلستان معاً: $it") }
        fun cfg(p: ServerProfile) = buildCfg(com.redteam.snitunnel.net.RealitySni.pick(this, p, net)).copy(sshFallback = null)   // الجلسة هي اللي اتختارت بس
        val two = cfg(b!!)
        return two.copy(dual = com.redteam.snitunnel.net.DualPlan(mode, cfg(a!!), two, a.name, b.name))
    }

    /** يحاول على الجلستين بس لحد ما يتصل. null = المستخدم قفل «جلستان معاً» */
    private fun connectDual(): Pair<TunnelManager, TunnelConfig>? {
        var attempt = 0; var wait = 2_000L
        while (dualOn()) {
            if (!awaitNet()) throw InterruptedException()
            netChanged = false; netBack = false
            val net = com.redteam.snitunnel.NetworkMemory.current(this).first
            memNet = net; memProfileId = ""; curCombo = null; fallbackName = null; wifiFast = false
            com.redteam.snitunnel.net.SpeedLimit.apply(this, net)
            val cfg = dualCfg(net)
            attempt++
            setState(VpnStatus.CONNECTING, "جلستان معاً — المحاولة $attempt…"); updateNotification()
            val mgr = newManager()
            try { mgr.connect(cfg); return mgr to cfg } catch (e: Exception) {
                try { mgr.disconnect() } catch (_: Exception) {}
                if (e is InterruptedException || !shouldRun) throw InterruptedException()
                AppLog.w(TAG, "جلستان معاً: المحاولة $attempt فشلت", e)
                recordFailure(e)
                setState(VpnStatus.CONNECTING, "المحاولة $attempt فشلت — التالية بعد ${wait / 1000} ث (${e.hint() ?: "لا ردّ"})"); updateNotification()
                if (!pause(wait)) throw InterruptedException()
                wait = if (netChanged || netBack) 2_000L else (wait * 2).coerceAtMost(30_000L)
            }
        }
        return null
    }

    /**
     * يحاول على المثبّتة بس لحد ما تتصل ([com.redteam.snitunnel.net.PinLoop]). null = المستخدم رجّعها «تلقائي».
     * Reality بأسماء تلقائية: نفس الطريقة والخادم، والاسم بس بيتغيّر — لحد 3 أسماء في المحاولة، والجاية بالأسماء اللي بعدهم.
     */
    private fun connectPinned(): Pair<TunnelManager, TunnelConfig>? {
        val store = com.redteam.snitunnel.profile.ProfileStore.get(this)
        val sniTried = mutableSetOf<String>()
        val wayTried = mutableSetOf<com.redteam.snitunnel.profile.ServerProfile>()
        val me = Thread.currentThread()
        var net = ""
        fun say(msg: String) { setState(VpnStatus.CONNECTING, msg); updateNotification() }
        return com.redteam.snitunnel.net.PinLoop.run(object : com.redteam.snitunnel.net.PinLoop.Host<Pair<TunnelManager, TunnelConfig>> {
            override val pinned get() = store.pinnedId.value
            override val alive get() = shouldRun && worker === me
            override fun takeNetChange() = (netChanged || netBack).also { if (it) { netChanged = false; netBack = false } }
            override fun awaitNet() { val on = store.pinnedId.value; this@SshVpnService.awaitNet { store.pinnedId.value != on } }
            override fun sleep(ms: Long) = Thread.sleep(ms)

            override fun connect(id: String, attempt: Int): Pair<TunnelManager, TunnelConfig> {
                val svc = this@SshVpnService
                val p0 = store.get(id) ?: throw java.io.IOException("الطريقة المثبّتة لم تعد موجودة")
                val nowNet = com.redteam.snitunnel.NetworkMemory.current(svc).first
                if (nowNet != net) { net = nowNet; memNet = nowNet; sniTried.clear(); wayTried.clear(); com.redteam.snitunnel.net.SpeedLimit.apply(svc, nowNet) }
                if (memProfileId != id) { sniTried.clear(); wayTried.clear() }
                memProfileId = id; pickedId = id; fallbackName = null; wifiFast = false
                // 2.99.56 (#113): «Hysteria2 وAmneziaWG فقط» — نفس الطريقة والخادم، بأسرع أسمائها ومنافذها على الواي فاي ده، وبعدهم إعدادها الأصلي
                val fast = com.redteam.snitunnel.net.WifiHunter.variants(svc, net, p0)
                val tries = if (fast.isNotEmpty()) {
                    val all = fast + p0
                    if (wayTried.containsAll(all)) wayTried.clear()
                    all.filter { it !in wayTried }.take(3).also { wayTried += it }
                } else if (p0.protocol.isHysteria) {
                    // 2.99.92 (#172): نفس Hysteria2 ونفس الخادم والمنفذ — الاسم بس بيتغيّر: اسمها هي الأول، وبعده آخر اسمين نجحوا على الشبكة دي
                    var t = com.redteam.snitunnel.net.HyNames.tries(svc, net, p0, sniTried)
                    if (t.all { it.hySni.trim().lowercase() in sniTried }) { sniTried.clear(); t = com.redteam.snitunnel.net.HyNames.tries(svc, net, p0, sniTried) }
                    sniTried += t.map { it.hySni.trim().lowercase() }
                    if (t.size > 1) AppLog.i(TAG, "📌 Hysteria2: الأسماء بالترتيب ${t.joinToString { it.hySni }}")
                    t
                } else if (!com.redteam.snitunnel.net.RealitySni.isAuto(p0)) listOf(p0) else {
                    val order = com.redteam.snitunnel.net.RealitySni.order(svc, net)
                    // إعادة اتصال: الاسم اللي كان شغّال الأول
                    val was = curCombo?.takeIf { it.id == id && attempt == 1 }?.vSni
                    if (order.all { it in sniTried }) sniTried.clear()
                    val names = (listOfNotNull(was?.takeIf { it in order }) + order).distinct().filter { it !in sniTried }.take(3)
                    sniTried += names
                    names.map { p0.copy(vSni = it) }
                }
                if (attempt == 1) VpnStateHolder.pinTry.value = com.redteam.snitunnel.PinTry()
                // 2.99.57 (#114): «أسرع 4 مع بعض» لنفس النوع المثبّت — وكل تالت محاولة، والباقي بطريق واحد
                if (fast.isNotEmpty() && attempt % 3 == 1) connectTeam(net)?.let { memProfileId = id; return it }
                say("المحاولة $attempt على ${p0.name}…")
                AppLog.i(TAG, "📌 ثابت على ${p0.name} — المحاولة $attempt")
                var last: Exception? = null
                for (p in tries) {
                    if (!alive) throw InterruptedException()
                    val mgr = newManager()
                    try {
                        val cfg = buildCfg(p)
                        mgr.connect(cfg)
                        if (!alive) throw InterruptedException()
                        com.redteam.snitunnel.NetworkMemory.recordSuccess(svc, net, id, mgr.lastConnectMs)
                        if (com.redteam.snitunnel.net.RealitySni.isAuto(p)) com.redteam.snitunnel.net.RealitySni.ok(svc, net, p.vSni, mgr.lastConnectMs)
                        if (p.protocol.isHysteria) com.redteam.snitunnel.net.HyNames.ok(svc, net, p, mgr.lastConnectMs)
                        mgr.lastAddresses.forEach { a -> com.redteam.snitunnel.net.AddressBook.record(svc, a, true, addIfMissing = false) }
                        curCombo = p; wifiFast = p in fast
                        if (wifiFast) com.redteam.snitunnel.net.WifiHunter.failed(svc, net, tries.takeWhile { it !== p }, p)
                        wayTried.clear()
                        return mgr to cfg
                    } catch (e: Exception) {
                        try { mgr.disconnect() } catch (_: Exception) {}
                        if (e is InterruptedException || !alive) throw InterruptedException()
                        if (com.redteam.snitunnel.net.RealitySni.isAuto(p)) com.redteam.snitunnel.net.RealitySni.fail(svc, net, p.vSni)
                        if (p.protocol.isHysteria && hasNet() && lineOk()) com.redteam.snitunnel.net.HyNames.fail(svc, net, p)   // النت نفسه غايب؟ مش ذنب الاسم
                        AppLog.w(TAG, "📌 ${p0.name}${if (tries.size > 1) " (${com.redteam.snitunnel.net.ComboLife.label(p)})" else ""}: المحاولة $attempt فشلت", e)
                        last = e
                    }
                }
                throw last ?: java.io.IOException("لا يوجد إعداد صالح")
            }

            override fun failed(id: String, attempt: Int, e: Exception, waitMs: Long) {
                val svc = this@SshVpnService
                recordFailure(e)
                // 2.99.59 (#120): النت نفسه اللي غاب ← الطريقة مالهاش ذنب
                if (!hasNet() || !lineOk()) {
                    com.redteam.snitunnel.VpnStateHolder.pinTry.value = com.redteam.snitunnel.PinTry(attempt, if (hasNet()) NO_LINE else com.redteam.snitunnel.net.PinLoop.NO_NET)
                    return
                }
                // المحاولات بتتكرر بلا نهاية ← أول 3 بس بيتحسبوا على الطريقة، وإلا أرقام «نجح/فشل» على الشبكة مابقاش ليها معنى
                if (attempt <= 3 && net != "none") com.redteam.snitunnel.NetworkMemory.recordFailure(svc, net, id)
                val why = if (net == "none") com.redteam.snitunnel.net.PinLoop.NO_NET else e.hint() ?: e.userMessage()
                com.redteam.snitunnel.VpnStateHolder.pinTry.value = com.redteam.snitunnel.PinTry(attempt, why)
                say("المحاولة $attempt فشلت — التالية بعد ${waitMs / 1000} ث")
            }
        })
    }

    /** 2.99.57 «أسرع 4 مع بعض» (problems.md #114): null = المستخدم مااختارهاش على الشبكة دي، أو ولا طريق رد */
    private fun connectTeam(net: String): Pair<TunnelManager, TunnelConfig>? {
        val lanes = com.redteam.snitunnel.net.WifiHunter.team(this, net).ifEmpty { return null }
        setState(VpnStatus.CONNECTING, "جارٍ الاتصال بأسرع الطرق معاً…")
        val p = lanes[0].profile
        val mgr = newManager()
        try {
            val cfg = buildCfg(p).copy(team = lanes)
            mgr.connect(cfg)
            if (!shouldRun) throw InterruptedException()
            com.redteam.snitunnel.NetworkMemory.recordSuccess(this, net, p.id, mgr.lastConnectMs)
            memProfileId = p.id; curCombo = p; wifiFast = true; fallbackName = null
            return mgr to cfg
        } catch (e: Exception) {
            try { mgr.disconnect() } catch (_: Exception) {}
            if (e is InterruptedException || !shouldRun) throw InterruptedException()
            AppLog.w(TAG, "أسرع الطرق معاً لم تفتح — أجرّب طريقاً واحداً", e)
            return null
        }
    }

    private fun connectWithFallback(cfg0: TunnelConfig, profile: ServerProfile): Pair<TunnelManager, TunnelConfig> {
        val st = com.redteam.snitunnel.AppSettings(this)
        val store = com.redteam.snitunnel.profile.ProfileStore.get(this)
        connectDual()?.let { return it }
        if (pinned() != null) {
            connectPinned()?.let { return it }
            AppLog.i(TAG, "أُلغي التثبيت — أكمل الاتصال تلقائياً")
            com.redteam.snitunnel.VpnStateHolder.pinTry.value = com.redteam.snitunnel.PinTry()
            store.active?.takeIf { it.id != profile.id }?.let { return connectWithFallback(buildCfg(it), it) }
        }
        val net = com.redteam.snitunnel.NetworkMemory.current(this).first
        memNet = net
        com.redteam.snitunnel.net.SpeedLimit.apply(this, net)   // 2.94: حد السرعة للشبكة دي (قبل الاتصال — Hysteria بياخده في الإعداد)
        if (startedBy != BY_USER && startedBy != BY_HUNTER) connectTeam(net)?.let { return it }
        // 2.99.22 (problems.md #72): البدائل بترتيب الطرق — Reality ← Hysteria2 ← AmneziaWG ← Cloudflare (واحد من كل نوع،
        // حتى لو مانجحش قبل كده على الشبكة دي)، وبعدهم اللي نجح قبل كده على الشبكة دي
        val others = if (!st.autoFallback) emptyList() else {
            val ids0 = store.profiles.value.filter { it.id != profile.id && it.protocol.implemented }.map { it.id }
            val ids = skipDead(ids0, net)   // 2.99.40 (#90): «لا تعمل هنا» مابتتجرّبش كبديل
            val ranked = com.redteam.snitunnel.NetworkMemory.rank(this, ids, net).mapNotNull { store.get(it) }
            val primary = ranked.filter { routeRank(it) < 9 }.sortedBy { routeRank(it) }.distinctBy { routeRank(it) }
            val proven = ranked.filter { com.redteam.snitunnel.NetworkMemory.stat(this, it.id, net).ok > 0 }
            (primary + proven).distinctBy { it.id }.take(4)
        }
        // 2.99.40 (problems.md #90): «خطة الساعة» — لو المختار UDP وUDP عادةً مقفول في الساعة دي على الشبكة دي
        // (من مفكرة الشبكة)، نبدأ بأحسن طريقة TCP نجحت في نفس الساعة، والمختار بعدها على طول
        val base = listOf(profile) + others
        // 2.99.53 (problems.md #108): حكم المحقّق و«لا تعمل هنا» بيرتّبوا الزرار كمان. قبلها كان بيجرّب Reality (6 ثواني لكل اسم) والمحقّق
        // عارف إن TCP للخادم مقفول، وبيبدأ بالمختارة حتى لو عمرها ما نجحت هنا. اللي المستخدم داس عليها بعينها، أو مستكشف المسارات لسه مجرّبها، الأول دايماً
        val picked = startedBy == BY_USER || startedBy == BY_HUNTER || startedBy == BY_WIFI
        val expect = base.associate { it.id to com.redteam.snitunnel.net.ConnectionHunter.expected(this, net, it) }
        val byId = base.associateBy { it.id }
        val plan = com.redteam.snitunnel.net.RouteMath.connectOrder(
            if (picked) com.redteam.snitunnel.net.RouteMath.Try(profile.id, 0)
            else com.redteam.snitunnel.net.RouteMath.Try(profile.id, expect.getValue(profile.id), com.redteam.snitunnel.NetworkMemory.isDead(this, profile.id, net)),
            others.map { com.redteam.snitunnel.net.RouteMath.Try(it.id, expect.getValue(it.id)) }).map { byId.getValue(it) }
        if (plan.first().id != profile.id) AppLog.i(TAG, "${profile.name} مؤجَّلة: ${if (expect[profile.id] == 2) "المحقّق يتوقع حجبها على هذه الشبكة" else "لا تعمل على هذه الشبكة"} — نبدأ بـ ${plan.first().name}")
        val first = if (!st.autoFallback || expect[profile.id] == 0) null
            else hourPlan(profile, net, store)?.takeIf { com.redteam.snitunnel.net.ConnectionHunter.expected(this, net, it) < 2 }
        val ordered = if (first == null) plan else listOf(first) + plan.filter { it.id != first.id }
        // Reality تلقائي: كل خادم بيتجرّب بأكتر من اسم يوتيوب (3 للمختار، 2 للبديل) بترتيب الشبكة دي
        // 2.99.52: الواي فاي — أسرع طريق قاسه مستكشف المسارات هنا الأول (بإعداده بالظبط)، و(2.99.56) احتياطي سريع مختلف عنه، والمختار بعدهم
        val fast = when (startedBy) {
            BY_HUNTER -> listOf(profile)
            BY_WIFI -> (listOf(profile) + com.redteam.snitunnel.net.WifiHunter.forConnect(this, net, profile)).distinct().take(3)
            BY_USER -> emptyList()
            else -> com.redteam.snitunnel.net.WifiHunter.forConnect(this, net, profile)
        }
        val attempts = fast.map { 0 to it } + ordered.flatMap { p ->
            val i = base.indexOfFirst { it.id == p.id }.let { if (it < 0) base.size else it }   // 0 = المختار، غيره = بديل
            if (!com.redteam.snitunnel.net.RealitySni.isAuto(p)) listOf(i to p)
            else com.redteam.snitunnel.net.RealitySni.order(this, net).take(if (expect[p.id] == 2) 1 else if (i == 0) 3 else 2).map { n -> i to p.copy(vSni = n) }
        }.filter { it.second !in fast }   // اللي بدأنا بيها مابتتعادش
        var lastErr: Exception? = null
        attempts.forEachIndexed { k, (i, p) ->
            if (!shouldRun) throw InterruptedException()
            val cfg = if (p === profile) cfg0 else try { buildCfg(p) } catch (e: Exception) { lastErr = e; return@forEachIndexed }
            if (com.redteam.snitunnel.net.RealitySni.isAuto(p)) AppLog.i(TAG, "Reality · SNI ${p.vSni} (${p.name})")
            if (i > 0 && attempts.getOrNull(k - 1)?.first != i) {
                AppLog.w(TAG, "↪ بديل تلقائي: ${p.name} (${routeName(p)})")
                setState(VpnStatus.CONNECTING, "Trying ${p.name}… | تجربة خادم بديل")
            }
            val mgr = newManager()
            try {
                mgr.connect(cfg)
                com.redteam.snitunnel.NetworkMemory.recordSuccess(this, net, p.id, mgr.lastConnectMs)
                if (com.redteam.snitunnel.net.RealitySni.isAuto(p)) com.redteam.snitunnel.net.RealitySni.ok(this, net, p.vSni, mgr.lastConnectMs)
                mgr.lastAddresses.forEach { a -> com.redteam.snitunnel.net.AddressBook.record(this, a, true, addIfMissing = false) }
                memProfileId = p.id
                wifiFast = startedBy != BY_HUNTER && fast.any { it === p }
                if (startedBy != BY_HUNTER) com.redteam.snitunnel.net.WifiHunter.failed(this, net, fast.takeWhile { it !== p }, p)
                fallbackName = if (i > 0) p.name else null
                curCombo = p
                // 2.99.12 (problems.md #64): Hysteria2 فشل وAmneziaWG نجح على نفس الخادم ← UDP مش مقفول كله والعنوان شغّال
                if (i > 0 && profile.protocol.isHysteria && p.protocol.isAwg && p.serverIp.isNotBlank() && p.serverIp == profile.serverIp)
                    AppLog.w(TAG, "ملاحظة: AmneziaWG وصل إلى الخادم نفسه عبر UDP، إذن العنوان يعمل وUDP غير محجوب كله على هذه الشبكة — " +
                        "سبب فشل Hysteria2 غالباً حجب منفذه (UDP ${profile.port} أو مدى المنافذ) على هذه الشبكة الآن، أو توقّف خدمة hysteria-server " +
                        "(تحقّق من «المختبر ← لوحة الخادم» وأنت متصل)")
                return mgr to cfg
            } catch (e: InterruptedException) {
                try { mgr.disconnect() } catch (_: Exception) {}
                throw e
            } catch (e: Exception) {
                if (!shouldRun) { try { mgr.disconnect() } catch (_: Exception) {}; throw InterruptedException() }
                com.redteam.snitunnel.NetworkMemory.recordFailure(this, net, p.id)
                if (com.redteam.snitunnel.net.RealitySni.isAuto(p)) com.redteam.snitunnel.net.RealitySni.fail(this, net, p.vSni)
                AppLog.w(TAG, "فشل ${p.name}${if (com.redteam.snitunnel.net.RealitySni.isAuto(p)) " (SNI ${p.vSni})" else ""}${if (k < attempts.size - 1) " — سأجرّب التالي" else ""}", e)
                try { mgr.disconnect() } catch (_: Exception) {}
                lastErr = e
            }
        }
        // علاج ذاتي: كل السيرفرات فشلت → المولّد يبني إعداد جديد للشبكة دي من بطاقة السيرفر
        if (shouldRun) healFromCard(net)?.let { return it }
        throw lastErr ?: IllegalStateException("No server")
    }

    @Volatile private var lastHealAt = 0L

    private fun healFromCard(net: String): Pair<TunnelManager, TunnelConfig>? {
        if (!com.redteam.snitunnel.AppSettings(this).autoFallback) return null
        if (com.redteam.snitunnel.net.AutoSetup.card(this) == null) return null
        val now = System.currentTimeMillis()
        if (now - lastHealAt < 10 * 60_000) return null       // مرة كل 10 دقائق بالكتير
        lastHealAt = now
        AppLog.w(TAG, "🩹 فشلت جميع الخوادم على $net — يبني المولّد إعداداً جديداً")
        setState(VpnStatus.CONNECTING, "Building a new config for this network… | جارٍ تجهيز إعداد جديد لهذه الشبكة")
        val out = try {
            kotlinx.coroutines.runBlocking { com.redteam.snitunnel.net.AutoSetup.run(this@SshVpnService, quick = true) { } }
        } catch (e: Exception) { AppLog.w(TAG, "العلاج الذاتي فشل", e); return null }
        for (p in out.saved) {
            if (!shouldRun) throw InterruptedException()
            val cfg = try { buildCfg(p) } catch (_: Exception) { continue }
            val mgr = newManager()
            try {
                mgr.connect(cfg)
                com.redteam.snitunnel.NetworkMemory.recordSuccess(this, net, p.id, mgr.lastConnectMs)
                memProfileId = p.id
                fallbackName = p.name; wifiFast = false
                curCombo = p
                AppLog.i(TAG, "🩹 عولج: ${p.name}")
                return mgr to cfg
            } catch (e: InterruptedException) { try { mgr.disconnect() } catch (_: Exception) {}; throw e
            } catch (e: Exception) { try { mgr.disconnect() } catch (_: Exception) {} }
        }
        return null
    }

    @Volatile private var fallbackName: String? = null
    /** 2.99.52: الاتصال الحالي بأسرع طريق على الواي فاي (اسم/منفذ مخصوص للشبكة دي) */
    @Volatile private var wifiFast = false
    @Volatile private var startedBy = ""
    /** الطريقة اللي المستخدم اختارها — بنرجع لها لما نسيب الواي فاي اللي كنا عليه بأسرع طريق */
    @Volatile private var pickedId = ""
    /** « · أسرع طريق على هذا الواي فاي» — عشان يبان ليه الطريقة غير المختارة */
    private fun viaNote() = (fallbackName?.let { " · بديل: $it" } ?: "") + if (wifiFast && tunnelManager?.usesTeam != true) " · أسرع طريق على هذا الواي فاي" else ""

    /**
     * 2.99.59 (#120): أول اتصال. مفيش شبكة ← نستناها. فشل والمستخدم قدام الشاشة ← يشوف السبب زي الأول. فشل والنظام هو اللي شغّلنا
     * ([revived]) أو النت نفسه مقطوع ← نعيد كل شوية لحد ما يرجع، من غير ما حد يفتح التطبيق.
     */
    private fun connectFirst(cfg0: TunnelConfig, profile: ServerProfile): Pair<TunnelManager, TunnelConfig> {
        var wait = 5_000L
        while (true) {
            if (!awaitNet()) throw InterruptedException()
            netChanged = false; netBack = false
            try { return connectWithFallback(cfg0, profile) } catch (e: InterruptedException) { throw e } catch (e: Exception) {
                if (!shouldRun) throw InterruptedException()
                if (!revived && hasNet()) throw e
                AppLog.w(TAG, "لم يعد الاتصال بعد — محاولة جديدة خلال ${wait / 1000} ثانية", e)
                recordFailure(e)
                setState(VpnStatus.CONNECTING, "لم يعد الاتصال بعد — محاولة جديدة خلال ${wait / 1000} ث"); updateNotification()
                if (!pause(wait)) throw InterruptedException()
                wait = if (netChanged || netBack) 5_000L else (wait * 2).coerceAtMost(120_000L)
            }
        }
    }

    @Synchronized
    private fun startTunnel(cfg0: TunnelConfig, profile: ServerProfile) {
        if (worker != null) {
            AppLog.w(TAG, "في اتصال شغال أو جاري — تجاهلت الطلب")
            return
        }
        setState(VpnStatus.CONNECTING, "جاري الاتصال...")
        wanted = true
        netChanged = false; netBack = false; switchRequested = false; hyReconfigure = 0; netKey = null; lastNet = null; lineSeen = ""; lastNotifText = ""
        teamReturn.reset(); teamReady = false
        curCombo = null; comboSince = 0; standbyNextAt = 0; standbySkip.clear(); com.redteam.snitunnel.net.ComboLife.resetLive()
        VpnStateHolder.stats.value = TunnelStats()   // إحصائيات جلسة جديدة
        com.redteam.snitunnel.net.DualBridge.resetCounters()
        registerNetworkLogger()
        napUntil = 0L
        com.redteam.snitunnel.net.ComboLife.resetLearnedOnce(this)
        acquireWakeLock()
        useKeeper = com.redteam.snitunnel.AppSettings(this).keeperOn
        keeperActive = false; keeperFailAt = 0L

        // 2.99.54: العامل بيتسجّل قبل ما يبدأ — [connectPinned] بيعرف منه إن الاتصال ده لسه هو المطلوب
        worker = Worker {
            try {
                // 1) اتصال SSH + SOCKS (مع بديل تلقائي لو الأساسي فشل)
                val (manager, cfg) = connectFirst(cfg0, profile)
                if (!adopt(manager)) throw InterruptedException()
                keeperRoute(manager, cfg)

                // 2) واجهة TUN
                val st = com.redteam.snitunnel.AppSettings(this)
                mtu = st.mtu
                com.redteam.snitunnel.net.UploadPacer.endHunt()   // 2.99.64: ممر البحث المؤقت
                val builder = tunBuilder(manager, cfg, st)
                tunCfg = cfg

                // 2.99.66 (#129): جوه قفل القطع — لو المستخدم قطع في اللحظة دي مافيش واجهة تفضل مفتوحة من غير صاحب
                val fd = synchronized(this) {
                    if (!shouldRun) throw InterruptedException()
                    (builder.establish() ?: throw IllegalStateException("فشل إنشاء واجهة TUN")).also { tunFd = it }
                }
                AppLog.i(TAG, "أُنشئت واجهة TUN (lite=${cfg.lite} MTU=$mtu lan=${st.bypassLan} ipv6Block=${st.blockIpv6} apps=${st.perAppMode}/${st.perAppList.size})")

                // 3) config الخاص بـ hev-socks5-tunnel
                // 2.99.25: الجلسة الدائمة ← hev بيكلّم keeper، وإلا المحرّك مباشرة زي الأول
                val hevPort = startKeeperOrDirect(manager)
                val configPath = writeTproxyConfig(hevPort, manager.udpOverUdpgw, !manager.dnsViaUdpgw)

                // 2.99.5: جدول «الاسم ↔ العنوان الوهمي» (mapdns) بيتحفظ بين الجلسات (باتش hev 0002). من غيره كل جلسة
                // بتوزّع 100.64.0.0… من الأول على أسماء تانية، فالتطبيق اللي فاكر عنوان قديم بيتوصّل لموقع غلط
                // أو بيستنى لحد ما يفشل (problems.md #58)
                useMapDnsFile()

                // 4) تشغيل tun2socks — المكتبة بترفض تشتغل لو فيه نسخة قديمة لسه شغّالة
                // (ممكن تحصل لو أندرويد عمل الخدمة من جديد والعملية لسه عايشة)، فنقفلها الأول
                synchronized(this) {
                    if (!shouldRun) throw InterruptedException()
                    stopStaleTun2socks("قبل التشغيل")
                    if (!TProxyService.TProxyStartService(configPath, fd.fd)) {
                        AppLog.w(TAG, "رفض tun2socks العمل — أغلق أي نسخة قديمة وأعيد المحاولة")
                        stopStaleTun2socks("بعد فشل التشغيل", force = true)
                        Thread.sleep(300)
                        if (!TProxyService.TProxyStartService(configPath, fd.fd))
                            throw IllegalStateException("فشل تشغيل tun2socks")
                    }
                    nativeRunning = true
                    AppLog.i(TAG, "tun2socks اشتغل")

                    val now = System.currentTimeMillis()
                    VpnStateHolder.updateStats {
                        it.copy(connectedSinceMs = now, sessions = it.sessions + 1, lastConnectMs = manager.lastConnectMs)
                    }
                    setState(VpnStatus.CONNECTED, "متصل عبر ${connLabel(manager, cfg)}" +
                        viaNote())
                }
                AppLog.i(TAG, "✔ متصل عبر ${connLabel(manager, cfg)} (اتصال خد ${manager.lastConnectMs}ms)")
                comboStarted()
                com.redteam.snitunnel.net.TunnelShare.ensure(this)   // 2.99.62: لو المستخدم فاتح «شارك النفق»

                // 5) مراقبة الاتصال وإعادته تلقائياً لو قطع
                superviseConnection(cfg)
            } catch (e: InterruptedException) {
                // اتقفل بإيد المستخدم
            } catch (e: Exception) {
                val mine = synchronized(this) { if (!shouldRun) return@synchronized false
                    if (e is HuntHandoff) AppLog.w(TAG, "انقطع الاتصال ولم يعد — أسلّم الأمر إلى مستكشف المسارات")
                    else AppLog.e(TAG, "فشل الاتصال", e)
                    recordFailure(e)
                    setState(VpnStatus.ERROR, if (e is HuntHandoff) "انقطع الاتصال — مستكشف المسارات يبحث عن طريق | Hunting…" else "خطأ: ${e.userMessage()}")
                    stopTunnel(keepErrorState = true); true
                }
                if (mine) handOffToHunter(memProfileId.ifBlank { profile.id })
            }
        }
        worker?.start()
    }

    /** الاتصال وقع ومحاولات الإعادة والبدائل فشلت — مستكشف المسارات يكمّل */
    private class HuntHandoff : Exception("reconnect exhausted")

    /** حارس الاتصال: بعد الفشل، مستكشف المسارات يدوّر على تركيبة شغالة للسيرفر ده (لو مفعّل) */
    private fun handOffToHunter(profileId: String) {
        if (!com.redteam.snitunnel.AppSettings(this).autoHunt || pinned() != null) return
        val key = com.redteam.snitunnel.net.ConnectionHunter.serverKeyFor(this, profileId) ?: return
        if (com.redteam.snitunnel.net.ConnectionHunter.isRunning()) return
        AppLog.i(TAG, "مستكشف المسارات بدأ تلقائياً بعد فشل الاتصال")
        com.redteam.snitunnel.net.ConnectionHunter.startAndConnect(applicationContext, key)
    }

    private fun recordFailure(e: Throwable) {
        val reason = e.hint() ?: e.describe().take(120)
        VpnStateHolder.updateStats {
            it.copy(failures = it.failures + 1, lastError = reason, lastErrorAt = System.currentTimeMillis())
        }
    }

    /** بيشيك كل 5 ثواني؛ لو الـ SSH وقع بيعيده من غير ما يلمس الـ TUN */
    private fun superviseConnection(cfg: TunnelConfig) {
        var tick = 0
        var lastRxSeen = VpnStateHolder.stats.value.rxBytes
        var lastRxChangeAt = System.currentTimeMillis()
        var lastStuckProbeAt = 0L
        var activeCfg = cfg
        var rideAt = 0L; var rideOver = false   // 2.99.58: [TunnelManager.ride]
        // 2.99.59 (#120): الاتصال مشكوك فيه (الهاتف كان نايم / الشبكة غابت / ساكت) — بيتساب يرجع لوحده الأول
        var wait: com.redteam.snitunnel.net.Comeback? = null; var waitWhy = ""; var blame = false
        fun doubt(why: String, itsFault: Boolean = false) {
            if (wait != null) { if (!itsFault) blame = false; return }
            waitWhy = why; blame = itsFault
            wait = com.redteam.snitunnel.net.Comeback(if (tunnelManager?.parallel == true) com.redteam.snitunnel.net.Comeback.PARALLEL_MS else com.redteam.snitunnel.net.Comeback.SINGLE_MS)
        }
        fun back(c: TunnelConfig): TunnelConfig {
            wait = null
            val r = reconnect(c)
            if (!shouldRun) return r
            lastRxChangeAt = System.currentTimeMillis()
            appsForNet()
            return r
        }
        val drops = ArrayDeque<Long>()   // أوقات آخر وقعات — لكي مانعيدش كل 5 ثواني بلا نهاية
        // 2.99.6: نوم الهاتف — المعالج بيقف (الشاشة مقفولة) فالإشارات اللي بتخلّي الاتصال عايش مابتتبعتش، وخادم Hysteria2
        // بيقفل الاتصال بعد مهلته (كانت 30 ثانية) ← «received a stateless reset» أول ما الهاتف يصحى (problems.md #59).
        // وقت النوم بيتحسب في elapsedRealtime ومابيتحسبش في uptimeMillis
        var napUp = android.os.SystemClock.uptimeMillis()
        var napEl = android.os.SystemClock.elapsedRealtime()
        while (shouldRun) {
            try { Thread.sleep(1000) } catch (_: InterruptedException) { return }
            if (!shouldRun) return
            val up = android.os.SystemClock.uptimeMillis(); val el = android.os.SystemClock.elapsedRealtime()
            val slept = (el - napEl) - (up - napUp)
            if (slept >= 20_000) AppLog.i(TAG, "الهاتف كان نائماً ${slept / 1000} ثانية (المعالج متوقف — لا إشارات للخادم في هذه المدة)")
            napUp = up; napEl = el
            // 2.99.20 (problems.md #70): بعد نوم ≥ 25 ثانية الاتصال ممكن يكون مات عند الخادم (مهلة QUIC 30–120 ثانية).
            // (1) فحص سريع على طول بدل ما نستنى فحصين كل 30 ثانية (كان النت بيفضل واقف لحد دقيقة بعد الصحيان)
            // (2) أي انقطاع خلال 90 ثانية بعد الصحيان مايتحسبش على التركيبة (كان بيقصّر «عمرها» ويشغّل التجديد كل كام دقيقة)
            if (slept >= 25_000 && shouldRun) {
                napUntil = System.currentTimeMillis() + 90_000
                tunnelManager?.wake()
                if (VpnStateHolder.status.value == VpnStatus.CONNECTED) doubt("بعد النوم")
            }
            // نفس الشبكة غابت ورجعت: الاتصال ممكن يكون لسه عايش، والطرق تتجرّب دلوقتي
            if (netBack) { netBack = false; tunnelManager?.wake(); doubt("بعد رجوع الشبكة") }
            else if (wait == null && !hasNet()) { AppLog.w(TAG, "غابت الشبكة — أُبقي الاتصال كما هو حتى ترجع"); doubt("بعد رجوع الشبكة") }
            if (tick % 10 == 9) checkNetKey()
            sampleTraffic()
            updateNotification()
            keeperWatch()
            keeperRetry()
            // 2.99.64 (#126): «منظّم الرفع»
            com.redteam.snitunnel.net.UploadPacer.tick(this, memNet, nativeRunning && VpnStateHolder.status.value == VpnStatus.CONNECTED, tunnelManager?.socksPort ?: enginePort())
            tick++

            // ١) تبديل السيرفر من الإشعار
            if (switchRequested) {
                switchRequested = false
                if (pinned() != null) { AppLog.i(TAG, "الطريقة مثبّتة — لا تبديل من الإشعار"); continue }
                switchToNext()?.let { activeCfg = it }
                wait = null; lastRxChangeAt = System.currentTimeMillis()
                continue
            }
            // 2.99.2: إعداد Hysteria2 اتغيّر (حد السرعة / شكل QUIC) — بيتحدد وقت بداية الاتصال بس، فلازم إعادة اتصال
            if (hyReconfigure > 0) {
                val scope = hyReconfigure
                hyReconfigure = 0
                if (scope == 2 || tunnelManager?.usesHysteria == true || tunnelManager?.usesMany == true) {
                    AppLog.i(TAG, if (scope == 2) "حد السرعة تغيّر — إعادة اتصال لتطبيقه بالكامل (منع QUIC والمخازن)"
                        else "إعداد Hysteria2 تغيّر (شكل الاتصال) — إعادة اتصال لتطبيقه")
                    activeCfg = back(activeCfg)
                    continue
                }
            }
            // 2.99.58 «بيانات الجوال تساعد الواي فاي»: الواي فاي وقع واللي مفتوح كمّل عليها ← نستنى الواي فاي نص دقيقة قبل ما ننقل
            if (rideAt > 0L) {
                val back = com.redteam.snitunnel.NetworkMemory.current(this).first == memNet
                if (back || tunnelManager?.riding != true || System.currentTimeMillis() - rideAt > RIDE_MS) {
                    val sec = (System.currentTimeMillis() - rideAt) / 1000
                    rideAt = 0L
                    if (back) {
                        netChanged = false; tunnelManager?.rideEnd()
                        AppLog.i(TAG, "رجع الواي فاي بعد $sec ث — ما كان مفتوحاً لم ينقطع")
                        tunnelManager?.let { setState(VpnStatus.CONNECTED, "متصل عبر ${connLabel(it, activeCfg)}" + viaNote()) }
                    } else { netChanged = true; rideOver = true; AppLog.i(TAG, "لم يرجع الواي فاي بعد $sec ث — الانتقال إلى بيانات الجوال") }
                } else netChanged = false
            }
            if (netChanged && !rideOver && memNet.startsWith("wifi") && com.redteam.snitunnel.NetworkMemory.current(this).first != memNet && tunnelManager?.ride() == true) {
                netChanged = false; rideAt = System.currentTimeMillis()
                AppLog.w(TAG, "انقطع الواي فاي — ما هو مفتوح يكمل عبر بيانات الجوال حتى ${RIDE_MS / 1000} ث")
                setState(VpnStatus.CONNECTED, "انقطع الواي فاي — بيانات الجوال تكمل عنه")
            }
            // ٢) الشبكة اتغيرت: إعادة اتصال فورية (بأنجح سيرفر للشبكة الجديدة لو الحالي ما نجحش عليها من قبل)
            if (netChanged) {
                netChanged = false; rideOver = false
                Thread.sleep(1500)   // نستنى الشبكة الجديدة تستقر
                val (newNet, label) = com.redteam.snitunnel.NetworkMemory.current(this)
                // 2.99.59 (#120): راحت ورجعت في ثانية، أو غابت خالص ← الاتصال اللي عندنا لسه هو المطلوب
                if (newNet == memNet || newNet == "none") { netChanged = false; tunnelManager?.wake(); doubt("بعد رجوع الشبكة"); continue }
                netChanged = false
                AppLog.w(TAG, "تغيّرت الشبكة → $label — إعادة اتصال فورية")
                val since = VpnStateHolder.stats.value.connectedSinceMs
                if (since > 0) com.redteam.snitunnel.NetworkMemory.addUptime(this, memNet, memProfileId, System.currentTimeMillis() - since)
                endCombo(dropped = false)   // الشبكة اتغيرت — مش ذنب التركيبة
                VpnStateHolder.updateStats { it.copy(connectedSinceMs = 0, reconnects = it.reconnects + 1) }
                setState(VpnStatus.CONNECTING, "Network changed — reconnecting | تغيّرت الشبكة، جارٍ إعادة الاتصال")
                activeCfg = back(moveTo(newNet, label, activeCfg))
                continue
            }
            // 2.99.59 (#120): [doubt] — نسأل والشبكة موجودة بس، ومانعيدش إلا لو فضل ساكت وهي موجودة
            val w = wait
            if (w != null && tunnelManager?.isConnected() == true) {
                val act = w.step(android.os.SystemClock.uptimeMillis(), hasNet())
                if (act == com.redteam.snitunnel.net.Comeback.Act.ASK) {
                    stayUp(true)
                    val ok = healthProbe(tunnelManager?.socksPort ?: enginePort(), 4_000)
                    if (!ok) w.silent(android.os.SystemClock.uptimeMillis(), lineOk())
                    else { wait = null; lastRxChangeAt = System.currentTimeMillis(); AppLog.i(TAG, "$waitWhy: الاتصال سليم ✓") }
                    if (ok || w.noNet) stayUp(false)
                }
                val live = "متصل عبر ${connLabel(tunnelManager!!, activeCfg)}" + viaNote()
                val note = if (wait == null || !w.noNet) live else if (hasNet()) "$NO_LINE — يكمل الاتصال وحده" else "غابت الشبكة — يكمل الاتصال وحده"
                if (VpnStateHolder.message.value != note) setState(VpnStatus.CONNECTED, note)
                if (act != com.redteam.snitunnel.net.Comeback.Act.RESTART) continue
                AppLog.w(TAG, "$waitWhy: الاتصال لا يردّ والشبكة موجودة — إعادة اتصال" + if (blame) "" else " (لا يُحتسب على التركيبة)")
                if (blame) com.redteam.snitunnel.NetworkMemory.recordDrop(this, memNet, memProfileId)
                val rested = if (blame) endCombo(dropped = true) else endCombo(dropped = false, record = false)
                VpnStateHolder.updateStats { it.copy(connectedSinceMs = 0, reconnects = it.reconnects + 1) }
                setState(VpnStatus.CONNECTING, "إعادة الاتصال…")
                if (blame) comboSwitch(rested, "الاتصال وقف")?.let { activeCfg = it }
                activeCfg = back(activeCfg)
                stayUp(false)
                continue
            }
            // نزلنا من الأربع طرق على واحد؟ نرجع لهم والخط هادي
            if (tick % 5 == 0) askTeam(System.currentTimeMillis())
            if (teamReady && VpnStateHolder.stats.value.let { it.rxRate + it.txRate } < 15_000) {
                teamReady = false
                val c = if (pinned() != null) activeCfg else teamCfg()
                if (c != null && tunnelManager?.usesTeam == false) {
                    AppLog.i(TAG, "أعود إلى أسرع الطرق معاً")
                    endCombo(dropped = false)
                    VpnStateHolder.updateStats { it.copy(connectedSinceMs = 0) }
                    setState(VpnStatus.CONNECTING, "العودة إلى أسرع الطرق معاً…")
                    activeCfg = back(c)
                    continue
                }
            }
            // ٣) كشف الاتصال الميت: لو مفيش بيانات نازلة من 25 ثانية نبعت طلب صغير عبر النفق كل 30 ثانية
            val rx = VpnStateHolder.stats.value.rxBytes
            if (rx != lastRxSeen) { lastRxSeen = rx; lastRxChangeAt = System.currentTimeMillis() }
            val idleMs = System.currentTimeMillis() - lastRxChangeAt
            // (وقوع البرنامج نفسه بيتلاحظ كل 5 ثواني تحت)
            val tm = tunnelManager
            val every = 30
            // 2.93 (problems.md #48): وسيط Xray بيفشل في كل اتصال من 20 ثانية ← فحص صحة على طول، ولو فشل إعادة اتصال
            // من غير ما نستنى السكون (البيانات اللي لسه ماشية على اتصالات قديمة كانت بتأخّر الاكتشاف)
            val stuck = tm?.relayStuckMs() ?: 0L
            val stuckProbe = stuck >= 20_000 && System.currentTimeMillis() - lastStuckProbeAt >= 20_000
            if (stuckProbe) {
                lastStuckProbeAt = System.currentTimeMillis()
                AppLog.w(TAG, "الوسيط يفشل في كل اتصال منذ ${stuck / 1000} ثانية — فحص صحة الآن")
            }
            if (((tick % every == 0 && idleMs > (every - 5) * 1000L) || stuckProbe) && tm?.isConnected() == true) {
                if (healthProbe(tm.socksPort, 10_000)) lastRxChangeAt = System.currentTimeMillis()
                else {
                    AppLog.w(TAG, "فحص الصحة فشل — الاتصال قد يكون ميتاً")
                    tm.wake()
                    // مش بعد نوم الهاتف؟ يتحسب على التركيبة لو اتأكد
                    doubt("الاتصال ساكت", itsFault = System.currentTimeMillis() >= napUntil)
                    if (!lineOk()) wait?.silent(android.os.SystemClock.uptimeMillis(), false)
                    continue
                }
            }
            // 2.93: «آخر نجاح عبر Cloudflare» في التقرير — كل 5 دقايق والبيانات ماشية على طريقة عبر Cloudflare
            if (tick % 300 == 0 && idleMs < 60_000 && tm?.isConnected() == true)
                curCombo?.let { p -> if (com.redteam.snitunnel.net.ConnectionHunter.isCfRoute(p)) runCatching { com.redteam.snitunnel.net.ConnectionHunter.cfWorks(this, memNet) } }
            if (tick % 60 == 0) checkDataPlan()
            if (tick % 5 == 0) { maybeStandby(); maybeRecordTried() }
            // 2.80: «النجاح القصير نجاح» — التركيبة بتنقطع بعد وقت معروف، فبنجدّد الاتصال قبله.
            // 2.86 (problems.md #42): التجديد بنفس التركيبة بس. كان بينقل لنسخة تانية (comboSwitch) — واللي بيكتبها مكان
            // الطريقة المحفوظة — فمع كل تجديد كل كام دقيقة الطريقة اللي كانت شغّالة كانت بتتبدّل بنسخة ممكن ماتشتغلش.
            // النقل لنسخة تانية بيفضل عند الانقطاع الفعلي بس (زي قبل 2.80).
            if (tick % 5 == 0 && rotateDue()) {
                comboSince = 0   // مش جلسة انقطعت — مابنسجّلهاش عشان العمر المعتاد مايقصرش مع كل تجديد
                VpnStateHolder.updateStats { it.copy(connectedSinceMs = 0, reconnects = it.reconnects + 1) }
                setState(VpnStatus.CONNECTING, "تجديد الاتصال قبل الانقطاع المتوقع…")
                activeCfg = back(activeCfg)
                continue
            }
            if (tick % 5 != 0) continue
            val mgr = tunnelManager
            if (mgr == null || !mgr.isConnected()) {
                val why = mgr?.diag() ?: "manager=null"
                AppLog.w(TAG, "النفق انقطع — $why")
                val now = System.currentTimeMillis()
                drops.addLast(now); while (drops.isNotEmpty() && now - drops.first() > 60_000) drops.removeFirst()
                if (drops.size >= 3) {
                    // وقع 3 مرات أو أكتر في دقيقة: إعادة الاتصال على طول مش هتفيد — نستنى أطول ونقول السبب
                    val waitSec = minOf(60, 10 * (drops.size - 2))
                    AppLog.w(TAG, "ينقطع النفق باستمرار (${drops.size} مرات في دقيقة) — سأنتظر ${waitSec}ث قبل المحاولة القادمة")
                    setState(VpnStatus.CONNECTING, "ينقطع باستمرار — محاولة بعد ${waitSec}ث (${why.take(120)})")
                    var w = 0
                    while (shouldRun && w < waitSec) { try { Thread.sleep(1000) } catch (_: InterruptedException) { return }; w++ }
                    if (!shouldRun) return
                }
                val nap = System.currentTimeMillis() < napUntil || wait != null && !blame || !hasNet()
                if (nap) AppLog.i(TAG, "الانقطاع حدث بعد نوم الهاتف أو غياب الشبكة — لن يُحتسب على التركيبة")
                else com.redteam.snitunnel.NetworkMemory.recordDrop(this, memNet, memProfileId)
                val since = VpnStateHolder.stats.value.connectedSinceMs
                if (since > 0) com.redteam.snitunnel.NetworkMemory.addUptime(this, memNet, memProfileId, System.currentTimeMillis() - since)
                val rested = if (nap) endCombo(dropped = false, record = false) else endCombo(dropped = true)
                VpnStateHolder.updateStats { it.copy(connectedSinceMs = 0, reconnects = it.reconnects + 1) }
                setState(VpnStatus.CONNECTING, "جاري إعادة الاتصال...")
                if (!nap) comboSwitch(rested, "الاتصال انقطع")?.let { activeCfg = it }
                activeCfg = back(activeCfg)
            }
        }
    }

    /** تنبيه مرة واحدة في كل فترة لو الباقة قربت تخلص أو المعدل هيخلّصها بدري */
    private fun checkDataPlan() {
        val dp = com.redteam.snitunnel.DataPlan.status(this) ?: return
        if (!dp.warn) return
        val sp = getSharedPreferences("data_plan", Context.MODE_PRIVATE)
        val key = "warned_${dp.periodStart}"
        if (sp.getBoolean(key, false)) return
        sp.edit().putBoolean(key, true).apply()
        val text = "استُهلك ${dp.percent}% من الباقة" + (dp.runOutAt?.takeIf { it < dp.periodEnd }?.let {
            " وقد تنفد قبل التجديد" } ?: "") + ". فعّل Lite Mode لتقليل الاستهلاك."
        try {
            val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, NOTIF_CHANNEL)
                else @Suppress("DEPRECATION") Notification.Builder(this)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID + 1,
                b.setContentTitle("باقة البيانات").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                    .setSmallIcon(android.R.drawable.stat_sys_warning).setAutoCancel(true).build())
        } catch (_: Exception) {}
    }

    // ── 2.99.25: «الجلسة الدائمة» (keeper) ──

    private fun enginePort(): Int = if (useKeeper) KEEPER_ENGINE_PORT else HEV_PORT

    /** المحرّك الجديد جاهز ← keeper يعرف يوصل للخادم منين (بيتقرا قبل كل حامل) */
    private fun keeperRoute(mgr: TunnelManager, cfg: TunnelConfig) {
        if (!useKeeper) return
        // 2.99.57: keeper بيعدّي كل حاجة في اتصال واحد = طريق واحد من الأربعة. والفريق أصلاً مابيقعش كله مع بعض
        if (mgr.usesMany) { if (keeperActive) keeperFallback("الجلسات المتعددة تعمل مباشرة"); return }
        try {
            com.redteam.snitunnel.net.KeeperBridge.writeRoute(cacheDir.absolutePath, mgr.socksPort,
                if (mgr.usesAwg) cfg.awgConf else null)
        } catch (e: Exception) { AppLog.w(TAG, "الجلسة الدائمة: تعذّر كتابة ملف المسار: ${e.message}") }
    }

    /** يشغّل keeper ويستنى أول حامل. لو keeper الخادم مش بيرد ← المحرّك مباشرة (زي من غير الجلسة الدائمة) */
    private fun startKeeperOrDirect(mgr: TunnelManager): Int {
        if (!useKeeper) return mgr.socksPort
        if (mgr.usesMany) { keeperFailAt = System.currentTimeMillis(); return mgr.socksPort }
        val k = com.redteam.snitunnel.net.KeeperBridge(applicationInfo.nativeLibraryDir, cacheDir.absolutePath, HEV_PORT)
        synchronized(this) { if (!shouldRun) throw InterruptedException(); keeper = k }   // 2.99.66: القطع يعرف يقفله وهو بيبدأ
        try {
            k.start()
            if (k.awaitCarrier(8_000)) {
                keeperActive = true
                AppLog.i(TAG, "الجلسة الدائمة تعمل ✓ — الاتصالات تبقى مفتوحة إذا انقطع الطريق إلى الخادم")
                return HEV_PORT
            }
            AppLog.w(TAG, keeperNoAnswer(mgr) + " — يعمل الاتصال دونها، ويُعاد المحاولة كل 5 دقائق")
        } catch (e: InterruptedException) { k.stop(); throw e
        } catch (e: Exception) {
            AppLog.w(TAG, "الجلسة الدائمة: ${e.message} — يعمل الاتصال دونها")
        }
        k.stop()
        synchronized(this) { if (keeper === k) keeper = null }
        keeperFailAt = System.currentTimeMillis()
        return mgr.socksPort
    }

    /** 2.99.42 (problems.md #92): رسالة فشل keeper بالسبب الأرجح حسب المحرّك */
    private fun keeperNoAnswer(mgr: TunnelManager?): String =
        if (mgr?.usesAwg == true) "الجلسة الدائمة: keeper لا يستجيب عبر AmneziaWG — غالباً جدار الخادم (ufw) يحجب المنفذ 7443 على awg0؛ " +
            "شغّل server/keeper-setup.sh من 2.99.42 أو أحدث مرة أخرى على الخادم (يضيف القاعدة)"
        else "الجلسة الدائمة: keeper على الخادم لا يستجيب (هل شُغّل server/keeper-setup.sh؟)"

    @Volatile private var keeperFailAt = 0L
    @Volatile private var keeperRetrying = false

    /**
     * 2.99.42 (#92): الجلسة الدائمة كانت شغّالة في الإعدادات وفشلت (وقت الاتصال أو بعده) ← محاولة كل 5 دقائق وانت متصل،
     * في الخلفية (مابتعطّلش المراقب). لو الحامل قام: tun2socks بيتنقل على keeper من غير قطع النفق.
     */
    private fun keeperRetry() {
        if (!useKeeper || keeperActive || keeperRetrying || !nativeRunning) return
        val now = System.currentTimeMillis()
        if (keeperFailAt == 0L || now - keeperFailAt < 5 * 60_000L) return
        if (VpnStateHolder.status.value != VpnStatus.CONNECTED) return
        val tm = tunnelManager?.takeIf { !it.usesMany } ?: return
        keeperRetrying = true
        thread(name = "keeper-retry") {
            val k = com.redteam.snitunnel.net.KeeperBridge(applicationInfo.nativeLibraryDir, cacheDir.absolutePath, HEV_PORT)
            try {
                keeperRoute(tm, tunCfg ?: return@thread)
                k.start()
                if (!k.awaitCarrier(8_000)) { k.stop(); keeperFailAt = System.currentTimeMillis()
                    AppLog.i(TAG, "الجلسة الدائمة: ما زال keeper لا يستجيب — المحاولة التالية بعد 5 دقائق"); return@thread }
                synchronized(tunLock) {
                    val fd = tunFd
                    if (!shouldRun || fd == null || tunnelManager !== tm) { k.stop(); return@synchronized }
                    val path = writeTproxyConfig(HEV_PORT, tm.udpOverUdpgw, !tm.dnsViaUdpgw)
                    sampleTraffic()
                    try { TProxyService.TProxyStopService() } catch (_: Throwable) {}
                    nativeRunning = false
                    var ok = TProxyService.TProxyStartService(path, fd.fd)
                    if (!ok) { Thread.sleep(300); ok = TProxyService.TProxyStartService(path, fd.fd) }
                    if (ok) {
                        nativeRunning = true; keeper = k; keeperActive = true
                        AppLog.i(TAG, "الجلسة الدائمة تعمل الآن ✓ (بعد إعادة المحاولة) — الاتصالات تبقى مفتوحة إذا انقطع الطريق إلى الخادم")
                    } else {
                        k.stop(); keeperFailAt = System.currentTimeMillis()
                        AppLog.e(TAG, "الجلسة الدائمة: فشل نقل tun2socks إلى keeper — يعمل الاتصال دونها")
                        val p2 = writeTproxyConfig(tm.socksPort, tm.udpOverUdpgw, !tm.dnsViaUdpgw)
                        if (TProxyService.TProxyStartService(p2, fd.fd)) nativeRunning = true
                    }
                }
            } catch (e: Exception) {
                try { k.stop() } catch (_: Exception) {}
                keeperFailAt = System.currentTimeMillis()
                AppLog.w(TAG, "الجلسة الدائمة: إعادة المحاولة فشلت: ${e.message}")
            } finally { keeperRetrying = false }
        }
    }

    /** كل ثانية من المراقب: keeper وقع ← يرجع؛ والحامل ميت والمحرّك سليم ← المشكلة في keeper الخادم ← المحرّك مباشرة */
    private fun keeperWatch() {
        if (!keeperActive) return
        val k = keeper ?: return
        val now = System.currentTimeMillis()
        if (!k.isAlive()) {
            if (now - keeperRestartAt < 30_000) return
            keeperRestartAt = now
            AppLog.w(TAG, "الجلسة الدائمة: توقف keeper — إعادة تشغيله (الاتصالات المفتوحة ستُعاد)")
            try { k.start() } catch (e: Exception) { keeperFallback("تعذّر تشغيل keeper: ${e.message}") }
            return
        }
        if (k.carrierDownMs() > 45_000 && now - keeperCheckAt > 15_000) {
            keeperCheckAt = now
            val tm = tunnelManager ?: return
            if (tm.isConnected() && healthProbe(tm.socksPort, 8_000))
                keeperFallback("المحرّك يعمل لكن keeper على الخادم لا يستجيب منذ ${k.carrierDownMs() / 1000} ثانية")
        }
    }

    private fun keeperFallback(why: String) {
        AppLog.w(TAG, "الجلسة الدائمة: $why — يعمل الاتصال دونها، ويُعاد المحاولة كل 5 دقائق")
        keeperActive = false
        keeperFailAt = System.currentTimeMillis()
        try { keeper?.stop() } catch (_: Exception) {}
        keeper = null
        val tm = tunnelManager ?: return
        val fd = tunFd ?: return
        synchronized(tunLock) { try {
            val fd2 = tunFd ?: fd
            val path = writeTproxyConfig(tm.socksPort, tm.udpOverUdpgw, !tm.dnsViaUdpgw)
            stopStaleTun2socks("الانتقال إلى المحرّك مباشرة", force = true)
            Thread.sleep(300)
            if (TProxyService.TProxyStartService(path, fd2.fd)) nativeRunning = true
            else AppLog.e(TAG, "فشل إعادة تشغيل tun2socks على المحرّك مباشرة")
        } catch (e: Exception) { AppLog.e(TAG, "فشل إعادة تشغيل tun2socks", e) } }
    }

    /** طلب HTTP صغير جداً عبر SOCKS المحلي (يعني عبر النفق فعلاً) — رد 204 = النفق شغال */
    private fun healthProbe(socksPort: Int, timeoutMs: Int = 10_000): Boolean = try {
        val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", socksPort))
        Socket(proxy).use { s ->
            s.soTimeout = timeoutMs
            s.connect(java.net.InetSocketAddress.createUnresolved("cp.cloudflare.com", 80), timeoutMs)
            s.getOutputStream().apply {
                write("GET /generate_204 HTTP/1.1\r\nHost: cp.cloudflare.com\r\nConnection: close\r\n\r\n".toByteArray()); flush()
            }
            val line = s.getInputStream().bufferedReader().readLine().orEmpty()
            line.startsWith("HTTP/") 
        }
    } catch (e: Exception) { false }

    /** تبديل لأنجح سيرفر تاني على الشبكة الحالية (أو اللي بعده في القايمة) — يرجّع الـ cfg الجديد */
    private fun switchToNext(): TunnelConfig? {
        val store = com.redteam.snitunnel.profile.ProfileStore.get(this)
        val all = store.profiles.value.filter { it.protocol.implemented }
        if (all.size < 2) return null
        val ranked = com.redteam.snitunnel.NetworkMemory.rank(this, skipDead(all.map { it.id }, memNet), memNet).filter { it != memProfileId }
        val next = ranked.firstOrNull()?.let { store.get(it) } ?: return null
        val cfg = try { buildCfg(next) } catch (e: Exception) { AppLog.w(TAG, "تعذّر تجهيز ${next.name}", e); return null }
        AppLog.i(TAG, "تبديل إلى ${next.name}")
        endCombo(dropped = false)
        curCombo = next
        val since = VpnStateHolder.stats.value.connectedSinceMs
        if (since > 0) com.redteam.snitunnel.NetworkMemory.addUptime(this, memNet, memProfileId, System.currentTimeMillis() - since)
        VpnStateHolder.updateStats { it.copy(connectedSinceMs = 0) }
        setState(VpnStatus.CONNECTING, "Switching to ${next.name}… | جارٍ التبديل")
        memProfileId = next.id
        fallbackName = null; wifiFast = false; pickedId = next.id
        store.setActive(next.id)
        return reconnect(cfg)
    }

    /** الإشعار: اسم السيرفر + السرعة اللحظية + أزرار Switch / Disconnect */
    private fun updateNotification(force: Boolean = false) {
        if (Thread.currentThread() is Worker && !shouldRun) return
        val st = VpnStateHolder.stats.value
        val fixed = pinned() != null
        val name = (if (fixed) "📌 " else "") + (com.redteam.snitunnel.profile.ProfileStore.get(this).get(memProfileId)?.name ?: if (dualOn()) "جلستان معاً" else "SNI Tunnel")
        val text = when (VpnStateHolder.status.value) {
            VpnStatus.CONNECTED -> "↓ ${com.redteam.snitunnel.formatRate(st.rxRate)}  ↑ ${com.redteam.snitunnel.formatRate(st.txRate)}"
            VpnStatus.CONNECTING -> if (fixed) VpnStateHolder.message.value else "Connecting… | جارٍ الاتصال"
            else -> VpnStateHolder.message.value
        }
        val key = "$name|$text"
        if (!force && key == lastNotifText) return
        lastNotifText = key
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, buildNotification(name, text))
        } catch (_: Exception) {}
    }

    private fun buildNotification(title: String, text: String): Notification {
        val tapIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun svc(action: String, code: Int) = PendingIntent.getService(this, code,
            Intent(this, SshVpnService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, NOTIF_CHANNEL)
            else @Suppress("DEPRECATION") Notification.Builder(this)
        @Suppress("DEPRECATION")
        return b.setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(com.redteam.snitunnel.R.drawable.ic_tile)   // 2.99.31: الحرباية
            .setContentIntent(tapIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "اكشف التطبيق الحالي", svc(ACTION_EXPOSE_FG, 13)).build())
            .apply { if (pinned() == null) addAction(Notification.Action.Builder(null, "Switch server", svc(ACTION_SWITCH, 11)).build()) }
            .addAction(Notification.Action.Builder(null, "Disconnect", svc(ACTION_DISCONNECT, 12)).build())
            .build()
    }

    /** بيقرا عدّاد البيانات من tun2socks (إجمالي الجلسة) */
    private fun sampleTraffic() {
        try {
            val st = TProxyService.TProxyGetStats() ?: return
            if (st.size >= 4) {
                val now = System.currentTimeMillis()
                val tx = st[1]; val rx = st[3]
                val dt = now - lastSampleAt
                val (txR, rxR) = if (lastSampleAt > 0 && dt in 200..10_000 && tx >= lastTx && rx >= lastRx)
                    ((tx - lastTx) * 1000 / dt) to ((rx - lastRx) * 1000 / dt) else 0L to 0L
                if (lastSampleAt > 0 && tx >= lastTx && rx >= lastRx)
                    com.redteam.snitunnel.DataPlan.add(this, (tx - lastTx) + (rx - lastRx), memNet.startsWith("cell"))
                lastTx = tx; lastRx = rx; lastSampleAt = now
                VpnStateHolder.updateStats { it.copy(txBytes = tx, rxBytes = rx, txRate = txR, rxRate = rxR) }
                minuteLine(now, tx, rx)
            }
        } catch (_: Throwable) {}
    }

    // 2.99.4: سطر كل دقيقة في السجل (لو فيه حركة) — عدّاد tun2socks جنب اللي خرج فعلاً على بيانات الموبايل حسب أندرويد.
    // العدّاد بيعدّ اللي التطبيقات حطّته في النفق، ولو اتكوّم في مخزن جوه الموبايل بيبان أكبر من الحقيقي (problems.md #57)
    private var minuteAt = 0L
    private var minuteTx = 0L; private var minuteRx = 0L
    private var minuteMobTx = -1L; private var minuteMobRx = -1L

    private fun minuteLine(now: Long, tx: Long, rx: Long) {
        val mTx = android.net.TrafficStats.getMobileTxBytes()
        val mRx = android.net.TrafficStats.getMobileRxBytes()
        // أول مرة، أو العدّاد اتصفّر (اتصال جديد) ← نبدأ من هنا
        if (minuteAt == 0L || tx < minuteTx || rx < minuteRx) {
            minuteAt = now; minuteTx = tx; minuteRx = rx; minuteMobTx = mTx; minuteMobRx = mRx; return
        }
        if (now - minuteAt < 60_000) return
        val dTx = tx - minuteTx; val dRx = rx - minuteRx
        if (dTx + dRx >= 256 * 1024) {
            val cell = memNet.startsWith("cell")
            val real = if (cell && mTx >= 0 && mRx >= 0 && minuteMobTx >= 0 && mTx >= minuteMobTx && mRx >= minuteMobRx)
                "خرج فعلاً على بيانات الهاتف (حسب أندرويد، مع غلاف النفق): ↑ ${com.redteam.snitunnel.formatBytes(mTx - minuteMobTx)}" +
                    " ↓ ${com.redteam.snitunnel.formatBytes(mRx - minuteMobRx)}"
            else if (cell) "أندرويد لا يوفّر عدّاد بيانات الهاتف على هذا الجهاز" else "ليس على بيانات الهاتف"
            val lim = com.redteam.snitunnel.net.SpeedLimit.homeLine()
            // 2.99.7: سطور Xray «اتصال أغلقه التطبيق» مابقتش بتتكتب — عددها هنا بس
            val closes = com.redteam.snitunnel.net.XrayHyBridge.takeQuietCloses()
            AppLog.i(TAG, "آخر ${(now - minuteAt) / 1000} ثانية — عدّاد النفق: ↑ ${com.redteam.snitunnel.formatBytes(dTx)}" +
                " ↓ ${com.redteam.snitunnel.formatBytes(dRx)} · $real" + (if (lim.isNotEmpty()) " · $lim" else "") +
                (if (closes > 0) " · اتصالات أغلقتها التطبيقات (غير مسجّلة): $closes" else ""))
        }
        minuteAt = now; minuteTx = tx; minuteRx = rx; minuteMobTx = mTx; minuteMobRx = mRx
    }

    /**
     * إعادة المحاولة بانتظار متزايد: 2 → 4 → 8 ... لحد 30 ثانية.
     * بعد 3 محاولات فاشلة على نفس السيرفر (والبديل التلقائي مفعّل) بننتقل للسيرفر اللي بعده
     * في ترتيب الشبكة الحالية — بدل ما نفضل نخبط على طريق محجوب للأبد.
     * بيرجّع الإعداد اللي اتوصل بيه فعلاً (ممكن يكون بديل).
     */
    private fun reconnect(cfg0: TunnelConfig): TunnelConfig {
        var cfg = cfg0
        // 2.99.94 (#174): الجلستين بس. والمستخدم قفلها وهو متصل ← الطريقة المختارة
        if (dualOn()) {
            try { tunnelManager?.disconnect() } catch (_: Exception) {}
            tunnelManager = null
            connectDual()?.let { r ->
                if (!adopt(r.first)) return cfg
                keeperRoute(r.first, r.second)
                VpnStateHolder.updateStats { it.copy(connectedSinceMs = System.currentTimeMillis(), lastConnectMs = r.first.lastConnectMs) }
                setState(VpnStatus.CONNECTED, "متصل عبر ${connLabel(r.first, r.second)}")
                comboStarted()
                return r.second
            }
        }
        if (cfg.dual != null) com.redteam.snitunnel.profile.ProfileStore.get(this).active?.let { p ->
            cfg = buildCfg(com.redteam.snitunnel.net.RealitySni.pick(this, p, memNet)); memProfileId = p.id; pickedId = p.id; curCombo = p
        }
        // 2.99.54 «ثبّت» (#110): المثبّتة بس، من غير حد للمحاولات. رجّعها «تلقائي» وهو بيحاول ← نكمّل عادي تحت
        if (pinned() != null) {
            try { tunnelManager?.disconnect() } catch (_: Exception) {}
            tunnelManager = null
            val r = connectPinned()
            if (r != null) {
                if (!adopt(r.first)) return cfg
                keeperRoute(r.first, r.second)
                VpnStateHolder.updateStats { it.copy(connectedSinceMs = System.currentTimeMillis(), lastConnectMs = r.first.lastConnectMs) }
                setState(VpnStatus.CONNECTED, "متصل عبر ${connLabel(r.first, r.second)}" + viaNote())
                AppLog.i(TAG, "✔ رجع الاتصال على الطريقة المثبّتة (${r.first.lastConnectMs}ms)")
                comboStarted()
                return r.second
            }
            AppLog.i(TAG, "أُلغي التثبيت — أكمل الاتصال تلقائياً")
            com.redteam.snitunnel.VpnStateHolder.pinTry.value = com.redteam.snitunnel.PinTry()
            // المحاولات كانت على المثبّتة، و[cfg0] ممكن يكون إعداد طريقة قبلها
            com.redteam.snitunnel.profile.ProfileStore.get(this).get(memProfileId)?.let { p0 ->
                try { val v = com.redteam.snitunnel.net.RealitySni.pick(this, p0, memNet); cfg = buildCfg(v); curCombo = v } catch (_: Exception) {}
            }
        }
        var delayMs = 2000L
        var attempt = 0
        var failsHere = 0
        val hadTeam = cfg.team.isNotEmpty()
        val tried = mutableSetOf(memProfileId)
        // 2.99.56 (#113): أسرع طريق على الواي فاي وقع ← الاحتياطي السريع المحفوظ، قبل أي طريقة تانية
        val fastLost = mutableListOf<com.redteam.snitunnel.profile.ServerProfile>()
        val triedSni = mutableSetOf<String>()   // 2.99.22: أسماء Reality اللي فشلت في الإعادة دي
        if (cfg.team.isNotEmpty() && com.redteam.snitunnel.net.SpeedLimit.isActive()) cfg = cfg.copy(team = emptyList())   // حد السرعة اتفعّل: طريق واحد
        while (shouldRun) {
            // 2.99.59 (#120): من غير شبكة مفيش محاولات ولا فشل يتحسب، وأول ما ترجع نبدأ من الأول (وبالأربعة لو كنا عليهم)
            val cut = !hasNet() || !lineOk()
            if (cut || netChanged || netBack) {
                if (cut) { tunnelManager?.disconnect(); tunnelManager = null }
                if (!awaitNet()) return cfg
                if (netChanged) Thread.sleep(1000)
                val moved = netChanged; netChanged = false; netBack = false
                val (net, label) = com.redteam.snitunnel.NetworkMemory.current(this)
                if (moved && net != memNet && net != "none") { AppLog.w(TAG, "تغيّرت الشبكة → $label"); cfg = moveTo(net, label, cfg) }
                else if (hadTeam && cfg.team.isEmpty() && pinned() == null) teamCfg()?.let { cfg = it }
                attempt = 0; failsHere = 0; delayMs = 2000L; tried.clear(); tried += memProfileId; fastLost.clear(); triedSni.clear()
                setState(VpnStatus.CONNECTING, "جاري إعادة الاتصال...")
            }
            attempt++
            try {
                tunnelManager?.disconnect()
                tunnelManager = null
                AppLog.i(TAG, "إعادة اتصال — محاولة $attempt")
                val mgr = newManager()
                mgr.connect(cfg)
                if (!adopt(mgr)) return cfg
                keeperRoute(mgr, cfg)
                if (memProfileId.isNotBlank())
                    com.redteam.snitunnel.NetworkMemory.recordSuccess(this, memNet, memProfileId, mgr.lastConnectMs)
                curCombo?.takeIf { com.redteam.snitunnel.net.RealitySni.isAuto(it) }?.let { com.redteam.snitunnel.net.RealitySni.ok(this, memNet, it.vSni, mgr.lastConnectMs) }
                if (fastLost.isNotEmpty() && wifiFast) com.redteam.snitunnel.net.WifiHunter.failed(this, memNet, fastLost, curCombo)
                VpnStateHolder.updateStats {
                    it.copy(connectedSinceMs = System.currentTimeMillis(), lastConnectMs = mgr.lastConnectMs)
                }
                setState(VpnStatus.CONNECTED, "متصل عبر ${connLabel(mgr, cfg)}" +
                    viaNote())
                AppLog.i(TAG, "✔ رجع الاتصال بعد $attempt محاولة (${mgr.lastConnectMs}ms)")
                comboStarted()
                return cfg
            } catch (e: Exception) {
                if (!shouldRun) return cfg
                AppLog.w(TAG, "محاولة إعادة الاتصال $attempt فشلت", e)
                recordFailure(e)
                if (netChanged || netBack || !hasNet() || !lineOk()) continue   // الشبكة وقعت في النص: مش ذنب الطريق
                if (memProfileId.isNotBlank()) com.redteam.snitunnel.NetworkMemory.recordFailure(this, memNet, memProfileId)
                // 2.99.57 (#114): الفريق كله مابيردّش مرتين ← طريق واحد زي الأول
                if (cfg.team.isNotEmpty()) {
                    if (attempt >= 2) { AppLog.w(TAG, "أسرع الطرق معاً لا تعود — أجرّب طريقاً واحداً"); cfg = cfg.copy(team = emptyList()) }
                    if (!pause(delayMs)) return cfg
                    continue
                }
                // 2.99.22: Reality تلقائي — الاسم فشل ← الاسم اللي بعده على طول (لحد 3 أسماء في الإعادة الواحدة)
                val rc = curCombo
                if (rc != null && com.redteam.snitunnel.net.RealitySni.isAuto(rc)) {
                    com.redteam.snitunnel.net.RealitySni.fail(this, memNet, rc.vSni)
                    triedSni += rc.vSni
                    val n = if (triedSni.size < 4) com.redteam.snitunnel.net.RealitySni.next(this, memNet, triedSni) else null
                    if (n != null) {
                        val v = rc.copy(vSni = n)
                        val c = try { buildCfg(v) } catch (_: Exception) { null }
                        if (c != null) {
                            AppLog.i(TAG, "Reality: ${rc.vSni} فشل — تجربة ${n}")
                            setState(VpnStatus.CONNECTING, "Reality · $n…")
                            cfg = c; curCombo = v
                            if (!pause(500L)) return cfg
                            continue
                        }
                    }
                }
                failsHere++
                if (wifiFast && failsHere >= 2 && fastLost.size < 4) {
                    curCombo?.let { fastLost += it }
                    val back = com.redteam.snitunnel.profile.ProfileStore.get(this).get(memProfileId)
                        ?.let { com.redteam.snitunnel.net.WifiHunter.forConnect(this, memNet, it) }.orEmpty().firstOrNull { it !in fastLost }
                    val c = back?.let { try { buildCfg(it) } catch (_: Exception) { null } }
                    if (back != null && c != null) {
                        AppLog.i(TAG, "أسرع طريق لا يعود — تجربة احتياطي سريع محفوظ: ${com.redteam.snitunnel.net.ComboLife.label(back)}")
                        setState(VpnStatus.CONNECTING, "تجربة طريق احتياطي سريع…")
                        cfg = c; curCombo = back; memProfileId = back.id; failsHere = 0; delayMs = 2000L
                        if (!pause(500L)) return cfg
                        continue
                    }
                }
                // 2.72 (#2): لطريقة مستكشف المسارات — التركيبة اللي فشلت 3 مرات ترتاح، والاتصال يتنقل لتركيبة تانية محفوظة
                // على نفس السيرفر (والـ VPN لسه شغّال) قبل ما نروح لسيرفر تاني
                if (failsHere >= 3) {
                    curCombo?.let { com.redteam.snitunnel.net.ComboLife.rest(this, memNet, it, "3 محاولات إعادة اتصال فشلت") }
                    val sw = comboSwitch(rested = true, why = "التركيبة لا تعود للعمل")
                    if (sw != null) {
                        cfg = sw; failsHere = 0; delayMs = 2000L
                        if (!pause(500L)) return cfg
                        continue
                    }
                }
                val next = if (failsHere >= 3) nextFallback(tried) else null
                if (next != null) {
                    val (p, c) = next
                    AppLog.w(TAG, "↪ فشلت 3 محاولات — ننتقل إلى ${p.name} (التالي في ترتيب هذه الشبكة)")
                    setState(VpnStatus.CONNECTING, "جارٍ تجربة ${p.name}… | تبديل تلقائي")
                    cfg = c; memProfileId = p.id; fallbackName = p.name; wifiFast = false; tried += p.id; curCombo = p
                    failsHere = 0; delayMs = 2000L; triedSni.clear()
                    if (!pause(1000L)) return cfg
                    continue
                }
                // 8 محاولات من غير ما يرجع ولا بديل نفع: مستكشف المسارات ياخد الدور (لو مفعّل وفيه طرق يقدر يجرّبها)
                if (attempt >= 8 && com.redteam.snitunnel.AppSettings(this).autoHunt &&
                    com.redteam.snitunnel.net.ConnectionHunter.serverKeyFor(this, memProfileId) != null) throw HuntHandoff()
                setState(VpnStatus.CONNECTING, "إعادة المحاولة بعد ${delayMs / 1000} ث... (${e.hint() ?: "فشل"})")
                if (!pause(delayMs)) return cfg
                delayMs = (delayMs * 2).coerceAtMost(30000L)
            }
        }
        return cfg
    }

    // ───────────── 2.72: عمر التركيبات، النقل من غير قفل الـ VPN، والاحتياطي ─────────────

    private fun isHunterProfile(id: String) =
        com.redteam.snitunnel.profile.ProfileStore.get(this).get(id)?.name?.startsWith(com.redteam.snitunnel.net.ConnectionHunter.HUNTER_PREFIX) == true

    /** الاتصال وصل (أول مرة أو بعد إعادة) — نبدأ نعدّ عمر التركيبة */
    private fun comboStarted() {
        learnLine()
        if (Build.VERSION.SDK_INT >= 29) runCatching { com.redteam.snitunnel.AppHealth.saveAlwaysOn(this, isAlwaysOn, isLockdownEnabled) }
        // 2.99.57: الفريق كذا طريق — نجاحه وعمره مش بتوع تركيبة واحدة
        if (tunnelManager?.usesMany == true) { comboSince = 0; com.redteam.snitunnel.net.ComboLife.resetLive(); return }
        val p = curCombo ?: com.redteam.snitunnel.profile.ProfileStore.get(this).get(memProfileId)?.also { curCombo = it } ?: return
        comboSince = System.currentTimeMillis(); showWay()
        // 2.89: الـ VPN اتصل عبر Cloudflare ← حكم مستكشف المسارات «Cloudflare مغلق» على الشبكة دي بيتشال فوراً
        if (com.redteam.snitunnel.net.ConnectionHunter.isCfRoute(p)) runCatching { com.redteam.snitunnel.net.ConnectionHunter.cfWorks(this, memNet) }
        val life = com.redteam.snitunnel.net.ComboLife.stat(this, memNet, p).lifeMs
        com.redteam.snitunnel.net.ComboLife.update { it.copy(current = com.redteam.snitunnel.net.ComboLife.label(p), since = comboSince, lifeMs = life,
            standby = com.redteam.snitunnel.net.ComboLife.standby(this, memNet)?.takeIf { s -> s.sig != com.redteam.snitunnel.net.ComboLife.sig(p) }) }
        // يُجهَّز الاحتياطي بعد أن يثبت الاتصال دقيقتين (زي أدوات ما بعد النجاح)
        standbyNextAt = maxOf(standbyNextAt, comboSince + 120_000)
    }

    /** 2.74: الطريقة ثبتت دقيقتين → تتسجل في «الطرق المجرَّبة» (مرة لكل جلسة) */
    @Volatile private var triedFor: Long = 0
    private fun maybeRecordTried() {
        if (VpnStateHolder.status.value != VpnStatus.CONNECTED) return
        val p = curCombo ?: return
        val since = comboSince
        if (since <= 0 || since == triedFor || System.currentTimeMillis() - since < com.redteam.snitunnel.net.TriedMethods.STABLE_MS) return
        triedFor = since
        runCatching {
            val label = com.redteam.snitunnel.NetworkMemory.current(this).second
            com.redteam.snitunnel.net.TriedMethods.record(this, p, memNet, label)
        }
    }

    /**
     * 2.80: التركيبة الحالية عمرها قصير ومعروف (انقطعت مرتين على الأقل في آخر 24 ساعة، والعمر المعتاد بين 20 ثانية و10 دقايق)
     * وعدّى 75% منه — نجدّد قبل ما تقع. مرة كل 15 ثانية بالكتير.
     */
    @Volatile private var lastRotateAt = 0L
    /** 2.99.92 (#172): كام تجديد مبكر ورا بعض لكل تركيبة من غير انقطاع حقيقي */
    private val rotateStreak = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private fun rotateDue(): Boolean {
        if (VpnStateHolder.status.value != VpnStatus.CONNECTED) return false
        val p = curCombo ?: return false
        val since = comboSince
        if (since <= 0) return false
        val now = System.currentTimeMillis()
        if (now - lastRotateAt < 15_000) return false
        val st = com.redteam.snitunnel.net.ComboLife.stat(this, memNet, p)
        val life = st.lifeMs
        if (st.sessions.size < 2 || st.drops.size < 2 || life < 20_000 || life > 10 * 60_000L) return false
        if (now - since < life * 3 / 4) return false
        // 2.99.92 (#172): 3 تجديدات ورا بعض والتركيبة ماوقعتش ولا مرة ← العمر المعروف غلط؛ نبطّل نجدّدها لحد ما تقع فعلاً
        val key = com.redteam.snitunnel.net.ComboLife.sig(p)
        if ((rotateStreak[key] ?: 0) >= 3) return false
        rotateStreak[key] = (rotateStreak[key] ?: 0) + 1
        if (rotateStreak[key] == 3) AppLog.i(TAG, "${com.redteam.snitunnel.net.ComboLife.label(p)}: جُدّدت 3 مرات ولم تنقطع — توقّف التجديد المبكر لها حتى تنقطع فعلاً")
        lastRotateAt = now
        AppLog.i(TAG, "${com.redteam.snitunnel.net.ComboLife.label(p)} تنقطع عادةً بعد ~${life / 1000} ثانية، ومرّ ${(now - since) / 1000} ثانية — تجديد قبل الانقطاع")
        return true
    }

    /** الجلسة خلصت — بيرجّع true لو التركيبة دخلت راحة (فصلت مرتين في نص ساعة) */
    private fun endCombo(dropped: Boolean, record: Boolean = true): Boolean {
        val p = curCombo ?: return false
        if (dropped) rotateStreak.remove(com.redteam.snitunnel.net.ComboLife.sig(p))   // وقعت فعلاً: التجديد المبكر يرجع يشتغل
        val since = comboSince; comboSince = 0
        if (since <= 0 || !record) return false   // 2.99.20: record=false ← انقطاع بسبب النوم، مابنسجّلش الجلسة خالص
        return com.redteam.snitunnel.net.ComboLife.session(this, memNet, p, System.currentTimeMillis() - since, dropped)
    }

    /**
     * #2 و#3: لو في احتياطي جاهز (اتجرّب ونجح من أقل من 10 دقايق) بننقل عليه على طول.
     * لو مفيش، وكانت التركيبة دخلت راحة ([rested])، بننقل لأطول تركيبة عمراً مش مرتاحة.
     * بس لطرق مستكشف المسارات (هي اللي ليها تركيبات محفوظة). الـ TUN مابيتقفلش — reconnect بيغيّر المحرّك بس.
     * بيرجّع الإعداد الجديد، أو null لو هنفضل على نفس التركيبة.
     */
    private fun comboSwitch(rested: Boolean, why: String): TunnelConfig? {
        if (pinned() != null) return null   // 2.99.54 (#110)
        val cur = curCombo ?: return null
        val store = com.redteam.snitunnel.profile.ProfileStore.get(this)
        val active = store.get(memProfileId) ?: return null
        // 2.75.1: طريقة من «الطرق المجرَّبة» — لو اتقفلت، ننقل لنسخة تانية من نفس الطريق (تمويه أو عنوان تاني)
        if (active.name.startsWith(com.redteam.snitunnel.net.TriedMethods.PREFIX)) {
            if (!rested) return null
            val now0 = System.currentTimeMillis()
            val alt = com.redteam.snitunnel.net.TriedMethods.variants(this, cur, memNet)
                .firstOrNull { !com.redteam.snitunnel.net.ComboLife.stat(this, memNet, it).resting(now0) } ?: run {
                    AppLog.w(TAG, "لا توجد نسخة أخرى من الطريق نفسه على هذه الشبكة — سنعيد المحاولة عليها"); return null
                }
            val np = alt.copy(id = active.id, name = active.name, credId = active.credId.ifBlank { alt.credId },
                backupAddresses = if (alt.protocol.isXray) active.backupAddresses.lines().map { it.trim() }
                    .filter { it.isNotBlank() && it != alt.vServer.trim() }.joinToString("\n") else alt.backupAddresses)
            val cfg = try { buildCfg(np) } catch (e: Exception) { AppLog.w(TAG, "تعذّر تجهيز ${com.redteam.snitunnel.net.ComboLife.label(np)}", e); return null }
            store.upsert(np)
            curCombo = np
            val line = "$why — انتقلت إلى نسخة أخرى: ${com.redteam.snitunnel.net.ComboLife.variantLabel(np).ifBlank { com.redteam.snitunnel.net.ComboLife.label(np) }} دون أن يُغلق VPN"
            AppLog.w(TAG, "↪ $line")
            com.redteam.snitunnel.net.ComboLife.update { it.copy(lastSwitch = line, current = com.redteam.snitunnel.net.ComboLife.label(np), since = 0) }
            setState(VpnStatus.CONNECTING, "بنقل لـ ${com.redteam.snitunnel.net.ComboLife.label(np)}… (الـ VPN يعمل)")
            return cfg
        }
        if (!isHunterProfile(active.id)) return null
        val now = System.currentTimeMillis()
        val curSig = com.redteam.snitunnel.net.ComboLife.sig(cur)
        val sb = com.redteam.snitunnel.net.ComboLife.standby(this, memNet)?.takeIf { it.ready(now) && it.sig != curSig }
        val sbProfile = sb?.profile()?.takeIf { !com.redteam.snitunnel.net.ComboLife.stat(this, memNet, it).resting(now) }
        val next = sbProfile ?: if (!rested) null else
            com.redteam.snitunnel.net.ComboLife.rank(this, memNet, com.redteam.snitunnel.net.ConnectionHunter.combos(this, memNet, active.credId)
                .filter { com.redteam.snitunnel.net.ComboLife.sig(it) != curSig })
                .firstOrNull { !com.redteam.snitunnel.net.ComboLife.stat(this, memNet, it).resting(now) }
        if (next == null) {
            if (rested) AppLog.w(TAG, "التركيبة موقوفة مؤقتاً ولا توجد تركيبة أخرى محفوظة على هذه الشبكة — سنعيد المحاولة عليها")
            return null
        }
        // نفس هوية طريقة مستكشف المسارات (الاسم والـ id والسيرفر) بإعداد التركيبة الجديدة — والعناوين الاحتياطي لو مالهاش
        val np = next.copy(id = active.id, name = active.name, credId = active.credId,
            backupAddresses = if (next.protocol.isXray && next.backupAddresses.isBlank())
                active.backupAddresses.lines().map { it.trim() }.filter { it.isNotBlank() && it != next.vServer.trim() }.joinToString("\n")
            else next.backupAddresses)
        val cfg = try { buildCfg(np) } catch (e: Exception) { AppLog.w(TAG, "تعذّر تجهيز ${ com.redteam.snitunnel.net.ComboLife.label(np) }", e); return null }
        store.upsert(np)
        curCombo = np
        if (sb != null) { com.redteam.snitunnel.net.ComboLife.clearStandby(this, memNet); standbyNextAt = 0 }
        val line = (if (sb != null) "$why — الاحتياطي جاهز" else "$why مرتين خلال نصف ساعة — تُوقَف التركيبة مؤقتاً") +
            ": نقلت لـ ${ com.redteam.snitunnel.net.ComboLife.label(np) } دون أن يُغلق VPN"
        AppLog.w(TAG, "↪ $line")
        com.redteam.snitunnel.net.ComboLife.update { it.copy(lastSwitch = line, current = com.redteam.snitunnel.net.ComboLife.label(np), since = 0, lifeMs = com.redteam.snitunnel.net.ComboLife.stat(this, memNet, np).lifeMs) }
        setState(VpnStatus.CONNECTING, "بنقل لـ ${ com.redteam.snitunnel.net.ComboLife.label(np) }… (الـ VPN يعمل)")
        return cfg
    }

    /**
     * #3: الاحتياطي — وانت متصل بطريقة مستكشف المسارات، تركيبة تانية محفوظة بتتجرّب في الخلفية (اختبار كامل عبرها، ~60 كيلو):
     * كل 5 دقايق في أول نص ساعة من الجلسة، وبعدين كل 15 دقيقة. لو فشلت، اللي بعدها بعد دقيقة.
     * التطبيق مستثنى من الـ VPN، فالاختبار بيطلع على الشبكة مباشرة ومابيلمسش الاتصال الشغّال.
     */
    private fun maybeStandby() {
        if (standbyBusy || !shouldRun || pinned() != null) return
        // 2.99.20 (problems.md #70): تجربة الاحتياطي والشاشة شغّالة بس — والشاشة مقفولة بتصرف داتا وبطارية وبتزاحم الاتصال
        if (getSystemService(android.os.PowerManager::class.java)?.isInteractive == false) return
        if (VpnStateHolder.status.value != VpnStatus.CONNECTED) return
        val cur = curCombo ?: return
        val since = comboSince
        val now = System.currentTimeMillis()
        if (since <= 0 || now < standbyNextAt) return
        val store = com.redteam.snitunnel.profile.ProfileStore.get(this)
        val active = store.get(memProfileId) ?: return
        if (!isHunterProfile(active.id)) return
        val net = memNet
        val curSig = com.redteam.snitunnel.net.ComboLife.sig(cur)
        standbySkip.entries.removeIf { it.value < now }
        val cand = com.redteam.snitunnel.net.ComboLife.rank(this, net, com.redteam.snitunnel.net.ConnectionHunter.combos(this, net, active.credId)
            .filter { com.redteam.snitunnel.net.ComboLife.sig(it) != curSig && com.redteam.snitunnel.net.ComboLife.sig(it) !in standbySkip.keys })
            .firstOrNull { !com.redteam.snitunnel.net.ComboLife.stat(this, net, it).resting(now) }
        if (cand == null) {
            com.redteam.snitunnel.net.ComboLife.update { it.copy(standbyNote = "لا توجد تركيبة أخرى محفوظة على هذه الشبكة بعد — يحفظ مستكشف المسارات احتياطياً حين يجد أكثر من واحدة") }
            standbyNextAt = now + 10 * 60_000
            return
        }
        standbyBusy = true
        com.redteam.snitunnel.net.ComboLife.update { it.copy(standbyNote = "جارٍ تجربة الاحتياطي: ${ com.redteam.snitunnel.net.ComboLife.label(cand) }…") }
        thread(name = "standby", isDaemon = true) {
            var ok = false
            try {
                com.redteam.snitunnel.net.ServerTester.appContext = applicationContext
                com.redteam.snitunnel.net.ServerTester.nativeLibDir = applicationInfo.nativeLibraryDir
                val test = cand.copy(id = active.id, name = active.name, credId = active.credId)
                val r = kotlinx.coroutines.runBlocking { com.redteam.snitunnel.net.ServerTester.test(test) }
                if (!shouldRun || memNet != net) return@thread
                ok = r.ok
                com.redteam.snitunnel.net.ComboLife.setStandby(this, net, cand, r.ok, r.totalMs, if (r.ok) "" else r.summary)
                com.redteam.snitunnel.DataPlan.add(this, 60_000, net.startsWith("cell"))
                if (r.ok) AppLog.i(TAG, "احتياطي جاهز: ${ com.redteam.snitunnel.net.ComboLife.label(cand) } (${r.totalMs}ms)")
                else {
                    standbySkip[com.redteam.snitunnel.net.ComboLife.sig(cand)] = System.currentTimeMillis() + 30 * 60_000
                    AppLog.i(TAG, "الاحتياطي ${ com.redteam.snitunnel.net.ComboLife.label(cand) } فشل (${r.summary}) — سأجرّب الذي يليه")
                }
            } catch (e: Exception) {
                AppLog.w(TAG, "تجربة الاحتياطي انقطعت", e)
            } finally {
                com.redteam.snitunnel.net.ComboLife.update { it.copy(standbyNote = "") }
                val t = System.currentTimeMillis()
                val age = if (comboSince > 0) t - comboSince else 0
                standbyNextAt = t + when { !ok -> 60_000L; age < 30 * 60_000 -> 5 * 60_000L; else -> 15 * 60_000L }
                standbyBusy = false
            }
        }
    }

    /** السيرفر اللي بعده في ترتيب الشبكة الحالية (الأنجح الأول) — بيلف من الأول لو جرّبنا الكل */
    /** 2.99.22: ترتيب الطرق — 0 Reality · 1 Hysteria2 · 2 AmneziaWG · 3 عبر Cloudflare · 9 الباقي */
    /**
     * 2.99.40 (problems.md #90): «خطة الساعة». لو [chosen] Hysteria2/AmneziaWG، وفي الساعة دي على الشبكة دي طرق UDP
     * فشلت 3 مرات على الأقل ونجاحها ≤ 20% ([com.redteam.snitunnel.net.RouteMath.udpBadAtHour])، بيرجّع أحسن طريقة TCP نجحت
     * في نفس الساعة (نسبتها ≥ 50%) — غير كده null والترتيب زي ما هو.
     */
    private fun hourPlan(chosen: ServerProfile, net: String, store: com.redteam.snitunnel.profile.ProfileStore): ServerProfile? {
        if (!(chosen.protocol.isHysteria || chosen.protocol.isAwg)) return null
        val h = com.redteam.snitunnel.NetDiary.hourNow()
        val grid = runCatching { com.redteam.snitunnel.NetDiary.grid(this, net) }.getOrNull() ?: return null
        val profs = store.profiles.value.filter { it.protocol.implemented }
        val cells = profs.mapNotNull { p ->
            grid[p.id]?.getOrNull(h)?.let { c ->
                com.redteam.snitunnel.net.RouteMath.HourCell(p.id, p.protocol.isHysteria || p.protocol.isAwg, c.ok, c.fail)
            }
        }
        if (!com.redteam.snitunnel.net.RouteMath.udpBadAtHour(cells)) return null
        val alive = cells.filter { !com.redteam.snitunnel.NetworkMemory.isDead(this, it.id, net) }
        val id = com.redteam.snitunnel.net.RouteMath.bestTcpAtHour(alive) ?: run {
            AppLog.i(TAG, "خطة الساعة: UDP عادةً محجوب الساعة ${"%02d".format(h)} على هذه الشبكة، ولا توجد طريقة TCP نجحت في هذه الساعة — الترتيب كما هو")
            return null
        }
        val p = store.get(id) ?: return null
        AppLog.i(TAG, "خطة الساعة: UDP عادةً محجوب الساعة ${"%02d".format(h)} على هذه الشبكة — نبدأ بـ ${p.name} ثم ${chosen.name}")
        return p
    }

    /**
     * 2.99.40 (problems.md #90): يشيل الطرق اللي «لا تعمل هنا» على الشبكة دي من البدائل (وبيكتب مرة في السجل).
     * لو كلهم ميتين بيرجّع القايمة زي ما هي — أحسن من مفيش بديل خالص.
     */
    private val deadLogged = java.util.Collections.synchronizedSet(HashSet<String>())
    private fun skipDead(ids: List<String>, net: String): List<String> {
        val dead = ids.filter { com.redteam.snitunnel.NetworkMemory.isDead(this, it, net) }.toSet()
        if (dead.isEmpty() || dead.size == ids.size) return ids
        val store = com.redteam.snitunnel.profile.ProfileStore.get(this)
        val fresh = dead.filter { deadLogged.add("$net|$it") }
        if (fresh.isNotEmpty()) AppLog.i(TAG, "تُتخطّى كبديل (لم تنجح قط على هذه الشبكة وفشلت مرتين أو أكثر — تُجرَّب ثانيةً بعد " +
            "${com.redteam.snitunnel.net.RouteMath.DEAD_DAYS} أيام): " + fresh.mapNotNull { store.get(it)?.name }.joinToString("، "))
        return ids.filter { it !in dead }
    }

    private fun routeRank(p: ServerProfile): Int = when {
        com.redteam.snitunnel.net.RealitySni.isReality(p) -> 0
        p.protocol.isHysteria -> 1
        p.protocol.isAwg -> 2
        runCatching { com.redteam.snitunnel.net.ConnectionHunter.isCfRoute(p) }.getOrDefault(false) -> 3
        else -> 9
    }

    private fun routeName(p: ServerProfile) = when (routeRank(p)) {
        0 -> "Reality"; 1 -> "Hysteria2"; 2 -> "AmneziaWG"; 3 -> "عبر Cloudflare"; else -> p.protocol.label
    }

    /** السطر تحت زرار الاتصال: «Reality · s.ytimg.com» لـ Reality، وإلا زي قبل كده */
    private fun connLabel(mgr: TunnelManager, cfg: TunnelConfig): String =
        if (mgr.usesMany) mgr.activeSni.orEmpty() else curCombo?.takeIf { com.redteam.snitunnel.net.RealitySni.isReality(it) }?.let { "Reality · ${it.vSni}" }
            ?: mgr.activeSni ?: cfg.sniList.firstOrNull() ?: ""

    private fun nextFallback(tried: MutableSet<String>): Pair<ServerProfile, TunnelConfig>? {
        if (!com.redteam.snitunnel.AppSettings(this).autoFallback) return null
        val store = com.redteam.snitunnel.profile.ProfileStore.get(this)
        val ids = skipDead(store.profiles.value.filter { it.protocol.implemented }.map { it.id }, memNet)
        if (ids.size < 2) return null
        var ranked = com.redteam.snitunnel.NetworkMemory.rank(this, ids, memNet).filter { it !in tried }
        if (ranked.isEmpty()) {
            tried.clear(); tried += memProfileId
            ranked = com.redteam.snitunnel.NetworkMemory.rank(this, ids, memNet).filter { it != memProfileId }
        }
        // 2.99.22: نفس ترتيب الطرق (Reality ← Hysteria2 ← AmneziaWG ← Cloudflare ← الباقي)، وReality باسم الشبكة دي
        // 2.99.53 (#108): واللي المحقّق متوقّع حجبه بعد الباقي
        for (p0 in ranked.mapNotNull { store.get(it) }.sortedWith(compareBy({ com.redteam.snitunnel.net.ConnectionHunter.expected(this, memNet, it) }, { routeRank(it) }))) {
            val p = com.redteam.snitunnel.net.RealitySni.pick(this, p0, memNet)
            val c = try { buildCfg(p) } catch (e: Exception) { AppLog.w(TAG, "تعذّر تجهيز ${p.name}", e); tried += p.id; continue }
            return p to c
        }
        return null
    }

    /** 2.99.5: مكان ملف جدول الأسماء الوهمية لـ hev (بيقراه من البيئة وقت التشغيل) + سطر في السجل بعدد المحفوظ */
    private fun useMapDnsFile() {
        try {
            val f = File(filesDir, "mapdns.txt")
            android.system.Os.setenv("SNITUNNEL_MAPDNS_FILE", f.absolutePath, true)
            val n = if (f.exists()) f.useLines { it.count() } else 0
            AppLog.i(TAG, "جدول الأسماء الوهمية: $n اسم محفوظ من الجلسات السابقة")
        } catch (e: Exception) {
            AppLog.w(TAG, "تعذّر تجهيز ملف جدول الأسماء الوهمية: ${e.message}")
        }
    }

    private fun writeTproxyConfig(socksPort: Int, udpgw: Boolean, mapDns: Boolean): String {
        com.redteam.snitunnel.net.TunnelShare.socksPort = socksPort   // 2.99.62: المشاركة بتمشي ورا hev
        // udpgw: SOCKS5 UDP ASSOCIATE عادي → UdpgwSocks5Server → badvpn-udpgw على السيرفر
        // غير كده: UDP-in-TCP لـ hev-socks5-server على السيرفر
        val udpMode = if (udpgw) "udp" else "tcp"
        val mapdns = if (!mapDns) "" else """
            mapdns:
              address: $MAPDNS_ADDR
              port: 53
              network: 100.64.0.0
              netmask: 255.192.0.0
              cache-size: 10000"""
        val yaml = ("""
            tunnel:
              mtu: $mtu
            socks5:
              address: 127.0.0.1
              port: $socksPort
              udp: '$udpMode'""" + mapdns + """
            misc:
              task-stack-size: 20480
              log-level: warn
        """).trimIndent()
        val f = File(filesDir, "tproxy.yml")
        f.writeText(yaml)
        return f.absolutePath
    }

    // ---------- 2.99.20: منع نوم الهاتف (اختياري) ----------
    private fun acquireWakeLock() {
        if (!com.redteam.snitunnel.AppSettings(this).keepAwake || wakeLock != null) return
        try {
            val pm = getSystemService(android.os.PowerManager::class.java) ?: return
            wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SniTunnel:tunnel").apply {
                setReferenceCounted(false); acquire()
            }
            AppLog.i(TAG, "منع نوم الهاتف مفعّل — يبقى المعالج يعمل طوال الاتصال (استهلاك بطارية أعلى)")
        } catch (e: Exception) { AppLog.w(TAG, "تعذّر منع نوم الهاتف", e) }
    }

    private fun releaseWakeLock() {
        val w = wakeLock ?: return
        wakeLock = null
        try { if (w.isHeld) w.release() } catch (_: Exception) {}
    }

    // ---------- تسجيل تغيّرات الشبكة الأصلية (واي فاي/بيانات) لتفسير الانقطاعات ----------
    private fun registerNetworkLogger() {
        if (netCallback != null) return
        try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()   // الافتراضي بيستبعد شبكات الـ VPN، فبنشوف الشبكات الحقيقية بس
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    AppLog.i("Net", "شبكة متاحة: ${describeNet(cm, network)}")
                    checkNetKey()
                }
                override fun onLost(network: Network) {
                    AppLog.w("Net", "فُقدت الشبكة: ${describeNet(cm, network)}")
                    checkNetKey()
                }
            }
            cm.registerNetworkCallback(req, cb)
            netCallback = cb
        } catch (e: Exception) {
            AppLog.w("Net", "تعذّر تسجيل مراقب الشبكة", e)
        }
    }

    /** الشبكة المفضّلة (واي فاي قبل الداتا) اتغيرت فعلاً؟ — مش أي شبكة ظهرت في الخلفية، ومش نفس الشبكة غابت ورجعت ([netBack]) */
    @Synchronized private fun checkNetKey() {
        val k = com.redteam.snitunnel.NetworkMemory.current(this).first
        val prev = netKey; val real = lastNet
        netKey = k
        if (k == "none") return
        lastNet = k
        when {
            real == null -> Unit
            real == k -> if (prev == "none") { AppLog.i("Net", "رجعت الشبكة نفسها: $k"); netBack = true }
            // نفس الواي فاي واسمه كان مخفي (الشاشة كانت مقفولة) — مش شبكة جديدة
            real == "wifi" && k.startsWith("wifi:") && prev == real -> { if (memNet == real) memNet = k; AppLog.i("Net", "اسم الشبكة: $k") }
            else -> { AppLog.i("Net", "الشبكة الأساسية: $real → $k"); netChanged = true }
        }
    }

    // ---------- 2.99.59 (problems.md #120): «الاتصال ما يموتش» ----------
    private var netAskAt = 0L
    /** فيه شبكة أصلاً؟ ([netKey] من أندرويد أول بأول؛ ولو «مفيش» بنتأكد كل ثانيتين، ممكن الإشارة تكون فاتتنا) */
    private fun hasNet(): Boolean {
        val k = netKey
        if (k != null && k != "none") return true
        val t = android.os.SystemClock.uptimeMillis()
        if (k == null || t - netAskAt > 2_000) { netAskAt = t; checkNetKey() }
        return netKey != "none"
    }

    /** الإنترنت شغّال على الواي فاي من غير النفق؟ بيانات الجوال (ممكن من غير باقة) أو واي فاي عمره ما رد مباشرة ← مانعرفش، يبقى آه */
    private fun lineOk(): Boolean = lineSeen != memNet || com.redteam.snitunnel.net.Line.up()

    /** والاتصال شغّال: الواي فاي ده بيرد من غير النفق؟ عشان بعد كده نعرف نفرّق بين طريق اتقفل ونت اتقطع */
    private fun learnLine() {
        val net = memNet
        if (net.startsWith("wifi") && lineSeen != net) thread(name = "line", isDaemon = true) { if (com.redteam.snitunnel.net.Line.up()) lineSeen = net }
    }

    /** يستنى الشبكة (والإنترنت عليها) ترجع. مابيحاولش ولا بيظلم طريق. false = المستخدم وقف */
    private fun awaitNet(stop: () -> Boolean = { false }): Boolean {
        var said = ""; var gap = 1_000L
        while (shouldRun && !stop()) {
            val net = hasNet()
            if (net && (netChanged || lineOk())) {   // شبكة تانية: اللي نادانا هيختار طريقها
                if (said.isNotEmpty()) { AppLog.i(TAG, "رجعت الشبكة — أكمل"); Thread.sleep(500) }
                return true
            }
            val msg = (if (net) NO_LINE else "لا توجد شبكة") + " — يعود الاتصال وحده"
            if (msg != said) { said = msg; AppLog.w(TAG, msg); setState(VpnStatus.CONNECTING, msg) }
            updateNotification()
            // مفيش شبكة: ننتبه أول ما ترجع. الراوتر من غير إنترنت: نسأل كل شوية
            val end = android.os.SystemClock.uptimeMillis() + if (net) gap.also { gap = (gap * 2).coerceAtMost(15_000L) } else 1_000L
            do Thread.sleep(250) while (shouldRun && !stop() && !netBack && !(netChanged && hasNet()) && android.os.SystemClock.uptimeMillis() < end)
            if (netBack) { netBack = false; gap = 1_000L }
        }
        return shouldRun
    }

    /** انتظار بين المحاولات، بيخلص على طول لو الشبكة رجعت أو اتغيّرت. false = المستخدم وقف */
    private fun pause(ms: Long): Boolean {
        var left = ms
        while (left > 0 && shouldRun && !netChanged && !netBack) { Thread.sleep(minOf(left, 250L)); left -= 250 }
        return shouldRun
    }

    /** والاتصال بيرجع بعد نوم: المعالج مايقفش في النص (ربع دقيقة بالكتير، وبيتساب أول ما النفق يرد) */
    private var backLock: android.os.PowerManager.WakeLock? = null
    private fun stayUp(on: Boolean) {
        try {
            if (!on) { backLock?.let { if (it.isHeld) it.release() }; return }
            val w = backLock ?: (getSystemService(android.os.PowerManager::class.java) ?: return)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SniTunnel:back").also { it.setReferenceCounted(false); backLock = it }
            w.acquire(15_000L)
        } catch (_: Exception) {}
    }

    private val teamReturn = com.redteam.snitunnel.net.TeamReturn()
    @Volatile private var teamReady = false
    @Volatile private var teamAsking = false

    /** «أسرع 4 مع بعض» متاحة للشبكة دي وإحنا على طريق واحد؟ (اللي المستخدم داس عليه بعينه أو مستكشف المسارات بيجرّبه مابيتنقلش) */
    private fun teamHere(): List<com.redteam.snitunnel.net.TeamLane> {
        if (dualOn() || com.redteam.snitunnel.net.SpeedLimit.isActive()) return emptyList()
        val fixed = pinned()
        if (if (fixed != null) com.redteam.snitunnel.net.WifiHunter.variants(this, memNet, fixed).isEmpty() else startedBy == BY_USER || startedBy == BY_HUNTER) return emptyList()
        return com.redteam.snitunnel.net.WifiHunter.team(this, memNet)
    }

    /** إعداد الأربعة للشبكة دي، أو null */
    private fun teamCfg(): TunnelConfig? {
        val crew = teamHere(); val p = crew.firstOrNull()?.profile ?: return null
        return try { buildCfg(p).copy(team = crew).also { memProfileId = p.id; curCombo = p; wifiFast = true; fallbackName = null } } catch (_: Exception) { null }
    }

    /** نزلنا على طريق واحد؟ نتأكد في الخلفية إن طريقين من الأربعة على الأقل بيردّوا، وبعدها [superviseConnection] بينقل والخط هادي */
    private fun askTeam(now: Long) {
        val tm = tunnelManager ?: return
        if (!teamReturn.due(now, !tm.usesTeam) || teamAsking || teamReady) return
        val crew = teamHere().ifEmpty { return }
        teamAsking = true
        thread(name = "team-return", isDaemon = true) {
            try {
                com.redteam.snitunnel.net.ServerTester.appContext = applicationContext
                com.redteam.snitunnel.net.ServerTester.nativeLibDir = applicationInfo.nativeLibraryDir
                // AmneziaWG مايتجرّبش هنا: مفتاح واحد، ونسخة تانية منه بتقطع الشغّالة
                val up = crew.filter { !it.profile.protocol.isAwg }.take(3).count { shouldRun && kotlinx.coroutines.runBlocking { com.redteam.snitunnel.net.ServerTester.test(it.profile) }.ok }
                if (up >= 2 && tunnelManager === tm) { teamReady = true; AppLog.i(TAG, "الطرق السريعة ترد من جديد ($up) — أعود إليها حين يهدأ الخط") }
            } catch (e: Exception) { AppLog.w(TAG, "فحص الطرق السريعة", e) } finally { teamAsking = false }
        }
    }

    /** إعداد الطريق المناسب للشبكة [newNet] (نقلنا عليها دلوقتي). بيرجّع [cfg0] لو الحالي ينفع */
    private fun moveTo(newNet: String, label: String, cfg0: TunnelConfig): TunnelConfig {
        var activeCfg = cfg0
        memNet = newNet
        com.redteam.snitunnel.net.SpeedLimit.apply(this, newNet)
        teamReturn.reset(); teamReady = false
        val store = com.redteam.snitunnel.profile.ProfileStore.get(this)
        val wasFast = wifiFast
        if (wasFast && store.get(pickedId) != null) memProfileId = pickedId
        val cur = com.redteam.snitunnel.NetworkMemory.stat(this, memProfileId, newNet)
        // 2.99.54 (#110): مثبّتة ← نفس الطريقة على الشبكة الجديدة (reconnect بيبني إعدادها من جديد)
        val fixed = store.pinnedId.value != null
        val best = if (fixed) null else com.redteam.snitunnel.NetworkMemory.best(this, store.profiles.value.map { it.id }, newNet)
        // 2.99.52: رجعنا لواي فاي متقاس ← أسرع طريق فيه؛ سبناه ← الطريقة نفسها بإعدادها الأصلي (الاسم السريع هناك ممكن يكون مقفول هنا)
        val crew = if (startedBy == BY_USER || fixed) emptyList() else com.redteam.snitunnel.net.WifiHunter.team(this, newNet)
        val fast = crew.firstOrNull()?.profile
            ?: store.get(memProfileId)?.takeIf { startedBy != BY_USER && !fixed }?.let { com.redteam.snitunnel.net.WifiHunter.forConnect(this, newNet, it).firstOrNull() }
        wifiFast = fast != null
        if (fast != null) {
            try { activeCfg = buildCfg(fast).copy(team = crew); memProfileId = fast.id; fallbackName = null; curCombo = fast } catch (_: Exception) {}
        } else if (cur.ok == 0 && best != null && best != memProfileId) {
            store.get(best)?.let { bp ->
                try { val bpv = com.redteam.snitunnel.net.RealitySni.pick(this, bp, newNet)
                    activeCfg = buildCfg(bpv); memProfileId = bp.id; fallbackName = bp.name; curCombo = bpv
                    AppLog.i(TAG, "على $label سنستخدم ${bp.name} (الأنجح هنا)") } catch (_: Exception) {}
            }
        }
        else if (wasFast) store.get(memProfileId)?.let { p0 ->
            try { val v = com.redteam.snitunnel.net.RealitySni.pick(this, p0, newNet); activeCfg = buildCfg(v); curCombo = v } catch (_: Exception) {}
        }
        return activeCfg
    }

    /** 2.99.41 (#91): واي فاي ↔ بيانات وقوائم «خارج التمويه» مختلفة ← تتطبّق قايمة الشبكة الجديدة من غير قطع */
    private fun appsForNet() {
        val typeNow = if (memNet.startsWith("wifi")) "wifi" else "cell"
        val st2 = com.redteam.snitunnel.AppSettings(this)
        if (VpnStateHolder.status.value == VpnStatus.CONNECTED && tunType.isNotEmpty() && typeNow != tunType && st2.bypassApps(typeNow) != st2.bypassApps(tunType))
            reapplyApps("انتقال إلى ${if (typeNow == "wifi") "الواي فاي" else "بيانات الجوال"}")
    }

    private fun describeNet(cm: ConnectivityManager, n: Network): String {
        val caps = try { cm.getNetworkCapabilities(n) } catch (_: Exception) { null }
        val type = when {
            caps == null -> "غير معروف"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "بيانات الجوال"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "أخرى"
        }
        return "$type ($n)"
    }

    private fun unregisterNetworkLogger() {
        val cb = netCallback ?: return
        netCallback = null
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {}
    }

    /** يقفل tun2socks لو المكتبة بتقول إنها شغّالة (الحالة الحقيقية على مستوى العملية كلها) */
    private fun stopStaleTun2socks(where: String, force: Boolean = false) {
        try {
            val running = runCatching { TProxyService.TProxyIsRunning() }.getOrDefault(false)
            if (running || force) {
                if (running) AppLog.w(TAG, "كان tun2socks ما زال يعمل من جلسة قديمة ($where) — جارٍ إغلاقه")
                TProxyService.TProxyStopService()
            }
        } catch (_: Throwable) {}
        nativeRunning = false
    }

    @Synchronized
    private fun stopTunnel(keepErrorState: Boolean = false) {
        AppLog.i(TAG, "إيقاف النفق${if (keepErrorState) " (بسبب خطأ)" else ""}")
        wanted = false
        val w = worker
        worker = null; revived = false
        stayUp(false)
        if (w != null && w != Thread.currentThread()) w.interrupt()

        sampleTraffic()
        com.redteam.snitunnel.net.UploadPacer.stop()
        try {
            // نسأل المكتبة نفسها: العلامة nativeRunning بترجع false لو الخدمة اتعملت من جديد
            val running = nativeRunning || runCatching { TProxyService.TProxyIsRunning() }.getOrDefault(false)
            if (running) TProxyService.TProxyStopService()
            nativeRunning = false
        } catch (_: Throwable) {}
        try { tunFd?.close() } catch (_: Exception) {}
        tunFd = null
        com.redteam.snitunnel.net.TunnelShare.socksPort = 0; com.redteam.snitunnel.net.TunnelShare.stop()
        try { keeper?.stop() } catch (_: Exception) {}
        keeper = null
        keeperActive = false
        try { opening?.disconnect() } catch (_: Exception) {}
        opening = null
        try { tunnelManager?.disconnect() } catch (_: Exception) {}
        tunnelManager = null
        unregisterNetworkLogger()
        releaseWakeLock()
        endCombo(dropped = false)
        com.redteam.snitunnel.net.ComboLife.resetLive()
        val since = VpnStateHolder.stats.value.connectedSinceMs
        if (since > 0 && memProfileId.isNotBlank())
            com.redteam.snitunnel.NetworkMemory.addUptime(this, memNet, memProfileId, System.currentTimeMillis() - since)
        lastSampleAt = 0; lastTx = 0; lastRx = 0
        com.redteam.snitunnel.DataPlan.flush(this)
        VpnStateHolder.updateStats { it.copy(connectedSinceMs = 0, txRate = 0, rxRate = 0) }

        if (!keepErrorState) setState(VpnStatus.DISCONNECTED, "غير متصل")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        AppLog.w(TAG, "النظام سحب صلاحية الـ VPN (onRevoke) — غالباً عمل تطبيق VPN آخر")
        com.redteam.snitunnel.AppSettings(this).wasConnected = false
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        if (shouldRun || worker != null) stopTunnel()
        super.onDestroy()
    }

    private fun startForegroundSafe() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(NOTIF_CHANNEL, "VPN Tunnel", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notif = buildNotification("SNI Tunnel", "Connecting… | جارٍ الاتصال")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    /** 2.99.60: الطريق المتصل دلوقتي — للون الحرباء في الرئيسية وصفحة «طرقي» */
    private fun showWay() {
        val p = curCombo ?: memProfileId.takeIf { it.isNotBlank() }?.let { com.redteam.snitunnel.profile.ProfileStore.get(this).get(it) }
        VpnStateHolder.runningKey.value = if (VpnStateHolder.status.value == VpnStatus.CONNECTED && p != null) runCatching { com.redteam.snitunnel.net.MyWays.key(p) }.getOrDefault("") else ""
    }

    private fun setState(s: VpnStatus, msg: String) {
        if (Thread.currentThread() is Worker && !shouldRun) return   // عامل اتلغى: الشاشة بقت بتاعة اللي بعده
        VpnStateHolder.status.value = s
        VpnStateHolder.message.value = msg
        VpnStateHolder.runningId.value = if (s == VpnStatus.CONNECTED && !wifiFast) memProfileId else ""
        showWay()
        if (s != VpnStatus.CONNECTING) VpnStateHolder.pinTry.value = com.redteam.snitunnel.PinTry()
    }
}
