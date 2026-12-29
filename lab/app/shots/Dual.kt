package shots
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.ui.components.DualCard
import com.redteam.snitunnel.ui.theme.*
/** «جلستان معاً» (problems.md #174): كارت الرئيسية في كل حالاته */
object Dual { @JvmStatic fun main(a: Array<String>) {
    fun leg(n: String, st: DualView.St, b: Long) = DualView.Leg(n, st, b)
    val y = "Hysteria2 يوتيوب"; val c = "XHTTP Cloudflare"
    val l = listOf(null to DualMode.SIDE,
        DualView(DualMode.SIDE, 1, leg(y, DualView.St.ON, 4_200_000), leg(c, DualView.St.OPENING, 0), "متصل بالجلسة 1، وجارٍ فتح الجلسة 2…", false, false) to DualMode.SIDE,
        DualView(DualMode.SIDE, 2, leg(y, DualView.St.CLOSING, 9_800_000), leg(c, DualView.St.ON, 61_000_000), "انتقل الاتصال إلى الجلسة 2. تُكمل الاتصالات القديمة على الجلسة 1 حتى 60 ثانية ثم تُغلق.", false, false) to DualMode.SIDE,
        DualView(DualMode.SIDE, 0, leg(y, DualView.St.OFF, 0), leg(c, DualView.St.DOWN, 61_000_000), "توقفت الجلسة 2. الإنترنت متوقف حتى تعود، ولا رجوع إلى الجلسة 1.", true, true) to DualMode.SIDE,
        DualView(DualMode.NESTED, 2, leg(y, DualView.St.ON, 108_000_000), leg(c, DualView.St.ON, 100_000_000), "تعمل الجلسة 2 داخل الجلسة 1.", false, false) to DualMode.NESTED)
    val sc = ImageComposeScene(760, 2300, Density(2f, 1f)) { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { SniTunnelTheme { Column(Modifier.fillMaxSize().background(SigBg).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { l.forEach { (v, m) -> DualCard(v, m, y, c, v == null) } } } } }
    var img = sc.render(0); for (i in 1..5) img = sc.render(i * 100_000_000L)
    java.io.File("png/dual.png").writeBytes(img.encodeToData()!!.bytes); println("shot ok"); System.exit(0) } }
