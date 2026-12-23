package io.yuno.quota

import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun UpdateScreen(activity: MainActivity) {
    var check by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(true) }
    var progress by remember { mutableIntStateOf(-1) }
    var latest by remember { mutableStateOf<Release?>(null) }
    var apk by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val version = BuildConfig.VERSION_NAME
    val release = latest
    val available = release?.newerThan(version) == true
    val busy = checking || progress >= 0
    LaunchedEffect(check) {
        checking = true
        latest = null
        error = null
        apk = null
        try {
            latest = withContext(Dispatchers.IO) { GitHubUpdate.latest() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "暂时无法获取正式版，请检查网络或稍后重试"
        } finally {
            checking = false
        }
    }
    fun download(item: Release) {
        if (busy) return
        error = null
        progress = 0
        scope.launch {
            try {
                apk = withContext(Dispatchers.IO) {
                    GitHubUpdate.download(activity.applicationContext, item) { progress = it }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                error = "安装包校验失败，已停止安装。请重新检查版本"
            } catch (_: Exception) {
                error = "下载未完成，请检查网络和可用空间后重试"
            } finally {
                progress = -1
            }
        }
    }
    fun install(file: File) {
        error = null
        if (!file.isFile) {
            apk = null
            error = "安装包已被清理，请重新下载"
            return
        }
        try {
            if (!activity.packageManager.canRequestPackageInstalls()) {
                error = "请允许于额安装应用，返回后再点安装"
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${activity.packageName}".toUri()))
            } else {
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", file)
                activity.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        } catch (_: Exception) {
            error = "无法打开系统安装器，请前往 GitHub 发布页下载"
        }
    }
    PageBody {
        Column(Modifier.fillMaxWidth().padding(vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BrandMark(68.dp)
            Text("于额  v$version", fontSize = 20.sp)
            val state = when {
                checking -> "正在检查更新…"
                progress == 100 -> "正在校验安装包…"
                progress >= 0 -> "正在下载  $progress%"
                apk != null -> "安装包已校验"
                release == null -> "检查未完成"
                available -> "发现新版本  v${release.version}"
                else -> "已是最新版本"
            }
            Text(state, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                fontSize = 16.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Card(Modifier.fillMaxWidth()) {
            MenuRow("GitHub 发布页", release?.let { "v${it.version}" }) {
                runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, "$RELEASES/latest".toUri())) }
                    .onFailure { error = "找不到可用的浏览器" }
            }
        }
        error?.let {
            Text(it, Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = MiuixTheme.colorScheme.error, fontSize = 14.sp)
        }
        if (release != null && (available || version == release.version)) {
            val size = Formatter.formatShortFileSize(activity, release.size)
            val file = apk
            TextButton(text = when {
                progress >= 0 -> "下载中  $progress%"
                file != null -> "安装 v${release.version}"
                available -> "下载更新  ·  $size"
                else -> "下载当前版本  ·  $size"
            }, modifier = Modifier.fillMaxWidth().padding(top = 18.dp).heightIn(min = 48.dp).pressMotion(!busy),
                colors = ButtonDefaults.textButtonColorsPrimary(), enabled = !busy,
                onClick = { if (file == null) download(release) else install(file) })
        }
        TextButton(text = if (checking) "检查中…" else "重新检查", enabled = !busy,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp).pressMotion(!busy),
            onClick = { check++ })
    }
}
