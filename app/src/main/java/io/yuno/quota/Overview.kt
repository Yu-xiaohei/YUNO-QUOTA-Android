package io.yuno.quota

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

internal fun stamp(time: Long): String {
    val at = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    val today = java.time.LocalDate.now()
    return at.format(DateTimeFormatter.ofPattern(if (today == at.toLocalDate()) "HH:mm" else "MM/dd HH:mm"))
}

private fun Source.lastUpdate() = when {
    updated <= 0 -> "暂无更新"
    manual -> "${stamp(updated)} 手动记录"
    else -> "${stamp(updated)} 更新"
}
private fun Source.placeholder() = when {
    manual -> "待记录"
    !active -> "待授权"
    preferred.isNotBlank() -> "指标暂无数据"
    else -> "暂无数据"
}

private fun Source.low(d: Dashboard): Boolean {
    val m = current ?: return false
    val limit = d.resolvedLimits(this)[m.unit] ?: return false
    return m.monitorable && limit >= 0 && m.value < limit
}

private fun Dashboard.pin(group: String, pinned: Boolean) = copy(
    sources = sources.map { if (it.groupId == group) it.copy(pinned = pinned) else it }
)

private fun Dashboard.swap(a: String, b: String): Dashboard {
    val groups = sources.groupBy { it.groupId }
    return copy(sources = groups.keys.flatMap { groups.getValue(when (it) { a -> b; b -> a; else -> it }) })
}

@Composable
internal fun Overview(d: Dashboard, open: (Route) -> Unit, update: ((Dashboard) -> Dashboard) -> Unit) {
    val main = d.main
    if (main == null) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(Modifier.arrive()) { BrandMark(84.dp) }
            Text("还没有服务商", Modifier.arrive(40).padding(top = 20.dp, bottom = 22.dp),
                fontSize = 19.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Spacer(Modifier.height(110.dp))
        }
        return
    }
    val rest = d.accounts().filterNot { it.groupId == main.groupId }
    var ordering by remember { mutableStateOf<String?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 106.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "main") {
            QuotaCard(d, main, primary = true) { open(Route(Page.DETAIL, main.id)) }
        }
        if (rest.isNotEmpty()) item { SmallTitle("其他账户  ·  ${rest.size}") }
        items(rest, key = { it.id }) { s ->
            Card(Modifier.fillMaxWidth().animateItem().pressMotion().quotaGlass(), insideMargin = PaddingValues(19.dp, 17.dp),
                cornerRadius = 23.dp, colors = CardDefaults.defaultColors(Color.Transparent), showIndication = true,
                onClick = { open(Route(Page.DETAIL, s.id)) }, onLongPress = { ordering = s.groupId }) {
                val status = when {
                    s.manual -> s.lastUpdate()
                    !s.active -> "需重新授权"
                    s.error.isNotBlank() -> "更新失败"
                    else -> s.lastUpdate()
                }
                val note = listOfNotNull("置顶".takeIf { s.pinned }, status, s.current?.name).joinToString(" · ")
                RowLabels(s.title, s.current?.display() ?: s.placeholder(), note, metric = true,
                    warning = s.low(d) || s.error.isNotBlank())
            }
        }
    }
    val target = rest.firstOrNull { it.groupId == ordering } ?: return
    val peers = rest.filter { it.pinned == target.pinned }
    val index = peers.indexOf(target)
    fun shift(offset: Int) {
        val other = peers.getOrNull(index + offset) ?: return
        update { it.swap(target.groupId, other.groupId) }
        ordering = null
    }
    WindowDialog(show = true, title = target.name, onDismissRequest = { ordering = null }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (target.active || main.active.not()) BasicComponent(Modifier.pressMotion(), title = "设为主监看", onClick = {
                ordering = null
                update { it.copy(primary = target.id) }
            })
            BasicComponent(Modifier.pressMotion(), title = if (target.pinned) "取消置顶" else "置顶", onClick = {
                ordering = null
                update { it.pin(target.groupId, !target.pinned) }
            })
            if (index > 0) BasicComponent(Modifier.pressMotion(), title = "上移", onClick = { shift(-1) })
            if (index < peers.lastIndex) BasicComponent(Modifier.pressMotion(), title = "下移", onClick = { shift(1) })
            TextButton(text = "取消", onClick = { ordering = null }, modifier = Modifier.fillMaxWidth().pressMotion())
        }
    }
}

@Composable
private fun QuotaCard(d: Dashboard, s: Source, primary: Boolean, click: (() -> Unit)? = null) {
    val colors = MiuixTheme.colorScheme
    val m = s.current
    val low = s.low(d)
    val accent by animateColorAsState(if (low) colors.error else colors.primary, tween(ControlMs), label = "limit")
    val ratio = m?.let { WidgetSelection.percent(it.value, it.total, it.unit) }
    Card(Modifier.fillMaxWidth().pressMotion(click != null).quotaGlass(primary = true),
        cornerRadius = 28.dp, colors = CardDefaults.defaultColors(Color.Transparent), insideMargin = PaddingValues(22.dp),
        onClick = click, showIndication = click != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(s.title, Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Medium,
                overflow = TextOverflow.Ellipsis, maxLines = 2)
            if (primary) Text("主监看", Modifier.padding(start = 12.dp), color = colors.primary, fontSize = 14.sp)
            if (click != null) Icon(imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null, modifier = Modifier.size(20.dp), tint = colors.onSurfaceVariantActions)
        }
        Spacer(Modifier.height(26.dp))
        val label = when {
            m == null -> "剩余额度"
            m.unit == "%" -> "${m.name} 剩余"
            else -> m.name
        }
        val amount = m?.display() ?: s.placeholder()
        RollingValue(label to amount) { (title, reading) ->
            Column {
                Text(title, fontSize = 14.sp, color = colors.onSurfaceVariantSummary)
                Text(reading, Modifier.padding(top = 2.dp, bottom = 10.dp), fontWeight = FontWeight.Medium,
                    fontSize = when { m == null -> 25.sp; reading.length > 10 -> 29.sp; else -> 40.sp },
                    color = if (low) colors.error else colors.onBackground)
            }
        }
        if (ratio != null) {
            val fill = remember { Animatable(0f) }
            LaunchedEffect(ratio) { fill.animateTo(ratio / 100f, tween(PanelMs, easing = LinearOutSlowInEasing)) }
            Box(Modifier.fillMaxWidth().height(7.dp).clip(CircleShape).background(accent.copy(alpha = .12f))) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    transformOrigin = TransformOrigin(0f, .5f)
                    scaleX = fill.value
                }.background(accent, CircleShape))
            }
            Spacer(Modifier.height(11.dp))
        }
        Text(s.lastUpdate(), fontSize = 13.sp, color = colors.onSurfaceVariantSummary)
        if (s.error.isNotBlank()) Text(s.error, Modifier.padding(top = 8.dp), color = colors.error, fontSize = 14.sp)
    }
}

@Composable
internal fun Detail(
    d: Dashboard, s: Source, busy: Boolean, open: (Route) -> Unit,
    update: ((Dashboard) -> Dashboard) -> Unit, remove: () -> Unit
) {
    var confirm by remember { mutableStateOf(false) }
    val primary = d.main?.id == s.id
    val group = d.sources.filter { it.groupId == s.groupId }
    val subscription = s.adapter.isSubscription
    val removeLabel = if (subscription) "移除此订阅" else "移除此密钥"
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.updated) {
        while (s.metrics.any { (it.resetAt ?: 0L) > now }) {
            delay(30_000L)
            now = System.currentTimeMillis()
        }
    }
    PageBody {
        QuotaCard(d, s, primary)
        AnimatedVisibility(busy) {
            Text("正在刷新…", Modifier.padding(12.dp), fontSize = 14.sp, color = MiuixTheme.colorScheme.primary)
        }
        if (s.metrics.isNotEmpty()) {
            SmallTitle("显示指标")
            Card(Modifier.fillMaxWidth()) {
                for ((index, m) in s.metrics.withIndex()) {
                    val reset = m.resetAt?.let { at ->
                        val minutes = ((at - now) / 60_000.0).toLong().coerceAtLeast(0)
                        if (at > now) "${stamp(at)} 重置 · 还剩 ${minutes / 60} 时 ${minutes % 60} 分"
                        else "已到重置时间，等待刷新"
                    }
                    val total = m.total?.takeIf { m.unit != "%" }?.let { "总计 ${m.copy(value = it).display()}" }
                    BasicComponent(
                        modifier = Modifier.pressMotion().semantics { selected = index == s.selected }, role = Role.RadioButton,
                        endActions = {
                            RadioButton(selected = index == s.selected, onClick = null)
                        },
                        onClick = {
                            update { current ->
                                current.copy(sources = current.sources.map { live ->
                                    if (live.id != s.id) live else live.copy(
                                        selected = live.metrics.indexOfFirst { it.key == m.key }, preferred = m.key)
                                })
                            }
                        }) {
                        RowLabels(m.name, m.display(), listOfNotNull(reset, total).joinToString(" · "), metric = true)
                    }
                }
            }
        }
        SmallTitle("监控")
        Card(Modifier.fillMaxWidth()) {
            if (!primary && (s.active || d.main?.active != true)) {
                BasicComponent(modifier = Modifier.pressMotion(), title = "设为主监看", onClick = { update { it.copy(primary = s.id) } })
            }
            ToggleRow("置顶账户", s.pinned) { value -> update { it.pin(s.groupId, value) } }
            MenuRow("用量历史") { open(Route(Page.HISTORY, s.id)) }
            if (!s.manual) MenuRow("独立预警") { open(Route(Page.ALERTS, s.id)) }
        }
        SmallTitle("来源")
        Card(Modifier.fillMaxWidth()) {
            if (subscription) MenuRow(when {
                s.manual -> "更新记录"
                s.phoneCodex -> "重新登录"
                else -> "手机配置"
            }, s.adapter.label, if (s.manual) "手动记录，不会自动刷新" else null) { open(Route(Page.FORM, s.id)) }
            else {
                MenuRow(if (s.active) "重新配置" else "重新授权", s.adapter.label, s.base) { open(Route(Page.FORM, s.id)) }
                MenuRow("账户密钥", "${group.size} 把") { open(Route(Page.KEYS, s.id)) }
            }
        }
        Spacer(Modifier.height(22.dp))
        TextButton(text = removeLabel, onClick = { confirm = true }, modifier = Modifier.fillMaxWidth().pressMotion())
    }
    if (confirm) WindowDialog(show = true, title = "$removeLabel？", onDismissRequest = { confirm = false }) {
        Column {
            Text("将从本机移除「${s.title}」及其历史记录，" +
                if (subscription) "同时清除此订阅的本机授权。" else "不会撤销服务商端的密钥。")
            Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "取消", onClick = { confirm = false }, modifier = Modifier.weight(1f).pressMotion())
                PrimaryButton("移除", Modifier.weight(1f)) { confirm = false; remove() }
            }
        }
    }
}

@Composable
internal fun KeyList(d: Dashboard, s: Source, detail: (String) -> Unit, open: (Route) -> Unit) {
    PageBody {
        SmallTitle(listOf(s.name, s.account).filter(String::isNotBlank).joinToString(" · "))
        Card(Modifier.fillMaxWidth()) {
            d.sources.filter { it.groupId == s.groupId }.forEachIndexed { i, key ->
                MenuRow(key.keyName.ifBlank { "密钥 ${i + 1}" }, key.current?.display() ?: key.placeholder(),
                    if (s.id == key.id) "当前密钥" else null) { detail(key.id) }
            }
        }
        Spacer(Modifier.height(20.dp))
        PrimaryButton("添加密钥", Modifier.fillMaxWidth()) { open(Route(Page.FORM, s.id, addKey = true)) }
    }
}

@Composable
internal fun PrimaryList(d: Dashboard, choose: (String) -> Unit) {
    PageBody {
        Card(Modifier.fillMaxWidth()) {
            for (s in d.sources.filter { it.active || d.main?.active != true }) {
                BasicComponent(modifier = Modifier.pressMotion(), title = s.title, summary = s.current?.display() ?: s.placeholder(),
                    onClick = { choose(s.id) }, endActions = {
                        if (d.main?.id == s.id) Icon(imageVector = Icons.Filled.Check,
                            contentDescription = "主监看", tint = MiuixTheme.colorScheme.primary)
                    })
            }
        }
    }
}
