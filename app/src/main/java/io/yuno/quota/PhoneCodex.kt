package io.yuno.quota

import android.content.Context
import android.os.SystemClock
import android.system.Os
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class DevicePrompt(val url: String, val code: String)
internal fun keepPhoneLogin(locked: Boolean, rotating: Boolean) = locked || rotating
internal fun isOfficialDevicePage(url: String) = url == "https://auth.openai.com/codex/device"

// Keep the in-progress device flow across screen rotation and app lock. No saved state
// or navigation arguments contain a code, and leaving the form cancels the request.
internal class PhoneLogin : ViewModel() {
    var prompt by mutableStateOf<DevicePrompt?>(null)
        private set
    var pending by mutableStateOf<Source?>(null)
        private set
    var result by mutableStateOf<Source?>(null)
        private set
    var failure by mutableStateOf("")
        private set
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
        job = null
        prompt = null
        pending = null
        result = null
        failure = ""
    }

    fun start(context: Context, request: Source) {
        if (pending != null) return
        pending = request
        failure = ""
        job = viewModelScope.launch {
            var persisted = false
            try {
                val sample = runInterruptible(Dispatchers.IO) {
                    PhoneCodex.read(context, request) { code ->
                        if (pending?.rev == request.rev) prompt = code
                    }
                }
                ensureActive()
                val source = request.succeeded(sample.metrics, sample.at)
                withContext(Dispatchers.IO) {
                    ensureActive()
                    Store.add(context, source)
                    persisted = true
                    runCatching { History.record(context, source) }
                }
                result = source
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                if (pending?.rev == request.rev)
                    failure = (e as? QueryException)?.hint ?: "官网授权未完成，请检查网络后重试"
            } finally {
                if (pending?.rev == request.rev) {
                    prompt = null
                    pending = null
                    job = null
                }
                if (!persisted) withContext(Dispatchers.IO + NonCancellable) {
                    PhoneCodex.discard(context, request.rev)
                }
            }
        }
    }
}

internal object PhoneCodex {
    private val guard = Any()
    private val inUse = mutableSetOf<String>()
    private val deleting = mutableSetOf<String>()

    private fun home(context: Context, rev: String): File {
        require(UUID.fromString(rev).toString() == rev)
        return File(context.noBackupFilesDir, "codex/$rev")
    }

    fun discard(context: Context, rev: String) {
        synchronized(guard) {
            if (rev in inUse) deleting.add(rev)
            else runCatching { home(context, rev).deleteRecursively() }
        }
    }

    fun read(context: Context, source: Source, onPrompt: ((DevicePrompt) -> Unit)? = null): UsageSnapshot {
        require(source.phoneCodex)
        val dir = home(context, source.rev)
        synchronized(guard) {
            if (source.rev in inUse) throw QueryException(Issue.QUERY, "正在读取此账户")
            if (onPrompt == null && !dir.isDirectory) throw QueryException(Issue.AUTH, "请重新登录 ChatGPT")
            inUse.add(source.rev)
        }
        try {
            check(dir.isDirectory || dir.mkdirs())
            val native = File(context.applicationInfo.nativeLibraryDir)
            val executable = File(native, "libyuno_codex.so")
            if (!executable.canExecute()) throw QueryException(Issue.QUERY, "本机不支持此版本的 Codex 组件")
            // Android packages native libraries as lib*.so. Resolve the original SONAMEs
            // to the immutable installed libraries, including after APK path changes.
            val libraries = File(dir, "lib").apply { mkdirs() }
            for (name in listOf("crypto", "ssl")) {
                val lib = File(native, "libyuno_$name.so")
                val link = File(libraries, "lib$name.so.4")
                check(lib.isFile)
                if (runCatching { Os.readlink(link.path) }.getOrNull() != lib.path) {
                    link.delete()
                    Os.symlink(lib.path, link.path)
                }
            }
            val roots = systemRoots(context)
            val process = ProcessBuilder(executable.absolutePath, "app-server", "--listen", "stdio://",
                "-c", "analytics.enabled=false", "-c", "cli_auth_credentials_store=\"file\"")
                .directory(dir).redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
            process.environment().apply {
                put("HOME", dir.absolutePath)
                put("CODEX_HOME", dir.absolutePath)
                put("TMPDIR", context.cacheDir.absolutePath)
                put("CODEX_CA_CERTIFICATE", roots.absolutePath)
                put("SSL_CERT_FILE", roots.absolutePath)
                put("LD_LIBRARY_PATH", libraries.absolutePath)
            }
            return CodexPipe(process.start()).use { it.read(source.updated, onPrompt) }
        } finally {
            synchronized(guard) {
                inUse.remove(source.rev)
                if (deleting.remove(source.rev)) dir.deleteRecursively()
            }
        }
    }

    @Synchronized private fun systemRoots(context: Context): File {
        val file = File(context.cacheDir, "codex-system-roots.pem")
        if (file.length() > 0 && System.currentTimeMillis() - file.lastModified() in 0..3600000) return file
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trust.init(null as java.security.KeyStore?)
        val anchors = trust.trustManagers.filterIsInstance<X509TrustManager>().first().acceptedIssuers
        require(anchors.isNotEmpty())
        val temp = File.createTempFile("roots-", ".pem", context.cacheDir)
        try {
            temp.bufferedWriter().use { writer ->
                for (cert in anchors) {
                    writer.appendLine("-----BEGIN CERTIFICATE-----")
                    writer.appendLine(Base64.encodeToString(cert.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n"))
                    writer.appendLine("-----END CERTIFICATE-----")
                }
            }
            check(temp.renameTo(file))
        } finally {
            if (temp.exists()) temp.delete()
        }
        return file
    }
}

private class CodexPipe(private val process: Process) : Closeable {
    private val incoming = ArrayBlockingQueue<JSONObject>(64)
    private val output = process.outputStream.bufferedWriter()
    private val reader = thread(name = "quota-codex", isDaemon = true) {
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val msg = JSONObject(line)
                    if (msg.has("id") || msg.optString("method") == "account/login/completed") {
                        if (!incoming.offer(msg)) break
                    }
                }
            }
        } catch (_: Exception) { /* Closing the pipe unblocks the reader. */ }
        finally { incoming.offer(JSONObject()) }
    }

    private fun send(id: Int?, method: String, params: JSONObject? = null) {
        val request = JSONObject().put("method", method)
        if (id != null) request.put("id", id)
        if (params != null) request.put("params", params)
        output.write(request.toString())
        output.newLine()
        output.flush()
    }

    private fun next(deadline: Long): JSONObject {
        val msg = incoming.poll((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            ?: throw QueryException(Issue.QUERY, "等待 Codex 超时，请检查网络后重试")
        if (msg.length() == 0) throw QueryException(Issue.QUERY, "本机 Codex 组件已退出")
        return msg
    }

    private fun response(id: Int, hint: String): JSONObject {
        val deadline = SystemClock.elapsedRealtime() + 25_000
        while (true) {
            val msg = next(deadline)
            if (msg.optInt("id", -1) != id) continue
            return msg.optJSONObject("result") ?: throw QueryException(Issue.QUERY, hint)
        }
    }

    fun read(previous: Long, onPrompt: ((DevicePrompt) -> Unit)?): UsageSnapshot {
        send(1, "initialize", JSONObject().put("clientInfo", JSONObject()
            .put("name", "yuno_quota").put("version", BuildConfig.VERSION_NAME)))
        response(1, "本机 Codex 初始化失败")
        send(null, "initialized")
        if (onPrompt != null) {
            send(2, "account/login/start", JSONObject().put("type", "chatgptDeviceCode"))
            val login = response(2, "无法请求授权，请检查网络和 ChatGPT 设备代码登录设置")
            val url = login.getString("verificationUrl")
            val code = login.getString("userCode")
            require(isOfficialDevicePage(url) && code.matches(Regex("[A-Za-z0-9-]{4,32}")))
            onPrompt(DevicePrompt(url, code))
            val deadline = SystemClock.elapsedRealtime() + 10 * 60_000L
            while (true) {
                val msg = next(deadline)
                if (msg.optString("method") != "account/login/completed") continue
                val params = msg.getJSONObject("params")
                if (params.optString("loginId") != login.getString("loginId")) continue
                if (!params.optBoolean("success")) throw QueryException(Issue.AUTH, "授权未完成，请重新登录")
                break
            }
        }
        send(3, "account/read", JSONObject())
        val account = response(3, "账号读取失败，请重新登录").optJSONObject("account")
        if (account?.optString("type") != "chatgpt") throw QueryException(Issue.AUTH, "请在本机登录 ChatGPT")
        send(4, "account/rateLimits/read", JSONObject())
        val data = response(4, "未取得 Codex 额度，请检查网络和订阅状态")
        return parseUsage(Adapter.CODEX_USAGE, data.toString(), System.currentTimeMillis(), previous)
    }

    override fun close() {
        runCatching { output.close() }
        process.destroy()
        if (process.isAlive) process.destroyForcibly()
        reader.interrupt()
    }
}
