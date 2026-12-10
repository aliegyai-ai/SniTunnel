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

@Composable
fun AppNav() {
    val nav: NavHostController = rememberNavController()
    NavHost(navController = nav, startDestination = "home") {
        composable("home") {
            HomeScreen(
                onOpenServers = { nav.navigate("servers") },
                onOpenLogs = { nav.navigate("logs") },
                onOpenSettings = { nav.navigate("settings") }
            )
        }
        composable("servers") {
            ServersScreen(
                onBack = { nav.popBackStack() },
                onAdd = { nav.navigate("edit") },
                onEdit = { id -> nav.navigate("edit/$id") }
            )
        }
        composable("edit") {
            ServerEditScreen(profileId = null, onBack = { nav.popBackStack() }, onManageProfiles = { nav.navigate("credentials") })
        }
        composable(
            "edit/{id}",
            arguments = listOf(navArgument("id") { type = NavType.StringType })
        ) { backStack ->
            ServerEditScreen(profileId = backStack.arguments?.getString("id"), onBack = { nav.popBackStack() },
                onManageProfiles = { nav.navigate("credentials") })
        }
        composable("logs") { LogsScreen(onBack = { nav.popBackStack() }) }
        composable("settings") { SettingsScreen(onBack = { nav.popBackStack() }, onOpenApps = { nav.navigate("apps") },
            onOpenProfiles = { nav.navigate("credentials") }) }
        composable("apps") { AppPickerScreen(onBack = { nav.popBackStack() }) }
        composable("credentials") { CredentialsScreen(onBack = { nav.popBackStack() }) }
    }
}
