package com.redteam.snitunnel.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/*
 * 3.0 (التمويه) — رسمة الحرباية. رسم بس (من غير @Composable ولا أندرويد) عشان تتجرّب برّه الموبايل.
 * الإحداثيات هي نفس إحداثيات التصميم: المشهد 354×400، والحرباية فيه بصّة لليمين وقاعدة على فرع.
 * كل الأشكال من نفس خطوط SVG بتاعة التصميم (canvas «الحرباية — باقي الشاشات»).
 */

/** جلد الحرباية: الجسم، والبطن (أفتح)، والأغمق (الرجلين اللي ورا والبقع) */
data class ChameleonSkin(val body: Color, val belly: Color, val dark: Color)

object ChameleonArt {
    const val W = 354f
    const val H = 400f
    /** نص الحرباية رأسياً في المشهد (بعد إزاحة -36) */
    const val CENTER_Y = 208f

    val Ink = Color(0xFF2B2A1F)
    val Sand = Color(0xFFE6DCC3)
    val Olive = Color(0xFF4B5A2A)
    val Khaki = Color(0xFFA89B6C)
    val Brown = Color(0xFF6E6A3E)
    val Light = Color(0xFFC9BB8C)
    val Red = Color(0xFFD2452B)
    val Paper = Color(0xFFFFF8E6)

    /** الألوان اللي بتتلوّن بيها (أول واحد = الأساسي) */
    val OliveSkin = ChameleonSkin(Olive, Khaki, Color(0xFF33401C))
    val RedSkin = ChameleonSkin(Red, Color(0xFFF0A08F), Color(0xFF8A2A18))
    val KhakiSkin = ChameleonSkin(Khaki, Sand, Brown)
    val BrownSkin = ChameleonSkin(Brown, Light, Ink)
    val InkSkin = ChameleonSkin(Ink, Brown, Color(0xFF11110C))
    val ClearSkin = ChameleonSkin(Color(0xFFEFE7D2), Color(0xFFEFE7D2), Light)
    val TrySkins = listOf(OliveSkin, RedSkin, KhakiSkin, BrownSkin, InkSkin)
    /** ألوان الخوادم: كل خادم ليه لون ثابت (من معرّفه) */
    val ServerSkins = listOf(OliveSkin, KhakiSkin, BrownSkin, InkSkin)
    fun skinFor(id: String?): ChameleonSkin = if (id.isNullOrEmpty()) OliveSkin else ServerSkins[Math.floorMod(id.hashCode(), ServerSkins.size)]

    private fun p(d: String): Path = PathParser().parsePathString(d).toPath()

    private const val BODY_D = "M108 222 C 128 168, 212 156, 246 190 C 250 176, 256 166, 263 160 " +
        "C 286 176, 308 196, 324 216 C 322 224, 312 232, 292 236 C 274 240, 262 242, 250 248 " +
        "C 214 266, 150 266, 114 250 C 100 244, 98 230, 108 222 Z"
    private val body = p(BODY_D)
    private class Limb(val path: Path, val width: Float) { val shape = thick(path, width) }
    private val tail = listOf(
        Limb(p("M114 240 C 84 244, 58 266, 58 298"), 20f),
        Limb(p("M58 298 C 58 330, 100 336, 103 308"), 13f),
        Limb(p("M103 308 C 105 288, 79 286, 78 302 C 77 313, 91 316, 92 306"), 8f)
    )
    private val farLegs = listOf(Limb(p("M172 252 L188 274 L178 292"), 7f), Limb(p("M258 244 L278 266 L268 290"), 7f))
    private val nearLegs = listOf(Limb(p("M146 254 L120 274 L134 294"), 8f), Limb(p("M230 252 L256 272 L246 294"), 8f))
    private val belly = p("M100 262 C 160 238, 230 236, 300 236 L 330 300 L 90 300 Z")
    private val stripe = p("M126 236 C 160 222, 210 218, 250 226")
    private val casque = p("M248 194 C 256 182, 262 172, 264 162")
    private val mouth = p("M323 218 C 308 226, 292 228, 278 226")
    private val crest: List<Path> = (2..10).mapIndexed { i, t ->
        val (x, y) = bez(108f, 222f, 128f, 168f, 212f, 156f, 246f, 190f, t / 11f)
        Path().apply { moveTo(x - 5, y + 2); lineTo(x, y - 7 - (i % 2) * 2); lineTo(x + 5, y + 2); close() }
    }
    private val crestAll = Path().apply { crest.forEach { addPath(it) } }
    private val scales = Path().apply {
        var y = 150f
        while (y < 280f) { var x = 90f; while (x < 340f) { addOval(Rect(x + 1.9f, y + 1.4f, x + 7.1f, y + 6.6f)); x += 9f }; y += 8f }
    }
    private val eye = Offset(282f, 204f)
    private val eyeDisc = Path().apply { addOval(Rect(eye, 17f)) }
    private val lid = p("M272 203 Q 282 211, 292 203")

    private val leaf = Path().apply { moveTo(0f, 0f); quadraticBezierTo(14f, -22f, 30f, -6f); quadraticBezierTo(22f, 16f, 0f, 0f); close() }
    private val leafSpots: List<Triple<Offset, Float, Color>> = buildList {
        val cols = listOf(Olive, Brown, Light, Ink)
        var x = -10
        while (x < 370) {
            var y = -10
            while (y < 410) {
                add(Triple(Offset(x.toFloat(), y.toFloat()), Math.floorMod(x * 7 + y * 3, 360).toFloat(),
                    cols[Math.floorMod(Math.floorDiv(x + y, 23), 4)]))
                y += 30
            }
            x += 34
        }
    }

    private val branch = p("M-10 262 C 100 252, 220 262, 370 246")
    private val branchLight = p("M-10 259 C 100 249, 220 259, 370 243")
    private val twig = p("M300 249 q22 -14 40 -30")
    private val twigLeaves = listOf(p("M340 219 q10 -18 -4 -26 q-10 14 4 26 Z"), p("M30 256 q-8 -20 6 -32 q10 16 -6 32 Z"))
    private val drop = p("M312 150 q7 11 0 16 q-7 -5 0 -16 Z")

    private fun bez(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float, t: Float): Pair<Float, Float> {
        val u = 1 - t
        return (u * u * u * x0 + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t * t * t * x3) to
            (u * u * u * y0 + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t * y3)
    }

    /** خط سميك كشكل مقفول (دواير على طول الخط) — عشان نقدر نملاه بورق الشجر زي أي شكل */
    private fun thick(path: Path, w: Float): Path {
        val m = PathMeasure().apply { setPath(path, false) }
        val out = Path()
        val r = w / 2
        var d = 0f
        while (true) {
            out.addOval(Rect(m.getPosition(d), r))
            if (d >= m.length) break
            d = minOf(d + 1.2f, m.length)
        }
        return out
    }

    /** ورق الشجر (خلفية «مستخبية» وجلدها) */
    fun DrawScope.drawLeaves(bg: Color = Khaki, alpha: Float = 1f) {
        drawRect(bg, Offset(-60f, -60f), Size(W + 120f, H + 120f), alpha = alpha)
        for ((o, r, c) in leafSpots) {
            withTransform({ translate(o.x, o.y); rotate(r, Offset.Zero) }) { drawPath(leaf, c, alpha = alpha) }
        }
    }

    fun DrawScope.drawBranch(ink: Color = Ink) {
        drawPath(branch, ink, style = Stroke(14f, cap = StrokeCap.Round))
        drawPath(branchLight, Brown, alpha = 0.7f, style = Stroke(5f, cap = StrokeCap.Round))
        drawPath(twig, ink, style = Stroke(7f, cap = StrokeCap.Round))
        twigLeaves.forEach { drawPath(it, Olive); drawPath(it, ink, style = Stroke(2.5f)) }
    }

    /** دوامة «اتكشفت»: نقطة عرق (بتنزل) */
    fun DrawScope.drawSweat(fall: Float) {
        translate(0f, 16f * fall) {
            drawPath(drop, Paper, alpha = 1f - fall)
            drawPath(drop, Ink, alpha = 1f - fall, style = Stroke(2f))
        }
    }

    /** علامة «!» */
    fun DrawScope.drawBang(cx: Float, top: Float, alpha: Float) {
        drawRoundRect(Ink, Offset(cx - 4.5f, top), Size(9f, 30f), androidx.compose.ui.geometry.CornerRadius(4.5f), alpha = alpha)
        drawCircle(Ink, 5f, Offset(cx, top + 40f), alpha = alpha)
    }

    /**
     * الحرباية نفسها.
     * [leaves]: جلدها ورق شجر (مستخبية) بدل لون [skin].
     * [line]: لون الخط حواليها، [dashed]: الخط متقطّع، [sw]: سُمكه.
     * [pupil]: إزاحة الحدقة (بتبص يمين وشمال)، [alpha]: شفافيتها كلها.
     */
    fun DrawScope.drawChameleon(
        skin: ChameleonSkin,
        leaves: Boolean = false,
        line: Color = Ink,
        dashed: FloatArray? = null,
        sw: Float = 3.2f,
        spots: Boolean = !leaves,
        showBelly: Boolean = !leaves,
        pupil: Float = 0f,
        alpha: Float = 1f,
        eyeClosed: Boolean = false
    ) = translate(0f, -36f) {
        val dash = dashed?.let { PathEffect.dashPathEffect(it) }
        fun fill(shape: Path, c: Color) {
            if (leaves) clipPath(shape) { drawLeaves(alpha = alpha) } else drawPath(shape, c, alpha = alpha)
        }
        fun outline(path: Path, w: Float) =
            drawPath(path, line, alpha = alpha, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash))
        fun foot(x: Float, y: Float, c: Color) {
            val a = Rect(x - 12f, y - 5f, x + 2f, y + 5f)
            val b = Rect(x - 1f, y - 3.5f, x + 11f, y + 5.5f)
            for (r in listOf(a, b)) {
                val o = Path().apply { addOval(r) }
                fill(o, c)
                drawPath(o, Ink, alpha = alpha, style = Stroke(2.5f))
            }
        }

        // الرجلين اللي ورا
        farLegs.forEach { outline(it.path, it.width + 2 * sw - 1.4f); fill(it.shape, skin.dark) }
        foot(178f, 293f, skin.dark); foot(268f, 291f, skin.dark)
        // الديل الملفوف
        tail.forEach { outline(it.path, it.width + 2 * sw) }
        tail.forEach { fill(it.shape, skin.body) }
        tail.take(2).forEach {
            drawPath(it.path, Color.Black, alpha = 0.12f * alpha,
                style = Stroke(it.width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 7f))))
        }
        // الجسم
        fill(body, skin.body)
        drawPath(body, line, alpha = alpha, style = Stroke(sw, join = StrokeJoin.Round, pathEffect = dash))
        clipPath(body) {
            drawPath(scales, Color.Black, alpha = 0.13f * alpha, style = Stroke(1f))
            if (showBelly) drawPath(belly, skin.belly, alpha = 0.85f * alpha)
            drawPath(stripe, Sand, alpha = 0.75f * alpha,
                style = Stroke(5f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 7f))))
            if (spots) for ((x, y, r) in listOf(Triple(150f, 206f, 8f), Triple(182f, 196f, 9f), Triple(214f, 200f, 7f),
                    Triple(170f, 226f, 5f), Triple(204f, 222f, 5f), Triple(232f, 212f, 5f)))
                drawOval(skin.dark, Offset(x - r, y - r * 0.7f), Size(2 * r, 1.4f * r), alpha = 0.55f * alpha)
            drawRect(shade(150f, 280f), Offset(90f, 150f), Size(250f, 130f), alpha = alpha)
        }
        // الشوك اللي على الضهر
        fill(crestAll, skin.body)
        crest.forEach { drawPath(it, line, alpha = alpha, style = Stroke(2f, join = StrokeJoin.Round)) }
        // الخوذة والبُق وفتحة المناخير
        drawPath(casque, line, alpha = 0.55f * alpha, style = Stroke(2f))
        drawPath(mouth, line, alpha = alpha, style = Stroke(2.5f, cap = StrokeCap.Round))
        drawCircle(Ink, 1.8f, Offset(316f, 211f), alpha = alpha)
        // الرجلين اللي قدّام
        nearLegs.forEach { outline(it.path, it.width + 2 * sw - 1.4f); fill(it.shape, skin.body) }
        foot(134f, 295f, skin.body); foot(246f, 295f, skin.body)
        // العين البارزة
        fill(eyeDisc, skin.body)
        drawCircle(shade(eye.y - 17f, eye.y + 17f), 17f, eye, alpha = alpha)
        drawCircle(line, 17f, eye, alpha = alpha, style = Stroke(sw, pathEffect = dash))
        for (i in 0 until 12) {
            val a = i * 0.52f
            drawLine(line, Offset(eye.x + 13 * cos(a), eye.y + 13 * sin(a)), Offset(eye.x + 17 * cos(a), eye.y + 17 * sin(a)),
                strokeWidth = 1.5f, alpha = 0.5f * alpha)
        }
        if (eyeClosed) {
            // مغمّضة: جفن بلون الجلد وخط هادي (بتستنى من غير ما تتحرك)
            drawPath(lid, Ink, alpha = alpha, style = Stroke(2.5f, cap = StrokeCap.Round))
        } else {
            drawCircle(Sand, 9f, eye, alpha = alpha)
            drawCircle(line, 9f, eye, alpha = alpha, style = Stroke(2f))
            drawCircle(Ink, 4.5f, Offset(eye.x + 3f + pupil, eye.y), alpha = alpha)
            drawCircle(Color.White, 1.4f, Offset(eye.x + 4.5f + pupil, eye.y - 1.5f), alpha = alpha)
        }
    }

    private fun shade(top: Float, bottom: Float) = Brush.verticalGradient(
        0f to Color.Black.copy(alpha = 0.18f), 0.45f to Color.Transparent, 0.8f to Color.White.copy(alpha = 0.18f), 1f to Color.White.copy(alpha = 0.18f),
        startY = top, endY = bottom
    )

    /** الأوضاع الأربعة كمشاهد كاملة (من غير حركة: القيم بتيجي من برّه) */
    fun DrawScope.drawScene(mood: ChameleonMood, f: SceneFrame, skin: ChameleonSkin = OliveSkin, focus: Float = -1f) {
        // المشهد بيغطي المساحة كلها (cover). [focus]: نسبة من ارتفاع المساحة يقع عندها نص الحرباية
        // (عشان الكلام اللي تحت مايغطّيش الديل)؛ سالب = المشهد متوسّط
        val s = max(size.width / W, size.height / H)
        val ty = if (focus < 0f) (size.height - H * s) / 2
            else (focus * size.height - CENTER_Y * s).coerceIn(size.height - H * s, 0f)
        clipRect {
            withTransform({
                translate((size.width - W * s) / 2, ty)
                scale(s, s, Offset.Zero)
            }) {
                when (mood) {
                    ChameleonMood.IDLE -> {
                        drawLeaves(alpha = 0.5f)
                        drawBranch()
                        drawChameleon(skin, pupil = f.pupil)
                    }
                    ChameleonMood.HOLD -> {
                        drawLeaves(alpha = 0.5f)
                        drawBranch()
                        drawChameleon(OliveSkin, eyeClosed = true)
                    }
                    ChameleonMood.HIDDEN -> {
                        drawLeaves()
                        drawBranch()
                        drawChameleon(OliveSkin, leaves = true, line = Sand, dashed = floatArrayOf(5f, 5f), sw = 1.6f,
                            pupil = f.pupil, alpha = f.fade)
                    }
                    ChameleonMood.TRYING -> {
                        drawLeaves(alpha = 0.5f)
                        drawBranch()
                        drawChameleon(TrySkins[f.skinIndex.coerceIn(0, TrySkins.lastIndex)], pupil = f.pupil)
                    }
                    ChameleonMood.EXPOSED -> {
                        drawLeaves(alpha = 0.5f)
                        drawCircle(Sand, 190f, Offset(177f, 40f), alpha = 0.22f)
                        drawBranch()
                        translate(f.shake, 0f) {
                            drawChameleon(RedSkin)
                            drawSweat(f.sweat)
                        }
                        drawBang(300f, 84f, f.blink)
                    }
                    ChameleonMood.CLEAR -> {
                        drawRect(Sand, Offset(-60f, -60f), Size(W + 120f, H + 120f))
                        var y = 40f
                        while (y < H + 60f) { drawLine(Light, Offset(-60f, y), Offset(W + 60f, y), 1.5f); y += 32f }
                        drawBranch(Brown)
                        drawChameleon(ClearSkin, line = Brown, dashed = floatArrayOf(8f, 6f), spots = false, pupil = f.pupil)
                        listOf(Triple(70f, 60f, Olive), Triple(140f, 44f, Khaki), Triple(214f, 44f, Brown), Triple(284f, 60f, Red))
                            .forEachIndexed { i, (x, cy, c) ->
                                val r = 15f * f.pop.getOrElse(i) { 1f }
                                drawCircle(c, r, Offset(x, cy)); drawCircle(Ink, r, Offset(x, cy), style = Stroke(3f))
                            }
                    }
                }
            }
        }
    }

    /** حرباية صغيرة لوحدها (أيقونة الخادم) — من غير خلفية */
    fun DrawScope.drawChameleonIcon(skin: ChameleonSkin, dashed: Boolean = false) {
        // نفس إطار التصميم: viewBox="40 112 296 196"
        val s = minOf(size.width / 296f, size.height / 196f)
        withTransform({
            translate((size.width - 296f * s) / 2, (size.height - 196f * s) / 2)
            scale(s, s, Offset.Zero)
            translate(-40f, -112f)
        }) {
            if (dashed) drawChameleon(skin, line = Brown, dashed = floatArrayOf(9f, 7f), spots = false, showBelly = false)
            else drawChameleon(skin)
        }
    }
}

/**
 * أوضاع الحرباية: واقفة بلون الخادم (مش متصل)، مستخبية (متصل)، بتجرّب ألوان (بيتصل)،
 * مكشوفة (فشل)، شفافة (مفيش خوادم)، مغمّضة ثابتة (الطريق وقع والجلسة الدائمة ماسكة الاتصالات)
 */
enum class ChameleonMood { IDLE, HIDDEN, TRYING, EXPOSED, CLEAR, HOLD }

/** قيم الحركة في لحظة واحدة (بتتحسب في Chameleon.kt) */
data class SceneFrame(
    val pupil: Float = 0f,
    val fade: Float = 0.75f,
    val skinIndex: Int = 0,
    val shake: Float = 0f,
    val sweat: Float = 0f,
    val blink: Float = 1f,
    val pop: List<Float> = emptyList()
)
