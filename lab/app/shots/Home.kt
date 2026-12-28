package shots
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*

/** 2.99.73: شاشة «اتصال» و«الإعدادات» من نفس القطع الحقيقية (HomePanels وSigControls) */
private val YT = LaneShow("يوتيوب", "Hysteria2", WayFamily.HY, "m.youtube.com:443", 0.0)

@Composable private fun Home(mood: ChameleonMood, title: String, sub: String, ink: androidx.compose.ui.graphics.Color, on: Boolean, g: NetGrade, pinned: Boolean, lanes: List<LaneShow> = listOf(YT)) =
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("SNI Tunnel", style = MaterialTheme.typography.headlineSmall)
        val sh = RoundedCornerShape(28.dp)
        Box(Modifier.fillMaxWidth().height(300.dp).clip(sh).border(2.dp, SigText, sh)) {
            ChameleonScene(mood, Modifier.fillMaxSize(), skin = if (on) WayFamily.HY.look().skin else ChameleonArt.KhakiSkin, focus = 0.40f)
            ConnectStrip(title, sub, ink, on, Modifier.align(Alignment.BottomCenter).padding(12.dp), clock = on)
        }
        NetLine("بيانات vodafone", g, if (on) SigLime else SigMuted, !on) {}
        NowCard(pinned, change = {}) { if (lanes.size == 1) NowWay(lanes[0]) else { Text("السرعة الآن", fontSize = 14.sp, color = SigMuted); LaneList(lanes, true) } }
        if (on) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("12.4 MB" to "↓ تنزيل", "1.8 MB" to "↑ رفع", "0" to "إعادة اتصال").forEach { (a, b) -> StatBox(a, b, Modifier.weight(1f), small = true) } }
        SetGroup("") { SetLink("خارج النفق", appsCount(8) + " على بيانات الجوال") {} }
    }

@Composable private fun Sets() = Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
    SetGroup("الاتصال", "شرح") { SetSwitch("التبديل التلقائي", true, "ينتقل إلى طريق آخر إذا فشل الحالي") {}; SetSwitch("الاتصال عند تشغيل الهاتف", false) {} }
    SetGroup("السرعة والباقة", "شرح") {
        SetChips("حد التنزيل (ميغابت/ث)", SpeedLimit.CHOICES_KBPS, 0, SpeedLimit::chip) {}
        SetPick("الحصة الشهرية", "", listOf(Opt("", "متوقفة"))) {}
    }
    SetGroup("التطبيقات والإعلانات") {
        SetPick("حاجب الإعلانات", "ads_track", AdLists.Mode.entries.map { Opt(it.key, it.ar) }) {}
        SetPick("خادم DNS داخل النفق", "1.1.1.1", listOf(Opt("", "تلقائي"))) {}
        SetLink("صحة التطبيق", "توفير البطارية يوقف الاتصال", bad = true) {}
    }
    FoldRow("متقدم", "الشبكة، والتجارب، وتقنيات TLS", false) {}
    SectionCard("قسم عادي", info = "شرح", subtitle = "سطر تحت العنوان") { SwitchRow("مفتاح", true) {}; Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { SigButton({}, Modifier.weight(1f)) { Text("تصدير") }; SigOutlinedButton({}, Modifier.weight(1f)) { Text("استيراد") } }; Hint("سطر توضيح") }
    IdleNote("لم تُفحص هذه الشبكة بعد", "يفحص الوصول إلى Cloudflare والخادم، والحجب بالاسم، وUDP وQUIC، ثم يقول السبب والحل.")
}
object Home { @JvmStatic fun main(a: Array<String>) {
    val ctx = Ctx()
    fun shot(name: String, w: Int = 768, h: Int = 1500, font: Float = 1f, body: @Composable () -> Unit) { try {
        val sc = ImageComposeScene(w, h, Density(2f, font)) { CompositionLocalProvider(LocalContext provides ctx, LocalLayoutDirection provides LayoutDirection.Rtl) { SniTunnelTheme { CompositionLocalProvider(LocalContentColor provides SigText) { Column(Modifier.fillMaxSize().background(SigBg).padding(16.dp)) { body() } } } } }
        var img = sc.render(0); for (i in 1..8) { Thread.sleep(20); img = sc.render(i * 100_000_000L) }
        java.io.File("png/$name.png").writeBytes(img.encodeToData()!!.bytes); sc.close() } catch (e: Throwable) { println("$name $e"); e.printStackTrace(System.out) } }
    shot("idle") { Home(ChameleonMood.IDLE, "اضغط للاتصال", "", SigText, false, NetGrade.of(128, 87), false) }
    shot("on", h = 1900) { Home(ChameleonMood.HIDDEN, "متصل بطريقين", "01:12:31", SigLime, true, NetGrade.of(90, 5), false, listOf(YT.copy(now = 12.4), LaneShow("Cloudflare 2", "XHTTP", WayFamily.CF, "104.18.0.1:443", 7.1))) }
    shot("big", 720, 2000, 1.3f) { Home(ChameleonMood.EXPOSED, "لم يتصل", "اضغط لتحاول مرة أخرى", BrandError, false, NetGrade.of(2, 9), true) }
    shot("sets", h = 3300) { Sets() }; shot("setsbig", 720, 4200, 1.3f) { Sets() }
    System.exit(0)
} }
