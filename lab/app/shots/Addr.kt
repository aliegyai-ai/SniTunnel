package shots
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.flow.MutableStateFlow

private fun c(ip: String, m: Double, t: String = "VLESS XHTTP", port: Int = 443) = WifiScore(WifiWay("c|$t|$ip|$port", "Cloudflare", ip, port, ""), 2, m, 300.0, at = 1)
private val rows = listOf(c("104.17.33.120", 14.2), WifiScore(WifiWay("h|www.youtube.com|443", "Hysteria2", "www.youtube.com", 443, ""), 3, 12.8, 200.0), c("172.67.80.14", 11.9), c("104.16.201.7", 11.0, "Trojan WS"), c("104.17.33.120", 10.2, port = 2053)) +
    (1..20).map { c("104.${17 + it % 7}.${it * 11}.${it * 9 + 3}", 10.0 - it * 0.43, if (it % 4 == 0) "Trojan WS" else "VLESS XHTTP") }
private fun set(s: WifiHunter.State) { val f = WifiHunter::class.java.getDeclaredField("_state"); f.isAccessible = true; @Suppress("UNCHECKED_CAST") (f.get(WifiHunter) as MutableStateFlow<WifiHunter.State>).value = s }
private val done = WifiHunter.State(serverKey = "k", netKey = "wifi:demo", phase = WifiHunterRace.Phase.DONE, rows = rows, best = rows[0], verdict = WifiHunterMath.Verdict.FULL_SPEED, at = 1, tried = 41, byAddr = true, swept = 36, reached = 33, together = 18.4, bytes = 121_000_000)
object Addr { @JvmStatic fun main(a: Array<String>) {
    val ctx = Ctx()
    fun shot(name: String, w: Int = 780, h: Int = 2100, font: Float = 1f, body: @Composable () -> Unit) { try {
        val sc = ImageComposeScene(w, h, Density(2f, font)) { CompositionLocalProvider(LocalContext provides ctx, LocalLayoutDirection provides LayoutDirection.Rtl) { SniTunnelTheme { Column(Modifier.fillMaxSize().background(Color(0xFFE6DCC3)).padding(16.dp)) { body() } } } }
        var img = sc.render(0); for (i in 1..14) { Thread.sleep(20); img = sc.render(i * 100_000_000L) }
        java.io.File("png/$name.png").writeBytes(img.encodeToData()!!.bytes); sc.close() } catch (e: Throwable) { println("$name $e"); e.printStackTrace(System.out) } }
    set(WifiHunter.State()); shot("a1", h = 1300) { WifiHunterPanel("k", "wifi:demo", true) }
    set(done.copy(running = true, at = 0, phase = WifiHunterRace.Phase.MORE, depth = WifiHunter.Depth.DEEP, fresh = 14, rows = rows.take(15), now = rows[9].way, dots = List(31) { if (it % 3 == 0) WifiHunter.Dot.SLOW else WifiHunter.Dot.FAST }))
    shot("a2") { WifiHunterPanel("k", "wifi:demo", true) }
    set(done); shot("a3", h = 2500) { WifiHunterPanel("k", "wifi:demo", true) }
    set(done.copy(rows = listOf(rows[0], rows[4], c("104.17.33.120", 9.1, "Trojan WS"), c("104.17.33.120", 8.1, "Trojan WS", 2053)), reached = 1)); shot("a4", 720, 2300, 1.3f) { WifiHunterPanel("k", "wifi:demo", true) }
    System.exit(0)
} }
