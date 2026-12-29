package com.redteam.snitunnel.ui.screens.lab

import androidx.compose.ui.graphics.Color
import com.redteam.snitunnel.ui.theme.Tone

/* 2.99.93 (#173): لون كل صفحة في «الحرباية حيّة» — ألوان الأدوات زي صفحة الأدوات، والباقي هنا */
/** لون كل صفحة: ألوان الأدوات زي ما هي في صفحة الأدوات، والباقي هنا */
object PageTint {
    private val extra = mapOf(
        "الإعدادات" to Tone.Slate, "طرقي" to Tone.Olive, "الأدوات" to Tone.Olive, "تعديل الخادم" to Tone.Olive, "خادم جديد" to Tone.Olive,
        "ملفات الخوادم" to Tone.Plum, "ملف الخادم" to Tone.Plum, "اختيار التطبيقات" to Tone.Teal, "التشخيص" to Tone.Green,
        "اختبار كل الطرق" to Tone.Green, "دفتر العناوين" to Tone.Magenta, "عناويني" to Tone.Magenta, "باحث العناوين" to Tone.Magenta,
        "أمان الخادم" to Tone.Rose, "ورشة الحمولة" to Tone.Plum, "تشخيص Cloudflare" to Tone.Sea, "مستكشف Cloudflare" to Tone.Sea,
        "فحص النطاقات" to Tone.Magenta, "اختبار خفيف" to Tone.Sea, "البطولة" to Tone.Sea, "قياس المحرّكات" to Tone.Sea,
        "حالة تطوير المكوّنات" to Tone.Slate, "الطرق المجرَّبة" to Tone.Olive, "الدوائر" to Tone.Teal, "مستكشف المسارات" to Tone.Teal,
    )
    private val routes = mapOf(
        "home" to Tone.Olive, "servers" to Tone.Olive, "server/{key}" to Tone.Plum, "edit" to Tone.Olive, "edit/{id}" to Tone.Olive,
        "settings" to Tone.Slate, "apps" to Tone.Teal, "credentials" to Tone.Plum, "diagnostics" to Tone.Green, "hunt" to Tone.Teal,
        "lab/rings" to Tone.Teal, "lab/book" to Tone.Magenta, "lab/finder" to Tone.Magenta, "lab/rde" to Tone.Slate, "lab" to Tone.Olive,
    )
    fun ofRoute(route: String): Color =
        LAB_TOOLS.firstOrNull { it.route == route }?.color ?: routes[route] ?: Tone.Olive
    fun of(title: String): Color =
        LAB_TOOLS.firstOrNull { it.title == title }?.color ?: extra[title] ?: Tone.Olive
}

