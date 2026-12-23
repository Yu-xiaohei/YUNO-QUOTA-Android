package io.yuno.quota

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

private val settingsPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 32.dp)
private val limitNames = linkedMapOf(
    "USD" to "美元余额", "CNY" to "人民币余额", "%" to "周期额度",
    "额度" to "剩余额度", "次" to "剩余次数", "Token" to "剩余 Token"
)

@Composable
internal fun IntervalSettings(d: Dashboard, save: (Dashboard) -> Unit) {
    val field = rememberTextFieldState(d.minutes.toString())
    val focus = LocalFocusManager.current
    val custom = refreshMinutes(field.text.toString())
    fun applyMinutes(value: Int) {
        field.setTextAndPlaceCursorAtEnd(value.toString())
        focus.clearFocus()
        if (value != d.minutes) save(d.copy(minutes = value))
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface).imePadding(),
        contentPadding = settingsPadding
    ) {
        item {
            SmallTitle("全部服务商")
            Card(Modifier.fillMaxWidth().selectableGroup()) {
                for (minutes in listOf(1, 5, 10, 30, 60)) {
                    val active = d.minutes == minutes
                    BasicComponent(
                        modifier = Modifier.pressMotion().semantics { selected = active },
                        title = "$minutes 分钟",
                        endActions = { RadioButton(selected = active, onClick = null) },
                        role = Role.RadioButton,
                        onClick = { applyMinutes(minutes) }
                    )
                }
            }
        }
        item {
            SmallTitle("自定义间隔")
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                NumberField(field, "1 至 120", "分钟", decimal = false, error = if (custom == null) {
                    "请输入 1 至 120 的整数"
                } else null) { custom?.let(::applyMinutes) }
                TextButton(
                    text = if (custom == d.minutes) "已应用" else "应用",
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).pressMotion(custom != null && custom != d.minutes),
                    enabled = custom != null && custom != d.minutes,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { custom?.let(::applyMinutes) }
                )
            }
        }
    }
}

@Composable
internal fun AlertSettings(d: Dashboard, source: Source?, save: (Dashboard) -> Unit) {
    var scope by rememberSaveable(source?.id) { mutableStateOf(AlertScope.KEY) }
    val local = if (source == null) d.limits else d.localLimits(source, scope)
    val effective = if (source == null) d.limits else d.resolvedLimits(source, scope)
    val units = if (source == null) {
        limitNames.keys + d.limits.keys + d.sources.flatMap { it.metrics.filter(Metric::monitorable).map(Metric::unit) }
    } else {
        source.metrics.filter(Metric::monitorable).map(Metric::unit).toSet() + local.keys
    }.filter { it.isNotBlank() }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface).imePadding(),
        contentPadding = settingsPadding
    ) {
        if (source != null) item {
            TabRow(AlertScope.entries.map { it.title }, scope.ordinal, { scope = AlertScope.entries[it] },
                Modifier.fillMaxWidth(), height = 48.dp)
        }
        item(key = "${source?.id ?: "global"}:$scope") {
            SmallTitle(if (source == null) "余额与额度" else when (scope) {
                AlertScope.KEY -> source.title
                AlertScope.ACCOUNT -> listOf(source.name, source.account).filter { it.isNotBlank() }.joinToString(" · ")
                AlertScope.PROVIDER -> source.base
            })
            Card(Modifier.fillMaxWidth().arrive()) {
                if (units.isEmpty()) BasicComponent(title = "暂无可监控的指标")
                for (unit in units) key(scope, unit) {
                    val current = effective[unit]
                    val inherited = source != null && unit !in local
                    val detail = when {
                        source == null -> null
                        inherited -> "继承${scope.parent}"
                        else -> "独立设置"
                    }
                    val title = limitNames[unit] ?: unit
                    val threshold = current?.takeIf { it.isFinite() && it >= 0.0 }
                    val value = threshold?.let { "低于 ${it.plain()} $unit" } ?: "已关闭"
                    ValueRow(title, value, detail) { dismiss ->
                        var follow by rememberSaveable { mutableStateOf(inherited) }
                        var enabled by rememberSaveable { mutableStateOf(threshold != null) }
                        val field = rememberTextFieldState(threshold?.plain().orEmpty())
                        val integer = unit == "次" || unit == "Token"
                        val number = thresholdNumber(field.text.toString(), unit, integer)
                        val editing = !follow && enabled
                        fun commit() {
                            val next = when {
                                follow -> null
                                !enabled -> -1.0
                                else -> number ?: return
                            }
                            if (source == null) {
                                save(d.copy(limits = d.limits + (unit to (next ?: return))))
                            } else {
                                save(d.setLimit(source, scope, unit, next))
                            }
                            dismiss()
                        }
                        if (source != null) SettingSwitch("继承${scope.parent}", follow) { follow = it }
                        AnimatedVisibility(!follow) { SettingSwitch("低于阈值时提醒", enabled) { enabled = it } }
                        AnimatedVisibility(editing) {
                            val error = when {
                                number != null -> null
                                unit == "%" -> "请输入 0 至 100 的数值"
                                integer -> "请输入非负整数"
                                else -> "请输入非负数值"
                            }
                            NumberField(field, "预警阈值", unit, !integer, error, ::commit)
                        }
                        ConfirmRow(!editing || number != null, dismiss, ::commit)
                    }
                }
            }
        }
        if (source == null) {
            item {
                SmallTitle("提醒频率")
                Card(Modifier.fillMaxWidth()) {
                    DurationRow("重复提醒", d.repeatMinutes, "分钟", allowOff = true) {
                        save(d.copy(repeatMinutes = it))
                    }
                }
            }
            item {
                SmallTitle("服务异常")
                Card(Modifier.fillMaxWidth()) {
                    for ((issue, title) in listOf(
                        Issue.SERVICE to "服务不可用", Issue.QUERY to "查询异常",
                        Issue.AUTH to "认证异常", Issue.ACCOUNT to "账户异常", Issue.NETWORK to "本地网络异常"
                    )) {
                        SettingSwitch(title, issue in d.enabledIssues) { enabled ->
                            val issues = if (enabled) d.enabledIssues + issue else d.enabledIssues - issue
                            save(d.copy(enabledIssues = issues))
                        }
                    }
                }
            }
            val failuresEnabled = Issue.SERVICE in d.enabledIssues || Issue.QUERY in d.enabledIssues
            val networkEnabled = Issue.NETWORK in d.enabledIssues
            if (failuresEnabled || networkEnabled) item {
                SmallTitle("触发条件")
                Card(Modifier.fillMaxWidth()) {
                    if (failuresEnabled) DurationRow("连续失败", d.failures, "次") {
                        save(d.copy(failures = it))
                    }
                    if (networkEnabled) DurationRow("持续断网", d.offlineMinutes, "分钟") {
                        save(d.copy(offlineMinutes = it))
                    }
                }
            }
        }
    }
}

private fun Double.plain() = toBigDecimal().stripTrailingZeros().toPlainString()

private fun thresholdNumber(input: String, unit: String, integer: Boolean): Double? {
    val text = input.trim().replace(',', '.')
    if (text.isEmpty() || text.any { it !in '0'..'9' && (it != '.' || integer) }) return null
    return text.toDoubleOrNull()?.takeIf { it.isFinite() && (unit != "%" || it <= 100) }
}

@Composable
private fun SettingSwitch(title: String, value: Boolean, onChange: (Boolean) -> Unit) {
    ToggleRow(title, value, change = onChange)
}

@Composable
private fun ValueRow(
    title: String, value: String, detail: String? = null,
    edit: @Composable (dismiss: () -> Unit) -> Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    MenuRow(title, value, detail) { open = true }
    if (open) WindowDialog(show = true, title = title, onDismissRequest = { open = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            edit { open = false }
        }
    }
}

@Composable
private fun DurationRow(
    title: String, count: Int, unit: String, allowOff: Boolean = false, onSave: (Int) -> Unit
) {
    ValueRow(title, if (allowOff && count == 0) "仅一次" else "$count $unit") { dismiss ->
        var enabled by rememberSaveable { mutableStateOf(!allowOff || count > 0) }
        val field = rememberTextFieldState(if (count == 0) "" else count.toString())
        val value = field.text.toString().toIntOrNull()?.takeIf { it > 0 }
        fun commit() {
            onSave(if (enabled) value ?: return else 0)
            dismiss()
        }
        if (allowOff) SettingSwitch("启用重复提醒", enabled) { enabled = it }
        AnimatedVisibility(enabled) {
            NumberField(
                field, if (allowOff) "提醒间隔" else title, unit, false,
                if (value == null) "请输入正整数" else null, ::commit
            )
        }
        ConfirmRow(!enabled || value != null, dismiss, ::commit)
    }
}

@Composable
private fun NumberField(
    field: TextFieldState, label: String, unit: String, decimal: Boolean, error: String?, done: () -> Unit
) = Column(Modifier.fillMaxWidth()) {
    TextField(
        state = field,
        modifier = Modifier.fillMaxWidth(),
        label = "$label（$unit）",
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number,
            imeAction = ImeAction.Done
        ),
        onKeyboardAction = { if (error == null) done() }
    )
    AnimatedVisibility(error != null) {
        Text(error.orEmpty(), Modifier.padding(start = 8.dp, top = 6.dp), fontSize = 13.sp,
            color = MiuixTheme.colorScheme.error)
    }
}

@Composable
private fun ConfirmRow(valid: Boolean, dismiss: () -> Unit, save: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(text = "取消", onClick = dismiss, modifier = Modifier.weight(1f).pressMotion())
        TextButton(
            text = "保存", onClick = save, modifier = Modifier.weight(1f).pressMotion(valid), enabled = valid,
            colors = ButtonDefaults.textButtonColorsPrimary()
        )
    }
}
