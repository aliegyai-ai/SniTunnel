package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.ComboField
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.Opt
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.screens.AddressScan
import com.redteam.snitunnel.ui.screens.PayloadLabDialog
import com.redteam.snitunnel.ui.screens.PortScan

/** اختيار سيرفر من المحفوظين (بفلتر) */
@Composable
private fun ServerPicker(label: String, filter: (ServerProfile) -> Boolean, selectedId: String?, onSelect: (String) -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val all by store.profiles.collectAsStateWithLifecycle()
    val list = all.filter(filter)
    if (list.isEmpty()) {
        Hint("لا توجد خوادم مناسبة لهذه الأداة. أضف خادماً أولاً.", error = true)
        return
    }
    ComboField(label, selectedId ?: "", list.map { Opt(it.id, it.name, it.protocol.label) }, onSelect, allowCustom = false)
}

@Composable
fun LabPayloadScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val settings = remember { AppSettings(ctx) }
    var lib by remember { mutableStateOf(settings.savedPayloads) }
    val usable: (ServerProfile) -> Boolean = { it.protocol.usesPayload }
    var selId by remember { mutableStateOf(store.profiles.value.firstOrNull { usable(it) && it.id == store.activeId.value }?.id
        ?: store.profiles.value.firstOrNull(usable)?.id) }
    var open by remember { mutableStateOf(false) }

    LabScaffold("ورشة الحمولات", onBack, info = "اختبار الحمولات (Payload) على خادم SSH + Payload: «إعادة إرسال» و«تجربة متعددة» وتطوير جيني.\n\nزر Apply داخل الورشة يحفظ الحمولة والمنفذ في الخادم المختار فوراً.") {
        SectionCard("الخادم", Icons.Outlined.Dns) {
            ServerPicker("الخادم", usable, selId) { selId = it }
            Button(onClick = { open = true }, enabled = selId != null, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Science, null); Spacer(Modifier.width(6.dp)); Text("افتح الورشة")
            }
            OutlinedButton(onClick = {
                val p = ServerProfile(name = "اختبار الحمولة", protocol = ProtocolType.SSH_TLS_PAYLOAD, plPort = 443)
                store.upsert(p); selId = p.id; open = true
            }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("خادم اختبار جديد") }
        }
    }
    val p = selId?.let { store.get(it) }
    if (open && p != null) {
        PayloadLabDialog(
            profile = p, library = lib, working = settings.workingAddresses,
            onApply = { store.upsert(it); Toast.makeText(ctx, "Saved to ${it.name} | تم الحفظ", Toast.LENGTH_SHORT).show() },
            onLibraryChanged = { lib = settings.savedPayloads },
            onDismiss = { open = false }
        )
    }
}

@Composable
fun LabScannerScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val settings = remember { AppSettings(ctx) }
    val all by store.profiles.collectAsStateWithLifecycle()
    val usable: (ServerProfile) -> Boolean = { (it.protocol.isXray && !it.vSecurity.equals("reality", true)) || it.protocol.usesProxy }
    var selId by remember { mutableStateOf(all.firstOrNull { usable(it) && it.id == store.activeId.value }?.id ?: all.firstOrNull(usable)?.id) }
    val p = all.firstOrNull { it.id == selId }

    LabScaffold("فحص النطاقات", onBack) {
        SectionCard("الخادم", Icons.Outlined.Dns, subtitle = "النتيجة التي تختارها تُحفظ في الخادم مباشرة") {
            ServerPicker("الخادم", usable, selId) { selId = it }
        }
        if (p != null) {
            SectionCard("العناوين", Icons.Outlined.Radar, subtitle = "أي عناوين Cloudflare تصل إلى خادمك على هذه الشبكة") {
                AddressScan(p, onPick = { store.upsert(it); Toast.makeText(ctx, "تم الحفظ", Toast.LENGTH_SHORT).show() }) { ok, real ->
                    settings.addWorking(ok, real)
                }
            }
            if (p.protocol.isXray && p.protocol != ProtocolType.SMART) {
                SectionCard("المنافذ", Icons.Outlined.SettingsEthernet, subtitle = "أي منافذ Cloudflare تعمل مع العنوان الحالي (${p.vServer})") {
                    PortScan(p) { port -> store.upsert(p.copy(vPort = port)); Toast.makeText(ctx, "حُفظ المنفذ $port", Toast.LENGTH_SHORT).show() }
                }
            } else {
                Hint("لفحص المنافذ مع الحمولة استخدم Compare داخل Payload Lab.", error = false)
            }
        }
    }
}
