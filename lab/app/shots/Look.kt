package shots
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*

/** 2.99.93 (#173): «الحرباية حيّة» — الشريط والأقسام والنقط بلون الصفحة */
object Look { @JvmStatic fun main(a: Array<String>) {
    val ctx = Ctx()
    fun shot(name: String, tint: Color, w: Int = 780, h: Int = 1700, body: @Composable ColumnScope.() -> Unit) { try {
        val sc = ImageComposeScene(w, h, Density(2f, 1f)) { CompositionLocalProvider(LocalContext provides ctx, LocalLayoutDirection provides LayoutDirection.Rtl) { SniTunnelTheme { ProvideTint(tint) {
            Column(Modifier.fillMaxSize().background(Color(0xFFE6DCC3)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) { body() } } } } }
        var img = sc.render(0); for (i in 1..14) { Thread.sleep(20); img = sc.render(i * 100_000_000L) }
        java.io.File("png/$name.png").writeBytes(img.encodeToData()!!.bytes); sc.close() } catch (e: Throwable) { println("$name $e"); e.printStackTrace(System.out) } }
    shot("edit", Tone.Olive) {
        CamoBand("تعديل الخادم", {}, subtitle = "Hysteria2 · يعمل الآن") { InfoButton("تعديل الخادم", "") }
        SetGroup("الاتصال", icon = Icons.Outlined.Lan) { SetLink("العنوان", "خادمي") {}; SetLink("المنفذ", "443") {}; SetSwitch("التعمية", true) {} }
        SectionCard("العناوين الاحتياطية (3)", Icons.Outlined.SwapHoriz) {
            listOf(Dot.OK to "www.speedtest.net · يعمل هنا · 84 ms", Dot.BAD to "www.nagwa.com · مستبعد هنا", Dot.OFF to "cdn.example.net · لم يُجرَّب هنا").forEach { (d, t) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { StatusDot(d); Text(t, fontSize = 15.sp) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { SigButton({}, Modifier.weight(1f)) { Text("أضف العاملة هنا") }; SigOutlinedButton({}, Modifier.weight(1f)) { Text("نظّف القائمة") } }
        }
    }
    shot("speed", Tone.Sea, h = 1100) {
        CamoBand("اختبار السرعة", {}, subtitle = "Vodafone EG")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("خفيف", "الشبكة", "الخوادم").forEachIndexed { i, t -> SigChip(i == 1, {}, { Text(t) }) } }
        SectionCard("آخر قياس", Icons.Outlined.Speed) { Text("18.4 Mbps", fontSize = 34.sp, color = MaterialTheme.colorScheme.primary) }
    }
    shot("compact", Tone.Magenta, h = 500) { CamoBand("دفتر العناوين", {}, close = true, compact = true) }
    System.exit(0)
} }
