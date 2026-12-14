package com.redteam.snitunnel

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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        AppLog.i("App", "—— التطبيق اتفتح ——")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
        setContent {
            SniTunnelTheme {
                Surface(Modifier.fillMaxSize()) { AppNav() }
            }
        }
    }
}

private data class Tab(val route: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

private val TABS = listOf(
    Tab("home", "Connect", androidx.compose.material.icons.Icons.Filled.PowerSettingsNew),
    Tab("servers", "Servers", androidx.compose.material.icons.Icons.Filled.Dns),
    Tab("lab", "Tools", androidx.compose.material.icons.Icons.Filled.Build)
)

@Composable
fun AppNav() {
    val nav: NavHostController = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    fun go(r: String) = nav.navigate(r) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true; restoreState = true
    }

    androidx.compose.material3.Scaffold(
        bottomBar = {
            if (TABS.any { it.route == route }) {
                androidx.compose.material3.NavigationBar {
                    TABS.forEach { t ->
                        NavigationBarItem(
                            selected = route == t.route,
                            onClick = { go(t.route) },
                            icon = { androidx.compose.material3.Icon(t.icon, null) },
                            label = { androidx.compose.material3.Text(t.label) }
                        )
                    }
                }
            }
        }
    ) { pad ->
        NavHost(navController = nav, startDestination = "home",
            modifier = Modifier.padding(bottom = pad.calculateBottomPadding())) {
            composable("home") {
                HomeScreen(onOpenServers = { go("servers") }, onOpenLogs = { nav.navigate("logs") },
                    onOpenSettings = { nav.navigate("settings") },
                    onAdd = { com.redteam.snitunnel.ui.screens.AddSheetRequest.pending = true; go("servers") })
            }
            composable("servers") {
                ServersScreen(onAdd = { nav.navigate("edit") }, onEdit = { id -> nav.navigate("edit/$id") },
                    onOpenServer = { key -> nav.navigate("server/$key") }, onOpen = { nav.navigate(it) },
                    onSettings = { nav.navigate("settings") })
            }
            composable("server/{key}", arguments = listOf(navArgument("key") { type = NavType.StringType })) { b ->
                com.redteam.snitunnel.ui.screens.ServerFileScreen(
                    serverKey = b.arguments?.getString("key").orEmpty(),
                    onBack = { nav.popBackStack() },
                    onEdit = { id -> nav.navigate("edit/$id") },
                    onAdd = { nav.navigate("edit") },
                    onOpen = { nav.navigate(it) })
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
            composable("lab/doctor") { com.redteam.snitunnel.ui.screens.lab.DoctorScreen(onBack = { nav.popBackStack() }) }
            composable("lab/payload") { com.redteam.snitunnel.ui.screens.lab.LabPayloadScreen(onBack = { nav.popBackStack() }) }
            composable("lab/resolvers") { com.redteam.snitunnel.ui.screens.lab.ResolverScreen(onBack = { nav.popBackStack() }) }
            composable("lab/book") { com.redteam.snitunnel.ui.screens.lab.AddressBookScreen(onBack = { nav.popBackStack() }) }
            composable("lab/hunter") { com.redteam.snitunnel.ui.screens.lab.HunterScreen(onBack = { nav.popBackStack() }) }
            composable("lab/speed") { com.redteam.snitunnel.ui.screens.lab.SpeedScreen(onBack = { nav.popBackStack() }) }
            composable("lab/tournament") { com.redteam.snitunnel.ui.screens.lab.TournamentScreen(onBack = { nav.popBackStack() }) }
            composable("lab/data") { com.redteam.snitunnel.ui.screens.lab.DataMonitorScreen(onBack = { nav.popBackStack() }) }
            composable("lab/awg") { com.redteam.snitunnel.ui.screens.lab.AwgLabScreen(onBack = { nav.popBackStack() }) }
            composable("lab/panel") { com.redteam.snitunnel.ui.screens.lab.ServerPanelScreen(onBack = { nav.popBackStack() }) }
            composable("lab/scanner") { com.redteam.snitunnel.ui.screens.lab.LabScannerScreen(onBack = { nav.popBackStack() }) }
            composable("logs") { LogsScreen(onBack = { nav.popBackStack() }, onOpenDiagnostics = { nav.navigate("diagnostics") }) }
            composable("diagnostics") { com.redteam.snitunnel.ui.screens.DiagnosticsScreen(onBack = { nav.popBackStack() }) }
            composable("settings") {
                SettingsScreen(onBack = { nav.popBackStack() }, onOpenApps = { nav.navigate("apps") }, onOpenProfiles = { nav.navigate("credentials") })
            }
            composable("apps") { AppPickerScreen(onBack = { nav.popBackStack() }) }
            composable("credentials") { CredentialsScreen(onBack = { nav.popBackStack() }) }
        }
    }
}
