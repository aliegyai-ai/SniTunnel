package com.redteam.snitunnel.ui.components


import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** خيار في قائمة منسدلة: القيمة الفعلية + اسم ظاهر + وصف اختياري */
data class Opt(val value: String, val title: String = value, val subtitle: String? = null)

const val CUSTOM_LABEL = "مخصص…"

/**
 * حقل قائمة منسدلة. إذا كانت القيمة الحالية ليست ضمن الخيارات (أو اختار المستخدم Custom…)
 * يتحول الحقل إلى حقل كتابة، مع بقاء زر القائمة متاحاً للرجوع إلى الخيارات.
 */
@Composable
fun ComboField(
    label: String,
    value: String,
    options: List<Opt>,
    onChange: (String) -> Unit,
    hint: String? = null,
    allowCustom: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Text,
    multiline: Boolean = false,
    secret: Boolean = false
) {
    var expanded by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    val match = options.firstOrNull { it.value == value }

    Box(Modifier.fillMaxWidth()) {
        if (allowCustom) {
            // خانة قابلة للكتابة دائماً؛ السهم يفتح الاقتراحات
            OutlinedTextField(
                value = value,
                onValueChange = onChange,
                label = { Text(label) },
                placeholder = match?.takeIf { value.isEmpty() }?.let { { Text(it.title) } }
                    ?: options.firstOrNull { it.value.isEmpty() }?.let { { Text(it.title) } },
                supportingText = (match?.takeIf { it.title != it.value && value.isNotEmpty() }?.title?.let { t ->
                    if (hint != null) "$t — $hint" else t
                } ?: hint)?.let { { Text(it, fontSize = 11.sp) } },
                singleLine = !multiline,
                minLines = if (multiline) 3 else 1,
                maxLines = if (multiline) 8 else 1,
                keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                trailingIcon = {
                    Row {
                        if (secret) IconButton(onClick = { reveal = !reveal }) {
                            Icon(if (reveal) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, "إظهار")
                        }
                        if (options.isNotEmpty()) IconButton(onClick = { expanded = true }) {
                            Icon(Icons.Filled.ArrowDropDown, "اقتراحات")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            // اختيار فقط
            OutlinedTextField(
                value = match?.title ?: value,
                onValueChange = {},
                readOnly = true,
                label = { Text(label) },
                supportingText = hint?.let { { Text(it, fontSize = 11.sp) } },
                singleLine = true,
                trailingIcon = { Icon(Icons.Filled.ArrowDropDown, "الخيارات") },
                modifier = Modifier.fillMaxWidth()
            )
            Box(Modifier.matchParentSize().padding(bottom = if (hint != null) 20.dp else 0.dp)
                .clickable { expanded = true })
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
            modifier = Modifier.fillMaxWidth(0.9f)) {
            options.forEach { o ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(o.title)
                            val sub = o.subtitle ?: o.value.takeIf { allowCustom && it.isNotEmpty() && it != o.title }
                            sub?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    },
                    trailingIcon = if (o === match) ({ Icon(Icons.Filled.Check, null) }) else null,
                    onClick = { onChange(o.value); expanded = false }
                )
            }
        }
    }
}

/** قسم بعنوان داخل بطاقة، قابل للطي اختيارياً */
@Composable
fun SectionCard(
    title: String,
    icon: ImageVector? = null,
    subtitle: String? = null,
    collapsible: Boolean = false,
    initiallyExpanded: Boolean = true,
    /** 2.87: شرح القسم ورا زرار ⓘ جنب العنوان (بدل سطور شرح تحت كل خيار) */
    info: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    var open by rememberSaveable(title) { mutableStateOf(initiallyExpanded || !collapsible) }
    Card(
        shape = RoundedCornerShape(6.dp),
        colors = CardDefaults.cardColors(containerColor = com.redteam.snitunnel.ui.theme.SigSurface),
        border = androidx.compose.foundation.BorderStroke(1.dp, com.redteam.snitunnel.ui.theme.SigLine),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().then(if (collapsible) Modifier.clickable { open = !open } else Modifier),
                verticalAlignment = Alignment.CenterVertically
            ) {
                icon?.let { Icon(it, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(10.dp)) }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    subtitle?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                info?.let { InfoButton(title, it, Modifier.size(36.dp)) }
                if (collapsible) Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
            }
            AnimatedVisibility(open) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
            }
        }
    }
}

/** حقل نصي لقيمة سرية مع زر إظهار/إخفاء */
@Composable
fun SecretField(label: String, value: String, onChange: (String) -> Unit, hint: String? = null) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        supportingText = hint?.let { { Text(it, fontSize = 11.sp) } },
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { show = !show }) {
                Icon(if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, null)
            }
        },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
fun SwitchRow(title: String, checked: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            hint?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked, onChange)
    }
}

/** سطر توضيح صغير بالعربية الفصحى */
@Composable
fun Hint(text: String, error: Boolean = false) {
    Text(text, fontSize = 12.sp,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * 2.99.32: زرار صغير مربّع (أيقونة فوق كلمة) — للصفوف اللي فيها 2–3 أزرار جنب بعض.
 * OutlinedButton العادي بيسيب 24dp فراغ من كل جنب، فالكلمة بتتكسّر حرف حرف والزرار يبقى دايرة.
 */
@Composable
fun ActionTile(label: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 64.dp),
        shape = RoundedCornerShape(8.dp), color = c.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, c.outline.copy(alpha = if (enabled) 1f else 0.4f))) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = if (enabled) c.primary else c.outline)
            Spacer(Modifier.height(4.dp))
            Text(label, fontSize = 12.sp, maxLines = 1, softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = if (enabled) c.onSurface else c.outline)
        }
    }
}

/** خانة رقمية (منفذ…): تسمح بمسح الرقم وكتابة غيره، وتبعت القيمة بس لما تبقى رقم صحيح */
@Composable
fun NumberComboField(
    label: String,
    value: Int,
    options: List<Opt>,
    onChange: (Int) -> Unit,
    hint: String? = null,
    min: Int = 1
) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    ComboField(label, text, options, { v ->
        val digits = v.filter { it.isDigit() }.take(5)
        text = digits
        digits.toIntOrNull()?.takeIf { it in min..65535 }?.let { if (it != value) onChange(it) }
    }, hint = hint, keyboard = KeyboardType.Number)
}

/**
 * خانة رقم بسيطة: النص محفوظ محلياً عشان تقدر تمسحها لحد ما تفضى وتكتب غيرها.
 * القيمة بتتبعت بس لما تبقى رقم صحيح جوه [range]، وإلا بيظهر سطر أحمر تحتها.
 */
@Composable
fun NumField(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    hint: String? = null,
    errorText: String = "اكتب رقم من ${range.first} لـ ${range.last}"
) {
    var text by remember { mutableStateOf(value.toString()) }
    // لو القيمة اتغيرت من برّه (مثلاً Server Profile) والنص الحالي صحيح ومختلف، نحدّثه
    LaunchedEffect(value) { if (text.toIntOrNull() != value) text = value.toString() }
    val parsed = text.toIntOrNull()
    val bad = parsed == null || parsed !in range
    OutlinedTextField(
        value = text,
        onValueChange = { v ->
            val digits = v.filter { it.isDigit() }.take(range.last.toString().length)
            text = digits
            digits.toIntOrNull()?.takeIf { it in range }?.let { if (it != value) onChange(it) }
        },
        label = { Text(label) }, singleLine = true, modifier = modifier, isError = bad,
        supportingText = when {
            bad -> ({ Text(errorText) })
            hint != null -> ({ Text(hint) })
            else -> null
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
    )
}
