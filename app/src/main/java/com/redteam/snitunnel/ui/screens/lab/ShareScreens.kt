package com.redteam.snitunnel.ui.screens.lab

import android.content.Intent
import android.provider.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.net.CellNumber
import com.redteam.snitunnel.net.HuntMap
import com.redteam.snitunnel.net.TunnelShare
import com.redteam.snitunnel.ui.components.NumberPanel
import com.redteam.snitunnel.ui.components.SharePanel
import com.redteam.snitunnel.ui.components.toast
import com.redteam.snitunnel.ui.screens.ago
import com.redteam.snitunnel.ui.theme.BrandError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

const val SHARE_ROUTE = "lab/share"
const val NUMBER_ROUTE = "lab/number"

/** 2.99.62 «شارك النفق» (problems.md #123) */
@Composable
fun ShareScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val s by TunnelShare.state.collectAsStateWithLifecycle()
    val vpn by VpnStateHolder.status.collectAsStateWithLifecycle()
    var on by remember { mutableStateOf(TunnelShare.isOn(ctx)) }
    var wifi by remember { mutableStateOf(TunnelShare.onWifi(ctx)) }
    // نقطة الاتصال بتتفتح من برّه التطبيق: الصفحة بتاخد بالها لوحدها
    LaunchedEffect(on, vpn) { while (true) { withContext(Dispatchers.IO) { TunnelShare.look(ctx) }; delay(2000) } }
    LabScaffold("شارك النفق", onBack, info = "الهاتف لا يُدخل الأجهزة التي توصّلها به في النفق من تلقاء نفسه. هذه الأداة تفتح باباً على الهاتف يمر منه الجهاز الآخر إلى النفق نفسه.\n\n" +
        "تعمل ما دام النفق متصلاً، وتتوقف معه. الجهاز الآخر لا يستطيع الوصول إلى الهاتف نفسه، ولا إلى الخادم من الداخل.") {
        SharePanel(on, wifi, vpn == VpnStatus.CONNECTED, s,
            setOn = { on = it; TunnelShare.setOn(ctx, it) }, setWifi = { wifi = it; TunnelShare.setWifi(ctx, it) },
            openHotspot = {
                val pages = listOf(Intent(Intent.ACTION_MAIN).setClassName("com.android.settings", "com.android.settings.TetherSettings"), Intent(Settings.ACTION_WIRELESS_SETTINGS), Intent(Settings.ACTION_SETTINGS))
                pages.any { i -> runCatching { ctx.startActivity(i) }.isSuccess }
            }, copy = { clip.setText(AnnotatedString(it)); toast(ctx, "نُسخ $it") })
    }
}

/** 2.99.62 «رقمك في فودافون» (problems.md #123) */
@Composable
fun NumberScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var turn by remember { mutableIntStateOf(0) }
    var ask by remember { mutableStateOf(false) }
    val seen by produceState<Triple<String, List<CellNumber.Num>, String?>?>(null, turn) {
        while (true) { value = withContext(Dispatchers.IO) { val k = HuntMap.cellNet(ctx); Triple(k, if (k.startsWith("cell")) CellNumber.load(ctx, k) else emptyList(), CellNumber.now(ctx)) }; delay(3000) }
    }
    LabScaffold("رقمك في فودافون", onBack, info = "في كل مرة تفتح بيانات الجوال تعطيك الشبكة رقماً جديداً (عنوان IP). قد تمر الأرقام المختلفة من أجهزة حجب مختلفة، فينجح الاتصال مع رقم ويفشل مع آخر.\n\n" +
        "يسجّل التطبيق أول جزأين من الرقم فقط مع كل اتصال، وتبقى الأرقام على هاتفك. بعد أيام تعرف هل يستحق تغيير الرقم أم لا.") {
        seen?.let { (_, l, now) ->
            NumberPanel(l, now) { ago(it) }
            if (l.isNotEmpty()) TextButton(onClick = { ask = true }) { Text("امسح الأرقام وابدأ من جديد", color = BrandError) }
        }
    }
    if (ask) AlertDialog(onDismissRequest = { ask = false }, title = { Text("مسح الأرقام؟") }, text = { Text("سيبدأ العد من الصفر على هذه الشبكة.") },
        confirmButton = { TextButton(onClick = { seen?.let { CellNumber.clear(ctx, it.first) }; ask = false; turn++ }) { Text("امسح", color = BrandError) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("إلغاء") } })
}
