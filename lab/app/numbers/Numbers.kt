import android.content.*
import android.net.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.profile.*
import java.io.File
import java.lang.reflect.Proxy as JP

class Prefs : SharedPreferences, SharedPreferences.Editor {
    val m = java.util.concurrent.ConcurrentHashMap<String, Any>()
    override fun getAll(): MutableMap<String, *> = HashMap(m)
    @Suppress("UNCHECKED_CAST") private fun <T> g(k: String, d: T) = (m[k] ?: d) as T
    override fun getString(k: String, d: String?) = g(k, d); override fun getStringSet(k: String, d: MutableSet<String>?) = g(k, d); override fun getInt(k: String, d: Int) = g(k, d)
    override fun getLong(k: String, d: Long) = g(k, d); override fun getFloat(k: String, d: Float) = g(k, d); override fun getBoolean(k: String, d: Boolean) = g(k, d); override fun contains(k: String) = m.containsKey(k)
    override fun edit() = this; override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}; override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    private fun p(k: String, v: Any?) = apply { if (v == null) m.remove(k) else m[k] = v }
    override fun putString(k: String, v: String?) = p(k, v); override fun putStringSet(k: String, v: MutableSet<String>?) = p(k, v); override fun putInt(k: String, v: Int) = p(k, v); override fun putLong(k: String, v: Long) = p(k, v)
    override fun putFloat(k: String, v: Float) = p(k, v); override fun putBoolean(k: String, v: Boolean) = p(k, v); override fun remove(k: String) = p(k, null); override fun clear() = apply { m.clear() }; override fun commit() = true; override fun apply() {}
}
class Fake(val home: File, lib: String) : ContextWrapper(null) {
    val prefs = java.util.concurrent.ConcurrentHashMap<String, Prefs>()
    val ai = android.content.pm.ApplicationInfo().apply { nativeLibraryDir = lib }
    val cm by lazy { ConnectivityManager::class.java.getConstructor().newInstance() }
    override fun getApplicationContext(): Context = this
    override fun getCacheDir() = File(home, "c").apply { mkdirs() }; override fun getFilesDir() = File(home, "f").apply { mkdirs() }; override fun getNoBackupFilesDir() = filesDir
    override fun getApplicationInfo() = ai; override fun getPackageName() = "com.redteam.snitunnel"; override fun getOpPackageName() = packageName; override fun getAttributionTag(): String? = null
    override fun getSharedPreferences(n: String, mode: Int): SharedPreferences = prefs.getOrPut(n) { Prefs() }
    override fun getSystemServiceName(c: Class<*>) = c.name
    override fun getSystemService(n: String): Any? = if (n == ConnectivityManager::class.java.name || n == "connectivity") cm else null
    override fun getAssets(): android.content.res.AssetManager = throw java.io.IOException("lab")
}
/** Nh <بيت> <lib> <مركز أو -> <عدد البحثات> <NUMBERS|ALL> */
fun main(a: Array<String>) {
    val ctx = Fake(File(a[0]).apply { mkdirs() }, a[1])
    val u = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as sun.misc.Unsafe
    val f = WifiSource::class.java.getDeclaredField("ALL"); val src = (1..2).map { WifiSource("s$it", "198.18.50.1", 8010, tls = false) { n -> "/?n=$n" } }
    u.ensureClassInitialized(WifiSource::class.java); u.putObject(u.staticFieldBase(f), u.staticFieldOffset(f), src)
    println("sources " + WifiSource.ALL.map { it.host + ":" + it.port + it.path(5) } + " " + runCatching { java.net.URL("http://198.18.50.1:8010/?n=5").openConnection(java.net.Proxy.NO_PROXY).getInputStream().readBytes().size })
    val p = ServerProfile(id = "w", name = "معمل", protocol = ProtocolType.VLESS, vServer = "104.16.0.1", vPort = 443, vUuid = "11111111-2222-4333-8444-555555555555", vPath = "/v", vSecurity = "tls", vHost = "lab.test", vSni = "lab.test", vNetwork = "ws", vMux = false)
    ProfileStore.get(ctx).upsert(p)
    val key = ServerGroups.group(ProfileStore.get(ctx).profiles.value, emptyList()).first().key
    val center = a[2].takeIf { it != "-" }
    Runtime.getRuntime().addShutdownHook(Thread { com.redteam.snitunnel.AppLog.entries.value.forEach { System.err.println(it) } })
    repeat(a[3].toInt()) { i ->
        val t0 = System.currentTimeMillis()
        WifiHunter.start(ctx, key, depth = WifiHunter.Depth.NORMAL.takeIf { a.getOrNull(5) == "few" } ?: WifiHunter.Depth.DEEP, numbers = a[4] == "NUMBERS", center = if (i == 0) center else null)
        System.getenv("STOP")?.toLong()?.let { ms -> kotlin.concurrent.thread(isDaemon = true) { Thread.sleep(ms); println("وقفت البحث"); WifiHunter.stop() } }
        var last = ""; while (true) { Thread.sleep(500); val s = WifiHunter.state.value; if (s.status != last && a.getOrNull(6) == "v") { last = s.status; println("   ${(System.currentTimeMillis() - t0) / 1000}s ${s.status}") }; if (!s.running || System.currentTimeMillis() - t0 > 400_000) break }
        val s = WifiHunter.state.value
        println("بحث ${i + 1}: ${(System.currentTimeMillis() - t0) / 1000}ث · خطأ=${s.error} · حكم=${s.verdict} · فُحص ${s.swept} وصل ${s.reached} قيس ${s.tried} · ${s.bytes / 1_000_000}MB · مركز ${s.center}")
        println("  جديد ${s.fresher.size}: " + s.fresher.map { "%.0f".format(it.mbps) } + " · قديم ${s.older.size}")
        println("  دواير: " + s.circles.joinToString(" | ") { "${it.ring} ${it.tried} نجح ${it.fast} أسرع ${"%.0f".format(it.best)}" })
        println("  مجموعات: " + s.groups.take(9).joinToString(" ") { "${it.net}=${it.tried}/${it.fast}/${"%.0f".format(it.best)}" } + " … (${s.groups.size})")
        println("  الأربعة: " + WifiHunter.teamOf(s).first.joinToString(" ") { "${it.way.site}@${"%.0f".format(it.mbps)}" } + " معاً ${"%.1f".format(s.together)}")
        System.out.flush()
    }
    // مشاركة وحذف على نتيجة بحث حقيقية
    fun page() = MyWays.load(ctx).ways
    fun line(w: MyWay) = "${w.name} · ${w.kind} · ${w.addr} · ${w.shelf} · نسخ ${w.seen.size}"
    val was = page(); println("===== طرقي: ${was.size}"); was.forEach { println("  " + line(it)) }
    var okShare = 0
    was.forEach { w -> for (full in listOf(false, true)) {
        val link = if (full) ShareLink.exportFull(w.profile) else ShareLink.export(w.profile)
        val back = ShareLink.parse(link)
        val m = runCatching { com.google.zxing.qrcode.QRCodeWriter().encode(link, com.google.zxing.BarcodeFormat.QR_CODE, 720, 720, mapOf(com.google.zxing.EncodeHintType.ERROR_CORRECTION to com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.L)) }
        fun f(p: ServerProfile) = p.toJson().let { o -> o.keys().asSequence().filter { it != "id" && it != "credId" && it != "backupAddresses" }.associateWith { o.get(it).toString() } }
        val lost = back.profile?.let { b -> f(w.profile).filter { (k, v) -> f(b)[k] != v }.keys }
        println("    ${if (link.startsWith("snitunnel")) "كامل" else "قياسي"} طول ${link.length} QR ${m.getOrNull()?.let { "ok" }} ضاع $lost")
        if (back.profile != null && MyWays.key(back.profile!!) == MyWays.key(w.profile) && m.isSuccess && lost.isNullOrEmpty()) okShare++ else println("  ✗ مشاركة ${line(w)} full=$full خطأ=${back.error} qr=${m.exceptionOrNull()} طول=${link.length}")
    } }
    println("===== مشاركة: نجح $okShare من ${was.size * 2}")
    was.take(6).forEach { w ->
        val n = page().size; MyWays.delete(ctx, w); val now = page()
        val same = now.filter { it.addr.substringBefore(':') == w.addr.substringBefore(':') }
        println("حذف ${line(w)}: $n ← ${now.size}" + (if (same.isNotEmpty()) " ✗ لسه ظاهر: " + same.joinToString { it.kind + " " + it.addr } else " ✓"))
    }
    System.exit(0)
}
