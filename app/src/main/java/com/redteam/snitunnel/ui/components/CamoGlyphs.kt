package com.redteam.snitunnel.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.cos
import kotlin.math.sin

/**
 * 2.99.34 (علي: «عدّل أشكال أيقونات الاتصال والخوادم والإعدادات حتى تتماشى مع التطبيق»):
 * أيقونات مرسومة من جسم الحرباية نفسها، بدل رادار وسيرفرات وسلايدرات وترس عاديين:
 * - اتصال = **عين الحرباية** (البرج الدوّار): الحدقة بتلف تدوّر وقت الاتصال، وبتبص قدّام لما يتصل.
 * - الخوادم = **مروحة ورق** (الألوان اللي بتلبسها الحرباية — كل خادم «جلد»).
 * - مستكشف المسارات = **عدسة بديل ملفوف** (ديل الحرباية الحلزوني هو اليد؛ كانت الأدوات لحد 2.99.60).
 * - الأدوات = **مفاتيح ضبط** مقابضها ورق شجر.
 * - الإعدادات = **ترس أسنانه ورق شجر**.
 * Kotlin رسم بس (DrawScope) عشان يترسم كمان على جهاز البناء ويتشاف كصورة.
 * الإحداثيات بوحدة 24 (زي أيقونات Material)، [u] = حجم الوحدة بالبكسل.
 */
object CamoGlyphs {

    private fun DrawScope.stroke(u: Float, w: Float = 1.75f) =
        Stroke(width = w * u, cap = StrokeCap.Round, join = StrokeJoin.Round)

    /** عين الحرباية. [look] زاوية نظر الحدقة بالدرجات (0 = يمين)، [fill] 0..1 للمختار */
    fun DrawScope.eye(color: Color, u: Float, fill: Float, look: Float, centered: Boolean = false) {
        val c = Offset(12f * u, 12f * u)
        val r1 = 9f * u
        // البرج: دايرة خارجية + حلقات الجلد (قشور) على الجنب الشمال
        if (fill > 0f) drawCircle(color.copy(alpha = 0.18f * fill), r1, c)
        drawCircle(color, r1, c, style = stroke(u))
        for (k in 0 until 3) {
            val rr = (9f - 2.6f * (k + 1)) * u + 0.6f * u
            drawArc(color.copy(alpha = 0.55f), startAngle = 120f, sweepAngle = 120f, useCenter = false,
                topLeft = Offset(c.x - rr, c.y - rr), size = Size(2 * rr, 2 * rr), style = stroke(u, 1.3f))
        }
        // الحدقة: بتتحرّك جوه العين
        val a = Math.toRadians(look.toDouble())
        val d = if (centered) 2.2f * u else 3.4f * u
        val p = Offset(c.x + d * cos(a).toFloat(), c.y + d * sin(a).toFloat())
        drawCircle(color, 3.1f * u, p)
        drawCircle(Color.White.copy(alpha = 0.9f), 0.9f * u, Offset(p.x + 0.9f * u, p.y - 0.9f * u))
    }

    private fun leaf(len: Float, w: Float): Path = Path().apply {
        moveTo(0f, 0f)
        quadraticBezierTo(w, -len * 0.5f, 0f, -len)
        quadraticBezierTo(-w, -len * 0.5f, 0f, 0f)
        close()
    }

    /** مروحة 3 ورقات من نقطة واحدة تحت. [fill]: الورقة النص بتتملى */
    fun DrawScope.skins(color: Color, u: Float, fill: Float, spread: Float = 1f) {
        val base = Offset(12f * u, 21.5f * u)
        val l = leaf(17f * u, 6.2f * u)
        listOf(-34f * spread, 34f * spread, 0f).forEach { ang ->
            withTransform({ translate(base.x, base.y); rotate(ang, Offset.Zero) }) {
                if (ang == 0f) {
                    drawPath(l, Color(0xFFE6DCC3))   // يغطّي الورقتين اللي ورا
                    if (fill > 0f) drawPath(l, color.copy(alpha = 0.85f * fill))
                }
                drawPath(l, color.copy(alpha = if (ang == 0f) 1f else 0.6f), style = stroke(u))
                if (ang == 0f) drawLine(if (fill > 0.5f) Color(0xFFE6DCC3) else color.copy(alpha = 0.55f),
                    Offset(0f, -3f * u), Offset(0f, -12.5f * u), strokeWidth = 1.2f * u, cap = StrokeCap.Round)
            }
        }
    }

    /** عدسة بيد = ديل حلزوني. [fill]: زجاج العدسة */
    fun DrawScope.lens(color: Color, u: Float, fill: Float, curl: Float = 0f) {
        val c = Offset(9.8f * u, 9.8f * u); val r = 6.3f * u
        if (fill > 0f) drawCircle(color.copy(alpha = 0.2f * fill), r, c)
        drawCircle(color, r, c, style = stroke(u))
        // لمعة على الزجاج
        drawArc(color.copy(alpha = 0.5f), 200f, 60f, false, Offset(c.x - r + 2.2f * u, c.y - r + 2.2f * u),
            Size(2 * r - 4.4f * u, 2 * r - 4.4f * u), style = stroke(u, 1.3f))
        // الديل: خط نازل وبعدين لفّة حلزون
        val t = Path().apply {
            moveTo(14.4f * u, 14.4f * u)
            lineTo(18.2f * u, 18.2f * u)
            cubicTo(20.6f * u, 20.6f * u, 20.4f * u, 23.2f * u, 18.0f * u, 23.0f * u)
            cubicTo(16.0f * u, 22.8f * u, 15.8f * u, 20.2f * u, 17.6f * u, (20.0f + curl) * u)
        }
        drawPath(t, color, style = stroke(u, 2.1f))
    }

    /** الأدوات (2.99.61، والعدسة راحت لـ «مستكشف المسارات»): 3 فروع على كل فرع ورقة، زي مفاتيح الضبط */
    fun DrawScope.sliders(color: Color, u: Float, fill: Float) {
        val l = leaf(8f * u, 3.6f * u)
        for ((y, x) in listOf(5f to 15.5f, 12f to 8.5f, 19f to 14f)) {
            drawLine(color, Offset(3f * u, y * u), Offset(21f * u, y * u), strokeWidth = 1.75f * u, cap = StrokeCap.Round)
            withTransform({ translate(x * u + 4f * u, y * u); rotate(-90f, Offset.Zero) }) {
                drawPath(l, Color(0xFFE6DCC3))
                if (fill > 0f) drawPath(l, color.copy(alpha = 0.85f * fill))
                drawPath(l, color, style = stroke(u))
            }
        }
    }

    /** ترس أسنانه 6 ورقات. [turn] لفّة بالدرجات */
    fun DrawScope.gear(color: Color, u: Float, fill: Float, turn: Float = 0f) {
        val c = Offset(12f * u, 12f * u)
        val l = leaf(5.2f * u, 2.6f * u)
        rotate(turn, c) {
            for (i in 0 until 6) {
                val a = i * 60f
                withTransform({ translate(c.x, c.y); rotate(a, Offset.Zero); translate(0f, -5.6f * u) }) {
                    drawPath(l, color.copy(alpha = 0.9f))
                }
            }
        }
        drawCircle(color, 5.6f * u, c, style = stroke(u))
        if (fill > 0f) drawCircle(color.copy(alpha = 0.25f * fill), 5f * u, c)
        drawCircle(color, 1.9f * u, c)
    }
}
