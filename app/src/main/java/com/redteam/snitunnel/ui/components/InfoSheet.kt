package com.redteam.snitunnel.ui.components

import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.redteam.snitunnel.ui.theme.SigBg
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.ui.theme.SigLime
import com.redteam.snitunnel.ui.theme.SigMuted
import com.redteam.snitunnel.ui.theme.SigSurface2

/*
 * 2.87 (طلب علي): الشرح مابقاش مكتوب في الصفحات — بقى ورا زرار ⓘ في شريط العنوان (أو جنب عنوان القسم)،
 * ويفتح ورقة من تحت. [text]: فقرات مفصولة بسطر فاضي؛ الفقرة اللي أولها «عنوان: » العنوان بيتلوّن.
 */

/** ورقة الشرح */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InfoSheet(title: String, text: String, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = SigSurface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Info, null, tint = SigLime, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }
            text.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }.forEach { p ->
                val cut = p.indexOf(": ")
                if (cut in 1..28 && !p.startsWith("•")) Text(androidx.compose.ui.text.buildAnnotatedString {
                    pushStyle(androidx.compose.ui.text.SpanStyle(color = SigLime, fontWeight = FontWeight.Medium))
                    append(p.substring(0, cut + 1)); pop()
                    append(p.substring(cut + 1))
                }, fontSize = 14.sp, lineHeight = 22.sp)
                else Text(p, fontSize = 14.sp, lineHeight = 22.sp)
            }
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) { Text("حسناً") }
        }
    }
}

/** زرار ⓘ صغير بيفتح ورقة الشرح */
@Composable
fun InfoButton(title: String, text: String, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = modifier) {
        Icon(Icons.Outlined.Info, "شرح: $title", tint = if (LocalInBand.current) SigBg else SigMuted, modifier = Modifier.size(20.dp))
    }
    if (open) InfoSheet(title, text) { open = false }
}
