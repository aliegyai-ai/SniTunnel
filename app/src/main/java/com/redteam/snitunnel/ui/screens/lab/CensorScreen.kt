package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigPlainCard as Card
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.CensorLocator
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.SigLime
import com.redteam.snitunnel.ui.theme.SigLine
import com.redteam.snitunnel.ui.theme.SigMuted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 2.99.36 (#86): «مكان الحجب» — نوع الحجب ومكانه بالقفزات */
@Composable
fun CensorScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    var step by com.redteam.snitunnel.ui.components.rememberKept("Censor.step") { "" }
    var running by com.redteam.snitunnel.ui.components.rememberKept("Censor.running") { false }
    var result by remember { mutableStateOf(CensorLocator.last(ctx)) }

    fun start() {
        running = true; step = ""
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { CensorLocator.run(ctx) { s -> main.post { step = s } } }.getOrNull() }
            if (r != null) result = r
            running = false
        }
    }

    LabScaffold("مكان الحجب", onBack, info = "يرسل رسالة بداية TLS باسم موقع محجوب، لكن بعمر محدود (عدد قفزات): " +
        "قفزة واحدة، ثم اثنتان… حتى 20. الرسالة تموت قبل أن تصل إلى جهاز الحجب ما دام عمرها قصيراً، فأول عمر يُقطع عنده الاتصال هو مكان الحجب.\n\n" +
        "ويقارن: اسم عادي يمرّ واسم محجوب يُقطع = حجب بالاسم، وعنوان خادمك لا يصل = حجب بالعنوان، وTLS لا يمرّ إطلاقاً = حجب بالبروتوكول.\n\n" +
        "النتيجة تُحفظ لكل شبكة ويستخدمها مستكشف المسارات ليبدأ بالتقنية المناسبة. يستغرق حوالي 20 ثانية ويستهلك أقل من 100 كيلوبايت، ولا يحفظ أي عنوان IP.") {
        Button(onClick = { start() }, enabled = !running, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            if (running) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("جارٍ التحديد…") }
            else { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(if (result == null) "حدِّد جهاز الحجب" else "تحديد مجدداً") }
        }
        if (running && step.isNotBlank()) Text(step, fontSize = 13.sp, color = SigMuted)
        result?.let { r ->
            if (r.serverHop != null || r.censorHop != null) HopPath(r.censorHop, r.serverHop)
            Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("النتيجة", fontWeight = FontWeight.SemiBold)
                    Text(CensorLocator.text(r), fontSize = 13.sp, lineHeight = 20.sp)
                    Text("آخر فحص: " + com.redteam.snitunnel.ui.screens.lab.ToolPulse.ago(r.at), fontSize = 13.sp, color = SigMuted)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/**
 * الطريق من الموبايل (يسار) للخادم (يمين) قفزة قفزة — جهاز الحجب نقطة حمرا بعين.
 * دايماً من الشمال لليمين زي أي خريطة طريق، حتى في الواجهة العربية.
 */
@Composable
private fun HopPath(censor: Int?, server: Int?) {
    val total = (server ?: censor ?: 1).coerceAtLeast(censor ?: 1).coerceIn(2, 20)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth()) {
            Canvas(Modifier.fillMaxWidth().height(56.dp)) {
                val y = size.height / 2
                val pad = 14.dp.toPx()
                val stepX = (size.width - pad * 2) / total
                val r = 4.dp.toPx()
                // الطريق
                drawLine(SigLine, Offset(pad, y), Offset(size.width - pad, y), strokeWidth = 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
                // اللي عدّاه جهاز الحجب بيتلوّن (الطريق لحد ما بيتقطع)
                censor?.let { c -> drawLine(BrandError, Offset(pad, y), Offset(pad + stepX * c, y), strokeWidth = 3.dp.toPx()) }
                for (i in 0..total) {
                    val x = pad + stepX * i
                    when {
                        i == 0 -> drawCircle(SigLime, r * 1.8f, Offset(x, y))
                        i == total && server != null -> drawCircle(SigLime, r * 1.8f, Offset(x, y))
                        i == censor -> {
                            drawCircle(BrandError, r * 3f, Offset(x, y))
                            // عين الحرباية جوه النقطة: «هنا اللي بيبصّ على اتصالك»
                            val u = r * 2.1f / 9f
                            translate(x - 12f * u, y - 12f * u) {
                                with(com.redteam.snitunnel.ui.components.CamoGlyphs) { eye(androidx.compose.ui.graphics.Color.White, u, 0f, 180f) }
                            }
                        }
                        else -> { drawCircle(com.redteam.snitunnel.ui.theme.SigBg, r, Offset(x, y)); drawCircle(SigLine, r, Offset(x, y), style = Stroke(1.5.dp.toPx())) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                Text("أنت", fontSize = 13.sp, color = SigMuted)
                Spacer(Modifier.weight(1f))
                censor?.let { Text("جهاز الحجب: القفزة \u2066$it\u2069", fontSize = 13.sp, color = BrandError, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.weight(1f))
                Text(if (server != null) "الخادم" else "…", fontSize = 13.sp, color = SigMuted)
            }
        }
    }
}
