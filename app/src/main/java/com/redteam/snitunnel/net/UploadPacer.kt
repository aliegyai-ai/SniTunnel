package com.redteam.snitunnel.net

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.TrafficStats
import android.os.Build
import android.os.Process
import android.system.Os
import android.system.OsConstants
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.tun2socks.TProxyService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** ping من غير root (نفس طريقة [NetworkDoctor])، بس من غير ما كل سؤال يستنى اللي قبله */
private class PingRtt(ip: String) : RttProbe() {
    private val to = InetAddress.getByName(ip)
    private val fd = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMP)
    @Volatile private var open = true

    init {
        Os.setsockoptTimeval(fd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVTIMEO, android.system.StructTimeval.fromMillis(1000))
        thread(name = "pace-ping", isDaemon = true) {
            val b = ByteArray(200)
            while (open) try {
                val n = Os.recvfrom(fd, b, 0, b.size, 0, null as InetSocketAddress?)
                if (n >= 12 && b[0].toInt() == 0) reply(ByteBuffer.wrap(b, 8, 4).int)
            } catch (_: android.system.ErrnoException) { if (open) Thread.sleep(20) } catch (_: Exception) { break }
            runCatching { Os.close(fd) }
        }
    }
    override fun send(id: Int) {
        val p = ByteBuffer.allocate(20).put(8).put(0).putShort(0).putShort(0).putShort(id.toShort()).putInt(id).array()
        try { Os.sendto(fd, p, 0, p.size, 0, to, 0) } catch (_: Exception) { drop(id) }
    }
    override fun close() { open = false }
}

/**
 * 2.99.64 «منظّم الرفع» (problems.md #126) على الهاتف. الحسابات في [PaceBrain]، والتنفيذ جوه hev، والمكان ده بيوصّلهم ببعض:
 *
 * - وإنت متصل: الخدمة بتنادي [tick] كل ثانية. واي فاي (أو سلك) بس؛ بيانات الجوال زمن الرد فيها بيتقلّب لوحده فالحكم منه غلط.
 * - وقت بحث مستكشف المسارات من غير نفق: [Hunt] بيفتح ممر مؤقت ([com.redteam.snitunnel.vpn.PaceVpnService]) لو فيه حاجة بترفع فعلاً.
 * - تطبيق «خارج التمويه» بيرفع كتير: بيعدّي من الممر عشان رفعه يتنظّم، ويخرج مباشر بعنوانه الحقيقي ([through]). محتاج صلاحية الاستخدام.
 *
 * مفيش تطبيق بيتوقّف في أي حالة.
 */
object UploadPacer {
    private const val TAG = "UploadPacer"
    private const val PREF = "upload_pacer"
    private const val ASK_PORT = 1094
    const val DIRECT_PORT = 1095
    private const val PROBE = "1.1.1.1"
    /** رفع من برّه النفق يستاهل ندوّر على صاحبه: 320 كيلوبت */
    private const val HEAVY = 40_000.0
    private const val PROOF_EVERY = 20 * 3_600_000L

    /** سرعة التنزيل وزمن الرد والرفع شغّال: من غير المنظّم ومعاه */
    data class Proof(val before: Double, val after: Double, val beforeMs: Int, val afterMs: Int, val at: Long)
    data class Ui(
        val on: Boolean = true,
        /** شغّال على الشبكة دي · فيه رفع بيتنظّم دلوقتي · السرعة المسموحة (Mbps، 0 = لسه بيقيس) */
        val running: Boolean = false, val active: Boolean = false, val up: Double = 0.0,
        val hunt: Boolean = false, val proof: Proof? = null, val proving: Boolean = false,
        /** أسماء تطبيقات «خارج التمويه» اللي رفعها بيتنظّم · فيه رفع من برّه ومش عارفين مين (الصلاحية مش ممنوحة) */
        val outside: List<String> = emptyList(), val needUsage: Boolean = false
    )
    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = sp(ctx).getBoolean("on", true)
    fun setEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("on", on).apply()
        _ui.value = _ui.value.copy(on = on)
        if (!on) { drop(ctx, "أُوقف المنظّم"); stop() }
        SpeedLimit.apply(ctx)
    }

    /** حد الرفع اليدوي شغّال؟ هو اللي ماسك الرفع، ومش محتاجين الاتنين */
    fun wants(ctx: Context, netKey: String) = enabled(ctx) && WifiHunter.handles(netKey) && !SpeedLimit.upActive()

    /** مخازن الرفع جوه الهاتف صغيرة ([SpeedLimit.RCVBUF_BYTES])؟ من غيرها الميجات بتتخزّن قبل المنظّم، وبيفضل يفضّيها 9 ثواني */
    @Volatile var armed = false
        private set
    fun arm(ctx: Context, netKey: String): Boolean { armed = enabled(ctx) && WifiHunter.handles(netKey); return armed }

    /** آخر رقم للشبكة دي — للشاشة قبل ما أي حاجة تبدأ */
    fun load(ctx: Context) { val k = NetworkMemory.current(ctx).first; _ui.value = _ui.value.copy(on = enabled(ctx), proof = proof(ctx, k)) }

    /** سطر الشاشة الرئيسية (فاضي = مفيش رفع بيتنظّم دلوقتي) */
    fun homeLine(): String = _ui.value.let { if (it.active && it.up > 0) "منظّم الرفع يعمل: ↑ ${String.format(java.util.Locale.US, "%.1f", it.up)} ميغابت/ث" else "" }

    // ───────────────────────── الحلقة ─────────────────────────

    private class Run(val net: String, val brain: PaceBrain, val probe: RttProbe, val iface: String?, val hunt: Boolean) {
        lateinit var loop: PaceLoop
        @Volatile var active = false; @Volatile var since = 0L; @Volatile var savedAt = 0L; @Volatile var proofAt = 0L
        var logged = PaceBrain.St.START; var logAt = 0L
    }
    @Volatile private var run: Run? = null

    private fun iface(ctx: Context): String? = runCatching {
        NetworkMemory.physical(ctx)?.let { ctx.getSystemService(ConnectivityManager::class.java).getLinkProperties(it)?.interfaceName }
    }.getOrNull()

    private fun txOf(i: String?) = if (i != null && Build.VERSION.SDK_INT >= 31) TrafficStats.getTxBytes(i) else -1L
    private fun rxOf(i: String?) = if (i != null && Build.VERSION.SDK_INT >= 31) TrafficStats.getRxBytes(i) else -1L

    @Synchronized private fun start(ctx: Context, net: String, hunt: Boolean) {
        halt()
        val app = ctx.applicationContext; val p = sp(app)
        val rate = p.getFloat("r_$net", 0f).toDouble(); val base = p.getInt("b_$net", 0)
        val nic = iface(app)
        val probe = EitherRtt({ PingRtt(PROBE) }, { TcpRtt(PROBE) })
        val r = Run(net, PaceBrain(rate, base), probe, nic, hunt)
        r.loop = PaceLoop(r.brain, probe, { runCatching { TProxyService.TProxySetPace(it) } }, {
            val s = runCatching { TProxyService.TProxyPaceStats() }.getOrNull()
            val rx = rxOf(nic).takeIf { it >= 0 } ?: runCatching { TProxyService.TProxyGetStats()?.getOrNull(3) }.getOrNull() ?: 0L
            if (s == null || s.size < 2) null else longArrayOf(s[0], s[1], rx)
        }, { txOf(nic) }) { b, on -> seen(app, r, b, on) }
        run = r
        _ui.value = _ui.value.copy(running = true, active = false, up = 0.0, hunt = hunt, proof = proof(app, net))
        AppLog.i(TAG, "منظّم الرفع جاهز" + (if (hunt) " وقت البحث" else "") + if (rate > 0) " — يبدأ من ${mb(rate)} Mbps (آخر قياس لهذه الشبكة)" else " — سيقيس سعة الرفع عند أول رفع كبير")
    }

    private fun mb(b: Double) = String.format(java.util.Locale.US, "%.1f", b * 8 / 1e6)

    private fun seen(ctx: Context, r: Run, b: PaceBrain, on: Boolean) {
        if (run !== r) return
        val now = System.currentTimeMillis()
        val act = on && b.busy() && b.state != PaceBrain.St.OFF
        if (act && !r.active) r.since = now
        r.active = act
        val up = if (b.state == PaceBrain.St.START || b.state == PaceBrain.St.OFF) 0.0 else Math.round(b.rate * 8 / 1e5) / 10.0
        val u = _ui.value
        if (u.active != act || u.up != up) _ui.value = u.copy(active = act, up = up)
        if (b.steady > 0 && now - r.savedAt > 30_000) { r.savedAt = now; save(ctx, r) }
        // سطر لكل تغيير مهم، ومش أكتر من سطر كل 20 ثانية
        if (b.state != r.logged && now - r.logAt > 20_000) {
            r.logged = b.state; r.logAt = now
            AppLog.i(TAG, when (b.state) {
                PaceBrain.St.START -> "رفع كبير بدأ — أقيس سعة الخط"
                PaceBrain.St.HOLD -> "الرفع منظّم عند ${mb(b.rate)} Mbps · زمن الرد ${b.base + b.bloat.coerceAtLeast(0)} مللي ثانية (الخط الهادئ ${b.base})"
                PaceBrain.St.DRAIN -> "الرفع تراكم في الموجّه (تأخير ${b.bloat} مللي ثانية) — أُهدّئه"
                PaceBrain.St.BLAMELESS -> "التأخير الآن من التنزيل لا من الرفع — أترك الرفع كما هو"
                PaceBrain.St.OFF -> "زمن الرد لا يُقاس على هذه الشبكة — الرفع بلا تنظيم"
            })
        }
    }

    private fun save(ctx: Context, r: Run) {
        if (r.brain.steady > 0) sp(ctx).edit().putFloat("r_${r.net}", r.brain.steady.toFloat()).putInt("b_${r.net}", r.brain.base).apply()
    }

    @Synchronized private fun halt() { val r = run ?: return; run = null; r.loop.stop() }

    fun stop() {
        halt(); closeSplit()
        _ui.value = _ui.value.copy(running = false, active = false, up = 0.0, hunt = false, proving = false, outside = emptyList(), needUsage = false)
    }

    // ───────────────────────── وإنت متصل ─────────────────────────

    /** كل ثانية من مراقب الاتصال */
    fun tick(ctx: Context, netKey: String, connected: Boolean, socksPort: Int) {
        if (!connected) return
        val r = run
        if (!wants(ctx, netKey)) { if (r != null) { drop(ctx, "لا تنظيم على هذه الشبكة"); stop() }; return }
        if (r == null || r.net != netKey || r.hunt) { if (r != null) drop(ctx, "تغيّرت الشبكة"); start(ctx, netKey, hunt = false); return }
        outside(ctx, r)
        if (wantsProof(ctx, r)) prove(ctx, r, socksPort)
    }

    // «قبل وبعد»: قياس واحد في اليوم لكل شبكة، والرفع شغّال فعلاً ← الرقم من خطه هو
    private fun proof(ctx: Context, net: String): Proof? = sp(ctx).getString("p_$net", null)?.split(',')?.let { a ->
        runCatching { Proof(a[0].toDouble(), a[1].toDouble(), a[2].toInt(), a[3].toInt(), a[4].toLong()) }.getOrNull()
    }
    private fun wantsProof(ctx: Context, r: Run): Boolean {
        val now = System.currentTimeMillis()
        return r.active && now - r.since > 20_000 && r.brain.state == PaceBrain.St.HOLD && !_ui.value.proving && !WifiHunter.isRunning() &&
            now - r.proofAt > 10 * 60_000 && now - (proof(ctx, r.net)?.at ?: 0) > PROOF_EVERY
    }

    private fun prove(ctx: Context, r: Run, socksPort: Int) {
        r.proofAt = System.currentTimeMillis(); _ui.value = _ui.value.copy(proving = true)
        thread(name = "pace-proof", isDaemon = true) {
            try {
                val px = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
                val afterMs = r.probe.current(); val after = ServerTester.downloadMbpsVia(px, 3)
                r.loop.hold = true
                Thread.sleep(5000)
                val beforeMs = r.probe.current(); val before = ServerTester.downloadMbpsVia(px, 3)
                r.loop.hold = false
                Thread.sleep(3000)
                // الرفع خلص في النص؟ المقارنة مالهاش معنى
                if (run === r && r.active && beforeMs >= 0 && afterMs >= 0) {
                    val p = Proof(before, after, beforeMs, afterMs, System.currentTimeMillis())
                    sp(ctx).edit().putString("p_${r.net}", "${p.before},${p.after},${p.beforeMs},${p.afterMs},${p.at}").apply()
                    _ui.value = _ui.value.copy(proof = p)
                    AppLog.i(TAG, String.format(java.util.Locale.US, "التنزيل أثناء الرفع: دون المنظّم %.1f Mbps (زمن الرد %d) — ومعه %.1f Mbps (زمن الرد %d)", before, beforeMs, after, afterMs))
                }
            } catch (e: Exception) { AppLog.w(TAG, "تعذّر قياس الفرق الآن: ${e.message}") }
            finally { r.loop.hold = false; _ui.value = _ui.value.copy(proving = false) }
        }
    }

    // ───────────────────────── «خارج التمويه» ─────────────────────────

    /** تطبيقات «خارج التمويه» اللي بتعدّي من الممر عشان رفعها يتنظّم، وبتخرج مباشر */
    @Volatile var through: Set<String> = emptySet()
        private set
    @Volatile private var uids: Set<Int> = emptySet()
    @Volatile private var looking = false
    private var outAt = 0L; private var outTx = 0L; private var outOwn = 0L; private var outRate = 0.0; private var lookedAt = 0L
    private var direct: java.lang.Process? = null
    private var asker: ServerSocket? = null

    private fun outsideApps(ctx: Context): Set<String> {
        val st = AppSettings(ctx)
        if (st.perAppMode == "include") return emptySet()
        return st.bypassApps(if (NetworkMemory.current(ctx).first.startsWith("wifi")) "wifi" else "cell") + (if (st.perAppMode == "exclude") st.perAppList else emptySet()) - ctx.packageName
    }

    /** اللي خرج من الهاتف ومش من عندنا (تطبيقنا هو اللي شايل النفق) = تطبيقات من برّه النفق */
    private fun outside(ctx: Context, r: Run) {
        if (through.isNotEmpty() && direct?.isAlive != true) { drop(ctx, "توقّف المخرج المباشر"); lookedAt = System.currentTimeMillis(); return }
        val now = System.currentTimeMillis(); val tx = txOf(r.iface); val own = TrafficStats.getUidTxBytes(Process.myUid())
        if (tx < 0 || own < 0 || Build.VERSION.SDK_INT < 29) return
        if (outAt > 0 && now - outAt in 500..5000) {
            val x = ((tx - outTx) - (own - outOwn)).coerceAtLeast(0) * 1000.0 / (now - outAt)
            outRate = outRate * .9 + x * .1
        } else outRate = 0.0
        outAt = now; outTx = tx; outOwn = own
        if (outRate < HEAVY || looking || now - lookedAt < 60_000) return
        lookedAt = now
        val list = outsideApps(ctx) - through
        if (list.isEmpty()) return
        if (!UsageAccess.granted(ctx)) { if (!_ui.value.needUsage) { _ui.value = _ui.value.copy(needUsage = true); AppLog.i(TAG, "تطبيق «خارج التمويه» يرفع الآن — امنح صلاحية «الوصول إلى بيانات الاستخدام» ليُنظَّم رفعه أيضاً") }; return }
        looking = true
        thread(name = "pace-who", isDaemon = true) {
            try {
                val a = sent(ctx); Thread.sleep(15_000); val b = sent(ctx)
                val pm = ctx.packageManager
                val heavy = list.filter { p -> runCatching { pm.getApplicationInfo(p, 0).uid }.getOrNull()?.let { u -> (b[u] ?: 0) - (a[u] ?: 0) > HEAVY / 2 * 15 } == true }
                if (heavy.isNotEmpty() && run === r) add(ctx, heavy)
            } catch (e: Exception) { AppLog.w(TAG, "تعذّر معرفة التطبيق الذي يرفع", e) } finally { looking = false }
        }
    }

    /** كام بايت رفع كل تطبيق على الواي فاي (آخر ساعتين) */
    private fun sent(ctx: Context): Map<Int, Long> {
        val nsm = ctx.getSystemService(NetworkStatsManager::class.java) ?: return emptyMap()
        val now = System.currentTimeMillis(); val out = HashMap<Int, Long>(); val b = NetworkStats.Bucket()
        @Suppress("DEPRECATION")
        nsm.querySummary(ConnectivityManager.TYPE_WIFI, null, now - 2 * 3_600_000, now + 60_000).use { s ->
            while (s.hasNextBucket()) { s.getNextBucket(b); out[b.uid] = (out[b.uid] ?: 0) + b.txBytes }
        }
        return out
    }
    private inline fun NetworkStats.use(f: (NetworkStats) -> Unit) = try { f(this) } finally { close() }

    @Synchronized private fun add(ctx: Context, pkgs: List<String>) {
        val pm = ctx.packageManager
        openSplit(ctx)
        through = through + pkgs
        uids = through.mapNotNull { p -> runCatching { pm.getApplicationInfo(p, 0).uid }.getOrNull() }.toSet()
        val names = through.map { p -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p) }
        _ui.value = _ui.value.copy(outside = names, needUsage = false)
        AppLog.i(TAG, "«خارج التمويه»: ${names.joinToString("، ")} — يُنظَّم رفعه ويبقى بعنوانك الحقيقي")
        reapply(ctx)
    }

    private fun reapply(ctx: Context) = runCatching {
        ctx.startService(Intent(ctx, com.redteam.snitunnel.vpn.SshVpnService::class.java).setAction(com.redteam.snitunnel.vpn.SshVpnService.ACTION_REAPPLY_APPS))
    }

    /** نرجّع التطبيقات برّه زي ما كانت */
    private fun drop(ctx: Context, why: String) {
        val had = through.isNotEmpty(); closeSplit()
        if (had && VpnStateHolder.status.value == VpnStatus.CONNECTED) { AppLog.i(TAG, "$why — تعود تطبيقات «خارج التمويه» كما كانت"); reapply(ctx) }
    }

    /** المخرج المباشر + اللي بيجاوب hev «الاتصال ده تبع مين؟» */
    private fun openSplit(ctx: Context) {
        if (direct?.isAlive == true && asker?.isClosed == false) return
        closeSplit()
        direct = startDirect(ctx)
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val ss = ServerSocket(ASK_PORT, 64, InetAddress.getByName("127.0.0.1")); asker = ss
        repeat(2) {
            thread(name = "pace-ask", isDaemon = true) {
                val m = ByteArray(13)
                while (!ss.isClosed) try {
                    ss.accept().use { c ->
                        c.soTimeout = 1000
                        java.io.DataInputStream(c.getInputStream()).readFully(m)
                        c.getOutputStream().write(if (owner(cm, m) in uids) 1 else 0)
                    }
                } catch (_: Exception) {}
            }
        }
        TProxyService.TProxySetSplit(ASK_PORT, DIRECT_PORT)
    }

    /** [عنوان التطبيق 4، الوجهة 4، منفذه 2، منفذ الوجهة 2، البروتوكول 1] */
    private fun owner(cm: ConnectivityManager, m: ByteArray): Int = runCatching {
        val b = ByteBuffer.wrap(m); fun ip() = InetAddress.getByAddress(ByteArray(4).also { b.get(it) })
        val src = ip(); val dst = ip(); val sp = b.short.toInt() and 0xffff; val dp = b.short.toInt() and 0xffff
        if (Build.VERSION.SDK_INT >= 29) cm.getConnectionOwnerUid(b.get().toInt(), InetSocketAddress(src, sp), InetSocketAddress(dst, dp)) else -1
    }.getOrDefault(-1)

    @Synchronized private fun closeSplit() {
        if (asker != null) runCatching { TProxyService.TProxySetSplit(0, 0) }
        runCatching { asker?.close() }; asker = null
        direct?.destroy(); direct = null
        through = emptySet(); uids = emptySet()
        if (_ui.value.outside.isNotEmpty()) _ui.value = _ui.value.copy(outside = emptyList())
    }

    // ───────────────────────── المخرج المباشر ─────────────────────────

    /** عنوان DNS الوهمي في الممر المؤقت: `keeper direct` بيبعته لخادم الشبكة الحقيقي */
    const val HUNT_DNS = "198.18.0.53"

    fun startDirect(ctx: Context): java.lang.Process {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, KeeperBridge.BIN)
        val dns = runCatching {
            NetworkMemory.physical(ctx)?.let { ctx.getSystemService(ConnectivityManager::class.java).getLinkProperties(it) }?.dnsServers
                ?.filterIsInstance<java.net.Inet4Address>()?.mapNotNull { it.hostAddress }
        }.getOrNull().orEmpty()
        val p = ProcessBuilder(bin.path, "direct", "-listen", "127.0.0.1:$DIRECT_PORT", "-dns", dns.joinToString(","), "-vdns", HUNT_DNS)
            .redirectErrorStream(true).start()
        val ready = CountDownLatch(1); var ok = false
        thread(name = "pace-direct", isDaemon = true) {
            runCatching { p.inputStream.bufferedReader().forEachLine { if (it.trim() == "READY") { ok = true; ready.countDown() } } }
            ready.countDown()
        }
        ready.await(5, TimeUnit.SECONDS)
        if (!ok) { p.destroy(); throw java.io.IOException("المخرج المباشر لم يبدأ") }
        return p
    }

    // ───────────────────────── وقت البحث ─────────────────────────

    /** النفق الحقيقي هيبدأ: الممر المؤقت يتقفل الأول */
    fun endHunt() { stopHunt(); com.redteam.snitunnel.vpn.PaceVpnService.shut() }
    private fun stopHunt() { if (run?.hunt == true) stop() }

    /**
     * طول البحث: لو التطبيقات التانية بترفع أكتر من [HEAVY] ومفيش نفق ولا تطبيق VPN تاني، بنفتح الممر المؤقت. فتحه بيخلّي التطبيقات
     * المفتوحة تعيد اتصالها لحظة، فمابنفتحوش من غير داعي.
     */
    class Hunt(ctx: Context, private val net: String) : AutoCloseable {
        private val app = ctx.applicationContext
        @Volatile private var live = true
        @Volatile private var tries = 0
        /** أعلى رفع من التطبيقات التانية في البحث (بايت/ث) · اتقاس أصلاً؟ */
        @Volatile private var peak = 0.0
        @Volatile private var looked = false
        @Volatile private var denied = false
        @Volatile private var worked = false
        /** 2.99.66 (#130): سطر «منظّم الرفع» في تقرير البحث */
        fun note(): String = "منظّم الرفع: " + when {
            Build.VERSION.SDK_INT < 31 -> "غير متاح على هذا الإصدار من أندرويد"
            worked -> "عمل أثناء البحث (رفعت التطبيقات حتى ${mb(peak)} Mbps)"
            !enabled(app) -> "متوقف من الإعدادات"
            !wants(app, net) -> "لا يعمل هنا (حد السرعة مفعّل أو الشبكة ليست واي فاي)"
            !looked -> "لم يبدأ"
            denied -> "احتاج إليه البحث ولم يُفتح: لا إذن VPN، أو يعمل تطبيق VPN آخر"
            tries > 0 -> "احتاج إليه البحث ولم يُفتح"
            peak > HEAVY -> "لم يعمل (رفعت التطبيقات حتى ${mb(peak)} Mbps للحظات، أو كان الاتصال يعمل أثناء البحث)"
            else -> "لم يلزم (أعلى رفع من التطبيقات ${mb(peak)} Mbps)"
        }
        /** الممر اشتغل في البحث ده؟ — اللي اتقاس قبله اتقاس على خط مزحوم */
        @Volatile var openedAt = 0L
            private set
        private val th = thread(name = "pace-hunt", isDaemon = true) { try { watch() } catch (_: InterruptedException) {} catch (e: Exception) { AppLog.w(TAG, "منظّم الرفع وقت البحث", e) } }

        private fun watch() {
            if (Build.VERSION.SDK_INT < 31) return
            val nic = iface(app); var tx = txOf(nic); var own = TrafficStats.getUidTxBytes(Process.myUid()); var hot = 0
            while (live) {
                Thread.sleep(1000)
                val t = txOf(nic); val o = TrafficStats.getUidTxBytes(Process.myUid())
                val others = (t - tx) - (o - own); tx = t; own = o
                looked = true; if (openedAt == 0L && others > peak) peak = others.toDouble()
                if (openedAt > 0) { if (!com.redteam.snitunnel.vpn.PaceVpnService.isOpen && VpnStateHolder.status.value == VpnStatus.DISCONNECTED && tries < 2) openedAt = 0 else continue }
                hot = if (others > HEAVY) hot + 1 else 0
                if (hot < 2 || tries >= 2 || !idle() || !wants(app, net)) continue
                if (android.net.VpnService.prepare(app) != null) { denied = true; return }   // الإذن مش معانا أو تطبيق VPN تاني شغّال
                tries++; hot = 0
                AppLog.i(TAG, "تطبيقات الهاتف ترفع ${mb(others.toDouble())} Mbps أثناء البحث — أنظّم رفعها حتى تُقاس العناوين بسرعتها الحقيقية")
                if (com.redteam.snitunnel.vpn.PaceVpnService.open(app)) { start(app, net, hunt = true); openedAt = System.currentTimeMillis(); worked = true }
            }
        }
        /** قبل أول قياس: 3 ثواني نشوف فيه رفع ولا لأ، ولو فيه نستنى المنظّم يمسك الخط. بيرجّع true لو الممر اتفتح */
        suspend fun settle(): Boolean {
            if (Build.VERSION.SDK_INT < 31 || !idle() || !wants(app, net)) return false
            var n = 0
            while (openedAt == 0L && n++ - (if (tries > 0) 48 else 14) < 0) kotlinx.coroutines.delay(250)
            if (openedAt == 0L) return false
            n = 0
            // أول 6 ثواني بيدوّر على سعة الخط
            while (n++ < 40 && (n < 24 || run?.brain?.state.let { it == PaceBrain.St.DRAIN || it == PaceBrain.St.START && run?.active == true })) kotlinx.coroutines.delay(250)
            return true
        }

        private fun idle() = VpnStateHolder.status.value.let { it == VpnStatus.DISCONNECTED || it == VpnStatus.ERROR }

        override fun close() {
            live = false; th.interrupt(); runCatching { th.join(1500) }
            stopHunt()
            com.redteam.snitunnel.vpn.PaceVpnService.shut()
        }
    }
}
