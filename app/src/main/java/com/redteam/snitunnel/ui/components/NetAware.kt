package com.redteam.snitunnel.ui.components

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.outlined.Close
import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.AddressBook

/** الشبكة الحالية (المفتاح، اسم للعرض) — بتتحدّث لوحدها لما تتنقل من شبكة لشبكة أو ترجع للشاشة */
class NetState(initial: Pair<String, String>) {
    var net by mutableStateOf(initial)
    val key get() = net.first
    val label get() = AddressBook.netLabel(net.first)
    /** الواي فاي الحالي من غير اسم (محتاج صلاحية الموقع) */
    val unnamedWifi get() = net.first == "wifi"
    fun refresh(ctx: Context) { net = NetworkMemory.current(ctx) }
}

/**
 * [notify]=true: لما الشبكة تتغير تظهر رسالة "اتنقلت لـ … — الترشيحات اتحدّثت".
 */
@Composable
fun rememberNetState(notify: Boolean = true): NetState {
    val ctx = LocalContext.current
    val state = remember { NetState(NetworkMemory.current(ctx)) }
    val main = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(Unit) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        var pending: Runnable? = null
        fun recheck() {
            pending?.let { main.removeCallbacks(it) }
            // استنى ثانية: أندرويد بيبعت أكتر من إشعار وقت التنقّل
            pending = Runnable {
                val old = state.net
                val now = NetworkMemory.current(ctx)
                if (now.first != old.first) {
                    state.net = now
                    if (notify && now.first != "none")
                        Toast.makeText(ctx, "انتقلتَ إلى ${AddressBook.netLabel(now.first)} — حُدّثت الترشيحات", Toast.LENGTH_SHORT).show()
                }
            }.also { main.postDelayed(it, 1000) }
        }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = recheck()
            override fun onLost(network: Network) = recheck()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = recheck()
        }
        val ok = try {
            cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb); true
        } catch (_: Exception) { false }
        onDispose {
            pending?.let { main.removeCallbacks(it) }
            if (ok) try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        }
    }
    // لما ترجع للشاشة (مثلاً بعد ما تشغّل الموقع من الإعدادات)
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) state.refresh(ctx) }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return state
}

/**
 * كارت بيظهر لو إنت على واي فاي واسمه مش معروف: بيطلب صلاحية الموقع مرة واحدة
 * (أندرويد مابيدّيش اسم الواي فاي من غيرها) عشان كل واي فاي يبقى ليه ترشيحاته.
 */
@Composable
fun WifiNamePrompt(state: NetState) {
    if (!state.unnamedWifi) return
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE) }
    // ✕ بيخفيه أسبوع
    var hiddenUntil by remember { mutableStateOf(prefs.getLong("wifiPromptHiddenUntil", 0L)) }
    if (System.currentTimeMillis() < hiddenUntil) return
    var asked by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        asked = true; state.refresh(ctx)
    }
    com.redteam.snitunnel.ui.components.SigCard(Modifier.fillMaxWidth(), border = com.redteam.snitunnel.ui.theme.SigLine) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Wifi, null, tint = com.redteam.snitunnel.ui.theme.BrandWarn, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (!asked) "اسم الواي فاي غير معروف" else "فعّل الموقع (GPS) من الأعلى",
                fontSize = 13.sp, modifier = Modifier.weight(1f).clickable { info = true }, maxLines = 1)
            TextButton(onClick = {
                if (!asked) launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                else try { ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }) { Text(if (!asked) "اسمح ›" else "الإعدادات ›", fontSize = 13.sp) }
            IconButton(onClick = {
                val until = System.currentTimeMillis() + 7L * 24 * 3600 * 1000
                prefs.edit().putLong("wifiPromptHiddenUntil", until).apply(); hiddenUntil = until
            }) { Icon(Icons.Outlined.Close, "إخفاء", tint = com.redteam.snitunnel.ui.theme.SigMuted, modifier = Modifier.size(18.dp)) }
        }
    }
    if (info) AlertDialog(onDismissRequest = { info = false },
        title = { Text("لماذا اسم الواي فاي؟") },
        text = { Text("لكي تكون لكل شبكة واي فاي عناوينها وترشيحاتها، يحتاج التطبيق إلى معرفة اسمها. " +
            "لا يعطي أندرويد اسم الواي فاي إلا بصلاحية الموقع، ويجب أن يكون الموقع (GPS) مفعّلاً. " +
            "لا يستخدم التطبيق موقعك في أي أمر آخر.") },
        confirmButton = { TextButton(onClick = { info = false }) { Text("حسناً") } })
}

/**
 * 2.87: سطر «اسم الشبكة · غير معروف · اسمح» جوه ورقة الشبكة (بدل الشريط اللي كان فوق في الرئيسية ودفتر العناوين).
 * بيطلب صلاحية الموقع مرة واحدة (أندرويد مابيدّيش اسم الواي فاي من غيرها)، وبعدها لو الـ GPS مقفول بيفتح إعداداته.
 */
@Composable
fun WifiNameRow(state: NetState) {
    if (!state.unnamedWifi) return
    val ctx = LocalContext.current
    var asked by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        asked = true; state.refresh(ctx)
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable { info = true }) {
            Text("اسم الشبكة", fontSize = 15.sp)
            Text(if (!asked) "غير معروف" else "فعّل الموقع (GPS)", fontSize = 13.sp, color = com.redteam.snitunnel.ui.theme.BrandWarn)
        }
        OutlinedButton(onClick = {
            if (!asked) launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            else try { ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        }) { Text(if (!asked) "اسمح" else "الإعدادات") }
    }
    if (info) InfoSheet("لماذا اسم الواي فاي؟", "لكي يكون لكل شبكة واي فاي عناوينها وترشيحاتها، يحتاج التطبيق إلى معرفة اسمها. " +
        "لا يعطي أندرويد اسم الواي فاي إلا بصلاحية الموقع، ويجب أن يكون الموقع (GPS) مفعّلاً.\n\nلا يستخدم التطبيق موقعك في أي أمر آخر.") { info = false }
}
