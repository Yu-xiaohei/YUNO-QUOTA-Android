package io.yuno.quota

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

internal const val ControlMs = 190
internal const val PanelMs = 340
private const val PageMs = 450
private val pageEase = CubicBezierEasing(.18f, .8f, .2f, 1f)

// 只观察按压，不消费手势；点击、滚动和长按仍由 Miuix 处理。
internal fun Modifier.pressMotion(enabled: Boolean = true): Modifier = if (!enabled) this else composed {
    var pressed by remember { mutableStateOf(false) }
    val scale = animateFloatAsState(if (pressed) .975f else 1f,
        if (pressed) tween(65) else spring(.72f, 680f), label = "press")
    graphicsLayer { scaleX = scale.value; scaleY = scale.value }.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            pressed = true
            try { waitForUpOrCancellation(pass = PointerEventPass.Initial) } finally { pressed = false }
        }
    }
}

internal fun Modifier.arrive(delayMs: Int = 0): Modifier = composed {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(PanelMs, delayMs, LinearOutSlowInEasing)) }
    graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 12.dp.toPx()
    }
}

@Composable
internal fun RouteTransition(stack: List<Route>, content: @Composable (Route) -> Unit) {
    AnimatedContent(stack, Modifier.fillMaxSize().clipToBounds(), contentKey = { it.last() },
        label = "navigation", transitionSpec = {
            // 前景页滑入，底页以五分之一速度退后。返回时保持两层的顺序。
            val back = targetState.size < initialState.size && targetState.last() in initialState
            val spec = tween<androidx.compose.ui.unit.IntOffset>(PageMs, easing = pageEase)
            if (back) {
                (slideInHorizontally(spec) { -it / 5 } + fadeIn(tween(PanelMs), .68f))
                    .togetherWith(slideOutHorizontally(spec) { it })
                    .apply { targetContentZIndex = -1f }.using(null)
            } else {
                slideInHorizontally(spec) { it }.togetherWith(
                    slideOutHorizontally(spec) { -it / 5 } + fadeOut(tween(PageMs), .68f)
                ).using(null)
            }
        }) { snapshot ->
        val current = snapshot.last() == stack.last()
        val inactive = if (current) Modifier else Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
        Box(Modifier.fillMaxSize().then(inactive)) { content(snapshot.last()) }
    }
}

@Composable
internal fun <T> RollingValue(value: T, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    AnimatedContent(value, modifier.clipToBounds(), label = "value", contentAlignment = Alignment.CenterStart,
        transitionSpec = {
            (slideInVertically(tween(ControlMs)) { it / 2 } + fadeIn(tween(ControlMs)))
                .togetherWith(slideOutVertically(tween(ControlMs)) { -it / 2 } + fadeOut(tween(135)))
                .using(null)
        }) { content(it) }
}
