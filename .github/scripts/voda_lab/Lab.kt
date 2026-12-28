package lab

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.net.ConnectionHunter
import com.redteam.snitunnel.net.MyServer
import com.redteam.snitunnel.net.ServerTester
import com.redteam.snitunnel.net.TriedMethods
import com.redteam.snitunnel.profile.AwgConf
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerCard
import com.redteam.snitunnel.profile.ServerCredentials
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.profile.withCard
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * موبايل المعمل: بيشغّل كود مستكشف المسارات الحقيقي على JVM عادي جوه namespace شبكته هي «فودافون المزيّفة».
 * الموبايل هنا = Context فيه إعدادات في الذاكرة وملفات في مجلد، والمحرّكات lib*.so بنسخة لينكس. الباقي كله كود التطبيق زي ما هو.
 */
class Prefs(private val file: File) : SharedPreferences {
    private val m = HashMap<String, Any?>()
    init { if (file.exists()) JSONObject(file.readText()).let { o -> o.keys().forEach { k ->
        val e = o.getJSONArray(k); m[k] = when (e.getString(0)) { "i" -> e.getInt(1); "l" -> e.getLong(1); "f" -> e.getDouble(1).toFloat()
            "b" -> e.getBoolean(1); "s" -> e.getString(1); else -> e.getJSONArray(1).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } } } } }
    @Synchronized private fun save() {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, JSONArray().put(when (v) { is Int -> "i"; is Long -> "l"; is Float -> "f"; is Boolean -> "b"; is String -> "s"; else -> "set" })
            .put(if (v is Set<*>) JSONArray(v) else v)) }
        file.parentFile!!.mkdirs(); val t = File(file.path + ".t"); t.writeText(o.toString()); t.renameTo(file)
    }
    @Suppress("UNCHECKED_CAST") @Synchronized private fun <T> g(k: String?, d: T): T = (m[k] ?: d) as T
    @Synchronized override fun getAll(): MutableMap<String, *> = HashMap(m)
    override fun getString(k: String?, d: String?): String? = g(k, d)
    override fun getStringSet(k: String?, d: MutableSet<String>?): MutableSet<String>? = g<Set<String>?>(k, d)?.toMutableSet()
    override fun getInt(k: String?, d: Int) = g(k, d)
    override fun getLong(k: String?, d: Long) = g(k, d)
    override fun getFloat(k: String?, d: Float) = g(k, d)
    override fun getBoolean(k: String?, d: Boolean) = g(k, d)
    @Synchronized override fun contains(k: String?) = m.containsKey(k)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val ch = LinkedHashMap<String, Any?>(); var wipe = false
        fun p(k: String?, v: Any?) = also { ch[k!!] = v }
        override fun putString(k: String?, v: String?) = p(k, v)
        override fun putStringSet(k: String?, v: MutableSet<String>?) = p(k, v?.toSet())
        override fun putInt(k: String?, v: Int) = p(k, v)
        override fun putLong(k: String?, v: Long) = p(k, v)
        override fun putFloat(k: String?, v: Float) = p(k, v)
        override fun putBoolean(k: String?, v: Boolean) = p(k, v)
        override fun remove(k: String?) = p(k, null)
        override fun clear() = also { wipe = true }
        override fun apply() { commit() }
        override fun commit(): Boolean { synchronized(this@Prefs) { if (wipe) m.clear(); ch.forEach { (k, v) -> if (v == null) m.remove(k) else m[k] = v }; save() }; return true }
    }
}

class Phone(private val dir: File, private val native: String) : ContextWrapper(null) {
    private val sp = HashMap<String, Prefs>()
    private val app = android.content.pm.ApplicationInfo().also { it.nativeLibraryDir = native; it.packageName = "com.redteam.snitunnel"; it.dataDir = dir.path }
    private val svc = mapOf<Class<*>, Any>(android.net.ConnectivityManager::class.java to android.net.ConnectivityManager(),
        android.net.wifi.WifiManager::class.java to android.net.wifi.WifiManager(), android.telephony.TelephonyManager::class.java to android.telephony.TelephonyManager())
    private val am = Class.forName("android.content.res.AssetManager").getDeclaredConstructor().newInstance() as android.content.res.AssetManager
    override fun getApplicationContext(): Context = this
    override fun getApplicationInfo() = app
    override fun getPackageName() = "com.redteam.snitunnel"
    override fun getFilesDir() = File(dir, "files").also { it.mkdirs() }
    override fun getCacheDir() = File(dir, "cache").also { it.mkdirs() }
    override fun getNoBackupFilesDir() = filesDir
    override fun getExternalFilesDir(t: String?): File? = null
    override fun getAssets() = am
    override fun getSharedPreferences(n: String, mode: Int): SharedPreferences = synchronized(sp) { sp.getOrPut(n) { Prefs(File(dir, "prefs/$n.json")) } }
    override fun getSystemServiceName(c: Class<*>) = c.name
    override fun getSystemService(n: String): Any? = svc.entries.firstOrNull { it.key.name == n }?.value
    override fun getPackageManager(): android.content.pm.PackageManager? = null
    override fun startService(i: android.content.Intent?): android.content.ComponentName? = null
    override fun startForegroundService(i: android.content.Intent?): android.content.ComponentName? = null
    override fun stopService(i: android.content.Intent?) = false
    override fun sendBroadcast(i: android.content.Intent?) {}
    override fun checkSelfPermission(p: String) = -1
    override fun getContentResolver(): android.content.ContentResolver? = null
}

/** الخادم بيتربط بنفس كود «خادمي» (MyServer.build) من البيانات اللي المعمل ولّدها */
private fun pair(ctx: Phone, c: JSONObject): String {
    MyServer.credId(ctx)?.let { return it }
    val card = c.optJSONObject("card")?.let { ServerCard.fromJson(it) }
    var cred = ServerCredentials(name = "خادمي", domain = card?.domain.orEmpty(), serverIp = c.getString("ip"))
    if (card != null) cred = cred.withCard(card)
    cred = cred.copy(serverIp = c.getString("ip"), sshUser = "", sshPass = "", hyPassword = c.optString("hyPw"), hyPin = c.optString("hyPin"), hyHop = c.optString("hyHop"))
    CredentialsRepository(ctx).upsert(cred)
    ctx.getSharedPreferences(MyServer.PREF, 0).edit().putString("cred_id", cred.id).apply()
    val awg = c.optString("awg").takeIf { it.isNotBlank() }?.let { AwgConf.parse(it) }
    val b = MyServer::class.java.declaredMethods.first { it.name == "build" && it.parameterCount == 4 }.also { it.isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    (b.invoke(MyServer, cred, card, c.optString("hyPw").isNotBlank(), awg) as List<ServerProfile>).forEach { ProfileStore.get(ctx).upsert(it) }
    return cred.id
}

/** نقطة بداية تانية غير مستكشف المسارات: "com.x.Object.method" بتاخد (Context, String) أو (Context) */
private fun call(entry: String, ctx: Context, key: String) {
    val k = Class.forName(entry.substringBeforeLast('.')); val n = entry.substringAfterLast('.')
    val me = k.fields.firstOrNull { it.name == "INSTANCE" }?.get(null)
    val all = k.methods.filter { it.name == n || it.name == "$n\$default" }.sortedBy { it.parameterCount }
    val m = all.firstOrNull { it.name == n && it.parameterCount in 1..2 && it.parameterTypes[0] == Context::class.java } ?: all.first { it.name != n }
    if (m.name == n) m.invoke(me, *(if (m.parameterCount == 1) arrayOf<Any?>(ctx) else arrayOf<Any?>(ctx, key)))
    else m.invoke(null, *Array<Any?>(m.parameterCount) { i -> when (m.parameterTypes[i]) { Context::class.java -> ctx; String::class.java -> key
        Int::class.java -> if (i == m.parameterCount - 2) 0b1111100 else 0; Long::class.java -> 0L; Boolean::class.java -> false; else -> if (i == 0) me else null } })
}

/** مستكشف الواي فاي (2.99.52) له حالة لوحده — النسخ القديمة مافيهاش الكلاس */
private val wifi = runCatching { Class.forName("com.redteam.snitunnel.net.WifiHunter") }.getOrNull()
/** اللي مستكشف الواي فاي نفسه بيقول إنه استهلكه (WifiHunter.state.bytes) */
private fun wifiBytes(): Long = wifi?.let { runCatching {
    val s = (it.getMethod("getState").invoke(it.getField("INSTANCE").get(null)) as kotlinx.coroutines.flow.StateFlow<*>).value!!
    s.javaClass.getMethod("getBytes").invoke(s) as Long }.getOrNull() } ?: 0L
private fun wifiRunning() = wifi?.let { it.getMethod("isRunning").invoke(it.getField("INSTANCE").get(null)) } == true

fun main(a: Array<String>) {
    val c = JSONObject(File(a[0]).readText()); val dir = File(c.getString("dir"))
    java.util.Locale.setDefault(java.util.Locale.US)
    // أندرويد عنده مطابقة أسماء حقيقية هنا، وJVM العادي بيرجّع «لأ» دايماً
    javax.net.ssl.HttpsURLConnection.setDefaultHostnameVerifier(okhttp3.internal.tls.OkHostnameVerifier)
    val ctx = Phone(dir, c.getString("native"))
    val out = File(c.getString("events")).bufferedWriter(); var t0 = System.nanoTime()
    fun t() = Math.round((System.nanoTime() - t0) / 1e7) / 100.0
    fun ev(e: String, vararg kv: Pair<String, Any?>) = synchronized(out) {
        out.write(JSONObject().put("t", t()).put("e", e).also { o -> kv.forEach { (k, v) -> o.put(k, v) } }.toString()); out.newLine(); out.flush() }
    // نفس ترتيب SniApp.onCreate في اللي مستكشف المسارات محتاجه
    AppLog.init(ctx)
    listOf("TlsTricks.load", "HyQuic.load", "CfIps.init", "CfSaver.init").forEach { runCatching { call("com.redteam.snitunnel.net.$it", ctx, "") }.onFailure { e -> println("$it: $e") } }
    ServerTester.nativeLibDir = c.getString("native"); ServerTester.appContext = ctx
    val key = pair(ctx, c.getJSONObject("server"))
    runCatching { MyServer.addH3Variant(ctx) }
    ev("methods", "x" to JSONArray(ProfileStore.get(ctx).profiles.value.map { it.name }))
    c.optJSONArray("truth")?.let { x -> truth(ctx, x, ::ev); out.close(); Runtime.getRuntime().halt(0) }
    val limit = c.optDouble("limit", 600.0); val started = System.currentTimeMillis(); t0 = System.nanoTime()
    ev("start", "u" to started / 1000.0); call(c.optString("entry").ifBlank { "com.redteam.snitunnel.net.ConnectionHunter.start" }, ctx, key)
    var seen = emptySet<String>(); var att: List<Any> = emptyList(); var st = ""; var found = 0; var tried = 0; var logs = AppLog.entries.value.size; var idle = 0
    while (t() < limit) {
        val s = ConnectionHunter.state.value
        if (s.status != st) { st = s.status; ev("status", "x" to st, "tried" to s.tried, "bytes" to s.bytes) }
        if (s.recent !== att) { s.recent.takeWhile { x -> att.none { it === x } }.reversed().forEach { ev("try", "stage" to it.stage, "ok" to it.ok, "label" to it.label, "note" to it.note) }; att = s.recent }
        TriedMethods.entries.value.filter { it.liveAt >= started && it.sig !in seen }.forEach { seen = seen + it.sig
            ev("live", "sig" to it.sig, "label" to it.label, "p" to it.profile.toJson()) }
        if (s.found.size > found) { found = s.found.size; ev("found", "n" to found, "x" to s.found.last()) }
        if (s.tried / 25 != tried) { tried = s.tried / 25; ev("tried", "n" to s.tried, "bytes" to s.bytes, "ring" to s.ring) }
        if (!wifiRunning() && (!s.running || s.waitUntil > 0)) { if (++idle > 20) break } else idle = 0
        Thread.sleep(50)
    }
    val s = ConnectionHunter.state.value
    ev("end", "running" to s.running, "tried" to s.tried, "bytes" to s.bytes + wifiBytes(), "found" to JSONArray(s.found), "wait" to s.waitWhy, "error" to s.error, "partials" to s.partials)
    ConnectionHunter.stop(); wifi?.let { runCatching { it.getMethod("stop").invoke(it.getField("INSTANCE").get(null)) } }; Thread.sleep(500)
    val live = TriedMethods.entries.value.filter { it.liveAt >= started && it.live() }.sortedBy { x -> seen.indexOf(x.sig) }
    // النتيجة اتحفظت؟ والاتصال هياخد نفس الطريق اللي كسب؟ (نفس الدالة اللي خدمة الـ VPN بتناديها)
    wifi?.let { k -> runCatching {
        val me = k.getField("INSTANCE").get(null); val net = com.redteam.snitunnel.NetworkMemory.current(ctx).first
        val f = k.getMethod("forConnect", Context::class.java, String::class.java, ServerProfile::class.java)
        ev("fast", "same" to ProfileStore.get(ctx).profiles.value.map { b -> (f.invoke(me, ctx, net, b) as ServerProfile?)?.let { p ->
            live.any { it.profile.copy(id = "", name = "") == p.copy(id = "", name = "") } to (ProfileStore.get(ctx).get(p.id) != null) }.toString() }.groupingBy { it }.eachCount().toString(),
            "other" to (f.invoke(me, ctx, "wifi:تاني", ProfileStore.get(ctx).profiles.value.first()) == null))
    }.onFailure { e -> ev("fast", "err" to e.toString()) } }
    // لحد 4 طرق: واحدة من كل نوع الأول
    val pick = (live.distinctBy { com.redteam.snitunnel.net.CardGen.family(it.profile) } + live).distinct().take(4)
    if (c.optInt("hold", 0) > 0) hold(pick, c.getInt("hold"), ::ev)
    // الواي فاي: سرعة الطريق اللي زرار الاتصال هيمشي فيه فعلاً (لو النسخة بتختار الأسرع)
    if (c.optBoolean("speed")) wifi?.let { k -> runCatching {
        val b = ProfileStore.get(ctx).profiles.value.first(); val net = com.redteam.snitunnel.NetworkMemory.current(ctx).first
        (k.getMethod("forConnect", Context::class.java, String::class.java, ServerProfile::class.java).invoke(k.getField("INSTANCE").get(null), ctx, net, b) as ServerProfile?)
            ?.let { ev("speed", "sig" to "connect", "label" to it.name, "mbps" to speed(ctx, it)) } }.onFailure { e -> ev("speed_err", "x" to e.toString()) } }
    if (c.optBoolean("speed")) pick.forEach { e -> ev("speed", "sig" to e.sig, "label" to e.label, "mbps" to speed(ctx, e.profile)) }
    out.close(); Runtime.getRuntime().halt(0)
}

/** بعد الاستكشاف: كل طريقة اتقال عليها شغّالة بتتفتح تاني بمحرّك التطبيق نفسه، وبتفضل متصلة [sec] ثانية (نجاح كاذب = مابتكملش) */
private fun hold(live: List<TriedMethods.Entry>, sec: Int, ev: (String, Array<out Pair<String, Any?>>) -> Unit) {
    for (e in live) runCatching {
        val r = kotlinx.coroutines.runBlocking { ServerTester.verify(e.profile, sec) { } }
        ev("hold", arrayOf("sig" to e.sig, "ok" to r.ok, "why" to r.reason, "bytes" to r.bytes))
    }.onFailure { x -> ev("hold", arrayOf("sig" to e.sig, "ok" to false, "why" to x.toString())) }
}

/** سرعة الطريقة فعلاً (ميجابت): 4 تنزيلات مع بعض من جوه النفق لمدة 6 ثواني (زي صفحة أو فيديو)، من غير أول ثانية */
private fun speed(ctx: Context, p: ServerProfile): Double = runCatching {
    val port = java.net.ServerSocket(0).use { it.localPort }
    val f = ServerTester::class.java.declaredFields.first { it.name == "noProtect" }.also { it.isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    val m = com.redteam.snitunnel.vpn.TunnelManager(protector = f.get(ServerTester) as com.redteam.snitunnel.net.Protector, nativeLibDir = ServerTester.nativeLibDir,
        workDir = ctx.cacheDir.absolutePath, socksPort = port, trial = true)
    try {
        m.connect(com.redteam.snitunnel.net.AddressBook.applyAuto(ctx, com.redteam.snitunnel.vpn.ConfigBuilder.build(p) { ProfileStore.get(ctx).get(it) }))
        val n = java.util.concurrent.atomic.AtomicLong(); val stop = System.nanoTime() + 7_000_000_000L
        val th = (1..4).map { Thread { runCatching {
            val u = java.net.URL("https://speed.cloudflare.com/__down?bytes=60000000").openConnection(java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", port)))
            u.connectTimeout = 7000; u.readTimeout = 5000; val b = ByteArray(65536)
            u.getInputStream().use { i -> while (System.nanoTime() < stop) { val k = i.read(b); if (k < 0) break; n.addAndGet(k.toLong()) } }
        } }.apply { isDaemon = true; start() } }
        Thread.sleep(1500); val a = n.get(); val t = System.nanoTime(); Thread.sleep(5000)
        val r = (n.get() - a) * 8e3 / (System.nanoTime() - t); th.forEach { it.interrupt() }; Math.round(r * 100) / 100.0
    } finally { runCatching { m.disconnect() } }
}.getOrElse { println("speed: $it"); -1.0 }

/** «الحقيقة»: سرعة كل طريقة ممكنة على اليوم ده من غير مستكشف — عشان نعرف أحسن حاجة كانت متاحة */
private fun truth(ctx: Context, hosts: JSONArray, ev: (String, Array<out Pair<String, Any?>>) -> Unit) {
    val all = ProfileStore.get(ctx).profiles.value; fun by(n: String) = all.first { it.name == MyServer.PREFIX + n }
    val r = by("VLESS · Reality"); val h = by("Hysteria2"); val t = by("Trojan · WS · TLS")
    val list = listOf("reality youtube" to r, "reality google" to r.copy(vSni = "www.google.com", vHost = "www.google.com"), "reality speedtest" to r.copy(vSni = "www.speedtest.net", vHost = "www.speedtest.net"),
        "hysteria youtube" to h.copy(hyHop = ""), "hysteria google :8080" to h.copy(hyHop = "", hyPort = 8080, hySni = "www.google.com"), "awg youtube" to by("AmneziaWG")) +
        (0 until hosts.length()).map { "trojan " + hosts.getString(it) to t.copy(vServer = hosts.getString(it)) }
    list.forEach { (n, p) -> ev("speed", arrayOf("label" to n, "mbps" to speed(ctx, p))) }
}

/** حزمة I1 من كود التطبيق نفسه، لملف AmneziaWG بتاع المعمل */
object I1 { @JvmStatic fun main(a: Array<String>) = println(com.redteam.snitunnel.profile.QuicInitial.i1(a[0])) }
