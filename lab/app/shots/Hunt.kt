package shots
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.net.HuntLog.Res
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*

private val h = 3600_000L
private fun r(id: String, n: String, vararg x: String) = HuntRings.Ring(id, n, x.toList())
private val rings = listOf(r("mine", "عناويني"), r("vf", "فودافون وشركات الاتصالات", "a.example.eg", "b.example.eg", "c.example.eg"), r("eg_gov", "مواقع حكومية مصرية", "tansik.digital.gov.eg", "www.egypt.gov.eg", "moe.gov.eg", "mohp.gov.eg", "psm.gov.eg", "very-long-name.services.portal.administrative.gov.eg", "x1.gov.eg", "x2.gov.eg", "x3.gov.eg", "x4.gov.eg"),
    HuntRings.Ring("eg_db", "القاعدة المصرية", List(9000) { "s$it.eg" }), r("arab_sites", "مواقع عربية", "a.com", "b.com"), r("global", "مواقع عالمية", "c.com"), r("wide", "عناوين جديدة"))
private fun sn(vararg p: Pair<String, Res>) = HuntLog.Seen(now - h, linkedMapOf(*p))
private val cell = HuntMap.cell(rings, setOf("arab_sites"), mapOf("vf" to now - h), mapOf("vf" to sn("a.example.eg" to Res.NO, "b.example.eg" to Res.OK, "c.example.eg" to Res.NO), "eg_gov" to sn("tansik.digital.gov.eg" to Res.OK, "www.egypt.gov.eg" to Res.NO, "moe.gov.eg" to Res.OUT, "mohp.gov.eg" to Res.NO)), "eg_gov", now, HuntMap.Db(120, 600, 4320, 45000))
private fun w(f: String, s: String, p: Int = 443) = WifiWay("$f|$s|$p", f, s, p, "")
private fun e(x: WifiWay, m: Double) = SpeedBook.Entry(x, m, now - h, true, true)
private val wifi = HuntMap.wifi(HuntMap.groups(emptyList(), listOf("www.youtube.com", "dl.google.com"), listOf(53, 8443, 0), listOf("104.16.1.1", "104.17.2.2"), false),
    listOf(e(w("Hysteria2", "www.youtube.com"), 11.8), e(w("Hysteria2", "i.ytimg.com", 53), 9.6), e(w("AmneziaWG", "www.whatsapp.com"), 2.2), e(w("Hysteria2", "www.google.com"), 6.1)), w("Hysteria2", "www.netflix.com"), now)

@Composable private fun Cell(open: String, run: Boolean) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Text("مستكشف المسارات", style = MaterialTheme.typography.headlineLarge)
    if (run) HuntBoard("يبحث الآن في", "مواقع حكومية مصرية", "psm.gov.eg", "4/10", "أوقف البحث", true, true, {})
    else HuntBoard("وقف عند 3 من 7، ويكمل من هنا", "مواقع حكومية مصرية", "", "4/10", "أكمل البحث", false, true, {}, listOf("ابدأ من المجموعة الأولى" to {}))
    if (run) FoundNote("Reality باسم tansik", "فودافون") {}
    HuntStops(cell, open, {}) { s -> StopButton(if (s.st == HuntMap.St.OFF) "ابحث في هذه المجموعة" else "تخطَّ هذه المجموعة") {} }
}
@Composable private fun Wifi(open: String) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    WifiHunterPanel("k", "wifi:demo", true)
    Text("المجموعات", style = big(26)); HuntStops(wifi, open, {}) {}
}
@Composable private fun Glyphs() = Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    for (f in listOf(0f, 1f)) for (k in 0..3) Canvas(Modifier.size(72.dp)) { val u = size.minDimension / 24f; with(CamoGlyphs) { when (k) { 0 -> eye(SigText, u, f, 0f); 1 -> skins(SigText, u, f); 2 -> lens(SigText, u, f); else -> sliders(SigText, u, f) } } }
}
object Hunt { @JvmStatic fun main(a: Array<String>) {
    val ctx = Ctx()
    fun shot(name: String, w: Int = 780, h: Int = 2700, font: Float = 1f, body: @Composable () -> Unit) { try {
        val sc = ImageComposeScene(w, h, Density(2f, font)) { CompositionLocalProvider(LocalContext provides ctx, LocalLayoutDirection provides LayoutDirection.Rtl) { SniTunnelTheme { Column(Modifier.fillMaxSize().background(Color(0xFFE6DCC3)).padding(16.dp)) { body() } } } }
        var img = sc.render(0); for (i in 1..14) { Thread.sleep(20); img = sc.render(i * 100_000_000L) }
        java.io.File("png/$name.png").writeBytes(img.encodeToData()!!.bytes); sc.close() } catch (e: Throwable) { println("$name $e"); e.printStackTrace(System.out) } }
    shot("c1") { Cell("", false) }; shot("c2") { Cell("eg_gov", true) }; shot("c3", 720, 3300, 1.3f) { Cell("eg_db", true) }; shot("c4") { Wifi("pop") }; shot("c5", 1500, 180) { Glyphs() }
    System.exit(0)
} }
