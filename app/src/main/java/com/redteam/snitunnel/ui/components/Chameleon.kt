package com.redteam.snitunnel.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.redteam.snitunnel.ui.components.ChameleonArt.drawChameleonIcon
import com.redteam.snitunnel.ui.components.ChameleonArt.drawScene
import com.redteam.snitunnel.ui.theme.reducedMotion

/*
 * 3.0 (التمويه) — المرحلة 2: الحرباية كـ Composable.
 * الحركة بـ rememberInfiniteTransition والقيم بتتقري جوه الرسم بس (مفيش recomposition كل فريم).
 * الحركة بتقف لوحدها لما الشاشة تتقفل أو التطبيق يروح الخلفية (أندرويد مابيطلبش فريمات)،
 * ولما الشاشة تتقفل في التنقّل. ولو «تقليل الحركة» شغّال في الموبايل: صورة ثابتة.
 */

/** مشهد الحرباية الكامل بخلفيته، بيغطي المساحة اللي يتحط فيها */
@Composable
fun ChameleonScene(mood: ChameleonMood, modifier: Modifier = Modifier, description: String? = null,
                   skin: ChameleonSkin = ChameleonArt.OliveSkin, focus: Float = -1f) {
    val still = reducedMotion()
    val frame = rememberSceneFrame(mood, still)
    Canvas(modifier.then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)) {
        drawScene(mood, frame.value, skin, focus)
    }
}

/** حرباية صغيرة بلون خادم (أيقونة) — [dashed]: باهتة ومتقطّعة (طريق مقفول) */
@Composable
fun ChameleonIcon(skin: ChameleonSkin, modifier: Modifier = Modifier, dashed: Boolean = false) {
    Canvas(modifier) { drawChameleonIcon(skin, dashed) }
}

@Composable
private fun rememberSceneFrame(mood: ChameleonMood, still: Boolean): State<SceneFrame> {
    if (still) return remember(mood) { androidx.compose.runtime.mutableStateOf(SceneFrame(fade = 0.8f)) }
    val t = rememberInfiniteTransition(label = "chameleon")
    // العين: تبص قدّام ← لورا ← قدّام (5 ثواني)
    val pupil = t.animateFloat(0f, 0f, infiniteRepeatable(keyframes {
        durationMillis = 5000
        0f at 0; 0f at 2000; -6f at 2500; -6f at 4500; 0f at 5000
    }), label = "pupil")
    val fade = t.animateFloat(0.45f, 0.95f, infiniteRepeatable(tween(2000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "fade")
    val skin = t.animateFloat(0f, ChameleonArt.TrySkins.size.toFloat(),
        infiniteRepeatable(tween(1000 * ChameleonArt.TrySkins.size, easing = LinearEasing)), label = "skin")
    val shake = t.animateFloat(0f, 0f, infiniteRepeatable(keyframes {
        durationMillis = 1600
        0f at 0; 0f at 1000; -4f at 1120; 4f at 1240; -2f at 1360; 0f at 1600
    }), label = "shake")
    val sweat = t.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "sweat")
    val blink = t.animateFloat(1f, 1f, infiniteRepeatable(keyframes {
        durationMillis = 1000
        1f at 0; 1f at 499; 0.3f at 500; 0.3f at 999
    }), label = "blink")
    val pops = (0 until 4).map { i ->
        t.animateFloat(1f, 1.15f, infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse,
            StartOffset(i * 300)), label = "pop$i")
    }
    return remember(mood) {
        androidx.compose.runtime.derivedStateOf {
            when (mood) {
                ChameleonMood.IDLE -> SceneFrame(pupil = pupil.value)
                ChameleonMood.HOLD -> SceneFrame()
                ChameleonMood.HIDDEN -> SceneFrame(pupil = pupil.value, fade = fade.value)
                ChameleonMood.TRYING -> SceneFrame(pupil = pupil.value, skinIndex = skin.value.toInt())
                ChameleonMood.EXPOSED -> SceneFrame(shake = shake.value, sweat = sweat.value, blink = blink.value)
                ChameleonMood.CLEAR -> SceneFrame(pupil = pupil.value, pop = pops.map { it.value })
            }
        }
    }
}
