import com.redteam.snitunnel.*
import com.redteam.snitunnel.vpn.*
import com.redteam.snitunnel.net.*
import java.net.*
import kotlin.concurrent.thread
/** زي SshVpnService بالظبط: العامل ماسك المدير لوحده، و«قطع الاتصال» بيقاطع العامل بس. وبعدها اتصال جديد على نفس المنفذ */
fun hy(port: Int) = TunnelConfig(serverIp = "127.0.0.1", port = port, username = "", password = "", sniList = emptyList(), hostKeyFingerprint = "", transport = TransportMode.HYSTERIA, hyServer = "127.0.0.1", hyPort = port, hyPassword = "x", hySni = "a.test", hyPin = "aa".repeat(32))
fun ways(port: Int) = TunnelConfig(serverIp = "127.0.0.1", port = port, username = "", password = "", sniList = emptyList(), hostKeyFingerprint = "", transport = TransportMode.VLESS, vServer = "127.0.0.1", vPort = port,
    vUuid = "6a1c1c1e-1111-4222-8333-444455556666", vHost = "a.test", xrayOuts = listOf(XrayOut("vless", "6a1c1c1e-1111-4222-8333-444455556666", "/vless")), stream = XrayStream(network = "ws", security = "none"))
fun main(a: Array<String>) {
    val lib = a[0]; val w = a[1]; val dead = DatagramSocket(0, InetAddress.getByName("127.0.0.1")); val sp = ServerSocket(0).use { it.localPort }
    fun mgr() = TunnelManager(protector = object : Protector { override fun protect(s: Socket) = true; override fun protect(s: DatagramSocket) = true }, nativeLibDir = lib, workDir = w, socksPort = sp)
    val t0 = System.currentTimeMillis(); fun at() = "%.1f".format((System.currentTimeMillis() - t0) / 1000.0)
    val old = thread { try { mgr().connect(hy(dead.localPort)) } catch (e: Throwable) { println("${at()}s القديم انتهى: ${e.javaClass.simpleName} ${e.message?.take(90)}") } }
    Thread.sleep(2000); println("${at()}s المستخدم داس قطع الاتصال"); old.interrupt(); Thread.sleep(500)
    for (i in 1..3) { println("${at()}s اتصال جديد $i"); try { mgr().connect(hy(dead.localPort)) } catch (e: Throwable) { println("${at()}s الجديد $i: ${e.message?.take(110)}") } }
    old.join(20000); System.exit(0)
}
