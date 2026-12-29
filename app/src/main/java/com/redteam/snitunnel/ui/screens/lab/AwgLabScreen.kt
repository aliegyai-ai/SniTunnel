package com.redteam.snitunnel.ui.screens.lab

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.screens.AwgTestCard

/** المختبر: اختبار AmneziaWG ومقارنة حزم التمويه على الشبكة الحالية */
@Composable
fun AwgLabScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val all by store.profiles.collectAsStateWithLifecycle()
    val awg = all.filter { it.protocol.isAwg }
    var selId by remember { mutableStateOf(awg.firstOrNull { it.id == store.activeId.value }?.id ?: awg.firstOrNull()?.id) }
    val p = awg.firstOrNull { it.id == selId }

    LabScaffold("اختبار AmneziaWG", onBack, info = "يختبر المصافحة وDNS داخل نفق AmneziaWG على الشبكة الحالية من غير تشغيل الـ VPN، ويقارن أسماء المواقع (I1) لاختيار أفضل تمويه.") {
        SectionCard("الخادم", Icons.Outlined.VpnLock) {
            if (awg.isEmpty()) Hint("لا يوجد خادم AmneziaWG بعد — أضفه من شاشة الخوادم (استيراد ملف .conf أو «From Server»).", error = true)
            else ComboField("خادم AmneziaWG", selId ?: "", awg.map { Opt(it.id, it.name, it.awgEndpoint) },
                { selId = it }, allowCustom = false)
        }
        p?.let { AwgTestCard(it, onUse = { updated -> store.upsert(updated) }) }
    }
}
