import android.app.*
import android.content.*
import android.os.*
import com.redteam.snitunnel.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.profile.*
import com.redteam.snitunnel.vpn.SshVpnService
import com.redteam.snitunnel.tun2socks.TProxyService
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.*
import java.io.File
import java.net.*
import kotlin.concurrent.thread

@Implements(android.net.VpnService.Builder::class) class ShB {
    @RealObject lateinit var me: android.net.VpnService.Builder
    @Implementation fun addAddress(a: String, n: Int) = me
    @Implementation fun addRoute(a: String, n: Int) = me
    @Implementation fun addDnsServer(a: String) = me
    @Implementation fun establish(): ParcelFileDescriptor { made++; return ParcelFileDescriptor.open(File.createTempFile("tun", "x"), ParcelFileDescriptor.MODE_READ_WRITE).also { fds += it } }
    companion object { @Volatile var made = 0; val fds = java.util.concurrent.CopyOnWriteArrayList<ParcelFileDescriptor>() }
}
/** خدمة الـ VPN الحقيقية على أندرويد 14 (Robolectric) بمحرّك Xray حقيقي: قطع ووصل بسرعة */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [34], manifest = Config.NONE, shadows = [ShB::class]) @LooperMode(LooperMode.Mode.PAUSED)
class VpnServiceLab {
    private val lib = System.getProperty("lab.lib"); private val lo = InetAddress.getByName("127.0.0.1")
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private fun idle() = Shadows.shadowOf(Looper.getMainLooper()).idle()
    private val t0 = System.currentTimeMillis(); private fun at() = "%.1f".format((System.currentTimeMillis() - t0) / 1000.0)
    private fun engines() = ProcessHandle.allProcesses().filter { p -> p.info().command().orElse("").startsWith(lib) && p.pid() != srv?.pid() }.toList()
    private fun until(what: String, ms: Long, f: () -> Boolean): Long { val s = System.currentTimeMillis(); while (!f()) { if (System.currentTimeMillis() - s > ms) { println("${at()}s ✗ $what — الحالة ${VpnStateHolder.status.value}: ${VpnStateHolder.message.value} · محرّكات ${engines().size}"); log(); fail(what) }; idle(); Thread.sleep(20) }; return System.currentTimeMillis() - s }
    private fun log() = AppLog.entries.value.takeLast(40).forEach { println("   " + it.toString().take(230)) }
    private fun start(s: ServiceController<SshVpnService>, p: ServerProfile) { s.get().onStartCommand(Intent(app, SshVpnService::class.java).setAction("com.redteam.snitunnel.CONNECT").putExtra("profileJson", p.toJson().toString()).putExtra("by", "user"), 0, 1); idle() }
    private fun stop(s: ServiceController<SshVpnService>) { s.get().onStartCommand(Intent(app, SshVpnService::class.java).setAction("com.redteam.snitunnel.DISCONNECT"), 0, 2); idle() }
    private fun svc(): ServiceController<SshVpnService> { app.applicationInfo.nativeLibraryDir = lib; return Robolectric.buildService(SshVpnService::class.java).create() }
    private fun up() = VpnStateHolder.status.value == VpnStatus.CONNECTED

    private val dead = DatagramSocket(0, lo); private val hole = ServerSocket(0, 50, lo); private val web = ServerSocket(0, 50, lo); private var srv: java.lang.Process? = null
    private val vport = ServerSocket(0).use { it.localPort }; private val id = "6a1c1c1e-1111-4222-8333-444455556666"
    private fun vless(n: String, port: Int) = ServerProfile(id = n, name = n, protocol = ProtocolType.VLESS).copy(vServer = "127.0.0.1", vPort = port, vHost = "127.0.0.1", vUuid = id, vPath = "/v", vNetwork = "ws", vSecurity = "none")
    private val good get() = vless("شغّالة", vport); private val stuck get() = vless("معلّقة", hole.localPort).copy(vNetwork = "tcp")
    private val silent get() = ServerProfile(id = "hy", name = "Hysteria2 ساكتة", protocol = ProtocolType.HYSTERIA2).copy(hyServer = "127.0.0.1", hyPort = dead.localPort, hyPassword = "x", hySni = "a.test", hyPin = "aa".repeat(32))

    @Before fun open() {
        org.robolectric.shadows.ShadowProcess.setPid(ProcessHandle.current().pid().toInt())
        VpnStateHolder.status.value = VpnStatus.DISCONNECTED; TProxyService.on = false; ShB.fds.clear()
        thread(isDaemon = true) { while (true) { val s = try { hole.accept() } catch (_: Exception) { break }; thread(isDaemon = true) { runCatching { val b = ByteArray(4096); while (s.getInputStream().read(b) >= 0) Unit } } } }
        thread(isDaemon = true) { while (true) { val s = try { web.accept() } catch (_: Exception) { break }; thread(isDaemon = true) { runCatching { s.use { val r = it.getInputStream().bufferedReader(); while (r.readLine().orEmpty().isNotEmpty()) Unit; it.getOutputStream().write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) } } } } }
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance(); Shadows.shadowOf(caps).run { addTransportType(1); addCapability(12); addCapability(16) }
        cm.allNetworks.forEach { Shadows.shadowOf(cm).setNetworkCapabilities(it, caps) }
        serve()
    }
    private fun serve() {
        val f = File(System.getProperty("java.io.tmpdir"), "$vport-server.json").also { it.writeText("""{"log":{"loglevel":"none"},"inbounds":[{"listen":"127.0.0.1","port":$vport,"protocol":"vless","settings":{"clients":[{"id":"$id"}],"decryption":"none"},"streamSettings":{"network":"ws","wsSettings":{"path":"/v"}}}],"outbounds":[{"protocol":"freedom","settings":{"redirect":"127.0.0.1:${web.localPort}","finalRules":[{"action":"allow"}]}}]}""") }
        srv = ProcessBuilder("$lib/libxray.so", "run", "-c", f.path).redirectErrorStream(true).start().also { p -> thread(isDaemon = true) { runCatching { p.inputStream.bufferedReader().forEachLine { l -> if ("Failed" in l || "error" in l) println("خادم: " + l.take(200)) } } } }
        until("خادم المعمل", 5000) { runCatching { Socket(lo, vport).close() }.isSuccess }
    }
    @After fun shut() { srv?.destroyForcibly(); hole.close(); web.close(); dead.close(); Thread.sleep(200); engines().let { l -> if (l.isNotEmpty()) { println("    ⚠ فضل ${l.size} محرّك عايش بعد الاختبار"); l.forEach { it.destroyForcibly() } } } }
    private fun portFree(p: Int) = runCatching { ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress(lo, p)) } }.isSuccess
    private fun clean(s: ServiceController<SshVpnService>) { stop(s); val ms = until("كل المحرّكات تتقفل بعد القطع", 4000) { engines().isEmpty() && portFree(1080) }; println("${at()}s بعد القطع: ولا محرّك عايش (خلال $ms ms) · tun2socks ${TProxyService.on}"); assertFalse(TProxyService.on); assertEquals(VpnStatus.DISCONNECTED, VpnStateHolder.status.value); assertTrue("واجهة فضلت مفتوحة", ShB.fds.none { it.fileDescriptor.valid() }) }
    private fun again(first: ServerProfile, fresh: Boolean) {
        var s = svc(); start(s, first); until("المحاولة الأولى بدأت", 4000) { engines().isNotEmpty() }; Thread.sleep(1200)
        println("${at()}s ${first.name}: بيحاول، والمستخدم قطع"); stop(s); if (fresh) { s.destroy(); s = svc() }; Thread.sleep(300); idle()
        start(s, good); val ms = until("الاتصال الجديد نجح", 9000) { up() }; Thread.sleep(500)
        println("${at()}s الاتصال الجديد نجح خلال $ms ms · محرّكات شغّالة ${engines().size}"); assertEquals("محرّك واحد بس", 1, engines().size)
        Thread.sleep(2500); assertTrue("فضل متصل: ${VpnStateHolder.message.value}", up()); clean(s)
    }
    @Test fun a_hysteriaSilent_sameService() = again(silent, false)
    @Test fun b_hysteriaSilent_newService() = again(silent, true)
    @Test fun c_xrayStuck_sameService() = again(stuck, false)
    @Test fun d_xrayStuck_newService() = again(stuck, true)
    @Test fun e_fastTaps() {
        var s = svc(); val r = java.util.Random(7)
        repeat(12) { i -> start(s, listOf(silent, stuck, good)[i % 3]); Thread.sleep(r.nextInt(900).toLong()); idle(); stop(s); if (r.nextBoolean()) { s.destroy(); s = svc() }; Thread.sleep(r.nextInt(120).toLong()) }
        start(s, good); val ms = until("بعد 12 قطع ووصل", 9000) { up() }; Thread.sleep(3000); println("${at()}s بعد 12 قطع ووصل: اتصل خلال $ms ms · محرّكات ${engines().size}"); assertTrue(up()); assertEquals(1, engines().size); clean(s)
    }
    @Test fun f_dropThenReconnectThenUserStops() {
        val s = svc(); start(s, good); until("اتصل", 9000) { up() }; srv!!.destroyForcibly(); srv!!.waitFor()
        engines().forEach { it.destroyForcibly() }   // المحرّك مات (أندرويد قفله)
        until("لاحظ الانقطاع وبيعيد", 9000) { VpnStateHolder.status.value == VpnStatus.CONNECTING }; Thread.sleep(1500); println("${at()}s بيعيد الاتصال، والمستخدم قطع"); stop(s); serve(); start(s, good)
        val ms = until("الاتصال الجديد", 9000) { up() }; Thread.sleep(4000); println("${at()}s اتصل خلال $ms ms · محرّكات ${engines().size}"); assertTrue(up()); assertEquals(1, engines().size); clean(s)
    }
}
