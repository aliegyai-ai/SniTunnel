package shots
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.redteam.snitunnel.profile.*
import com.redteam.snitunnel.ui.theme.*
@Composable fun ShareBody(p: ServerProfile) {
    val plain = remember(p) { ShareLink.plain(p) }
    var full by remember(p) { mutableStateOf(plain == null || ShareLink.tricky(p)) }
    val qr: Any? = 1
    Column(Modifier.fillMaxWidth().background(SigSurface).padding(24.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (qr != null) {
                    Box(Modifier.size(240.dp).background(Color.White))
                } else {
                    Text("الرابط أطول من سعة رمز QR، استخدم النسخ.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(if (full) "رابط كامل، يفتح في SNI Tunnel فقط" else "رابط قياسي، يفتح في التطبيقات الأخرى أيضاً", fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.primary)
                Text("يحتوي الرابط على بيانات الدخول إلى خادمك، فشاركه مع من تثق به فقط.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (plain != null) TextButton(onClick = { full = !full }) { Text(if (full) "استخدم الرابط القياسي" else "استخدم الرابط الكامل") }
            }
        
    }
}
object Share { @JvmStatic fun main(a: Array<String>) {
    val cf = ServerProfile(name = "Cloudflare", protocol = ProtocolType.VLESS, vServer = "198.51.100.7", vPort = 443, vUuid = "00000000-0000-4000-8000-000000000001", vSecurity = "tls")
    val l = listOf(cf, cf.copy(vFragment = true), ServerProfile(protocol = ProtocolType.HYSTERIA2, hyServer = "x", hyPassword = "y"))
    val sc = ImageComposeScene(640, 2300, Density(2f, 1f)) { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { SniTunnelTheme { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { l.forEach { ShareBody(it) } } } } }
    var img = sc.render(0); for (i in 1..5) img = sc.render(i * 100_000_000L)
    java.io.File("png/share.png").writeBytes(img.encodeToData()!!.bytes); println("shot ok"); System.exit(0) } }
