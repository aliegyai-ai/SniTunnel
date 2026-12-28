package com.redteam.snitunnel.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.MainActivity
import com.redteam.snitunnel.R
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.net.ConnectionHunter
import com.redteam.snitunnel.net.HuntNotice
import com.redteam.snitunnel.net.WifiHunter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 2.99.65 (problems.md #128، علي: «لماذا يجب أن أترك صفحة مستكشف المسارات مفتوحة أثناء البحث»): البحث بيكمّل والشاشة مقفولة أو وإنت في تطبيق تاني.
 *
 * البحث نفسه مكانه [WifiHunter] و[ConnectionHunter] زي ما هو. الخدمة دي بتعمل تلات حاجات بس طول ما واحد منهم شغّال: بتقول للنظام إن
 * فيه شغل (فمايجمّدش التطبيق)، وبتمنع المعالج ينام، وبتعرض التقدّم وزرار الإيقاف. البحث خلص؟ بتقفل لوحدها. **مابتبدأش بحث أبداً.**
 */
class HuntService : Service() {
    companion object {
        private const val TAG = "HuntService"
        const val ACTION_STOP = "com.redteam.snitunnel.HUNT_STOP"
        private const val LIVE = "hunt_live"
        private const val DONE = "hunt_done"
        private const val LIVE_ID = 4714
        private const val DONE_ID = 4713
        private const val STEP = 1000L
        /** القفل بيتجدّد طول ما البحث شغّال. لو أي حاجة علّقت، بيتفك لوحده */
        private const val LOCK_MS = 10 * 60_000L

        private val _refused = MutableStateFlow(false)
        /** النظام رفض الخدمة للبحث ده: الصفحة لازم تفضل مفتوحة زي قبل كده */
        val refused: StateFlow<Boolean> = _refused
        /** صفحة «مستكشف المسارات» قدّام المستخدم؟ ساعتها النتيجة قدّامه ومش محتاج إشعار */
        @Volatile var seen = false

        /** بيتنادى أول كل بحث. من الخلفية أندرويد ممكن يرفض: البحث بيكمّل زي قبل كده */
        fun follow(ctx: Context) {
            _refused.value = false
            runCatching {
                val i = Intent(ctx, HuntService::class.java)
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            }.onFailure { _refused.value = true; AppLog.w(TAG, "يعمل البحث دون خدمة في الخلفية: ${it.message}") }
        }

        /** إشعار النتيجة. الدوسة عليه بتفتح تاب «مستكشف المسارات» */
        fun announce(ctx: Context, wasWifi: Boolean) {
            if (seen) return
            val t = (if (wasWifi) HuntNotice.wifiDone(WifiHunter.state.value)
                else HuntNotice.cellDone(ConnectionHunter.state.value, VpnStateHolder.status.value == VpnStatus.CONNECTED)) ?: return
            runCatching { nm(ctx)?.notify(DONE_ID, builder(ctx, DONE).say(t).setAutoCancel(true).build()) }
        }

        fun tap(ctx: Context, code: Int): PendingIntent = PendingIntent.getActivity(ctx, code, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, "hunt")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)
        private fun builder(ctx: Context, channel: String): Notification.Builder {
            if (Build.VERSION.SDK_INT >= 26) nm(ctx)?.createNotificationChannel(
                if (channel == LIVE) NotificationChannel(LIVE, "تقدّم البحث", NotificationManager.IMPORTANCE_LOW)
                else NotificationChannel(DONE, "نتيجة البحث", NotificationManager.IMPORTANCE_DEFAULT))
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel) else @Suppress("DEPRECATION") Notification.Builder(ctx)
            return b.setSmallIcon(R.drawable.ic_tile).setContentIntent(tap(ctx, 14))
        }
        private fun Notification.Builder.say(t: HuntNotice.Text) = setContentTitle(t.title).setContentText(t.body).setStyle(Notification.BigTextStyle().bigText(t.body))
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    @Volatile private var lastId = 0
    private var shown: HuntNotice.Text? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        lastId = id
        // النظام بيستنى الإشعار خلال ثواني من كل نداء، حتى لو هنقفل على طول
        val up = runCatching {
            val n = live(text() ?: HuntNotice.Text("مستكشف المسارات يبحث", "جارٍ التجهيز…"))
            if (Build.VERSION.SDK_INT >= 34) startForeground(LIVE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(LIVE_ID, n)
        }.onFailure { AppLog.w(TAG, "رفض النظام خدمة البحث: ${it.message}") }.isSuccess
        if (i?.action == ACTION_STOP) { AppLog.i(TAG, "إيقاف البحث من الإشعار"); WifiHunter.stop(); ConnectionHunter.stop() }
        if (!up) { _refused.value = true; stopSelf(id); return START_NOT_STICKY }
        _refused.value = false
        if (job?.isActive != true) job = scope.launch { watch() }
        return START_NOT_STICKY
    }

    private fun text(): HuntNotice.Text? {
        val w = WifiHunter.state.value; val c = ConnectionHunter.state.value
        return if (w.running) HuntNotice.wifi(w) else if (c.running) HuntNotice.cell(c, System.currentTimeMillis()) else null
    }

    private suspend fun watch() {
        var wasWifi = true; var idle = 0; var lockAt = 0L
        while (true) {
            val t = text()
            if (t != null) {
                idle = 0; wasWifi = WifiHunter.state.value.running
                val now = System.currentTimeMillis()
                // مستني جولة بعد ربع ساعة؟ المعالج ينام براحته
                if (ConnectionHunter.state.value.waitUntil > now) { unlock(); lockAt = 0 } else if (now - lockAt > LOCK_MS / 4) { lock(); lockAt = now }
                if (t != shown) { shown = t; runCatching { nm(this)?.notify(LIVE_ID, live(t)) } }
            } else if (++idle >= 3) {   // مستكشف الواي فاي ممكن يسلّم للتاني: مانقفلش بينهم
                val id = lastId
                if (stopSelfResult(id)) { announce(this, wasWifi); com.redteam.snitunnel.net.WayPrune.afterSearch(this); return }   // 2.99.91 (#171)
            }
            delay(STEP)
        }
    }

    private fun live(t: HuntNotice.Text): Notification {
        val b = builder(this, LIVE).say(t).setOngoing(true).setOnlyAlertOnce(true)
        if (t.bar >= 0) b.setProgress(100, t.bar, false)
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (t.stop.isNotEmpty()) b.addAction(Notification.Action.Builder(null, t.stop, PendingIntent.getService(this, 15,
            Intent(this, HuntService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
        return b.build()
    }

    private fun lock() = runCatching {
        val c = cpu ?: getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SniTunnel:hunt").also { it.setReferenceCounted(false); cpu = it }
        c.acquire(LOCK_MS)
        // من أندرويد 14 القفل ده بيشتغل والشاشة منوّرة بس، فمالوش لازمة
        if (Build.VERSION.SDK_INT < 34 && wifi == null) @Suppress("DEPRECATION") {
            wifi = applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SniTunnel:hunt").also { it.setReferenceCounted(false); it.acquire() }
        }
    }.onFailure { AppLog.w(TAG, "تعذّر منع نوم الهاتف أثناء البحث: ${it.message}") }

    private fun unlock() {
        runCatching { cpu?.takeIf { it.isHeld }?.release() }
        runCatching { wifi?.takeIf { it.isHeld }?.release() }; wifi = null
    }

    override fun onDestroy() {
        _refused.value = text() != null   // اتقفلت والبحث لسه شغّال
        scope.cancel(); unlock()
        super.onDestroy()
    }
}
