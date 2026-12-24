import com.redteam.snitunnel.net.*
import kotlinx.coroutines.runBlocking
import java.net.*
/** مقياس التطبيق نفسه (WifiHunterMeter): الخط المباشر، وطريق عبر SOCKS، وزمن فتح TCP */
fun main() {
    val lanes = object : WifiLanes {
        override suspend fun prepare(ways: List<WifiWay>) = Unit
        override suspend fun open(w: WifiWay) = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 1081))
        override fun close(w: WifiWay) = Unit
    }
    val src = (1..3).map { WifiSource("s$it", "198.18.50.1", 8010, tls = false) { "/?n=$it" } }
    val m = WifiHunterMeter(lanes, src); val f = { d: Double -> "%.1f".format(d) }
    val tcp = (1..5).map { val t = System.nanoTime(); runCatching { Socket().use { s -> s.connect(InetSocketAddress("198.18.50.1", 8010), 9000) } }; (System.nanoTime() - t) / 1_000_000 }
    val o = runBlocking {
        val l = m.line().map { f(it.second.mbps) }
        val w = WifiWay("w", "Cloudflare", "x", 443, "x")
        val p = (1..3).map { val o = m.open(w); val a = if (o == null) "x" else f(m.down(w, 300_000, 800, 1).mbps); m.close(w); a }
        "app line $l | app way $p"
    }
    println("tcp connect $tcp ms (<950: ${tcp.count { it < 950 }}/5) | $o")
    System.exit(0)
}
