package com.redteam.snitunnel.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 2.71: شغل الأدوات بيكمّل لما تنقل لصفحة تانية.
 *
 * قبل كده كل أداة كانت بتشتغل على scope الصفحة (rememberCoroutineScope) — أول ما تخرج من الصفحة الـ scope بيتلغي
 * والفحص بيقف. دلوقتي الأدوات بتشتغل على scope التطبيق ([scope])، وحالتها (التقدم والنتايج) محفوظة هنا بمفتاح
 * ([rememberKept]) — فلما ترجع للصفحة تلاقي الفحص لسه شغّال أو خلص ونتيجته موجودة.
 * الحالة في الذاكرة بس (بتروح لو التطبيق اتقفل خالص).
 */
object BgWork {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val states = ConcurrentHashMap<String, MutableState<*>>()
    private val visible = ConcurrentHashMap<String, AtomicInteger>()

    @Suppress("UNCHECKED_CAST")
    fun <T> state(key: String, init: () -> T): MutableState<T> =
        states.getOrPut(key) { mutableStateOf(init()) } as MutableState<T>

    fun forget(prefix: String) { states.keys.filter { it.startsWith(prefix) }.forEach { states.remove(it) } }

    fun isVisible(screen: String) = (visible[screen]?.get() ?: 0) > 0
    fun shown(screen: String) { visible.getOrPut(screen) { AtomicInteger() }.incrementAndGet() }
    fun hidden(screen: String) { visible[screen]?.decrementAndGet() }

    /** يشغّل [block] بعد [ms] لو الصفحة [screen] لسه مش ظاهرة (لقفل حاجة زي جلسة SSH بعد ما تسيب الصفحة شوية) */
    fun laterIfHidden(screen: String, ms: Long, block: () -> Unit): Job = scope.launch {
        delay(ms); if (!isVisible(screen)) block()
    }
}

/** scope الأدوات — مابيتلغيش لما تخرج من الصفحة */
@Composable
fun rememberBgScope(): CoroutineScope = BgWork.scope

/** زي remember { mutableStateOf(init()) } بس الحالة بتفضل لما تخرج من الصفحة وترجع */
@Composable
fun <T> rememberKept(key: String, init: () -> T): MutableState<T> = remember(key) { BgWork.state(key, init) }

/** بيعلّم إن الصفحة [screen] ظاهرة (لـ [BgWork.laterIfHidden]) */
@Composable
fun TrackVisible(screen: String) {
    DisposableEffect(screen) { BgWork.shown(screen); onDispose { BgWork.hidden(screen) } }
}
