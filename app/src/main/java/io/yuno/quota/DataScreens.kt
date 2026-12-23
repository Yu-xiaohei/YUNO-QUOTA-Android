package io.yuno.quota

import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import android.util.JsonReader
import android.util.JsonToken
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

private val dataPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 32.dp)

@Composable
internal fun HistoryScreen(source: Source) {
    val context = LocalContext.current
    var period by rememberSaveable(source.id) { mutableIntStateOf(0) }
    var metricKey by rememberSaveable(source.id) { mutableStateOf(source.current?.key) }
    val metric = source.metrics.firstOrNull { it.key == metricKey } ?: source.metrics.firstOrNull()
    var offset by rememberSaveable(source.id, metric?.key, period) { mutableIntStateOf(0) }
    var history by remember(source.id, metric?.key, period) { mutableStateOf<List<Bucket>?>(null) }
    var failed by remember(source.id, metric?.key, period) { mutableStateOf(false) }
    LaunchedEffect(source.id, source.updated, metric?.key, period) {
        if (metric == null) return@LaunchedEffect
        try {
            val unit = listOf("hour", "day", "month")[period]
            history = withContext(Dispatchers.IO) { History.load(context, source.id, metric, unit) }
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val all = history.orEmpty()
    val step = listOf(24, 30, 12)[period]
    val end = if (offset in all.indices) all.size - offset else all.size
    val start = maxOf(0, end - step)
    val rows = all.subList(start, end)
    val dates = remember(period) {
        DateTimeFormatter.ofPattern(listOf("MM/dd HH:mm", "yyyy/MM/dd", "yyyy/MM")[period])
            .withZone(ZoneId.systemDefault())
    }
    fun date(b: Bucket) = dates.format(Instant.ofEpochMilli(b.start))
    LazyColumn(
        Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface),
        contentPadding = dataPadding
    ) {
        item {
            TabRow(listOf("小时", "日", "月"), period, { period = it }, Modifier.fillMaxWidth(), height = 48.dp)
            SmallTitle(source.title)
            Card(Modifier.fillMaxWidth()) {
                if (metric != null && source.metrics.size > 1) {
                    Choice("指标", source.metrics.map { "${it.name} · ${it.unit}" }, source.metrics.indexOf(metric)) {
                        metricKey = source.metrics[it].key
                    }
                }
                when {
                    failed -> BasicComponent(title = "历史记录读取失败")
                    metric == null -> BasicComponent(title = "还没有监测数据")
                    history == null -> BasicComponent(title = "正在读取历史记录")
                    rows.isEmpty() -> BasicComponent(title = "该周期暂无记录")
                    else -> {
                        val first = date(rows.first())
                        val last = date(rows.last())
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PageArrow(true, start > 0) { offset = all.size - start }
                            Text(
                                when {
                                    first == last -> first
                                    period == 0 && first.substringBefore(' ') == last.substringBefore(' ') ->
                                        "$first 至 ${last.substringAfter(' ')}"
                                    else -> "$first 至 $last"
                                },
                                Modifier.weight(1f), fontSize = 13.sp, textAlign = TextAlign.Center
                            )
                            PageArrow(false, end < all.size) { offset = maxOf(0, offset - step) }
                        }
                        androidx.compose.runtime.key(period, metric.key, offset) { Trend(rows, metric, ::date) }
                    }
                }
            }
        }
        if (metric != null && rows.isNotEmpty() && !failed) item {
            SmallTitle("分段明细")
            Card(Modifier.fillMaxWidth()) {
                for (b in rows.asReversed()) {
                    BasicComponent(
                        title = "${date(b)}  ·  ${metric.copy(value = b.last).display()}",
                        summary = "${b.count} 次记录  ·  最低 ${metric.copy(value = b.low).display()}  " +
                            "最高 ${metric.copy(value = b.high).display()}"
                    )
                }
            }
        }
    }
}

@Composable
private fun PageArrow(previous: Boolean, enabled: Boolean, label: String = if (previous) "更早" else "更新", go: () -> Unit) {
    val color = MiuixTheme.colorScheme.onSurface
    Box(Modifier.size(48.dp).pressMotion(enabled).clickable(enabled = enabled, role = Role.Button, onClick = go), Alignment.Center) {
        Icon(
            if (previous) Icons.AutoMirrored.Filled.KeyboardArrowLeft else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            label, tint = if (enabled) color else color.copy(alpha = .25f)
        )
    }
}

@Composable
private fun Trend(rows: List<Bucket>, metric: Metric, date: (Bucket) -> String) {
    val reveal = remember(rows, metric.key) { Animatable(0f) }
    LaunchedEffect(reveal) { reveal.animateTo(1f, tween(520, easing = LinearOutSlowInEasing)) }
    val high = rows.maxOf(Bucket::high)
    val low = rows.minOf(Bucket::low)
    var selection by rememberSaveable { mutableStateOf<Long?>(null) }
    val index = rows.indexOfFirst { it.start == selection }
    val point = rows.getOrNull(index)
    val initial = point?.first ?: rows.first().first
    val final = point?.last ?: rows.last().last
    val diff = final - initial
    val count = point?.count?.toLong() ?: rows.sumOf { it.count.toLong() }
    fun select(fraction: Float) { selection = rows[rows.nearestPoint(fraction)].start }
    fun show(value: Double) = metric.copy(value = value).display()
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val line = MiuixTheme.colorScheme.primary
    val summary = "${metric.name}，${point?.let(date) ?: "本期"}，期初 ${show(initial)}，期末 ${show(final)}"
    val surface = MiuixTheme.colorScheme.surface
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(point?.let(date) ?: "${metric.name} · 期末", fontSize = 14.sp, color = muted)
                Text(show(final), fontSize = 28.sp, fontWeight = FontWeight.Medium)
            }
            if (point != null) {
                PageArrow(true, index > 0, "上一节点") { selection = rows[index - 1].start }
                PageArrow(false, index < rows.lastIndex, "下一节点") { selection = rows[index + 1].start }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            val change = if (metric.unit == "%") metric.copy(value = diff, unit = "个百分点") else metric.copy(value = diff)
            val detail = if (point != null) "期初 ${show(initial)}" else if (diff.isFinite())
                "净变化 ${if (diff > 0) "+" else ""}${change.display()}" else ""
            Text(detail, Modifier.weight(1f), fontSize = 14.sp, color = muted)
            if (point != null) Text("查看整段", Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { selection = null }
                .padding(horizontal = 8.dp, vertical = 12.dp), fontSize = 14.sp, color = line)
        }
        Canvas(
            Modifier.fillMaxWidth().height(148.dp)
                .semantics {
                    contentDescription = summary
                    customActions = buildList {
                        if (index > 0) add(CustomAccessibilityAction("上一节点") { selection = rows[index - 1].start; true })
                        if (index < rows.lastIndex) add(CustomAccessibilityAction("下一节点") { selection = rows[index + 1].start; true })
                    }
                }
                .pointerInput(rows) { detectTapGestures { select(it.x / size.width) } }
                .pointerInput(rows) {
                    detectHorizontalDragGestures(onDragStart = { select(it.x / size.width) }) { change, _ ->
                        select(change.position.x / size.width)
                    }
                }.padding(vertical = 16.dp)
        ) {
            for (s in 0..2) {
                val y = size.height * s / 2f
                drawLine(muted.copy(alpha = .16f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            }
            val range = high - low
            fun y(value: Double) = if (range > 0 && range.isFinite()) {
                ((high - value) / range * size.height).toFloat()
            } else size.height / 2
            // 先保留坐标线，再沿时间方向揭开实际采样点。
            val edge = 5.dp.toPx()
            clipRect(-edge, -edge, (size.width + edge * 2) * reveal.value - edge, size.height + edge) {
                var prev: Offset? = null
                for (row in rows) {
                    val x = size.width * rows.timePosition(row)
                    val dot = Offset(x, y(row.last))
                    drawLine(line.copy(alpha = .3f), Offset(x, y(row.low)), Offset(x, y(row.high)), 3.dp.toPx())
                    prev?.let { drawLine(line, it, dot, 2.dp.toPx(), StrokeCap.Round) }
                    drawCircle(line, (if (row == rows.last()) 4.dp else 2.dp).toPx(), dot)
                    prev = dot
                }
            }
            if (point != null) {
                val x = size.width * rows.timePosition(point)
                val dot = Offset(x, y(point.last))
                drawLine(line.copy(alpha = .55f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                drawCircle(line.copy(alpha = .16f), 12.dp.toPx(), dot)
                drawCircle(surface, 7.dp.toPx(), dot)
                drawCircle(line, 5.dp.toPx(), dot)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((title, value) in listOf("最低" to show(point?.low ?: low), "最高" to show(point?.high ?: high), "记录" to "$count 次")) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 13.sp, color = muted)
                    Text(value, fontSize = 15.sp)
                }
            }
        }
    }
}

@Composable
private fun Choice(title: String, labels: List<String>, selected: Int, pick: (Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    MenuRow(title, labels.getOrNull(selected)) { open = true }
    if (open) WindowDialog(show = true, title = title, onDismissRequest = { open = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            labels.forEachIndexed { index, text ->
                BasicComponent(
                    title = text, modifier = Modifier.pressMotion(),
                    role = Role.RadioButton,
                    endActions = { RadioButton(selected = index == selected, onClick = null) },
                    onClick = { pick(index); open = false }
                )
            }
        }
    }
}

@Composable
internal fun DataSettings(d: Dashboard, save: (Dashboard) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = d.sources.firstOrNull { it.id == filter }
    val title = selected?.title ?: "全部来源"
    var stats by remember(filter) { mutableStateOf("正在统计") }
    var policy by rememberSaveable { mutableStateOf(false) }
    var range by rememberSaveable { mutableIntStateOf(0) }
    var clear by remember { mutableStateOf<Deletion?>(null) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    var includeHistory by rememberSaveable { mutableStateOf(true) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<List<BackupItem>?>(null) }
    var message by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val periods = listOf("30 天前", "90 天前", "1 年前", "全部历史")
    fun runAction(action: suspend () -> String) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                message = action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupError) {
                message = e.hint
            } catch (_: Exception) {
                message = "操作未完成，请检查文件或可用存储空间"
            } finally {
                busy = false
            }
        }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runAction {
            val sources = Store.snapshot(context).sources.filter { exportId == null || it.id == exportId }
            withContext(Dispatchers.IO) { writeBackup(context, uri, sources, includeHistory) }
            "已导出 ${sources.size} 个来源"
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runAction {
            pending = withContext(Dispatchers.IO) { readBackup(context, uri) }
            ""
        }
    }
    LaunchedEffect(filter, busy, d.sources) {
        if (busy) return@LaunchedEffect
        if (filter != null && selected == null) filter = null
        stats = try {
            val (count, bytes) = withContext(Dispatchers.IO) {
                History.count(context, selected?.id) to History.bytes(context)
            }
            "$count 条记录 · 历史库共 ${Formatter.formatFileSize(context, bytes)}"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "无法统计历史记录"
        }
    }
    LazyColumn(
        Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface).imePadding(),
        contentPadding = dataPadding
    ) {
        item {
            SmallTitle("存储")
            Card(Modifier.fillMaxWidth()) {
                BasicComponent(
                    title = "历史保留策略", modifier = Modifier.pressMotion(!busy),
                    summary = if (d.rawDays < 0) "永久保留原始记录"
                    else "原始 ${d.rawDays} 天 · 小时 ${d.hourDays} 天 · 日 ${d.dayDays} 天",
                    onClick = { if (!busy) policy = true }, role = Role.Button
                )
            }
        }
        item {
            SmallTitle("数据范围")
            Card(Modifier.fillMaxWidth()) {
                Choice("监控来源", listOf("全部来源") + d.sources.map(Source::title),
                    d.sources.indexOfFirst { it.id == selected?.id } + 1) { filter = d.sources.getOrNull(it - 1)?.id }
                BasicComponent(title = stats)
            }
        }
        item {
            SmallTitle("备份与恢复")
            Card(Modifier.fillMaxWidth()) {
                BasicComponent(
                    title = "导出备份", summary = title, role = Role.Button, modifier = Modifier.pressMotion(!busy),
                    onClick = {
                        if (!busy) {
                            if (d.sources.isEmpty()) message = "暂无可导出的来源"
                            else {
                                exportId = selected?.id
                                exporting = true
                            }
                        }
                    }
                )
                BasicComponent(
                    title = "导入备份", summary = "追加为新来源，不覆盖已有数据", role = Role.Button, modifier = Modifier.pressMotion(!busy),
                    onClick = { if (!busy) open.launch(arrayOf("application/json", "text/plain")) }
                )
            }
            if (busy || message.isNotBlank()) SmallTitle(if (busy) "正在处理…" else message)
        }
        item {
            SmallTitle("清理")
            Card(Modifier.fillMaxWidth()) {
                Choice("记录范围", periods, range) { range = it }
                BasicComponent(
                    title = "清理历史记录", summary = title, role = Role.Button, modifier = Modifier.pressMotion(!busy),
                    onClick = {
                        val id = selected?.id
                        val label = "$title · ${periods[range]}"
                        val before = when (range) {
                            0 -> LocalDate.now().minusDays(30)
                            1 -> LocalDate.now().minusDays(90)
                            2 -> LocalDate.now().minusYears(1)
                            else -> null
                        }?.atStartOfDay(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
                            ?: System.currentTimeMillis()
                        runAction {
                            val count = withContext(Dispatchers.IO) { History.count(context, id, before) }
                            if (count == 0L) "所选范围没有历史记录" else {
                                clear = Deletion(id, label, before, count)
                                ""
                            }
                        }
                    }
                )
            }
        }
    }
    if (policy) Retention(d, { policy = false }) { raw, hours, days ->
        policy = false
        synchronized(Store) {
            save(Store.snapshot(context).copy(rawDays = raw, hourDays = hours, dayDays = days))
        }
        runAction {
            withContext(Dispatchers.IO) { History.compact(context, raw, hours, days) }
            "已更新历史保留策略"
        }
    }
    if (exporting) DataDialog("导出备份", { exporting = false }) {
        Text(title)
        ToggleRow("包含历史记录", includeHistory) { includeHistory = it }
        Text("文件含服务地址和账户标签，不含查询密钥。请妥善保存。", fontSize = 14.sp)
        Actions("导出", true, { exporting = false }) {
            exporting = false
            create.launch("yuno-quota-${LocalDate.now()}.json")
        }
    }
    clear?.let { request ->
        DataDialog("清理历史记录？", { clear = null }) {
            Text(request.label)
            Text("将永久删除 ${request.count} 条记录，无法恢复。", color = MiuixTheme.colorScheme.error)
            Actions("清理", !busy, { clear = null }) {
                clear = null
                runAction {
                    withContext(Dispatchers.IO) { History.delete(context, request.id, request.before) }
                    "已清理所选历史记录"
                }
            }
        }
    }
    pending?.let { entries ->
        DataDialog("确认导入", { pending = null }) {
            Text("${entries.size} 个来源 · ${entries.sumOf { it.rows.length() }} 条历史记录")
            for (entry in entries) BasicComponent(title = entry.source.title, summary = entry.source.base)
            Text("所有新增来源均已暂停，重新填写密钥后方可查询。", fontSize = 14.sp)
            Actions("导入", !busy, { pending = null }) {
                pending = null
                runAction {
                    appendBackup(context, entries, save)
                    "已导入 ${entries.size} 个来源，请逐一核对地址并填写密钥"
                }
            }
        }
    }
}

private data class Deletion(val id: String?, val label: String, val before: Long, val count: Long)

@Composable
private fun DataDialog(title: String, dismiss: () -> Unit, content: @Composable () -> Unit) {
    WindowDialog(show = true, title = title, onDismissRequest = dismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) { content() }
    }
}

@Composable
private fun Actions(label: String, valid: Boolean, dismiss: () -> Unit, confirm: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(text = "取消", onClick = dismiss, modifier = Modifier.weight(1f).pressMotion())
        TextButton(
            text = label, onClick = confirm, modifier = Modifier.weight(1f).pressMotion(valid), enabled = valid,
            colors = ButtonDefaults.textButtonColorsPrimary()
        )
    }
}

@Composable
private fun Retention(d: Dashboard, dismiss: () -> Unit, save: (Int, Int, Int) -> Unit) {
    var forever by rememberSaveable { mutableStateOf(d.rawDays < 0) }
    val raw = rememberTextFieldState((d.rawDays.takeIf { it > 0 } ?: 90).toString())
    val hour = rememberTextFieldState(d.hourDays.toString())
    val day = rememberTextFieldState(d.dayDays.toString())
    val rawDays = raw.text.toString().toIntOrNull() ?: 0
    val hourDays = hour.text.toString().toIntOrNull() ?: 0
    val dayDays = day.text.toString().toIntOrNull() ?: 0
    val valid = rawDays > 0 && rawDays < hourDays && hourDays < dayDays && dayDays <= 36500
    DataDialog("历史保留策略", dismiss) {
        ToggleRow("永久保留原始记录", forever) { forever = it }
        AnimatedVisibility(!forever) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, state) in listOf("原始记录保留至" to raw, "小时汇总保留至" to hour, "每日汇总保留至" to day)) {
                    TextField(
                        state = state, label = "$label（天）", modifier = Modifier.fillMaxWidth(),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
                if (valid) {
                    Text("超过 $dayDays 天仅保留每月汇总。保存后立即合并旧记录，无法还原。", fontSize = 14.sp)
                } else {
                    Text("天数需依次递增，范围为 1 至 36500。", color = MiuixTheme.colorScheme.error)
                }
            }
        }
        Actions("保存", forever || valid, dismiss) {
            if (forever) save(-1, d.hourDays, d.dayDays) else save(rawDays, hourDays, dayDays)
        }
    }
}

private const val FORMAT = "yuno-quota-v1"
private const val MAX_BYTES = 6 * 1024 * 1024
private const val MAX_ROWS = 35_000
private const val MAX_SOURCES = 100
private class BackupError(val hint: String) : Exception(hint)
private data class BackupItem(val source: Source, val rows: JSONArray)

// Explicit allowlist: future account and authentication fields stay local by default.
private val configKeys = setOf(
    "id", "name", "account", "base", "adapter", "group", "keyName", "path", "field",
    "unit", "divisor", "preferred", "limits", "pinned", "metrics", "selected", "updated"
)
private val metricKeys = setOf("name", "unit", "value", "total", "resetAt", "monitorable")
private val looksSecret = Regex("""(?i)(?:\b(?:sk-|gh[pousr]_|github_pat_|AIza)[\w-]{12,}|\bbearer\s+\S+|(?:api[_-]?key|token|secret)\s*[:=]\s*\S{8,})""")

private fun safeLabel(value: String, limit: Int = 128) {
    require(value.length <= limit && value.none { it.isISOControl() })
    if (looksSecret.containsMatchIn(value)) throw BackupError("配置中疑似含有密钥，请检查服务地址及标签")
}

private fun JSONObject.only(allowed: Set<String>) {
    require(keys().asSequence().all { it in allowed })
}

private fun checkedSource(json: JSONObject): Source {
    json.only(configKeys)
    for (key in listOf("id", "name", "account", "base", "group", "keyName", "path", "field", "unit", "preferred")) {
        require(json.get(key) is String)
        safeLabel(json.getString(key), if (key in listOf("base", "field", "path")) 1024 else 256)
    }
    val metrics = json.getJSONArray("metrics")
    val limits = json.getJSONObject("limits")
    require(metrics.length() <= 128 && limits.length() <= 128)
    require(limits.keys().asSequence().all { limits.get(it) is Number })
    for (i in 0 until metrics.length()) {
        val row = metrics.getJSONObject(i)
        row.only(metricKeys)
        require(row.get("name") is String && row.get("unit") is String && row.get("value") is Number)
        require(row.get("monitorable") is Boolean)
        require(!row.has("resetAt") || row.get("resetAt") is Number)
        require(!row.has("total") || row.get("total") is Number)
        safeLabel(row.getString("name"))
        safeLabel(row.getString("unit"), 64)
    }
    require(json.get("divisor") is Number && json.get("pinned") is Boolean)
    require(json.get("updated") is Number && json.get("selected") is Number)
    val source = sourceFromJson(json)
    require(source.updated.toDouble() == json.getDouble("updated") && source.selected.toDouble() == json.getDouble("selected"))
    require(source.id.isNotBlank() && source.name.isNotBlank() && source.groupId.isNotBlank())
    require(source.divisor.isFinite() && source.divisor > 0 && source.unit.length <= 64)
    require(source.updated in 0..253402300799999L && source.selected in -1..maxOf(0, source.metrics.lastIndex))
    source.limits.forEach { (unit, n) ->
        safeLabel(unit, 64)
        require(n == -1.0 || (n >= 0 && (unit != "%" || n <= 100)))
    }
    // Backups omit the New API identity along with the token. Re-entry is required before a query.
    require(QuotaClient.validate(source, requireUserId = false) == null)
    return source
}

private fun writeBackup(context: Context, uri: Uri, sources: List<Source>, history: Boolean) {
    require(uri.scheme == "content")
    val tooLarge = "备份超过上限，请选择单个来源或关闭历史记录"
    if (sources.isEmpty()) throw BackupError("所选来源已不存在")
    if (sources.size > MAX_SOURCES || (history && sources.sumOf { History.count(context, it.id) } > MAX_ROWS)) {
        throw BackupError(tooLarge)
    }
    val entries = JSONArray()
    var remaining = MAX_ROWS
    for (source in sources) {
        val rows = if (history) History.export(context, source.id) else JSONArray()
        // Read after the cursor: a concurrent refresh commits its dashboard before its rows.
        val snapshot = if (history) {
            Store.snapshot(context).sources.firstOrNull { it.id == source.id && it.rev == source.rev }
                ?: throw BackupError("来源配置已变更，请重新导出")
        } else source.copy(metrics = emptyList(), selected = 0, updated = 0)
        val json = snapshot.toJson()
        val config = JSONObject()
        for (key in configKeys) config.put(key, json.get(key))
        checkedSource(config)
        remaining -= rows.length()
        if (remaining < 0) throw BackupError(tooLarge)
        for (i in 0 until rows.length()) {
            val row = rows.getJSONArray(i)
            if (row.getLong(5) > snapshot.updated) throw BackupError("历史记录时间异常，请核对系统时间")
            safeLabel(row.getString(0))
            safeLabel(row.getString(1), 64)
        }
        entries.put(JSONObject().put("source", config).put("history", rows))
    }
    val bytes = JSONObject().put("format", FORMAT).put("sources", entries).toString().toByteArray()
    if (bytes.size > MAX_BYTES) throw BackupError(tooLarge)
    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
}

// Bound the JSON tree before materializing nested values, even for small malformed files.
private fun parseBackup(text: String): JSONObject = JsonReader(text.reader()).use { reader ->
    var nodes = 600_000
    var containers = 60_000
    fun read(depth: Int): Any {
        require(depth <= 6 && --nodes >= 0)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                require(--containers >= 0)
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(length() < 128 && key.length <= 128 && !has(key))
                    put(key, read(depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                require(--containers >= 0)
                reader.beginArray()
                while (reader.hasNext()) {
                    require(length() < MAX_ROWS)
                    put(read(depth + 1))
                }
                reader.endArray()
            }
            JsonToken.STRING -> reader.nextString().also { require(it.length <= 1024) }
            JsonToken.NUMBER -> reader.nextDouble().also { require(it.isFinite()) }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            else -> error("备份包含无效值")
        }
    }
    val result = read(0) as JSONObject
    require(reader.peek() == JsonToken.END_DOCUMENT)
    result
}

private fun readBackup(context: Context, uri: Uri): List<BackupItem> {
    require(uri.scheme == "content")
    val bytes = ByteArrayOutputStream()
    requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (bytes.size() + read > MAX_BYTES) throw BackupError("备份文件不能超过 6 MB")
            bytes.write(buffer, 0, read)
        }
    }
    val invalid = "备份格式或内容有误，未导入任何数据"
    try {
        val root = parseBackup(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true))
        root.only(setOf("format", "sources"))
        require(root.getString("format") == FORMAT)
        val sources = root.getJSONArray("sources")
        require(sources.length() in 1..MAX_SOURCES)
        val groups = mutableMapOf<String, String>()
        val ids = mutableSetOf<String>()
        var remaining = MAX_ROWS
        return List(sources.length()) { i ->
            val item = sources.getJSONObject(i)
            item.only(setOf("source", "history"))
            val old = checkedSource(item.getJSONObject("source"))
            require(ids.add(old.id))
            val id = UUID.randomUUID().toString()
            val source = old.copy(
                id = id, rev = id, groupId = groups.getOrPut(old.groupId) { id },
                active = false, error = when {
                    old.manual -> ""
                    old.adapter.isSubscription -> "请在手机上重新配置订阅"
                    else -> "请重新填写查询凭据"
                }
            )
            val rows = item.getJSONArray("history")
            remaining -= rows.length()
            require(remaining >= 0)
            val times = mutableMapOf<Pair<String, String>, Long>()
            for (n in 0 until rows.length()) {
                val data = rows.getJSONArray(n)
                val row = HistoryRow.decode(id, data)
                require((3..5).all { data.getDouble(it) == data.getLong(it).toDouble() })
                safeLabel(row.name)
                safeLabel(row.unit, 64)
                val series = row.name to row.unit
                require(row.firstAt > (times[series] ?: -1L) && row.lastAt <= source.updated)
                times[series] = row.lastAt
            }
            BackupItem(source, rows)
        }
    } catch (e: BackupError) {
        throw e
    } catch (_: Exception) {
        throw BackupError(invalid)
    }
}

private suspend fun appendBackup(context: Context, items: List<BackupItem>, save: (Dashboard) -> Unit) {
    val restored = mutableListOf<String>()
    try {
        withContext(Dispatchers.IO) {
            for ((source, rows) in items) {
                if (rows.length() == 0) continue
                check(History.restore(context, source.id, rows) == rows.length())
                restored += source.id
            }
        }
        // Monitor refreshes can finish while the picker is open or SQLite is importing.
        synchronized(Store) {
            val current = Store.snapshot(context)
            save(current.copy(sources = current.sources + items.map { it.source }))
        }
    } catch (e: Exception) {
        withContext(NonCancellable + Dispatchers.IO) {
            val live = Store.snapshot(context).sources.map { it.id }.toSet()
            for (id in restored) if (id !in live) History.delete(context, id)
        }
        throw e
    }
}
