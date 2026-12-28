package shots
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.redteam.snitunnel.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.flow.MutableStateFlow

private fun way(site: String, port: Int, fam: String = "Hysteria2") = WifiWay((if (fam == "AmneziaWG") "a|" else "h|") + site + (if (port > 0) "|$port" else ""), fam, site, port, "$fam $site${if (port > 0) " :$port" else ""}")
@Suppress("UNCHECKED_CAST") private val st = WifiHunter::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(WifiHunter) as MutableStateFlow<WifiHunter.State>
private val K = "wifi:demo"
private val good = listOf(way("www.youtube.com", 53) to 11.8, way("i.ytimg.com", 27015) to 9.6, way("www.pinterest.com", 30120) to 8.8, way("www.whatsapp.com", 0, "AmneziaWG") to 8.2, way("www.amazon.eg", 53) to 7.7, way("fast.com", 8080) to 6.9, way("www.snapchat.com", 443) to 6.1)
private fun rows() = good.map { WifiScore(it.first, 2, it.second, 180.0, 260.0, at = now) }
private fun done(tg: Double, r: List<WifiScore> = rows(), v: WifiHunterMath.Verdict = WifiHunterMath.Verdict.FASTER) = WifiHunter.State(netKey = K, serverKey = "s", net = "x", at = now, phase = WifiHunterRace.Phase.DONE, rows = r, best = r[0], verdict = v, udpOnly = true, tried = 48, together = tg)

object Speed { @JvmStatic fun main(a: Array<String>) {
    val ctx = Ctx()
    SpeedBook.add(ctx, K, good.map { SpeedBook.Entry(it.first, it.second, now - 4 * 60_000, true) } + listOf(SpeedBook.Entry(way("www.facebook.com", 443), 2.1, now - 7 * 60_000, true), SpeedBook.Entry(way("www.tiktok.com", 443), 0.0, now - 90 * 60_000, true)))
    val r = java.util.Random(4)
    val scenes = listOf<Pair<String, () -> Unit>>(
        "1idle" to { st.value = WifiHunter.State() },
        "2search" to { st.value = WifiHunter.State(running = true, netKey = K, phase = WifiHunterRace.Phase.MORE, depth = WifiHunter.Depth.DEEP, status = "يجمع طرقاً احتياطية سريعة: 9 من 20 · جُرّب 37", rows = rows(), best = rows()[0], tried = 37, bytes = 71_000_000,
            dots = List(37) { if (it > 13 && r.nextInt(4) > 0) WifiHunter.Dot.FAST else if (r.nextInt(6) == 0) WifiHunter.Dot.MAYBE else WifiHunter.Dot.SLOW }) },
        "3found" to { st.value = done(31.4) },
        "4flat" to { st.value = done(12.1, v = WifiHunterMath.Verdict.DIRECT) },
        "5none" to { st.value = done(0.0, rows().take(2).map { it.copy(mbps = 2.4) }, WifiHunterMath.Verdict.PARTIAL) },
        "6one" to { st.value = done(0.0, rows().take(1)) },
        "7live" to { st.value = done(31.4); TeamBridge.view.value = TeamView(good.take(4).mapIndexed { i, x -> TeamView.Row(x.first, if (i == 1) 1.2 else x.second * 0.9, x.second, i != 1) }, 3, "ضعف i.ytimg.com، والثلاثة الباقية تعمل كما هي.", true) },
        "8rest" to { TeamBridge.view.value = TeamView(good.take(4).map { TeamView.Row(it.first, 0.0, it.second) }, 3, "متصل بأربعة طرق معاً. إذا ضعف أحدها حلّ مكانه طريق احتياطي.") })
    fun bv(b: BondView?, par: Boolean, cell: Boolean, cap: Int = 300) { ctx.getSharedPreferences("settings", 0).edit().putBoolean("parallel_on", par).putBoolean("cell_help_on", cell).putInt("cell_help_mb", cap).apply()
        st.value = done(31.4); TeamBridge.view.value = TeamView(good.take(4).map { TeamView.Row(it.first, it.second * 0.9, it.second) }, 3, "متصل بأربعة طرق معاً. إذا ضعف أحدها حلّ مكانه طريق احتياطي.", bond = b) }
    val M = 1_000_000L
    val more = listOf<Pair<String, () -> Unit>>("d1off" to { bv(null, false, false) }, "d2on" to { bv(BondView(BondView.St.ON, 4, null), true, false) },
        "d3help" to { bv(BondView(BondView.St.ON, 4, BondView.Cell(BondView.CellSt.HELPING, 3.4, 42 * M, 300 * M)), true, true) },
        "d4nosrv" to { bv(BondView(BondView.St.NO_SERVER, 0, null), true, true) },
        "d5spent" to { bv(BondView(BondView.St.ON, 3, BondView.Cell(BondView.CellSt.SPENT, 0.0, 1000 * M, 1000 * M)), true, true, 1000) },
        "d6found" to { bv(null, true, true); TeamBridge.view.value = null })
    fun shot(name: String, w: Int = 780, font: Float = 1f, tap: androidx.compose.ui.geometry.Offset? = null, body: @Composable () -> Unit) {
        val sc = ImageComposeScene(w, 2300, Density(2f, font)) { CompositionLocalProvider(LocalContext provides ctx, LocalLayoutDirection provides LayoutDirection.Rtl) { SniTunnelTheme {
            Column(Modifier.fillMaxSize().camoBackground().padding(16.dp)) { SectionCard("مستكشف المسارات") { body() } } } } }
        var img = sc.render(0); for (i in 1..8) { Thread.sleep(40); img = sc.render(i * 10_000_000L) }
        if (tap != null) { sc.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Press, tap); sc.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Release, tap) }
        for (i in 1..12) { Thread.sleep(40); img = sc.render(i * 100_000_000L) }
        java.io.File("png/$name.png").apply { parentFile.mkdirs() }.writeBytes(img.encodeToData()!!.bytes); sc.close()
    }
    for ((n, f) in scenes + more) if (a.isEmpty() || n in a) { TeamBridge.view.value = null; f(); try { shot(n) { WifiHunterPanel("s", "wifi:demo", true) } } catch (e: Throwable) { println("$n: $e"); e.printStackTrace() } }
    if (a.isEmpty() || a.any { it.startsWith("h") }) { val S = AppHealth.St.OK; val B = AppHealth.St.BAD; val N = AppHealth.St.NOTE; val i = listOf(android.content.Intent("x"))
        val bad = listOf(AppHealth.Check("توفير البطارية", B, "يوقف أندرويد الاتصال عندما تترك الهاتف. هذا أهم إعداد.", "اسمح للتطبيق بالعمل دائماً", i),
            AppHealth.Check("VPN الدائم", N, "غير مفعّل. إذا فعّلته يعيد أندرويد الاتصال وحده إن أُغلق التطبيق: اضغط الترس بجانب SniTunnel، ثم «VPN دائم»، وأبقِ «حظر الاتصالات بدون VPN» متوقفاً.", "افتح إعدادات VPN", i),
            AppHealth.Check("العمل في الخلفية", S, "مسموح. وفي سامسونج تأكد أيضاً من: الإعدادات ← البطارية ← حدود استخدام الخلفية ← «تطبيقات لا تدخل في وضع السكون أبداً»، ثم أضف SniTunnel."),
            AppHealth.Check("الإشعارات", S, "مسموحة"))
        val ex = listOf(AppHealth.Exit(now - 7_200_000, "ذاكرة الهاتف امتلأت", true), AppHealth.Exit(now - 90_000_000, "تحديث التطبيق", false))
        val load = "الذاكرة \u2066212\u2069 ميغابايت · المهام \u206664\u2069 · الملفات المفتوحة \u2066180\u2069"
        shot("h1") { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { HealthPanel(bad, ex) { } } }
        shot("h2") { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { HealthPanel(bad.map { it.copy(st = S, line = "سليم") }, emptyList()) { } } }
        shot("h3", 720, 1.3f) { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { HealthPanel(bad, ex) { } } }; System.exit(0) }
    TeamBridge.view.value = null; st.value = WifiHunter.State()
    if (a.isEmpty() || "9book" in a) { val o = androidx.compose.ui.geometry.Offset(560f, 690f)
        shot("9book", tap = o) { SpeedBookPanel("s", K, true) { } }
        shot("9bslow", tap = androidx.compose.ui.geometry.Offset(456f, 415f)) { SpeedBookPanel("s", K, true) { } } }
    if (a.isNotEmpty()) { bv(BondView(BondView.St.ON, 4, BondView.Cell(BondView.CellSt.HELPING, 3.4, 42 * M, 300 * M)), true, true); if ("d7small" in a) shot("d7small", 720, 1.3f) { WifiHunterPanel("s", "wifi:demo", true) }; System.exit(0) }
    st.value = WifiHunter.State(); shot("a_idle360", 720, 1.3f) { WifiHunterPanel("s", "wifi:demo", true) }
    st.value = done(31.4); shot("b_found360", 720, 1.3f) { WifiHunterPanel("s", "wifi:demo", true) }
    st.value = WifiHunter.State(); shot("c_book360", 720, 1.3f, androidx.compose.ui.geometry.Offset(500f, 850f)) { SpeedBookPanel("s", K, true) { } }
    System.exit(0)
} }
