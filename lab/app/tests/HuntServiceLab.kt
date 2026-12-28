import android.app.*
import android.content.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.vpn.HuntService
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/** الخدمة الحقيقية على أندرويد 14 (Robolectric): الإشعار والقفل والإيقاف والنتيجة. حالة البحث بتتحط بإيدينا */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [34], manifest = Config.NONE) @LooperMode(LooperMode.Mode.PAUSED)
class HuntServiceLab {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    @Suppress("UNCHECKED_CAST")
    private fun <X> flow(o: Any) = o.javaClass.getDeclaredField("_state").also { it.isAccessible = true }.get(o) as kotlinx.coroutines.flow.MutableStateFlow<X>
    private val w = flow<WifiHunter.State>(WifiHunter); private val c = flow<ConnectionHunter.State>(ConnectionHunter)
    private fun live() = nm.activeNotifications.firstOrNull { it.id == 4714 }?.notification
    private fun done() = nm.activeNotifications.firstOrNull { it.id == 4713 }?.notification
    private fun t(n: Notification?) = n?.extras?.let { "${it.getCharSequence("android.title")} | ${it.getCharSequence("android.text")} | ${it.getInt("android.progress")}/${it.getInt("android.progressMax")}" } + " | " + n?.actions?.joinToString { it.title }
    private fun until(what: String, ms: Long = 6000, f: () -> Boolean) { val e = System.currentTimeMillis() + ms; while (!f()) { if (System.currentTimeMillis() > e) fail("$what · ${t(live())} · ${t(done())}"); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(50) } }
    private fun held() = org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock()?.isHeld == true
    private fun svc(): org.robolectric.android.controller.ServiceController<HuntService> {
        HuntService.follow(app); val i = Shadows.shadowOf(app).nextStartedService; assertEquals(HuntService::class.java.name, i.component!!.className)
        return Robolectric.buildService(HuntService::class.java, i).create().startCommand(0, 1)
    }
    @Before fun reset() { w.value = WifiHunter.State(); c.value = ConnectionHunter.State(); HuntService.seen = false; nm.cancelAll() }

    @Test fun wifiFromStartToResult() {
        w.value = WifiHunter.State(running = true, depth = WifiHunter.Depth.DEEP, byAddr = true, status = "يبحث")
        val s = svc(); println("بداية: " + t(live()))
        assertNotNull(live()); until("قفل") { held() }
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, s.get().foregroundServiceType)
        w.value = w.value.copy(phase = WifiHunterRace.Phase.MORE, fresh = 12, tried = 30, sec = 300)
        until("تقدّم") { t(live()).contains("12 من 25") }; println("في النص: " + t(live()))
        // سلّم لمستكشف فودافون: الخدمة ماتقفلش
        w.value = w.value.copy(running = false); c.value = ConnectionHunter.State(running = true, ring = "مواقع", tried = 7)
        until("التسليم") { t(live()).contains("جُرّب 7") }; println("التاني: " + t(live())); assertFalse(Shadows.shadowOf(s.get()).isStoppedBySelf)
        c.value = c.value.copy(running = false, status = "انتهت كل المجموعات")
        until("النهاية") { Shadows.shadowOf(s.get()).isStoppedBySelf }; until("نتيجة") { done() != null }; println("نتيجة: " + t(done()))
        assertEquals("hunt", Shadows.shadowOf(done()!!.contentIntent).savedIntent.getStringExtra("open"))
        s.destroy(); assertFalse(held())
    }
    @Test fun stopButton() {
        w.value = WifiHunter.State(running = true, depth = WifiHunter.Depth.DEEP, byAddr = true)
        val s = svc(); val a = live()!!.actions.single(); val i = Shadows.shadowOf(a.actionIntent).savedIntent
        s.get().onStartCommand(i, 0, 2); assertFalse(w.value.running)
        until("وقف") { Shadows.shadowOf(s.get()).isStoppedBySelf }; Thread.sleep(300); assertNull(done()); s.destroy(); assertFalse(held())
    }
    @Test fun noResultNoticeWhenLooking() {
        HuntService.seen = true; c.value = ConnectionHunter.State(running = true); val s = svc(); println("فودافون: " + t(live()))
        c.value = c.value.copy(running = false, status = "انتهى"); until("وقف") { Shadows.shadowOf(s.get()).isStoppedBySelf }; Thread.sleep(300); assertNull(done()); s.destroy()
    }
    @Test fun waitingLetsThePhoneSleep() {
        c.value = ConnectionHunter.State(running = true); val s = svc(); until("قفل") { held() }
        c.value = c.value.copy(waitUntil = System.currentTimeMillis() + 900_000); until("يتفك") { !held() }; println("مستني: " + t(live()))
        c.value = c.value.copy(waitUntil = 0); until("يرجع") { held() }; s.destroy(); assertFalse(held())
    }
    @Test fun searchEndedBeforeServiceStarted() { val s = svc(); assertNotNull(live()); until("يقفل") { Shadows.shadowOf(s.get()).isStoppedBySelf }; s.destroy() }
    /** أندرويد رفض الخدمة (بداية من الخلفية): البحث مايقعش، والصفحة تعرف، والنتيجة بتتبعت برضه */
    @Test fun refusedByTheSystem() {
        val no = object : ContextWrapper(app) { override fun startForegroundService(i: Intent?): ComponentName? = throw ForegroundServiceStartNotAllowedException("bg") }
        HuntService.follow(no); assertTrue(HuntService.refused.value); assertNull(live())
        w.value = WifiHunter.State(at = 5, byAddr = true, verdict = WifiHunterMath.Verdict.DIRECT); HuntService.announce(app, true)
        println("رفض: " + t(done())); assertNotNull(done()); svc().destroy(); assertFalse(HuntService.refused.value)
    }
    /** الخدمة اتقفلت من برّه والبحث لسه شغّال */
    @Test fun killedWhileSearching() { w.value = WifiHunter.State(running = true); val s = svc(); assertFalse(HuntService.refused.value); s.destroy(); assertTrue(HuntService.refused.value) }
    /** بحثين ورا بعض: التاني ماياخدش قفلة الأول */
    @Test fun secondSearchKeepsItAlive() {
        w.value = WifiHunter.State(running = true); val s = svc(); w.value = w.value.copy(running = false); Thread.sleep(1500)
        w.value = WifiHunter.State(running = true, tried = 9); HuntService.follow(app); s.get().onStartCommand(Shadows.shadowOf(app).nextStartedService, 0, 2)
        Thread.sleep(4000); assertFalse(Shadows.shadowOf(s.get()).isStoppedBySelf); assertTrue(t(live()).contains("جُرّب 9")); s.destroy()
    }
}
