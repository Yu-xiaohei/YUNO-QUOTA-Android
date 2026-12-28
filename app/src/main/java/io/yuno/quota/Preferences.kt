package io.yuno.quota

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.browser.customtabs.CustomTabsIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun BrandMark(width: Dp) {
    Image(painterResource(R.drawable.logo_mark), contentDescription = "于额",
        modifier = Modifier.size(width).background(colorResource(R.color.logo_paper),
            RoundedCornerShape(width * (224f / 1024f))))
}

@Composable
internal fun MenuRow(title: String, value: String? = null, summary: String? = null, click: () -> Unit) {
    BasicComponent(modifier = Modifier.pressMotion(), onClick = click, role = Role.Button, endActions = {
        Icon(imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
            modifier = Modifier.size(20.dp), tint = MiuixTheme.colorScheme.onSurfaceVariantActions)
    }) { RowLabels(title, value, summary) }
}

@Composable
internal fun RowLabels(title: String, value: String?, summary: String?, metric: Boolean = false, warning: Boolean = false) {
    val colors = MiuixTheme.colorScheme
    Layout(modifier = Modifier.fillMaxWidth(), content = {
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        if (!value.isNullOrEmpty()) RollingValue(value) {
            Text(it, fontSize = if (metric) 16.sp else 15.sp,
                color = if (warning) colors.error else if (metric) colors.onSurface else colors.onSurfaceVariantSummary)
        }
        if (!summary.isNullOrEmpty()) Text(summary, color = colors.onSurfaceVariantSummary, fontSize = 14.sp)
    }) { children, constraints ->
        val space = constraints.copy(minWidth = 0, minHeight = 0)
        val heading = children.first().measure(space)
        val reading = if (value.isNullOrEmpty()) null else children[1].measure(space)
        val gap = 12.dp.roundToPx()
        val line = 3.dp.roundToPx()
        val width = constraints.maxWidth
        val side = reading != null && heading.width + gap + reading.width <= width &&
            (summary.isNullOrEmpty() || width - reading.width - gap >= width / 2)
        val noteWidth = if (side) width - reading!!.width - gap else width
        val note = if (summary.isNullOrEmpty()) null else children.last().measure(space.copy(maxWidth = noteWidth))
        val left = heading.height + (note?.let { line + it.height } ?: 0)
        val height = if (side) maxOf(left, reading!!.height) else left + (reading?.let { line + it.height } ?: 0)
        layout(width, height) {
            val y = if (side) (height - left) / 2 else 0
            heading.placeRelative(0, y)
            note?.placeRelative(0, y + heading.height + line)
            if (reading != null) {
                if (side) reading.placeRelative(width - reading.width, (height - reading.height) / 2)
                else reading.placeRelative(0, left + line)
            }
        }
    }
}

@Composable
internal fun ToggleRow(title: String, checked: Boolean, summary: String? = null, change: (Boolean) -> Unit) {
    BasicComponent(modifier = Modifier.pressMotion().semantics { toggleableState = ToggleableState(checked) },
        title = title, summary = summary, role = Role.Switch, onClick = { change(!checked) },
        endActions = { Switch(checked = checked, onCheckedChange = change) })
}

@Composable
internal fun PrimaryButton(text: String, modifier: Modifier = Modifier, click: () -> Unit) {
    TextButton(text = text, onClick = click, modifier = modifier.pressMotion(), colors = ButtonDefaults.textButtonColorsPrimary())
}

@Composable
internal fun PageBody(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(start = 16.dp, top = 6.dp, end = 16.dp, bottom = 32.dp), content = content)
}

@Composable
internal fun LockedScreen(unlock: () -> Unit) {
    Column(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface).safeDrawingPadding()
        .verticalScroll(rememberScrollState()).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        BrandMark(84.dp)
        Text("于额已锁定", Modifier.padding(vertical = 24.dp), fontSize = 23.sp)
        PrimaryButton("解锁", Modifier.width(176.dp), unlock)
    }
}

@Composable
internal fun AccessScreen(activity: MainActivity, first: Boolean, done: () -> Unit) {
    val notifications = activity.getSystemService(NotificationManager::class.java)
    val power = activity.getSystemService(PowerManager::class.java)
    var allowed by remember { mutableStateOf(notifications?.areNotificationsEnabled() == true) }
    var exempt by remember { mutableStateOf(false) }
    var requested by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        requested = true
    }
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                allowed = notifications?.areNotificationsEnabled() == true
                exempt = power?.isIgnoringBatteryOptimizations(activity.packageName) == true
                Monitoring.schedule(activity)
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    val info = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}"))
    fun settings(target: Intent) {
        runCatching { activity.startActivity(target) }.recoverCatching { activity.startActivity(info) }
            .onFailure { activity.message("请从系统设置中打开于额的应用详情") }
    }
    val frame = if (first) Modifier.background(MiuixTheme.colorScheme.surface).safeDrawingPadding() else Modifier
    Column(frame.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (first) {
            Spacer(Modifier.height(42.dp))
            Box(Modifier.arrive()) { BrandMark(88.dp) }
            Text("于额", Modifier.arrive(40).padding(top = 16.dp), fontSize = 32.sp, fontWeight = FontWeight.Medium)
            Text("YUNO QUOTA", Modifier.arrive(80).padding(top = 3.dp, bottom = 34.dp), fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            SmallTitle("后台权限")
        }
        Card(Modifier.fillMaxWidth()) {
            MenuRow("通知与常驻消息", if (allowed) "已允许" else "去开启", "额度预警和持续监控") {
                if (Build.VERSION.SDK_INT >= 33 && !allowed && !requested) {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else settings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
            }
            MenuRow("后台自启动", summary = "允许于额在后台启动") {
                val auto = Intent().setClassName("com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity")
                settings(if (Build.MANUFACTURER.equals("Xiaomi", true)) auto else info)
            }
            MenuRow("应用省电策略", if (exempt) "已豁免" else null, "建议设为「无限制」") {
                settings(if (Build.MANUFACTURER.equals("Xiaomi", true)) info
                    else Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        if (first) {
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(48.dp))
            PrimaryButton("进入于额", Modifier.fillMaxWidth().arrive(120), done)
            TextButton(text = "跳过", onClick = done, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).pressMotion())
        }
    }
}

@Composable
internal fun Preferences(
    activity: MainActivity, page: Page, d: Dashboard, open: (Route) -> Unit,
    update: ((Dashboard) -> Dashboard) -> Unit
) {
    fun go(to: Page) = open(Route(to))
    PageBody {
        when (page) {
            Page.SETTINGS -> {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 22.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    BrandMark(56.dp)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text("于额", fontSize = 22.sp, fontWeight = FontWeight.Medium)
                        Text("YUNO QUOTA  ·  ${BuildConfig.VERSION_NAME.substringBefore('-')}", fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text("作者  Yu_xiaohei", fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
                SmallTitle("监控")
                Card(Modifier.fillMaxWidth()) {
                    MenuRow("刷新与后台", "${d.minutes} 分钟") { go(Page.MONITOR) }
                    MenuRow("预警设置") { go(Page.ALERTS) }
                    MenuRow(Page.STATUS.title) { go(Page.STATUS) }
                }
                SmallTitle("本机")
                Card(Modifier.fillMaxWidth()) {
                    MenuRow("数据管理") { go(Page.DATA) }
                    ToggleRow("应用锁", d.lock, "桌面小组件和通知仍显示额度") { value ->
                        activity.authenticate { update { it.copy(lock = value) } }
                    }
                    MenuRow("检查更新", "v${BuildConfig.VERSION_NAME}") { go(Page.UPDATE) }
                }
            }
            Page.MONITOR -> {
                val restricted by Monitoring.backgroundRestricted.collectAsState()
                SmallTitle("刷新计划")
                Card(Modifier.fillMaxWidth()) {
                    MenuRow("刷新间隔", "${d.minutes} 分钟") { go(Page.INTERVAL) }
                    ToggleRow("持续监控", d.continuous, "开启后保持常驻通知，系统可能限制运行时长") {
                        activity.changeMode(true, it)
                    }
                }
                SmallTitle("系统")
                Card(Modifier.fillMaxWidth()) {
                    MenuRow("后台权限", summary = "自启动、省电策略、通知") { go(Page.ACCESS) }
                }
                Text(if (restricted) "系统未接受后台刷新任务，请检查后台权限。"
                    else "标准模式下，后台刷新间隔至少为 15 分钟，实际时间由系统调度。",
                    Modifier.padding(16.dp), fontSize = 13.sp,
                    color = if (restricted) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            Page.STATUS -> {
                SmallTitle("常驻内容")
                Card(Modifier.fillMaxWidth()) {
                    MenuRow("主监看", d.main?.title ?: "未设置") {
                        go(if (d.sources.isEmpty()) Page.ADD else Page.PRIMARY)
                    }
                    MenuRow("通知权限") { go(Page.ACCESS) }
                }
                SmallTitle("实时状态")
                Card(Modifier.fillMaxWidth()) {
                    ToggleRow("开启上岛", d.island, if (Build.VERSION.SDK_INT >= 36)
                        "持续监控时申请 Android 实时通知，未获提升时显示普通通知"
                    else "支持的小米设备使用超级岛，其他设备显示普通通知") {
                        activity.changeMode(false, it)
                    }
                    ToggleRow("跟随持续监控", d.follow) { value ->
                        update { it.copy(follow = value, island = if (value) it.continuous else it.island) }
                    }
                    if (Build.VERSION.SDK_INT >= 36) {
                        LivePermission(activity, d)
                        androidx.compose.animation.AnimatedVisibility(d.island && !d.continuous) {
                            MenuRow("持续监控", "未开启") { go(Page.MONITOR) }
                        }
                    }
                }
            }
            else -> Unit
        }
    }
}

@Composable
private fun LivePermission(activity: MainActivity, d: Dashboard) {
    if (Build.VERSION.SDK_INT < 36) return
    val manager = activity.getSystemService(NotificationManager::class.java) ?: return
    val state by produceState("检查中", d.island, d.continuous, d.main) {
        activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (d.island && d.continuous) delay(600)
            value = withContext(Dispatchers.IO) {
                when {
                    !manager.areNotificationsEnabled() || !activity.allowsLiveUpdates() -> "未允许"
                    !d.island || !d.continuous -> "已允许"
                    runCatching { manager.activeNotifications.any {
                        it.notification.flags and Notification.FLAG_PROMOTED_ONGOING != 0
                    } }.getOrDefault(false) -> "系统已提升"
                    else -> "暂未提升"
                }
            }
        }
    }
    MenuRow("系统实时通知", state) {
        fun launch(action: String) = activity.startActivity(Intent(action)
            .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
        runCatching { launch(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS) }
            .recoverCatching { launch(Settings.ACTION_APP_NOTIFICATION_SETTINGS) }
            .onFailure { activity.message("请在系统通知设置中查看于额的权限") }
    }
}

@Composable
internal fun ProviderList(page: Page, open: (Route) -> Unit) {
    fun form(adapter: Adapter) = open(Route(Page.FORM, adapter = adapter))
    fun site(platform: OfficialPlatform) = open(Route(Page.OFFICIAL_SITE, platform = platform))
    PageBody {
        when (page) {
            Page.ADD -> {
                SmallTitle("官方平台")
                Card(Modifier.fillMaxWidth().arrive()) {
                    MenuRow("国际服务商") { open(Route(Page.INTERNATIONAL)) }
                    MenuRow("中国服务商") { open(Route(Page.CHINA)) }
                }
                SmallTitle("第三方服务商")
                Card(Modifier.fillMaxWidth().arrive(45)) {
                    MenuRow("添加第三方服务商") { open(Route(Page.GATEWAY)) }
                    MenuRow("自定义接口查询") { form(Adapter.CUSTOM) }
                }
            }
            Page.INTERNATIONAL -> {
                SmallTitle("官方账户")
                Card(Modifier.fillMaxWidth()) {
                    MenuRow("ChatGPT", "Codex · 官网授权") { form(Adapter.CODEX_USAGE) }
                    MenuRow("Claude", "本机记录") { form(Adapter.CLAUDE_USAGE) }
                    MenuRow("Gemini", "本机记录 · AI Studio") { site(OfficialPlatform.GEMINI) }
                }
                SmallTitle("个人用量")
                Card(Modifier.fillMaxWidth().arrive(45)) {
                    MenuRow("GitHub Copilot", "本月已用") { form(Adapter.COPILOT) }
                }
            }
            Page.CHINA -> {
                SmallTitle("API 余额")
                Card(Modifier.fillMaxWidth()) {
                    MenuRow("DeepSeek", "账户余额") { form(Adapter.DEEPSEEK) }
                    MenuRow("Kimi", "可用余额") { form(Adapter.KIMI) }
                    MenuRow("雨云", "雨点余额") { form(Adapter.RAINYUN) }
                }
                SmallTitle("订阅与套餐")
                Card(Modifier.fillMaxWidth().arrive(45)) {
                    MenuRow("MiniMax", "5H · 7D") { form(Adapter.MINIMAX) }
                    MenuRow("智谱 GLM", "5H · 7D · MCP") { form(Adapter.GLM) }
                    MenuRow("小米 MiMo", "套餐管理") { site(OfficialPlatform.MIMO) }
                    MenuRow("豆包", "火山方舟") { site(OfficialPlatform.DOUBAO) }
                }
            }
            Page.GATEWAY -> {
                SmallTitle("查询方式")
                Card(Modifier.fillMaxWidth()) {
                    MenuRow("自动识别", "API Key") { form(Adapter.AUTO) }
                }
                SmallTitle("指定模板")
                Card(Modifier.fillMaxWidth().arrive(45)) {
                    MenuRow("New API", "账户余额 · 密钥额度") { open(Route(Page.NEW_API)) }
                    MenuRow("Sub2API", "API Key") { form(Adapter.SUB2) }
                }
            }
            Page.NEW_API -> {
                SmallTitle("查询范围")
                Card(Modifier.fillMaxWidth()) {
                    MenuRow("账户余额", summary = "用户访问令牌 + 用户 ID") { form(Adapter.NEW_API_USER) }
                    MenuRow("密钥额度", summary = "仅限设置了额度的 API Key") { form(Adapter.NEW_API) }
                }
            }
            else -> Unit
        }
    }
}

internal enum class OfficialPlatform(val label: String, val pages: List<Pair<String, String>>) {
    GEMINI("Gemini", listOf(
        "Gemini 账户" to "https://gemini.google.com/app",
        "API 速率限制" to "https://aistudio.google.com/rate-limit",
        "API 账单" to "https://aistudio.google.com/billing")),
    MIMO("小米 MiMo", listOf("套餐管理" to "https://mimo.mi.com/platform/token-plan",
        "开放平台" to "https://mimo.mi.com/platform")),
    DOUBAO("豆包", listOf("火山方舟控制台" to "https://console.volcengine.com/ark"))
}

@Composable
internal fun OfficialSite(activity: MainActivity, platform: OfficialPlatform, open: (Route) -> Unit) {
    fun visit(url: String) {
        val uri = Uri.parse(url)
        runCatching { CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(activity, uri) }
            .recoverCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { activity.message("无法打开网页，请检查默认浏览器") }
    }
    PageBody {
        if (platform == OfficialPlatform.GEMINI) {
            SmallTitle("订阅额度")
            Card(Modifier.fillMaxWidth()) {
                MenuRow("本机记录", "手动更新") { open(Route(Page.FORM, adapter = Adapter.GEMINI_USAGE)) }
            }
        }
        if (platform == OfficialPlatform.MIMO) {
            SmallTitle("自动同步")
            Card(Modifier.fillMaxWidth()) {
                MenuRow("账户余额", "普通 API Key") { open(Route(Page.FORM, adapter = Adapter.MIMO)) }
                MenuRow("Token Plan", "套餐专用 Key") { open(Route(Page.FORM, adapter = Adapter.MIMO_PLAN)) }
            }
        }
        if (platform == OfficialPlatform.DOUBAO) {
            SmallTitle("自动同步")
            Card(Modifier.fillMaxWidth()) {
                MenuRow("个人 Agent Plan", "5H · 1D · 7D · 月度") { open(Route(Page.FORM, adapter = Adapter.ARK)) }
            }
        }
        SmallTitle("登录官网查看")
        Card(Modifier.fillMaxWidth()) {
            for ((label, url) in platform.pages) MenuRow(label, Uri.parse(url).host) { visit(url) }
        }
        Text("登录由浏览器管理，网页额度不会自动同步。", Modifier.padding(16.dp),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
    }
}
