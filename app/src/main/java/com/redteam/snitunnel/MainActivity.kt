package com.redteam.snitunnel

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.compose.material3.NavigationBarItem
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Build
import androidx.navigation.navArgument
import androidx.navigation.NavType
import com.redteam.snitunnel.ui.screens.HomeScreen
import com.redteam.snitunnel.ui.screens.LogsScreen
import com.redteam.snitunnel.ui.screens.ServerEditScreen
import com.redteam.snitunnel.ui.screens.ServersScreen
import com.redteam.snitunnel.ui.screens.SettingsScreen
import com.redteam.snitunnel.ui.screens.AppPickerScreen
import com.redteam.snitunnel.ui.screens.CredentialsScreen
import com.redteam.snitunnel.ui.theme.SniTunnelTheme
import com.redteam.snitunnel.ui.theme.camoBackground

class MainActivity : ComponentActivity() {
    companion object {
        /** إشعار بيفتح تاب بعينه (route) */
        const val EXTRA_OPEN = "open"
        internal val open = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    }
    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); intent.getStringExtra(EXTRA_OPEN)?.let { open.value = it } }

    /**
     * 2.99.73 (problems.md #142): التطبيق كان بينهار مع حركة الماوس (عرض الشاشة من الماك): «ACTION_HOVER_EXIT event was not cleared» من Compose نفسها.
     * مرور الماوس مالوش فايدة هنا فبيتشال. اللمس والدوس والعجلة زي ما هم، وقارئ الشاشة كمان (مروره جاي من الشاشة مش من الماوس).
     */
    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean {
        val hover = ev.actionMasked == android.view.MotionEvent.ACTION_HOVER_ENTER || ev.actionMasked == android.view.MotionEvent.ACTION_HOVER_MOVE || ev.actionMasked == android.view.MotionEvent.ACTION_HOVER_EXIT
        return if (hover && ev.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) true else super.dispatchGenericMotionEvent(ev)
    }

    override fun onResume() {
        super.onResume()
        forceLatinDigits()   // 2.89: أندرويد ممكن يرجّع الافتراضي بعد تغيير إعدادات
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        forceLatinDigits()
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        AppLog.i("App", "—— فُتح التطبيق ——")
        // 2.99.70 (#136): لو التطبيق كان متصل وأُغلق فجأة (انهيار أو قفله النظام) والخدمة ماقامتش، يعود الاتصال أول ما يُفتح
        if (com.redteam.snitunnel.AppSettings(this).wasConnected && !com.redteam.snitunnel.quick.VpnControl.isActive
            && com.redteam.snitunnel.quick.VpnControl.hasPermission(this)) {
            AppLog.w("App", "كان متصلاً وأُغلق — يعود الاتصال")
            com.redteam.snitunnel.quick.VpnControl.connect(this)
        }
        if (savedInstanceState == null) intent?.getStringExtra(EXTRA_OPEN)?.let { open.value = it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
        // 3.0 (التمويه): خلفية رملي؛ شريط الحالة حبر غامق بأيقونات فاتحة، وشريط التنقّل رملي بأيقونات غامقة
        window.decorView.setBackgroundColor(0xFFE6DCC3.toInt())
        @Suppress("DEPRECATION")
        window.statusBarColor = 0xFF2B2A1F.toInt()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            @Suppress("DEPRECATION")
            window.navigationBarColor = 0xFFE6DCC3.toInt()
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = true
        }
        setContent {
            SniTunnelTheme {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().camoBackground()) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalContentColor provides com.redteam.snitunnel.ui.theme.SigText
                    ) { AppNav() }
                }
            }
        }
    }
}

private val TABS = listOf(
    com.redteam.snitunnel.ui.components.NavItem("home", "اتصال", com.redteam.snitunnel.ui.components.NavGlyph.RADAR),
    com.redteam.snitunnel.ui.components.NavItem("servers", "طرقي", com.redteam.snitunnel.ui.components.NavGlyph.SERVERS),
    com.redteam.snitunnel.ui.components.NavItem("hunt", "الصيّاد", com.redteam.snitunnel.ui.components.NavGlyph.HUNT),
    com.redteam.snitunnel.ui.components.NavItem("lab", "الأدوات", com.redteam.snitunnel.ui.components.NavGlyph.TOOLS)
)

@Composable
fun AppNav() {
    val nav: NavHostController = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    // 2.99.48: عدّاد «التقليم» — كل فتحة لأداة من الأدوات (محلي بس)
    val appCtx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(route) {
        val r = route ?: return@LaunchedEffect
        if (r != com.redteam.snitunnel.ui.screens.lab.PRUNE_ROUTE && com.redteam.snitunnel.ui.screens.lab.LAB_TOOLS.any { it.route == r })
            UsageMeter.tool(appCtx, r)
    }
    fun go(r: String) = nav.navigate(r) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true; restoreState = true
    }
    val ask by MainActivity.open.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(ask, route != null) {
        val r = ask ?: return@LaunchedEffect
        if (route == null) return@LaunchedEffect
        MainActivity.open.value = null
        if (TABS.any { it.route == r }) go(r)
    }

    androidx.compose.material3.Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        bottomBar = {
            if (TABS.any { it.route == route }) {
                val vpn by VpnStateHolder.status.collectAsStateWithLifecycle()
                com.redteam.snitunnel.ui.components.SigNavBar(TABS, route,
                    connecting = vpn == VpnStatus.CONNECTING, connected = vpn == VpnStatus.CONNECTED) { go(it) }
            }
        }
    ) { pad ->
        // حركة الانتقال: ظهور + طلوع خفيف (بتقف مع «تقليل الحركة» من إعدادات الموبايل)
        val still = com.redteam.snitunnel.ui.theme.reducedMotion()
        val ease = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
        NavHost(navController = nav, startDestination = "home",
            modifier = Modifier.padding(bottom = pad.calculateBottomPadding()),
            enterTransition = {
                if (still) androidx.compose.animation.EnterTransition.None
                else androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(260, easing = ease)) +
                    androidx.compose.animation.slideInVertically(androidx.compose.animation.core.tween(320, easing = ease)) { it / 30 }
            },
            exitTransition = {
                if (still) androidx.compose.animation.ExitTransition.None
                else androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160))
            },
            popEnterTransition = {
                if (still) androidx.compose.animation.EnterTransition.None
                else androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220))
            },
            popExitTransition = {
                if (still) androidx.compose.animation.ExitTransition.None
                else androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)) +
                    androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.tween(220)) { it / 30 }
            }) {
            composable("home") {
                HomeScreen(onOpenServers = { go("servers") }, onOpenLogs = { nav.navigate("logs") },
                    onOpenSettings = { nav.navigate("settings") },
                    onAdd = { com.redteam.snitunnel.ui.screens.AddSheetRequest.pending = true; go("servers") },
                    onOpenTried = { nav.navigate("tried") }, onOpenHunt = { go("hunt") }, onOpen = { nav.navigate(it) })
            }
            composable("tried") {
                com.redteam.snitunnel.ui.screens.TriedMethodsScreen(onBack = { nav.popBackStack() }, onHunt = { go("hunt") }, onOpenWays = { go("servers") })
            }
            composable("hunt") {
                com.redteam.snitunnel.ui.screens.HuntScreen(onRings = { nav.navigate("lab/rings") }, onBook = { nav.navigate("lab/book") }, onPair = { nav.navigate("tried") },
                    onWays = { go("servers") }, onHome = { go("home") })
            }
            composable("servers") {
                ServersScreen(onAdd = { nav.navigate("edit") }, onEdit = { id -> nav.navigate("edit/$id") },
                    onOpenServer = { key -> nav.navigate("server/$key") }, onOpen = { nav.navigate(it) },
                    onSettings = { nav.navigate("settings") }, onHome = { go("home") })
            }
            composable("server/{key}", arguments = listOf(navArgument("key") { type = NavType.StringType })) { b ->
                com.redteam.snitunnel.ui.screens.ServerFileScreen(
                    serverKey = b.arguments?.getString("key").orEmpty(),
                    onBack = { nav.popBackStack() },
                    onEdit = { id -> nav.navigate("edit/$id") },
                    onAdd = { nav.navigate("edit") },
                    onOpen = { nav.navigate(it) }, onHunt = { go("hunt") })
            }
            composable("edit") {
                ServerEditScreen(profileId = null, onBack = { nav.popBackStack() }, onManageProfiles = { nav.navigate("credentials") })
            }
            composable("edit/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) { b ->
                ServerEditScreen(profileId = b.arguments?.getString("id"), onBack = { nav.popBackStack() },
                    onManageProfiles = { nav.navigate("credentials") })
            }
            composable("lab") { com.redteam.snitunnel.ui.screens.lab.LabScreen(onOpen = { nav.navigate(it) }) }
            composable("lab/auto") { com.redteam.snitunnel.ui.screens.lab.AutoSetupScreen(onBack = { nav.popBackStack() }) }
            composable("lab/doctor") {
                com.redteam.snitunnel.ui.screens.lab.TabbedTool("طبيب الشبكة", listOf("فحص الشبكة", "كل الطرق", "Cloudflare"),
                    { com.redteam.snitunnel.ui.screens.lab.DoctorScreen(onBack = { nav.popBackStack() }) },
                    { com.redteam.snitunnel.ui.screens.DiagnosticsScreen(onBack = { nav.popBackStack() }) },
                    { com.redteam.snitunnel.ui.screens.lab.CfDiagScreen(onBack = { nav.popBackStack() }) })
            }
            composable("lab/payload") { com.redteam.snitunnel.ui.screens.lab.LabPayloadScreen(onBack = { nav.popBackStack() }) }
            composable("lab/book") { com.redteam.snitunnel.ui.screens.lab.AddressBookScreen(onBack = { nav.popBackStack() }, onOpen = { nav.navigate(it) }) }
            composable("lab/finder") {
                com.redteam.snitunnel.ui.screens.lab.TabbedTool("باحث العناوين", listOf("جيران الناجحة", "فحص النطاقات"),
                    { com.redteam.snitunnel.ui.screens.lab.HunterScreen(onBack = { nav.popBackStack() }) },
                    { com.redteam.snitunnel.ui.screens.lab.LabScannerScreen(onBack = { nav.popBackStack() }) })
            }
            composable("lab/diary") { com.redteam.snitunnel.ui.screens.lab.DiaryScreen(onBack = { nav.popBackStack() }) }
            composable("lab/report") { com.redteam.snitunnel.ui.screens.lab.ReportScreen(onBack = { nav.popBackStack() }) }
            composable("lab/hunter") { com.redteam.snitunnel.ui.screens.lab.HunterScreen(onBack = { nav.popBackStack() }) }
            composable("lab/speed") {
                com.redteam.snitunnel.ui.screens.lab.TabbedTool("اختبار السرعة", listOf("خفيف", "الشبكة", "الخوادم", "المحرّكات"),
                    { com.redteam.snitunnel.ui.screens.lab.LightTestScreen(onBack = { nav.popBackStack() }) },   // 2.99.62: كان أداة لوحده
                    { com.redteam.snitunnel.ui.screens.lab.SpeedScreen(onBack = { nav.popBackStack() }) },
                    { com.redteam.snitunnel.ui.screens.lab.TournamentScreen(onBack = { nav.popBackStack() }) },
                    { com.redteam.snitunnel.ui.screens.lab.EngineBenchScreen(onBack = { nav.popBackStack() }) })
            }
            composable("lab/tournament") { com.redteam.snitunnel.ui.screens.lab.TournamentScreen(onBack = { nav.popBackStack() }) }
            composable("lab/data") { com.redteam.snitunnel.ui.screens.lab.DataMonitorScreen(onBack = { nav.popBackStack() }) }
            composable(com.redteam.snitunnel.ui.screens.lab.HEALTH_ROUTE) { com.redteam.snitunnel.ui.screens.lab.HealthScreen(onBack = { nav.popBackStack() }) }   // 2.99.59
            composable("lab/censor") { com.redteam.snitunnel.ui.screens.lab.CensorScreen(onBack = { nav.popBackStack() }) }   // 2.99.36
            composable("lab/camo") { com.redteam.snitunnel.ui.screens.CamoAppsScreen(onBack = { nav.popBackStack() }) }   // 2.99.34
            composable(com.redteam.snitunnel.ui.screens.lab.PRUNE_ROUTE) { com.redteam.snitunnel.ui.screens.lab.PruneScreen(onBack = { nav.popBackStack() }) }   // 2.99.48
            composable("lab/gtun") { com.redteam.snitunnel.ui.screens.lab.GoogleTunnelScreen(onBack = { nav.popBackStack() }) }   // 2.99.49
            composable("lab/awg") { com.redteam.snitunnel.ui.screens.lab.AwgLabScreen(onBack = { nav.popBackStack() }) }
            composable(com.redteam.snitunnel.ui.screens.lab.SHARE_ROUTE) { com.redteam.snitunnel.ui.screens.lab.ShareScreen(onBack = { nav.popBackStack() }) }   // 2.99.62
            composable(com.redteam.snitunnel.ui.screens.lab.NUMBER_ROUTE) { com.redteam.snitunnel.ui.screens.lab.NumberScreen(onBack = { nav.popBackStack() }) }   // 2.99.62
            composable("lab/reality") { com.redteam.snitunnel.ui.screens.lab.RealityLabScreen(onBack = { nav.popBackStack() }) }   // 2.99.21
            composable("lab/cflanes") { com.redteam.snitunnel.ui.screens.lab.CfLanesScreen(onBack = { nav.popBackStack() }) }   // 2.99.14
            composable("lab/panel") { com.redteam.snitunnel.ui.screens.lab.ServerPanelScreen(onBack = { nav.popBackStack() }) }
            composable("lab/rings") { com.redteam.snitunnel.ui.screens.HuntRingsScreen(onBack = { nav.popBackStack() }, onHunt = { go("hunt") }) }
            composable("lab/scanner") { com.redteam.snitunnel.ui.screens.lab.LabScannerScreen(onBack = { nav.popBackStack() }) }
            composable("lab/metergate") { com.redteam.snitunnel.metergate.CalibrationScreen(onBack = { nav.popBackStack() }) }   // Stage 0.0 — redesign.md §3.4
            composable("lab/meter") { com.redteam.snitunnel.metergate.meter.MeterScreen(onBack = { nav.popBackStack() }) }   // Stage 0.3 — Meter v2 observation tool
            composable("lab/rde") { com.redteam.snitunnel.ui.screens.lab.RdeStatusScreen(onBack = { nav.popBackStack() }) }   // RDE scaffold status
            composable("lab/masque") { com.redteam.snitunnel.ui.screens.lab.MasqueTestScreen(onBack = { nav.popBackStack() }) }   // RDE Phase 4 — MASQUE handshake test
            composable("lab/udpcamo") { com.redteam.snitunnel.ui.screens.lab.UdpCamoTestScreen(onBack = { nav.popBackStack() }) }   // RDE Phase 4 — UDP camouflage probe
            composable("lab/scope") { com.redteam.snitunnel.ui.screens.lab.ScopeScreen(onBack = { nav.popBackStack() }) }   // مسح الوصول — reachability scan via snscan tls
            composable("logs") { LogsScreen(onBack = { nav.popBackStack() }, onOpenDiagnostics = { nav.navigate("diagnostics") }) }
            composable("diagnostics") { com.redteam.snitunnel.ui.screens.DiagnosticsScreen(onBack = { nav.popBackStack() }) }
            composable("settings") {
                SettingsScreen(onBack = { nav.popBackStack() }, onOpenApps = { nav.navigate("apps") }, onOpenProfiles = { nav.navigate("credentials") }, onOpenCamo = { nav.navigate("lab/camo") },
                    onOpenHealth = { nav.navigate(com.redteam.snitunnel.ui.screens.lab.HEALTH_ROUTE) })
            }
            composable("apps") { AppPickerScreen(onBack = { nav.popBackStack() }) }
            composable("credentials") { CredentialsScreen(onBack = { nav.popBackStack() }) }
        }
    }
}
