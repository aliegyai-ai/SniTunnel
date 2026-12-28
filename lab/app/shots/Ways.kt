package shots
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.profile.*
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*

val now = System.currentTimeMillis()
fun hy(sni: String, port: Int = 443, hop: String = "") = ServerProfile(protocol = ProtocolType.HYSTERIA2, hyServer = "s", hyPort = port, hyHop = hop, hySni = sni)
fun awg(sni: String) = ServerProfile(protocol = ProtocolType.AMNEZIAWG, awgEndpoint = "srv:51820", awgI1Mode = AwgPresets.SNI, awgI1Sni = sni)
fun cf(ip: String, n: String = "ws", al: String = "") = ServerProfile(protocol = ProtocolType.VLESS, vServer = ip, vPort = 443, vHost = "a.b", vSni = "a.b", vNetwork = n, vSecurity = "tls", vAlpn = al)
fun re(sni: String) = cf("s").copy(vSecurity = "reality", vSni = sni)
fun saw(p: ServerProfile, net: String, ok: Long = 0, dead: Long = 0, part: Long = 0, mbps: Double = 0.0) = WaySeen(p, net, "", "مستكشف الواي فاي، مجموعة مواقع مشهورة", 1, okAt = ok, deadAt = dead, partAt = part, mbps = mbps)
val seen = listOf(saw(hy("www.youtube.com", hop = "20000-50000"), "wifi:x", now, mbps = 11.8), saw(hy("i.ytimg.com", 27015), "wifi:x", now, mbps = 9.6), saw(awg("www.whatsapp.com"), "wifi:x", now, mbps = 8.2),
    saw(re("tansik.digital.gov.eg"), "wifi:x", now, mbps = 6.4), saw(cf("104.16.132.229", "xhttp", "h3"), "wifi:x", now, mbps = 5.1), saw(hy("very-long-subdomain-name.updates.cdn.playstation-network.com"), "wifi:x", now, mbps = 105.3), saw(hy("web.vodafone.com.eg"), "wifi:x", part = now),
    saw(cf("104.18.2.7"), "cell:Vodafone", now), saw(cf("172.67.10.4", "xhttp"), "cell:Vodafone", now - 99 * 3600_000L), saw(re("www.vodafone.com.eg"), ""), saw(hy("www.google.com"), "wifi:x", dead = now))
val ways = MyWays.merge(seen, "wifi:x", "wifi:x", "cell:Vodafone", emptyMap(), mapOf(MyWays.key(seen[0].profile) to 11.0), now)

@Composable fun Page(open: Int) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("طرقي", style = MaterialTheme.typography.headlineLarge)
        FamilyFilter(WayFamily.entries.associateWith { f -> ways.filter { it.family == f }.size }, if (open == 9) WayFamily.HY else null) {}
        for ((sh, n) in listOf(WayShelf.WIFI to ("الواي فاي الآن" to "Home-5G"), WayShelf.CELL to ("فودافون" to ""), WayShelf.OFF to ("متوقفة" to ""))) {
            val l = ways.filter { it.shelf == sh }
            ShelfHeader(n.first, n.second, l.size, true) {}
            Column(Modifier.clip(RoundedCornerShape(20.dp)).background(SigSurface)) { l.forEachIndexed { i, w ->
                WayItem(w, sh == WayShelf.WIFI && i == open, {}, share = {}) { WayDetails(w, listOf("الحالة" to "تعمل على هذه الشبكة", "العائلة" to w.family.label, "مصدرها" to w.from, "محفوظة في" to "طرقي، رف الواي فاي الآن (2 نسخ متطابقة في سطر واحد)", "آخر نجاح" to "منذ 5 دقائق"), i == 2, false, {}, {}, {}) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { listOf("اختبار", "مشاركة", "تعديل", "حذف").forEach { TextButton(onClick = {}, contentPadding = PaddingValues(horizontal = 6.dp)) { Text(it, fontSize = 14.sp) } } } } }
                if (i < l.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(SigLimeDim)) } }
            if (sh == WayShelf.WIFI) GainCard(TeamGain(9.8, 27.4, 4, "يوتيوب", now, true), if (open == 2) 0.4f else null, true, false, "منذ 5 دقائق", {}, {})
        }
    }
}
@Composable fun Home(team: Boolean) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Box(Modifier.fillMaxWidth().height(300.dp)) { ChameleonScene(ChameleonMood.HIDDEN, Modifier.fillMaxSize(), skin = animatedSkin(WayFamily.HY.look().skin)) }
    LaneList(if (team) listOf(LaneShow("يوتيوب", "Hysteria2", WayFamily.HY, "www.youtube.com:20000-50000", 10.8), LaneShow("واتساب", "AmneziaWG", WayFamily.AWG, "www.whatsapp.com:51820", 7.1), LaneShow("التنسيق", "Reality", WayFamily.DIRECT, "tansik.digital.gov.eg:443", 1.2, false), LaneShow("Cloudflare", "HTTP/3", WayFamily.CF, "104.16.132.229:443", 5.0))
        else listOf(LaneShow("Cloudflare", "HTTP/3", WayFamily.CF, "104.16.132.229:443", 0.0)), team)
}
object Ways { @JvmStatic fun main(a: Array<String>) {
    val ctx = Ctx()
    fun shot(name: String, w: Int = 780, h: Int = 3300, font: Float = 1f, body: @Composable () -> Unit) { try {
        val sc = ImageComposeScene(w, h, Density(2f, font)) { CompositionLocalProvider(LocalContext provides ctx, LocalLayoutDirection provides LayoutDirection.Rtl) { SniTunnelTheme { Column(Modifier.fillMaxSize().camoBackground().padding(16.dp)) { body() } } } }
        var img = sc.render(0); for (i in 1..14) { Thread.sleep(20); img = sc.render(i * 100_000_000L) }
        java.io.File("png/$name.png").writeBytes(img.encodeToData()!!.bytes); sc.close() } catch (e: Throwable) { println("$name $e"); e.printStackTrace(System.out) } }
    shot("w1") { Page(-1) }; shot("w2", 780, 3900) { Page(1) }; shot("w3", 720, 4300, 1.3f) { Page(2) }; shot("h1", h = 1500) { Home(true) }; shot("h2", 720, 1500, 1.3f) { Home(true) }; shot("h3", h = 1100) { Home(false) }
    System.exit(0)
} }
