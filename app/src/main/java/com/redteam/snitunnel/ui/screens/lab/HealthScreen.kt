package com.redteam.snitunnel.ui.screens.lab

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.redteam.snitunnel.AppHealth
import com.redteam.snitunnel.ui.components.HealthPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val HEALTH_ROUTE = "lab/health"

/** 2.99.59 (problems.md #120): بيفحص من أول وجديد كل ما ترجع من الإعدادات */
@Composable
fun HealthScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val seen by produceState<Pair<List<AppHealth.Check>, List<AppHealth.Exit>>?>(null, tick) {
        value = withContext(Dispatchers.IO) { AppHealth.checks(ctx) to AppHealth.exits(ctx) }
    }
    LabScaffold("صحة التطبيق", onBack, info = "يفحص إعدادات الهاتف التي توقف الاتصال والشاشة مغلقة، ويفتح لك مكان كل إعداد. لا يغيّر شيئاً وحده.\n\n" +
        "«متى أُغلق التطبيق؟»: الأوقات والأسباب كما سجّلها أندرويد.") {
        seen?.let { (c, x) ->
            HealthPanel(c, x) { acts ->
                // أول إعداد يعرفه الهاتف: مش كل الصفحات موجودة على كل هاتف
                acts.any { i -> runCatching { ctx.startActivity(i) }.isSuccess }
            }
        }
    }
}
