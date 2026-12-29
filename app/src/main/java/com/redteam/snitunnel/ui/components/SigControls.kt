package com.redteam.snitunnel.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.ui.theme.*

/*
 * 2.99.73 — النسق الموحّد (المعاينة اللي علي وافق عليها، problems.md #143): كل صفحات التطبيق من نفس القطع دي.
 *  - كارت ورقي بزوايا 20 من غير برواز، والعنوان بره الكارت، وبين السطور خط رفيع فاتح.
 *  - زرار بزوايا 14، والمختار زيتوني. أصغر خط في التطبيق 13.
 * الشاشات بتستوردها باسم Material نفسه (import … SigButton as Button)، فأي زرار أو كارت جديد بيطلع بنفس الشكل.
 */

val CardShape = RoundedCornerShape(20.dp)
val ButtonShape = RoundedCornerShape(14.dp)
private val PadH = PaddingValues(horizontal = 14.dp, vertical = 8.dp)

@Composable
fun SigButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = ButtonShape,
              colors: ButtonColors = ButtonDefaults.buttonColors(), border: BorderStroke? = null, contentPadding: PaddingValues = PadH, content: @Composable RowScope.() -> Unit) =
    Button(onClick, modifier.heightIn(min = 48.dp), enabled, shape, colors, null, border, contentPadding, content = content)

@Composable
fun SigOutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = ButtonShape,
                      colors: ButtonColors = ButtonDefaults.outlinedButtonColors(), border: BorderStroke? = BorderStroke(2.dp, if (enabled) MaterialTheme.colorScheme.primary else SigLimeDim),
                      contentPadding: PaddingValues = PadH, content: @Composable RowScope.() -> Unit) =
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp), enabled, shape, colors, null, border, contentPadding, content = content)

/** اختيار من كذا اختيار: المختار زيتوني */
@Composable
fun SigChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val shape = ButtonShape
    val ink = when { selected -> SigOnLime; enabled -> SigText; else -> SigMuted }
    Box(modifier.widthIn(min = 50.dp).heightIn(min = 42.dp).clip(shape)
        .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.6f) else Color.Transparent)
        .border(1.dp, if (selected) Color.Transparent else SigLine, shape)
        .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).padding(horizontal = 13.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides ink) { ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, color = ink)) { label() } }
    }
}

@Composable
fun SigPlainCard(modifier: Modifier = Modifier, shape: Shape = CardShape, colors: CardColors = CardDefaults.cardColors(containerColor = SigSurface, contentColor = SigText),
                 border: BorderStroke? = null, content: @Composable ColumnScope.() -> Unit) =
    Card(modifier = modifier.cardLift(shape), shape = shape, colors = colors, border = border, content = content)

// ---------- قسم وسطوره ----------

/** عنوان قسم فوق كارته، و[info] ورا ⓘ */
@Composable
fun GroupTitle(title: String, info: String? = null, subtitle: String? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) =
    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        icon?.let { SectionBadge(it) }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 19.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, color = SigText)
            subtitle?.let { Text(it, fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted) }
        }
        info?.let { InfoButton(title, it) }
    }

/** مجموعة سطور: كل سطر بيرسم خط فوقه، والأول بيتقص مع حافة الكارت */
@Composable
fun SetGroup(title: String, info: String? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, content: @Composable ColumnScope.() -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title.isNotBlank()) GroupTitle(title, info, icon = icon)
        Column(Modifier.fillMaxWidth().cardLift().clip(CardShape).background(SigSurface)) { Column(Modifier.offset(y = (-1).dp), content = content) }
    }

private fun Modifier.topLine() = drawBehind { drawLine(SigLimeDim, Offset(0f, 0.5.dp.toPx()), Offset(size.width, 0.5.dp.toPx()), 1.dp.toPx()) }

/** أي محتوى جوه المجموعة */
@Composable
fun SetBlock(title: String = "", content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().topLine().padding(horizontal = 16.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        if (title.isNotBlank()) Text(title, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
        content()
    }

@Composable
private fun RowScope.SetText(title: String, sub: String?, subColor: Color) = Column(Modifier.weight(1f)) {
    Text(title, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
    if (!sub.isNullOrBlank()) Text(sub, fontSize = 14.sp, lineHeight = 21.sp, color = subColor)
}

@Composable
fun SetSwitch(title: String, checked: Boolean, sub: String? = null, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().topLine().toggleable(checked, role = Role.Switch, onValueChange = onChange).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { SetText(title, sub, SigMuted); Switch(checked, null) }

/** سطر بيفتح صفحة تانية */
@Composable
fun SetLink(title: String, sub: String? = null, bad: Boolean = false, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().topLine().clickable(role = Role.Button, onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { SetText(title, sub, if (bad) BrandError else SigMuted); Icon(Icons.Outlined.ChevronLeft, null, tint = if (bad) BrandError else SigMuted) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> SetChips(title: String, options: List<T>, selected: T, name: (T) -> String, onPick: (T) -> Unit) = SetBlock(title) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o -> SigChip(o == selected, { onPick(o) }, { Text(ltrIfPlain(name(o))) }, Modifier.padding(bottom = 8.dp)) }
    }
}
private fun ltrIfPlain(s: String) = if (hasArabic(s)) s else ltr(s)

/** اختيار من ورقة من تحت: السطر بيقول الاسم المفهوم، عمره ما يعرض القيمة البرمجية. [custom] = خانة «قيمة أخرى» */
@Composable
fun SetPick(title: String, value: String, options: List<Opt>, custom: Boolean = false, keyboard: KeyboardType = KeyboardType.Text, valid: (String) -> Boolean = { true }, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val shown = options.firstOrNull { it.value == value }?.title ?: value
    Row(Modifier.fillMaxWidth().topLine().clickable(role = Role.Button) { open = true }.semantics { stateDescription = shown }.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SetText(title, ltrIfPlain(shown), SigLime)
        Icon(Icons.Outlined.ExpandMore, null, tint = SigMuted)
    }
    if (open) PickOne(title, value, options, custom, keyboard, valid, { open = false }) { open = false; onChange(it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickOne(title: String, value: String, options: List<Opt>, custom: Boolean, keyboard: KeyboardType, valid: (String) -> Boolean, close: () -> Unit, pick: (String) -> Unit) =
    ModalBottomSheet(onDismissRequest = close, containerColor = SigSurface2) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 4.dp))
            options.forEach { o -> PickLine(o.title, o.subtitle?.takeIf { it != o.title }, o.value == value) { pick(o.value) } }
            if (custom) {
                var text by remember { mutableStateOf(if (options.any { it.value == value }) "" else value) }
                val ok = text.isNotBlank() && valid(text.trim())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(text, { text = it.take(60) }, label = { Text("قيمة أخرى") }, singleLine = true, isError = text.isNotBlank() && !ok, modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { if (ok) pick(text.trim()) }))
                    SigButton({ pick(text.trim()) }, Modifier.padding(top = 8.dp), enabled = ok) { Text("حفظ") }
                }
            }
        }
    }

/** سطر اختيار جوه ورقة */
@Composable
fun PickLine(title: String, sub: String?, selected: Boolean, onClick: () -> Unit) {
    val shape = ButtonShape
    Row(Modifier.fillMaxWidth().clip(shape).background(if (selected) MaterialTheme.colorScheme.primaryContainer else SigSurface).border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else SigLine, shape)
        .selectable(selected, role = Role.RadioButton, onClick = onClick).heightIn(min = 58.dp).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(ltrIfPlain(title), fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold)
            if (!sub.isNullOrBlank()) Text(ltrIfPlain(sub), fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted)
        }
        if (selected) Icon(Icons.Outlined.CheckCircle, "مختار", tint = MaterialTheme.colorScheme.primary)
    }
}

/** عنوان قسم مقفول بيتفتح بالدوس («متقدم»، «المختبر») */
@Composable
fun FoldRow(title: String, sub: String?, open: Boolean, modifier: Modifier = Modifier, toggle: () -> Unit) =
    Row(modifier.fillMaxWidth().clip(CardShape).border(2.dp, SigLine, CardShape).clickable(onClickLabel = if (open) "إغلاق" else "فتح", role = Role.Button, onClick = toggle)
        .semantics { stateDescription = if (open) "مفتوح" else "مغلق" }.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SetText(title, sub, SigMuted)
        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = SigMuted)
    }

/** صفحة أداة لسه مالهاش نتيجة: حرباية وجملة بدل فراغ */
@Composable
fun IdleNote(title: String, text: String) =
    Row(Modifier.fillMaxWidth().clip(CardShape).background(SigSurface).padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ChameleonIcon(ChameleonArt.KhakiSkin, Modifier.size(74.dp, 50.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold)
            Text(text, fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted)
        }
    }
