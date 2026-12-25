package shots
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import androidx.compose.material.icons.outlined.*
import com.redteam.snitunnel.net.*
import com.redteam.snitunnel.net.CellNumber.Num
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*

@Composable private fun Tools() = Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
    Text("الأدوات", style = MaterialTheme.typography.headlineLarge)
    ToolGroup("لا يعمل؟", listOf(ToolRow("", "طبيب الشبكة", "آخر محاولة على \u2068بيانات الجوال · Vodafone\u2069 فشلت، قبل 5 د. افحصها.", BrandError, icon = androidx.compose.material.icons.Icons.Outlined.HealthAndSafety, tint = Tone.Green), ToolRow("", "السجلات", "هادئ في آخر ساعة", icon = androidx.compose.material.icons.Icons.Outlined.ReceiptLong, tint = Tone.Slate), ToolRow("", "صحة التطبيق", "إعداد واحد في الهاتف يوقف الاتصال", BrandError, true, icon = androidx.compose.material.icons.Icons.Outlined.Favorite, tint = Tone.Rose), ToolRow("", "تقرير شامل", "ترسله لمن يساعدك", icon = androidx.compose.material.icons.Icons.Outlined.Summarize, tint = Tone.Slate))) {}
    ToolGroup("بطيء؟", listOf(ToolRow("", "اختبار السرعة", "\u206615.2 Mbps\u2069 عبر النفق · قبل 3 س", icon = androidx.compose.material.icons.Icons.Outlined.Speed, tint = Tone.Sea), ToolRow("", "مفكرة الشبكة", "أفضل ساعات اليوم", icon = androidx.compose.material.icons.Icons.Outlined.CalendarMonth, tint = Tone.Green) { HourStrip(List(24) { if (it < 6) -1.0 else if (it in 18..21) 0.2 else 0.9 }) }, ToolRow("", "رقمك في فودافون", "أي رقم ينجح أكثر", null, true, icon = androidx.compose.material.icons.Icons.Outlined.SimCard, tint = Tone.Teal))) {}
    ToolGroup("الباقة والتطبيقات", listOf(ToolRow("", "مراقب البيانات", "اليوم \u20661.4 GB\u2069 · استهلكت 62% من الباقة", icon = androidx.compose.material.icons.Icons.Outlined.DataUsage, tint = Tone.Rose) { Bar(0.62f, SigLime) }, ToolRow("", "خارج التمويه", "على هذه الشبكة، التطبيقات خارج النفق: 3", icon = androidx.compose.material.icons.Icons.Outlined.Visibility, tint = Tone.Olive), ToolRow("", "شارك النفق", "يعمل الآن، الأجهزة: 2", SigLime, true, icon = androidx.compose.material.icons.Icons.Outlined.WifiTethering, tint = Tone.Sea))) {}
    ToolGroup("", listOf(ToolRow("", "التقليم", "يجمع استخدامك على هاتفك فقط. اليوم 6 من 14", icon = androidx.compose.material.icons.Icons.Outlined.ContentCut, tint = Tone.Slate))) {}
}
object Tools { @JvmStatic fun main(a: Array<String>) {
    val ctx = Ctx()
    fun shot(name: String, w: Int = 780, h: Int = 1800, font: Float = 1f, body: @Composable () -> Unit) { try {
        val sc = ImageComposeScene(w, h, Density(2f, font)) { CompositionLocalProvider(LocalContext provides ctx, LocalLayoutDirection provides LayoutDirection.Rtl) { SniTunnelTheme { androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides SigText) { Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFFE6DCC3)).padding(16.dp)) { body() } } } } }
        var img = sc.render(0); for (i in 1..8) { Thread.sleep(20); img = sc.render(i * 100_000_000L) }
        java.io.File("png/$name.png").writeBytes(img.encodeToData()!!.bytes); sc.close() } catch (e: Throwable) { println("$name $e"); e.printStackTrace(System.out) } }
    val t = System.currentTimeMillis(); val H = 3600_000L
    val on = TunnelShare.State(true, listOf("192.168.43.1"), listOf("192.168.1.5"), setOf("192.168.43.1"), 2, 5_000_000, 243_000_000)
    @Composable fun S(o: Boolean, w: Boolean, c: Boolean, s: TunnelShare.State) = SharePanel(o, w, c, s, {}, {}, {}, {})
    shot("t1", h = 2300) { Tools() }; shot("t1big", 720, 3000, 1.3f) { Tools() }
    shot("s0", h = 500) { S(false, false, true, TunnelShare.State()) }; shot("s1", h = 1100) { S(true, false, true, TunnelShare.State(true)) }; shot("s2", h = 1500) { S(true, false, true, on) }
    shot("s2big", 720, 2200, 1.3f) { S(true, true, true, on.copy(addrs = setOf("192.168.43.1", "192.168.1.5"), devices = 0)) }
    val few = listOf(Num("10.45", 3, 1, t - 60_000)); val many = listOf(Num("10.77", 1, 9, t - 60_000), Num("10.45", 13, 1, t - 5 * H), Num("10.12", 4, 3, t - 30 * H))
    shot("n1", h = 1100) { NumberPanel(few, "10.45") { "منذ دقيقة" } }; shot("n2", h = 1500) { NumberPanel(many, "10.77") { "منذ 5 ساعات" } }; shot("n3", 720, 1300, 1.3f) { NumberPanel(emptyList(), null) { "" } }
    System.exit(0)
} }
