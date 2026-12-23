package com.redteam.snitunnel.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 2.99.62 — «شارك النفق» (problems.md #123): جهاز تاني على نقطة اتصال الهاتف يعدّي من نفس النفق. أندرويد مابيدخّلش أجهزة نقطة الاتصال
 * في الـ VPN لوحده، فالهاتف بيسمع كوكيل (HTTP وSOCKS5 على منفذ واحد — native/keeper/share.go) والجهاز التاني بيتكتب فيه عنوانه.
 *
 * بيسمع على عنوان نقطة الاتصال بس، مش على بيانات الجوال أبداً، وعلى الواي فاي لو المستخدم طلب ([setWifi]). البرنامج شغّال
 * والنفق متصل بس: خيط واحد بيبص كل 3 ثواني على العناوين ومنفذ النفق، وبيقف مع النفق.
 */
object TunnelShare {
    private const val TAG = "Share"
    const val PORT = 8899
    private const val EACH_MS = 3_000L

    /** [addrs] = بيسمع عليها فعلاً (البرنامج أكّد). [devices] = أجهزة طلبت حاجة في آخر دقيقة */
    data class State(val on: Boolean = false, val hotspot: List<String> = emptyList(), val wifi: List<String> = emptyList(), val addrs: Set<String> = emptySet(),
                     val devices: Int = 0, val up: Long = 0, val down: Long = 0, val error: String = "")

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** منفذ الـ SOCKS اللي hev بيكلّمه دلوقتي (الخدمة بتكتبه مع كل إعداد لـ hev) */
    @Volatile var socksPort = 0
    @Volatile private var worker: Thread? = null

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("tunnel_share", Context.MODE_PRIVATE)
    fun isOn(ctx: Context) = sp(ctx).getBoolean("on", false)
    fun onWifi(ctx: Context) = sp(ctx).getBoolean("wifi", false)
    fun setOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("on", on).apply(); if (on) ensure(ctx) else stop() }
    fun setWifi(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("wifi", on).apply()   // الخيط بيشوفها في اللفة الجاية

    // ---------- العناوين ----------

    /** [addrs] = عناوين IPv4 بتاعة الواجهة */
    internal class Iface(val name: String, val addrs: List<String>)

    private val NEVER = Regex("^(lo|dummy|tun|ppp|rmnet|v4-|ccmni|pdp|clat|wwan|seth_lte|ip6|sit|gre|erspan).*")

    /**
     * نقطة الاتصال (أو USB أو بلوتوث) = واجهة بعنوان خاص ومش شبكة الهاتف نفسه متصل بيها ([online]: اسم الواجهة ← هي واي فاي؟).
     * بترجّع (نقطة الاتصال، الواي فاي اللي الهاتف عليه).
     */
    internal fun pick(all: List<Iface>, online: Map<String, Boolean>): Pair<List<String>, List<String>> {
        fun private4(a: String) = a.split('.').mapNotNull { it.toIntOrNull() }.let { it.size == 4 && (it[0] == 10 || it[0] == 192 && it[1] == 168 || it[0] == 172 && it[1] in 16..31) }
        val ok = all.filter { !NEVER.matches(it.name) }.map { it.name to it.addrs.filter(::private4) }.filter { it.second.isNotEmpty() }
        return ok.filter { it.first !in online }.flatMap { it.second }.distinct() to ok.filter { online[it.first] == true }.flatMap { it.second }.distinct()
    }

    private fun scan(ctx: Context): Pair<List<String>, List<String>> {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val online = HashMap<String, Boolean>()
        @Suppress("DEPRECATION")
        for (n in cm?.allNetworks.orEmpty()) runCatching {
            val name = cm!!.getLinkProperties(n)?.interfaceName ?: return@runCatching
            val c = cm.getNetworkCapabilities(n) ?: return@runCatching
            if (android.os.Build.VERSION.SDK_INT >= 35 && c.hasCapability(36)) return@runCatching   // 36 = LOCAL_NETWORK (أندرويد 15): نقطة الاتصال نفسها
            online[name] = !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
        val all = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList()).mapNotNull { i ->
            runCatching { if (!i.isUp) null else Iface(i.name, i.inetAddresses.toList().filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }) }.getOrNull() }
        return pick(all, online)
    }

    /** الصفحة مفتوحة والنفق مش متصل: نوري المستخدم نقطة اتصاله من غير ما نشغّل حاجة */
    fun look(ctx: Context) { val (h, w) = scan(ctx.applicationContext); _state.update { it.copy(hotspot = h, wifi = w) } }

    // ---------- البرنامج ----------

    private fun live() = VpnStateHolder.status.value.let { it == VpnStatus.CONNECTED || it == VpnStatus.CONNECTING }

    /** النفق اشتغل، أو المستخدم فتح المشاركة وهو متصل */
    @Synchronized
    fun ensure(ctx: Context) {
        val app = ctx.applicationContext
        if (!isOn(app) || !live() || worker?.isAlive == true) return
        _state.update { it.copy(on = true, error = "") }
        worker = thread(name = "tunnel-share", isDaemon = true) { loop(app) }
    }

    @Synchronized
    fun stop() { worker?.interrupt(); worker = null; _state.update { State(hotspot = it.hotspot, wifi = it.wifi) } }

    private fun loop(ctx: Context) {
        val me = Thread.currentThread()
        // البرنامج بتاع الخيط ده بس: وقف وتشغيل ورا بعض = خيطين، والقديم مايقفلش برنامج الجديد
        var p: Process? = null
        fun set(f: (State) -> State) { if (worker === me) _state.update(f) }
        // بيانات الجهاز التاني مابتعدّيش على hev، فعدّاد الباقة مش شايفها: بنضيفها من عدّاد البرنامج نفسه
        val moved = java.util.concurrent.atomic.AtomicLong(); var counted = 0L
        fun count() {
            val d = moved.get() - counted; if (d <= 0) return
            counted += d; com.redteam.snitunnel.DataPlan.add(ctx, d, com.redteam.snitunnel.NetworkMemory.current(ctx).first.startsWith("cell"))
        }
        try {
            var said: String? = null; var port = 0; var fails = 0; var born = 0L
            while (worker === me && isOn(ctx) && live()) {
                val (hot, wifi) = scan(ctx)
                set { it.copy(hotspot = hot, wifi = wifi) }
                runCatching { count() }
                if (socksPort > 0) {
                    if (p?.isAlive != true) {
                        if (System.currentTimeMillis() - born > 60_000) fails = 0   // عاش دقيقة = مش عطل متكرر
                        if (p != null && ++fails > 5) { set { it.copy(error = "توقف برنامج المشاركة أكثر من مرة. أغلق المشاركة ثم افتحها.") }; return }
                        said = null; port = 0; born = System.currentTimeMillis(); set { it.copy(addrs = emptySet(), up = 0, down = 0) }; moved.set(0); counted = 0
                        p = launch(ctx, moved, ::set) ?: run { set { it.copy(error = "هذه النسخة لا تحتوي على برنامج المشاركة.") }; return }
                    }
                    val want = (hot + if (onWifi(ctx)) wifi else emptyList()).sorted()
                    try {
                        val out = p!!.outputStream
                        if (port != socksPort) { port = socksPort; out.write("socks 127.0.0.1:$port\n".toByteArray()) }
                        val w = want.joinToString(",")
                        if (w != said || _state.value.error.isNotEmpty()) {   // منفذ مشغول ← بنحاول تاني كل لفة
                            if (w != said) AppLog.i(TAG, if (want.isEmpty()) "شارك النفق: لا توجد نقطة اتصال مفتوحة الآن" else "شارك النفق: يعمل على ${want.size} من عناوين الهاتف")
                            said = w; set { it.copy(addrs = it.addrs intersect want.toSet()) }
                            out.write("listen $w\n".toByteArray())
                        }
                        out.flush()
                    } catch (_: java.io.IOException) { }   // مات: اللفة الجاية بتشغّله
                }
                Thread.sleep(EACH_MS)
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) { AppLog.w(TAG, "شارك النفق: ${e.message}")
        } finally {
            runCatching { count() }
            p?.let { x -> runCatching { x.outputStream.close() }; runCatching { x.destroy() } }
            set { it.copy(on = false, addrs = emptySet(), devices = 0) }
            synchronized(this) { if (worker === me) worker = null }
        }
    }

    private fun launch(ctx: Context, moved: java.util.concurrent.atomic.AtomicLong, set: ((State) -> State) -> Unit): Process? {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, KeeperBridge.BIN)
        if (!bin.exists()) return null
        val p = ProcessBuilder(bin.absolutePath, "share", "-port", "$PORT").redirectErrorStream(true).directory(ctx.cacheDir).start()
        thread(name = "tunnel-share-out", isDaemon = true) { runCatching { p.inputStream.bufferedReader().useLines { l -> l.forEach { x -> set { s -> read(s, x) }; bytes(x)?.let(moved::set) } } } }
        return p
    }

    internal fun bytes(line: String): Long? = line.trim().split(' ').takeIf { it[0] == "STAT" && it.size == 5 }?.let { (it[3].toLongOrNull() ?: return null) + (it[4].toLongOrNull() ?: return null) }

    /** سطور البرنامج: «LISTEN 192.168.43.1 ok» و«STAT 2 14 1024 90210» */
    internal fun read(s: State, line: String): State {
        val f = line.trim().split(' ')
        return when {
            f[0] == "LISTEN" && f.size == 3 -> if (f[2] == "ok") s.copy(addrs = s.addrs + f[1], error = "") else s.copy(addrs = s.addrs - f[1], error = "المنفذ $PORT مشغول في الهاتف. أغلق أي تطبيق مشاركة آخر.")
            f[0] == "STAT" && f.size == 5 -> s.copy(devices = f[1].toIntOrNull() ?: 0, up = f[3].toLongOrNull() ?: 0, down = f[4].toLongOrNull() ?: 0)
            else -> s
        }
    }
}
