package io.yuno.quota

import android.content.Intent
import android.view.View
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.password
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ProviderForm(
    activity: MainActivity, adapter: Adapter, existing: Source?, addKey: Boolean,
    template: Adapter, selectTemplate: (Adapter) -> Unit, done: (Source) -> Unit
) = key(adapter, existing?.id, addKey) {
    val view = LocalView.current
    DisposableEffect(view) {
        val previous = view.importantForAutofill
        view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        onDispose { view.importantForAutofill = previous }
    }
    if (adapter.isSubscription) UsageForm(activity, adapter, existing, done)
    else KeyForm(adapter, existing, addKey, template, selectTemplate, done)
}

@Composable
private fun KeyForm(
    adapter: Adapter, existing: Source?, addKey: Boolean,
    template: Adapter, selectTemplate: (Adapter) -> Unit, done: (Source) -> Unit
) {
    val context = LocalContext.current.applicationContext
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val official = template.host != null
    val userMode = template == Adapter.NEW_API_USER
    val ark = template == Adapter.ARK
    val tokenLabel = when (template) {
        Adapter.MINIMAX -> "订阅 Key"
        Adapter.MIMO_PLAN -> "套餐专用 Key（tp-）"
        Adapter.MIMO -> "普通 API Key（sk-）"
        Adapter.COPILOT -> "个人访问令牌"
        Adapter.RAINYUN -> "雨云新版账户 API 密钥"
        Adapter.NEW_API_USER -> "用户访问令牌"
        Adapter.ARK -> "Secret Access Key"
        else -> "API Key"
    }
    val sameGroup = addKey && existing != null
    val name = remember { TextFieldState(existing?.name ?: if (official) template.label else "") }
    val account = remember { TextFieldState(existing?.account.orEmpty()) }
    val userId = remember { TextFieldState(existing?.newApiUserId.orEmpty()) }
    val base = remember {
        TextFieldState(when {
            official -> "https://${template.host}"
            existing != null -> existing.base
            else -> ""
        })
    }
    val note = remember { TextFieldState(if (sameGroup) "" else existing?.keyName.orEmpty()) }
    val path = remember { TextFieldState(existing?.path.orEmpty()) }
    val field = remember { TextFieldState(existing?.field.orEmpty()) }
    val unit = remember { TextFieldState(existing?.unit ?: if (template == Adapter.RAINYUN) "雨点" else "USD") }
    val divisor = remember {
        TextFieldState(existing?.divisor?.toBigDecimal()?.stripTrailingZeros()?.toPlainString() ?: "1")
    }
    // Unlike rememberTextFieldState, remember never writes the credential into saved instance state.
    val credential = remember { TextFieldState() }
    val accessId = remember { TextFieldState() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        snapshotFlow {
            listOf(name, account, userId, base, note, path, field, unit, divisor, credential, accessId).map { it.text }
        }.drop(1).collect { error = null }
    }

    fun submit() {
        if (busy) return
        focus.clearFocus()
        val key = credential.text.toString().trim()
        val access = accessId.text.toString().trim()
        val token = if (ark) "$access\n$key" else key
        val id = if (existing != null && !addKey) existing.id else UUID.randomUUID().toString()
        val initial = existing?.takeUnless { addKey } ?: Source(
            id = id, name = "", account = "", base = "", adapter = template,
            groupId = existing?.groupId ?: id, pinned = existing?.pinned ?: false
        )
        val request = initial.copy(
            name = name.text.toString().trim(), account = account.text.toString().trim(),
            base = base.text.toString().trim(), adapter = template, keyName = note.text.toString().trim(),
            path = path.text.toString().trim(), field = field.text.toString().trim(),
            unit = unit.text.toString().trim(),
            divisor = divisor.text.toString().trim().toDoubleOrNull() ?: Double.NaN,
            rev = UUID.randomUUID().toString(), active = true,
            newApiUserId = if (userMode) userId.text.toString().trim() else "",
            preferred = if (template != initial.adapter) "" else initial.preferred,
            metrics = if (template != initial.adapter) emptyList() else initial.metrics
        )
        error = when {
            request.name.isBlank() -> "请输入服务商名称"
            ark && access.isBlank() -> "请输入 Access Key ID"
            key.isBlank() -> "请输入 $tokenLabel"
            listOf(key, access).any { secret -> secret.length >= 8 && listOf(request.name, request.account,
                request.base, request.keyName, request.path, request.field, request.unit, request.newApiUserId)
                .any { it.contains(secret) } } -> "请勿在其他字段中填写查询凭据"
            else -> QuotaClient.validate(request)
        }
        if (error != null) return
        busy = true
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val values = QuotaClient.query(request, token)
                    val source = request.succeeded(values, System.currentTimeMillis())
                    ensureActive()
                    Store.add(context, source, token)
                    val recorded = try {
                        History.record(context, source)
                        true
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        false
                    }
                    source to recorded
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: QueryException) {
                error = failure.hint
                return@launch
            } catch (_: Exception) {
                error = "验证或安全保存失败，请稍后重试"
                return@launch
            } finally {
                busy = false
            }
            credential.setTextAndPlaceCursorAtEnd("")
            accessId.setTextAndPlaceCursorAtEnd("")
            if (!result.second) Toast.makeText(context, "已保存，本次历史记录写入失败", Toast.LENGTH_LONG).show()
            done(result.first)
        }
    }

    Column(
        Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface).imePadding()
            .verticalScroll(rememberScrollState()).padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 32.dp)
    ) {
        SmallTitle("服务商信息")
        if (sameGroup) {
            Card(Modifier.fillMaxWidth()) {
                BasicComponent(
                    title = listOf(existing.name, existing.account).filter { it.isNotBlank() }.joinToString(" · "),
                    summary = base.text.toString()
                )
            }
        } else {
            FormSection {
                FormField(name, "服务商名称", busy)
                if (official) {
                    Text(base.text.toString(), color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
                } else FormField(base, "服务地址（HTTPS）", busy, KeyboardType.Uri)
                if (template == Adapter.COPILOT) FormField(account, "GitHub 用户名", busy, KeyboardType.Ascii)
                else FormField(account, "账号（选填）", busy)
            }
            if (template == Adapter.CUSTOM) {
                SmallTitle("自定义查询")
                FormSection {
                    FormField(path, "相对路径，如 /balance", busy, KeyboardType.Uri)
                    FormField(field, "字段，如 data.balance", busy, KeyboardType.Ascii)
                    FormField(unit, "额度单位", busy)
                    FormField(divisor, "换算除数", busy, KeyboardType.Decimal)
                }
            }
        }
        val section = when (template) {
            Adapter.COPILOT -> "细粒度令牌 · 个人 Plan 只读权限"
            Adapter.GLM -> "GLM Coding Plan"
            Adapter.MINIMAX -> "MiniMax 订阅套餐"
            Adapter.NEW_API_USER -> "New API 账户凭据"
            Adapter.ARK -> "火山引擎访问密钥"
            else -> "查询凭据"
        }
        RollingValue(section) { SmallTitle(it) }
        FormSection {
            if (template == Adapter.RAINYUN) {
                Text("仅需雨点读取权限（rca:credit:read）。模型广场的 AI 密钥不能查询账户余额。",
                    fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            AnimatedVisibility(userMode) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("请使用站点个人设置中的用户访问令牌，不是模型 API Key。仅向信任的站点提交。",
                        fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    FormField(userId, "用户 ID", busy, KeyboardType.Number)
                }
            }
            if (ark) {
                Text("仅使用获准查询 GetAFPUsage 的最小权限密钥，不要使用主账号密钥。",
                    fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                CredentialField(accessId, busy, "Access Key ID", next = true)
            }
            CredentialField(credential, busy, if (existing != null && !sameGroup) "重新输入 $tokenLabel" else tokenLabel)
            FormField(note, "密钥备注（选填）", busy, last = true)
        }
        AnimatedVisibility(error != null) {
            Text(
                error.orEmpty(), Modifier.padding(start = 12.dp, top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = MiuixTheme.colorScheme.error, fontSize = 14.sp
            )
        }
        TextButton(
            text = if (busy) "验证中…" else "验证并保存",
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp).pressMotion(!busy),
            enabled = !busy, colors = ButtonDefaults.textButtonColorsPrimary(), onClick = ::submit
        )
        if (!sameGroup && adapter in listOf(Adapter.NEW_API, Adapter.AUTO)) {
            TextButton(text = if (userMode) "返回 API Key 查询" else "改查 New API 账户余额",
                enabled = !busy, modifier = Modifier.fillMaxWidth().padding(top = 10.dp).pressMotion(!busy),
                onClick = {
                    focus.clearFocus()
                    credential.setTextAndPlaceCursorAtEnd("")
                    selectTemplate(if (userMode) adapter else Adapter.NEW_API_USER)
                    error = null
                })
        }
    }
}

@Composable
private fun UsageForm(activity: MainActivity, adapter: Adapter, existing: Source?, done: (Source) -> Unit) {
    val context = activity.applicationContext
    val scope = rememberCoroutineScope()
    val login = remember(activity) { ViewModelProvider(activity)[PhoneLogin::class.java] }
    val account = remember { TextFieldState(login.pending?.account ?: existing?.account.orEmpty()) }
    val input = remember { TextFieldState() }
    val h5 = remember { TextFieldState() }
    val d7 = remember { TextFieldState() }
    val day = remember { TextFieldState() }
    val focus = LocalFocusManager.current
    val codex = adapter == Adapter.CODEX_USAGE
    var manual by remember { mutableStateOf(!codex || (existing?.manual == true && login.pending == null)) }
    var saving by remember { mutableStateOf(false) }
    val busy = saving || login.pending != null
    var message by remember { mutableStateOf("") }
    DisposableEffect(activity) {
        onDispose {
            if (codex && !keepPhoneLogin(activity.loginLocked, activity.isChangingConfigurations)) login.cancel()
        }
    }
    LaunchedEffect(login.result) {
        if (codex) login.result?.let { saved ->
            login.cancel()
            done(saved)
        }
    }
    fun save() {
        if (busy) return
        focus.clearFocus()
        val name = account.text.toString().trim()
        if (name.contains("YQ1|") || name.length > 128 || name.startsWith("sk-")) {
            message = "请检查账户备注，勿填写凭据"
            return
        }
        val captured = if (manual) try {
            val text = listOf("5H" to h5, "7D" to d7, "1D" to day).mapNotNull { (key, item) ->
                val n = item.text.toString().trim()
                if (n.isEmpty()) null else {
                    if (!n.matches(Regex("""\d{1,3}(?:\.\d+)?"""))) throw QueryException(Issue.QUERY, "请输入 0 到 100 的百分比")
                    "${if (key == "1D") "daily" else key} 剩余 $n%"
                }
            }.joinToString("\n")
            localWindows(adapter, text)
        } catch (e: QueryException) {
            message = "请至少填写一个周期，剩余百分比范围为 0 到 100"
            return
        } else null
        val id = UUID.randomUUID().toString()
        val initial = existing ?: Source(id, adapter.label, "", "", adapter)
        val request = initial.copy(account = name, rev = id, active = !manual,
            path = if (manual) "phone/manual" else "phone/codex", base = adapter.officialBase)
        message = ""
        if (captured == null) {
            login.start(context, request)
            return
        }
        saving = true
        scope.launch {
            try {
                val source = withContext(Dispatchers.IO) {
                    val saved = request.succeeded(captured, System.currentTimeMillis())
                    ensureActive()
                    Store.add(context, saved)
                    try {
                        History.record(context, saved)
                    } catch (_: android.database.sqlite.SQLiteException) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, "已保存，本次历史记录写入失败", Toast.LENGTH_LONG).show()
                        }
                    }
                    saved
                }
                done(source)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "无法保存读数，请稍后重试"
            } finally {
                saving = false
            }
        }
    }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
        .padding(start = 16.dp, top = 6.dp, end = 16.dp, bottom = 32.dp)) {
        SmallTitle("订阅账户")
        FormSection {
            FormField(account, "账户备注（选填）", busy)
            Text(if (manual) "仅保存确认后的数字，不自动刷新。"
                else "仅查询 Codex 订阅。授权由手机上的 Codex 组件管理，不是只读权限。",
                fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        if (manual) {
            SmallTitle("剩余百分比")
            FormSection {
                FormField(h5, "5 小时（%）", busy, KeyboardType.Decimal)
                FormField(d7, "7 天（%）", busy, KeyboardType.Decimal)
                if (adapter == Adapter.GEMINI_USAGE) FormField(day, "每日（%）", busy, KeyboardType.Decimal)
            }
            SmallTitle("从用量文字识别")
            FormSection {
                TextField(state = input, modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp)
                    .semantics { contentDescription = "用量文字" }, enabled = !busy,
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5))
                TextButton(text = "识别并填入", enabled = input.text.isNotBlank() && !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                        try {
                            val metrics = localWindows(adapter, input.text.toString())
                            for ((key, box) in listOf("5H" to h5, "7D" to d7, "1D" to day)) {
                                val value = metrics.find { it.name == key }?.display()?.removeSuffix("%")
                                box.setTextAndPlaceCursorAtEnd(value.orEmpty())
                            }
                            input.setTextAndPlaceCursorAtEnd("")
                            message = ""
                            focus.clearFocus()
                        } catch (e: QueryException) { message = e.hint }
                    })
            }
        }
        login.prompt?.takeIf { codex && !manual }?.let { device ->
            SmallTitle("OpenAI 设备授权")
            FormSection {
                Text(device.code, fontSize = 26.sp)
                Text("仅在自己的 OpenAI 授权页输入此码。授权后返回于额。",
                    fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                PrimaryButton("打开官方授权页", Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    runCatching { androidx.browser.customtabs.CustomTabsIntent.Builder().build()
                        .launchUrl(activity, device.url.toUri()) }.onFailure { message = "找不到可用的浏览器" }
                }
            }
        }
        val error = message.ifBlank { if (codex && !manual) login.failure else "" }
        if (error.isNotBlank()) Text(error, Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = MiuixTheme.colorScheme.error, fontSize = 14.sp)
        TextButton(text = when {
            busy && manual -> "保存中…"
            busy -> "取消授权"
            manual -> "确认记录"
            else -> "使用 ChatGPT 登录"
        }, enabled = !busy || !manual,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 48.dp).pressMotion(),
            colors = ButtonDefaults.textButtonColorsPrimary(), onClick = {
                if (busy) login.cancel() else save()
            })
        if (codex && existing?.phoneCodex != true && !busy) TextButton(
            text = if (manual) "切换至官网授权" else "手动记录", modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            onClick = { manual = !manual; message = "" })
        if (manual) TextButton(text = "查看官方用量", modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            onClick = {
                val url = when (adapter) {
                    Adapter.CLAUDE_USAGE -> "https://claude.ai/settings/usage"
                    Adapter.CODEX_USAGE -> "https://chatgpt.com/codex/settings/usage"
                    else -> "https://gemini.google.com/app"
                }
                runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
                    .onFailure { message = "找不到可用的浏览器" }
            })
    }
}

@Composable
private fun FormSection(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

@Composable
private fun FormField(
    state: TextFieldState, label: String, busy: Boolean,
    type: KeyboardType = KeyboardType.Text, last: Boolean = false
) {
    FieldLabel(label) {
        TextField(
            state = state, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .semantics { contentDescription = label }, enabled = !busy,
            textStyle = TextStyle(fontSize = 17.sp, lineHeight = 23.sp, color = MiuixTheme.colorScheme.onSurface),
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = if (last) ImeAction.Done else ImeAction.Next,
                autoCorrectEnabled = false)
        )
    }
}

@Composable
private fun FieldLabel(label: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        RollingValue(label, Modifier.padding(start = 4.dp)) {
            Text(it, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 14.sp)
        }
        content()
    }
}

@Composable
private fun CredentialField(state: TextFieldState, busy: Boolean, label: String, next: Boolean = false) {
    DisposableEffect(state) {
        onDispose { state.setTextAndPlaceCursorAtEnd("") }
    }
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val colors = MiuixTheme.colorScheme
    val shape = RoundedCornerShape(TextFieldDefaults.CornerRadius)
    val outline by animateColorAsState(if (focused) colors.primary else Color.Transparent,
        tween(ControlMs), label = "credentialFocus")
    FieldLabel(label) {
        BasicSecureTextField(
            state = state, enabled = !busy, interactionSource = interactions,
            modifier = Modifier.fillMaxWidth().background(colors.secondaryContainer, shape)
                .border(2.dp, outline, shape).semantics { contentDescription = label; password() },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false,
                imeAction = if (next) ImeAction.Next else ImeAction.Done),
            textObfuscationMode = TextObfuscationMode.Hidden,
            textStyle = TextStyle(color = colors.onSurface, fontSize = 17.sp, lineHeight = 23.sp),
            cursorBrush = SolidColor(colors.primary),
            decorator = { inner ->
                val margin = TextFieldDefaults.InsideMargin
                Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(margin.width, margin.height),
                    contentAlignment = Alignment.CenterStart) { inner() }
            }
        )
    }
}
