package io.yuno.quota

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import java.io.Serializable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*

internal enum class Page(val title: String) {
    HOME("于额"), DETAIL("账户详情"), HISTORY("用量历史"), ADD("添加服务商"),
    GATEWAY("添加第三方服务商"), FORM("查询配置"), SETTINGS("设置"), MONITOR("刷新与后台"),
    INTERVAL("刷新间隔"), ALERTS("预警设置"), STATUS("通知与悬浮岛"),
    ACCESS("后台权限"), DATA("数据管理"), KEYS("账户密钥"), PRIMARY("主监看"),
    INTERNATIONAL("国际服务商"), CHINA("中国服务商"), NEW_API("New API"),
    OFFICIAL_SITE("官方账户"), UPDATE("检查更新"), WELCOME("于额")
}

internal data class Route(
    val page: Page, val id: String = "", val adapter: Adapter = Adapter.AUTO,
    val addKey: Boolean = false, val platform: OfficialPlatform? = null
) : Serializable

@Composable
internal fun QuotaApp(activity: MainActivity, d: Dashboard, intent: Intent?, consume: () -> Unit) {
    val home = Route(Page.HOME)
    var stack by rememberSaveable { mutableStateOf(listOf(home)) }
    val route = stack.last()
    val source = d.sources.find { it.id == route.id }
    val busy by Monitoring.busy.collectAsState()
    fun back() { if (stack.size > 1) stack = stack.dropLast(1) }
    fun open(next: Route) { if (stack.last() != next) stack = stack + next }
    fun detail(id: String) { stack = listOf(home, Route(Page.DETAIL, id)) }
    fun update(transform: (Dashboard) -> Dashboard) {
        Store.change(activity, transform)
        Monitoring.schedule(activity)
    }
    fun save(settings: Dashboard) {
        // A background refresh may have completed while a settings dialog was open.
        update { now ->
            val original = d.sources.associateBy { it.id }
            val edits = settings.sources.associateBy { it.id }
            val merged = now.sources.map { live ->
                val before = original[live.id]
                val edited = edits[live.id]
                if (before == null || edited == null || live.rev != before.rev || before.limits == edited.limits)
                    live else live.copy(limits = edited.limits)
            } + settings.sources.filter { it.id !in original && now.sources.none { n -> n.id == it.id } }
            settings.copy(sources = merged, primary = if (settings.primary == d.primary) now.primary else settings.primary,
                continuous = now.continuous, island = if (d.island == settings.island) now.island else settings.island,
                lock = if (d.lock == settings.lock) now.lock else settings.lock)
        }
    }
    fun remove(target: Source) {
        stack = listOf(home)
        val context = activity.applicationContext
        activity.lifecycleScope.launch {
            val error = withContext(Dispatchers.IO + NonCancellable) {
                val removed = runCatching {
                    Store.change(context) { state ->
                        check(state.sources.any { it.rev == target.rev && it.id == target.id })
                        val rest = state.sources.filterNot { it.id == target.id }
                        val next = rest.firstOrNull { it.groupId == target.groupId && it.active }
                            ?: rest.firstOrNull { it.active } ?: rest.firstOrNull { it.groupId == target.groupId }
                        state.copy(sources = rest,
                            primary = if (state.main?.id == target.id) next?.id.orEmpty() else state.primary)
                    }
                }
                if (removed.isFailure) return@withContext "密钥移除未完成，请检查存储空间后重试"
                Monitoring.schedule(context)
                Alerts.clear(context, target.id)
                if (runCatching { History.delete(context, target.id) }.isFailure) "密钥已移除，历史清理失败" else null
            }
            if (error != null) activity.message(error)
        }
    }
    LaunchedEffect(intent, d.onboarded) {
        if (intent == null || !d.onboarded) return@LaunchedEffect
        val id = intent.getStringExtra("source")
        if (id != null && d.sources.any { it.id == id }) detail(id)
        when (intent.getStringExtra("action")) {
            "refresh" -> if (d.sources.any { it.active }) Monitoring.refresh(activity) else open(Route(Page.ADD))
            "switch" -> open(Route(if (d.sources.isEmpty()) Page.ADD else Page.PRIMARY))
            "monitor" -> activity.changeMode(true, !d.continuous)
            "island" -> activity.changeMode(false, !d.island)
        }
        consume()
    }
    LaunchedEffect(route.id, source == null) { if (route.id.isNotBlank() && source == null) stack = listOf(home) }
    SideEffect { activity.secure(d.lock) }
    BackHandler(enabled = stack.size > 1, onBack = ::back)
    RouteTransition(if (d.onboarded) stack else listOf(Route(Page.WELCOME))) { visible ->
        if (visible.page == Page.WELCOME) {
            AccessScreen(activity, first = true) { Store.change(activity) { it.copy(onboarded = true) } }
        } else {
            QuotaPage(activity, visible, d, busy, ::back, ::open, ::update, ::save, ::detail, ::remove)
        }
    }
}

@Composable
private fun QuotaPage(
    activity: MainActivity, route: Route, d: Dashboard, busy: Boolean, back: () -> Unit,
    open: (Route) -> Unit, update: ((Dashboard) -> Dashboard) -> Unit, save: (Dashboard) -> Unit,
    detail: (String) -> Unit, remove: (Source) -> Unit
) {
    val source = d.sources.find { it.id == route.id }
    if (route.id.isNotEmpty() && source == null) return
    val isHome = route.page == Page.HOME
    val behavior = if (isHome) MiuixScrollBehavior() else null
    val adapter = source?.adapter ?: route.adapter
    var template by rememberSaveable(route, adapter) { mutableStateOf(adapter) }
    val title = when (route.page) {
        Page.FORM -> when {
            route.addKey -> "添加密钥"
            source != null -> "重新配置"
            else -> template.label
        }
        Page.ALERTS -> if (source != null) "独立预警" else route.page.title
        Page.OFFICIAL_SITE -> route.platform!!.label
        else -> route.page.title
    }
    Scaffold(
        modifier = if (behavior != null) Modifier.nestedScroll(behavior.nestedScrollConnection) else Modifier,
        topBar = {
            TopAppBar(title = title, expandable = isHome, scrollBehavior = behavior,
                navigationIcon = {
                    if (!isHome) AppIcon(Icons.AutoMirrored.Filled.ArrowBack, "返回", action = back)
                },
                actions = {
                    if (isHome) {
                        IconButton(onClick = { open(Route(Page.SETTINGS)) },
                            modifier = Modifier.padding(end = 14.dp).size(48.dp).pressMotion().quotaGlass()) {
                            Icon(Icons.Filled.Settings, "设置", Modifier.size(24.dp))
                        }
                    } else if (route.page == Page.DETAIL && source?.active == true) {
                        AppIcon(Icons.Filled.Refresh, "刷新", !busy) { Monitoring.refresh(activity, source.id) }
                    }
                }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            key(route) {
                when (route.page) {
                    Page.HOME -> OverviewGlass(busy, d.sources.any { it.active }, d.sources.maxOfOrNull { it.updated } ?: 0L,
                        { Monitoring.refresh(activity) }, open) {
                        PullToRefresh(isRefreshing = busy, topAppBarScrollBehavior = behavior,
                            onRefresh = { Monitoring.refresh(activity) }) {
                            Overview(d, open, update)
                        }
                    }
                    Page.DETAIL -> source?.let { Detail(d, it, busy, open, update) { remove(it) } }
                    Page.HISTORY -> source?.let { HistoryScreen(it) }
                    Page.KEYS -> source?.let { KeyList(d, it, detail, open) }
                    Page.PRIMARY -> PrimaryList(d) { id ->
                        update { it.copy(primary = id) }
                        back()
                    }
                    Page.ADD, Page.GATEWAY, Page.INTERNATIONAL, Page.CHINA, Page.NEW_API ->
                        ProviderList(route.page, open)
                    Page.OFFICIAL_SITE -> OfficialSite(activity, route.platform!!, open)
                    Page.FORM -> {
                        DisposableEffect(activity) {
                            activity.protectForm(true)
                            onDispose { activity.protectForm(false) }
                        }
                        ProviderForm(activity, adapter, source, route.addKey, template, { template = it }) {
                            Alerts.process(activity, Store.snapshot(activity), mapOf(it.id to null))
                            Monitoring.schedule(activity)
                            detail(it.id)
                        }
                    }
                    Page.SETTINGS, Page.MONITOR, Page.STATUS -> Preferences(activity, route.page, d, open, update)
                    Page.UPDATE -> UpdateScreen(activity)
                    Page.ACCESS -> AccessScreen(activity, false, back)
                    Page.INTERVAL -> IntervalSettings(d, save)
                    Page.ALERTS -> AlertSettings(d, source, save)
                    Page.DATA -> DataSettings(d, save)
                    Page.WELCOME -> Unit
                }
            }
        }
    }
}

@Composable
internal fun AppIcon(vector: ImageVector, label: String, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.size(48.dp).pressMotion(enabled)) {
        Icon(imageVector = vector, contentDescription = label,
            modifier = Modifier.size(25.dp).alpha(if (enabled) 1f else .35f))
    }
}
