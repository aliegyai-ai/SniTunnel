package shots
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.net.NumberHunt.*
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.flow.MutableStateFlow

private const val T = 1_800_000_000_000L
private fun c(ip: String, m: Double, at: Long = T, t: String = "VLESS XHTTP") = WifiScore(WifiWay("c|$t|$ip|443", "Cloudflare", ip, 443, ""), 2, m, 300.0, at = at)
private fun <X> put(o: Any, v: X) { val f = o::class.java.getDeclaredField("_state".takeIf { o is WifiHunter } ?: "_ui"); f.isAccessible = true; @Suppress("UNCHECKED_CAST") (f.get(o) as MutableStateFlow<X>).value = v }
private val new = listOf(c("104.16.40.12", 21.4), c("104.16.40.88", 19.7), c("104.16.41.7", 17.2), c("104.16.40.201", 15.9), c("104.16.44.19", 12.0), c("104.16.40.63", 11.2), c("172.67.80.14", 9.1), c("104.16.46.5", 6.4), c("104.16.41.90", 3.4))
private val old = listOf(c("104.17.33.120", 14.2, System.currentTimeMillis() - 7_200_000), c("104.18.9.4", 8.0, System.currentTimeMillis() - 86_400_000 * 2), WifiScore(WifiWay("h|x|443", "Hysteria2", "www.youtube.com", 443, ""), 2, 4.4, 200.0, at = System.currentTimeMillis() - 86_400_000))
private val circles = listOf(Circle(Ring.SAME, 19, 254, 11, 21.4), Circle(Ring.NEAR, 24, 3810, 9, 17.2), Circle(Ring.FAR, 14, 1511808, 2, 9.1))
private val groups = listOf(Row("104.16.40.x", Ring.SAME, 19, 16, 13, 11, 21.4, ""), Row("104.16.41.x", Ring.NEAR, 9, 8, 6, 5, 17.2, ""), Row("104.16.44.x", Ring.NEAR, 6, 5, 4, 3, 12.0, ""), Row("172.67.80.x", Ring.FAR, 4, 3, 3, 2, 9.1, ""), Row("104.16.46.x", Ring.NEAR, 5, 4, 2, 1, 6.4, ""), Row("104.24.7.x", Ring.FAR, 2, 1, 1, 0, .6, ""), Row("188.114.98.x", Ring.FAR, 3, 0, 0, 0, .0, ""))
private val done = WifiHunter.State(serverKey = "k", netKey = "wifi:demo", phase = WifiHunterRace.Phase.DONE, rows = new + old, best = new[0], verdict = WifiHunterMath.Verdict.FULL_SPEED, at = T, tried = 41, byAddr = true, numbers = true,
    center = "104.16.40.12", circles = circles, groups = groups, had = setOf("104.17.33.120", "104.18.9.4", "server"), swept = 57, reached = 38, together = 22.4, bytes = 121_000_000)
object Num { @JvmStatic fun main(a: Array<String>) {
    val ctx = Ctx()
    fun shot(name: String, w: Int = 780, h: Int = 2100, font: Float = 1f, body: @Composable () -> Unit) { try {
        val sc = ImageComposeScene(w, h, Density(2f, font)) { CompositionLocalProvider(LocalContext provides ctx, LocalLayoutDirection provides LayoutDirection.Rtl) { SniTunnelTheme { Column(Modifier.fillMaxSize().background(Color(0xFFE6DCC3)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) { body() } } } }
        var img = sc.render(0); for (i in 1..14) { Thread.sleep(20); img = sc.render(i * 100_000_000L) }
        java.io.File("png/$name.png").writeBytes(img.encodeToData()!!.bytes); sc.close() } catch (e: Throwable) { println("$name $e"); e.printStackTrace(System.out) } }
    put(WifiHunter, WifiHunter.State()); shot("m1", h = 1500) { WifiHunterPanel("k", "wifi:demo", true) }
    put(WifiHunter, done.copy(running = true, at = 0, paced = true, phase = WifiHunterRace.Phase.MORE, depth = WifiHunter.Depth.DEEP, fresh = 9, rows = new.map { it.copy(at = 0) } + old, now = new[3].way, dots = List(31) { if (it % 3 == 0) WifiHunter.Dot.SLOW else WifiHunter.Dot.FAST }))
    shot("m2", h = 3100) { WifiHunterPanel("k", "wifi:demo", true) }
    put(WifiHunter, done); shot("m3", h = 4000) { WifiHunterPanel("k", "wifi:demo", true) }
    put(WifiHunter, done.copy(rows = old)); shot("m4", 720, 3700, 1.3f) { WifiHunterPanel("k", "wifi:demo", true) }
    put(WifiHunter, WifiHunter.State())
    shot("m5", h = 1500) { AroundField("8.8.8.8", null, "104.16.40.12") {}; AroundField("", null, "104.16.40.12") {}
        put(UploadPacer, UploadPacer.Ui(running = true, active = true, up = 1.4, proof = UploadPacer.Proof(1.7, 17.4, 1480, 92, System.currentTimeMillis() - 3_600_000), outside = listOf("Google Photos"))); PacerCard() }
    System.exit(0)
} }
