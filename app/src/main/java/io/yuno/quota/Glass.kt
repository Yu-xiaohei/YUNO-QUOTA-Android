package io.yuno.quota

import android.app.UiModeManager
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
private fun strongContrast(): Boolean = Build.VERSION.SDK_INT >= 34 &&
    (LocalContext.current.getSystemService(UiModeManager::class.java)?.contrast ?: 0f) > .5f

@Composable
internal fun Modifier.quotaGlass(primary: Boolean = false): Modifier {
    val dark = isSystemInDarkTheme()
    val shape = RoundedCornerShape(if (primary) 28.dp else 23.dp)
    val solid = if (dark) Color(0xFF222428) else Color.White
    val tint = if (dark) Color(0xFF293B4B) else Color(0xFFDEEDFF)
    val rim = if (dark) Color.White.copy(.18f) else Color.White
    if (strongContrast()) return background(solid, shape)
    val fill = Brush.linearGradient(listOf(solid.copy(.86f), solid.copy(.54f),
        if (primary) tint.copy(.52f) else solid.copy(.68f)))
    return shadow(if (primary) 8.dp else 4.dp, shape, clip = false,
        ambientColor = Color(0x34335065), spotColor = Color(0x25335065))
        .background(fill, shape)
        .border(1.3.dp, Brush.linearGradient(listOf(rim, rim.copy(.035f), rim.copy(if (dark) .14f else .90f))), shape)
}

@Composable
internal fun OverviewGlass(
    busy: Boolean, refreshable: Boolean, lastUpdate: Long, refresh: () -> Unit,
    open: (Route) -> Unit, content: @Composable () -> Unit
) {
    val dark = isSystemInDarkTheme()
    val base = MiuixTheme.colorScheme.surface
    val contrast = strongContrast()
    val backdrop = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    val frost = !contrast && Build.VERSION.SDK_INT >= 31
    val wash = Brush.verticalGradient(listOf(base,
        if (dark) Color(0xFF142027) else Color(0xFFE4EFFB),
        if (dark) Color(0xFF181D20) else Color(0xFFEAF4F3), base))
    Box(Modifier.fillMaxSize()) {
        // Record the list once, excluding the dock itself. Blur only the dock's footprint.
        val capture = if (!frost) Modifier else Modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            .drawWithContent {
                backdrop.record { this@drawWithContent.drawContent() }
                drawLayer(backdrop)
            }
        Box(Modifier.fillMaxSize().then(capture).background(wash).drawWithCache {
            val depth = 150.dp.toPx().coerceAtMost(size.height * .45f)
            val w = size.width
            val h = size.height
            val wave = Path().apply {
                moveTo(0f, h - depth * .47f)
                cubicTo(w * .34f, h + depth * .10f, w * .64f, h - depth, w, h - depth * .32f)
                lineTo(w, h); lineTo(0f, h); close()
            }
            val light = Brush.verticalGradient(listOf(
                if (dark) Color(0xFF28435B) else Color(0xFFB4D8FC), base), h - depth * .64f, h)
            onDrawBehind {
                if (!contrast) {
                    drawPath(wave, light, alpha = .57f)
                    drawPath(wave, Color.White.copy(if (dark) .14f else .64f), style = Stroke(1.dp.toPx()))
                }
            }
        }) { content() }
        Box(Modifier.align(Alignment.BottomCenter).padding(start = 22.dp, end = 22.dp, bottom = 18.dp)
            .widthIn(max = 384.dp).arrive(60)) {
            Lens(backdrop, origin, frost, dark) {
                val rotation = remember { Animatable(360f) }
                LaunchedEffect(busy) {
                    if (busy) {
                        rotation.snapTo(0f)
                        rotation.animateTo(360f, tween(650, easing = LinearEasing))
                    } else rotation.animateTo(360f, tween(ControlMs))
                }
                IconButton(onClick = refresh, enabled = refreshable && !busy,
                    modifier = Modifier.size(52.dp).pressMotion(refreshable && !busy)) {
                    Icon(Icons.Filled.Refresh, "刷新全部", Modifier.size(28.dp).graphicsLayer {
                        rotationZ = rotation.value
                        alpha = if (refreshable) 1f else .46f
                    }, tint = MiuixTheme.colorScheme.onSurface)
                }
                val label = when {
                    busy -> "正在刷新…"
                    lastUpdate > 0 -> "${stamp(lastUpdate)} 更新"
                    else -> "暂无更新"
                }
                RollingValue(label, Modifier.weight(1f)) {
                    Text(it, Modifier.fillMaxWidth(), fontSize = 14.sp, textAlign = TextAlign.Center,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = MiuixTheme.colorScheme.onSurface)
                }
                IconButton(onClick = { open(Route(Page.ADD)) }, modifier = Modifier.size(52.dp).pressMotion()) {
                    Icon(Icons.Filled.Add, "添加服务商", Modifier.size(30.dp),
                        tint = if (dark) Color(0xFF88BBFF) else Color(0xFF0058CF))
                }
            }
        }
    }
}

@Composable
private fun Lens(
    backdrop: GraphicsLayer, origin: Offset, frost: Boolean, dark: Boolean,
    content: @Composable RowScope.() -> Unit
) {
    var position by remember { mutableStateOf(Offset.Zero) }
    val tint = if (dark) Color(0xFF26282D) else Color.White
    val edge = if (dark) .67f else 1f
    val fill = if (!frost) SolidColor(tint) else Brush.verticalGradient(
        0f to lerp(tint, Color.White, .5f).copy(.82f),
        .2f to tint.copy(.54f),
        .75f to tint.copy(.33f),
        1f to lerp(tint, Color.White, .38f).copy(.83f))
    val rim = Brush.linearGradient(listOf(Color.White.copy(edge), Color.White.copy(.14f),
        Color(0x573A78AA), Color.White.copy(edge)))
    val effect = remember(frost) {
        if (frost && Build.VERSION.SDK_INT >= 33) runCatching { lensEffect() }.getOrNull() else null
    }
    Box(Modifier.onGloballyPositioned { position = it.positionInRoot() }
        .shadow(10.dp, CircleShape, clip = false, ambientColor = Color(0x80344155), spotColor = Color(0x85344155))
        .clip(CircleShape).border(1.5.dp, rim, CircleShape)) {
        if (frost) Box(Modifier.matchParentSize().graphicsLayer {
            val blur = 4.dp.toPx()
            renderEffect = effect?.invoke(size.width, size.height, blur) ?: BlurEffect(blur, blur, TileMode.Clamp)
        }.drawWithContent {
            val offset = origin - position
            translate(offset.x, offset.y) { drawLayer(backdrop) }
        })
        Row(Modifier.fillMaxWidth().background(fill).padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

// Bend the *recorded* content inwards near a capsule's perimeter; icons stay sharp on top.
@RequiresApi(33)
private fun lensEffect(): (Float, Float, Float) -> RenderEffect {
    val lens = RuntimeShader("""
        uniform shader source;
        uniform float2 bounds;
        half4 main(float2 p) {
            float r = bounds.y * 0.5;
            float2 nearest = float2(clamp(p.x, r, bounds.x-r), r);
            float2 d = (p-nearest) / r;
            float t = length(d);
            float edge = smoothstep(0.52, 1.0, t);
            half4 c = source.eval(p - d * (0.04 + 0.24 * edge) * r);
            float shine = smoothstep(0.85, 1.0, t) * max(0.0, -0.55*d.x-0.84*d.y);
            return half4(mix(c.rgb, half3(1.0), half(shine * 0.74)), c.a);
        }
    """.trimIndent())
    return { w, h, blur ->
        lens.setFloatUniform("bounds", w, h)
        android.graphics.RenderEffect.createChainEffect(
            android.graphics.RenderEffect.createRuntimeShaderEffect(lens, "source"),
            android.graphics.RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)
        ).asComposeRenderEffect()
    }
}
