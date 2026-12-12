package com.redteam.snitunnel.ui.components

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
import androidx.compose.material.icons.filled.Wifi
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
                        Toast.makeText(ctx, "اتنقلت لـ ${AddressBook.netLabel(now.first)} — الترشيحات اتحدّثت", Toast.LENGTH_SHORT).show()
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
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        asked = true; state.refresh(ctx)
    }
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Wifi, null); Spacer(Modifier.width(8.dp))
                Text("اسم الواي فاي ده مش معروف", style = MaterialTheme.typography.titleSmall)
            }
            Text(if (!asked) "عشان كل شبكة واي فاي يبقى ليها عناوينها وترشيحاتها لوحدها، التطبيق محتاج يعرف اسمها. " +
                    "أندرويد مابيدّيش اسم الواي فاي غير بصلاحية الموقع — التطبيق مابيستخدمش موقعك في أي حاجة تانية."
                else "الصلاحية لوحدها مش كفاية — لازم الموقع (GPS) يبقى شغّال من الإعدادات السريعة عشان أندرويد يدّي الاسم.",
                fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }) { Text("اسمح") }
                if (asked) OutlinedButton(onClick = {
                    try { ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                }) { Text("افتح إعدادات الموقع") }
            }
        }
    }
}
