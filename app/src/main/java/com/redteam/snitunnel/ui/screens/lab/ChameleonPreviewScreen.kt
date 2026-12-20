package com.redteam.snitunnel.ui.screens.lab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.ui.components.ChameleonArt
import com.redteam.snitunnel.ui.components.ChameleonIcon
import com.redteam.snitunnel.ui.components.ChameleonMood
import com.redteam.snitunnel.ui.components.ChameleonScene
import com.redteam.snitunnel.ui.theme.SigMuted

/**
 * 3.0 — المرحلة 2: معاينة الحرباية بأوضاعها الأربعة وأيقونات الخوادم.
 * مؤقتة: بتتشال لما الحرباية توصل للرئيسية والخوادم (المرحلتين 3 و4).
 */
@Composable
fun ChameleonPreviewScreen(onBack: () -> Unit) {
    LabScaffold("معاينة الحرباية", onBack, info = "الشكل الجديد للتطبيق: الحرباية تتلوّن بلون الخادم وتختبئ. " +
        "هذه الصفحة مؤقتة لمعاينة الأوضاع الأربعة قبل نقلها إلى الرئيسية والخوادم.") {
        val moods = listOf(
            ChameleonMood.HIDDEN to "مستخفية — متصل",
            ChameleonMood.TRYING to "تجرّب ألواناً — جارٍ الاتصال",
            ChameleonMood.EXPOSED to "انكشفت — فشل الاتصال",
            ChameleonMood.CLEAR to "بلا لون — لا توجد خوادم"
        )
        for ((mood, label) in moods) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            ChameleonScene(mood, Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(24.dp)), description = label)
        }
        Text("أيقونات الخوادم", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(ChameleonArt.OliveSkin, ChameleonArt.KhakiSkin, ChameleonArt.BrownSkin).forEach {
                ChameleonIcon(it, Modifier.size(72.dp, 48.dp))
            }
            ChameleonIcon(ChameleonArt.ClearSkin, Modifier.size(72.dp, 48.dp), dashed = true)
        }
        Text("الأخيرة: طريق مغلق على هذه الشبكة", fontSize = 12.sp, color = SigMuted)
    }
}
