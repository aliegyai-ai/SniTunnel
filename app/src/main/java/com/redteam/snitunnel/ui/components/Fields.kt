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

const val CUSTOM_LABEL = "Custom…"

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
    val inList = options.any { it.value == value }
    var custom by remember { mutableStateOf(!inList && value.isNotBlank() && allowCustom) }
    if (inList && custom && !multiline) custom = false
    var expanded by remember { mutableStateOf(false) }
    val shown = options.firstOrNull { it.value == value }?.title ?: value

    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = if (custom) value else shown,
            onValueChange = { if (custom) onChange(it) },
            readOnly = !custom,
            label = { Text(label) },
            supportingText = hint?.let { { Text(it, fontSize = 11.sp) } },
            singleLine = !multiline,
            minLines = if (multiline && custom) 3 else 1,
            maxLines = if (multiline) 6 else 1,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            visualTransformation = if (secret && custom) PasswordVisualTransformation() else VisualTransformation.None,
            trailingIcon = {
                IconButton(onClick = { expanded = true }) { Icon(Icons.Filled.ArrowDropDown, "Options") }
            },
            modifier = Modifier.fillMaxWidth()
        )
        if (!custom) {
            // طبقة شفافة تجعل الضغط على الحقل كله يفتح القائمة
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
                            o.subtitle?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    },
                    trailingIcon = if (o.value == value && !custom) ({ Icon(Icons.Filled.Check, null) }) else null,
                    onClick = { custom = false; onChange(o.value); expanded = false }
                )
            }
            if (allowCustom) {
                HorizontalDivider()
                DropdownMenuItem(text = { Text(CUSTOM_LABEL) }, onClick = { custom = true; expanded = false })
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
    content: @Composable ColumnScope.() -> Unit
) {
    var open by rememberSaveable(title) { mutableStateOf(initiallyExpanded || !collapsible) }
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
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
