package io.yuno.quota

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.database.sqlite.SQLiteException
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val JOB_ID = 2101
private const val SERVICE_ID = 2102
private const val STATUS_ID = 2103
private const val CHANNEL = "quota.status"
private const val STOP = "io.yuno.quota.STOP_MONITOR"

private data class Reading(
    val rev: String,
    val values: List<Metric> = emptyList(),
    val issue: Issue? = null,
    val hint: String = "",
    val time: Long = System.currentTimeMillis()
)

// Apply a response to the latest selection and settings, never to an edited or deleted key.
private fun Dashboard.merge(readings: Map<String, Reading>, accepted: MutableMap<String, Issue?>): Dashboard {
    return copy(sources = sources.map { source ->
        val result = readings[source.id]
        if (!source.active || result == null || source.rev != result.rev) return@map source
        accepted[source.id] = result.issue
        if (result.issue == null) source.succeeded(result.values, result.time)
        else if (source.adapter.isSubscription) {
            val valid = source.metrics.filter { it.resetAt == null || it.resetAt > result.time }
            source.succeeded(valid, source.updated).copy(error = result.hint)
        } else source.copy(error = result.hint)
    })
}

private fun Dashboard.standard() = copy(continuous = false, island = island && !follow)

private fun Dashboard.period(minimum: Long) = (minutes.coerceIn(1, 120) * 60_000L).coerceAtLeast(minimum)

private fun Source.configured(context: Context) = active && base.isNotBlank() && Store.hasSecret(context, this)

private fun Context.online(): Boolean {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return false
    val network = manager.activeNetwork ?: return false
    return manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

private fun query(context: Context, source: Source, online: Boolean): Reading? {
    if (!online) return Reading(source.rev, issue = Issue.NETWORK, hint = "手机网络不可用")
    if (source.phoneCodex) {
        return try {
            val sample = PhoneCodex.read(context, source)
            Reading(source.rev, sample.metrics, time = sample.at)
        } catch (e: QueryException) {
            Reading(source.rev, issue = e.issue, hint = e.hint)
        } catch (e: InterruptedException) {
            throw e
        } catch (_: Exception) {
            Reading(source.rev, issue = Issue.QUERY, hint = "无法读取本机 Codex 额度，请重试")
        }
    }
    val secret = try {
        Store.secret(context, source)
    } catch (_: Exception) {
        return Reading(source.rev, issue = Issue.QUERY, hint = "无法读取本机凭据，请重新配置")
    }
    if (secret.isNullOrBlank()) return null
    return try {
        Reading(source.rev, QuotaClient.query(source, secret))
    } catch (e: QueryException) {
        if (e.issue == Issue.NETWORK && context.online()) {
            Reading(source.rev, issue = Issue.QUERY, hint = "无法连接服务地址")
        } else {
            Reading(source.rev, issue = e.issue, hint = e.hint)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Reading(source.rev, issue = Issue.QUERY, hint = "无法解析查询结果，请检查服务配置")
    }
}

object Monitoring {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val requests = Dispatchers.IO.limitedParallelism(3)
    // Each background Codex query launches a native process. Avoid overlapping those processes.
    private val codexRequests = requests.limitedParallelism(1)
    private val refreshing = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = refreshing.asStateFlow()
    private val restricted = MutableStateFlow(false)
    val backgroundRestricted = restricted.asStateFlow()

    // Only the main thread changes these flags. A persisted setting cannot start a service at boot.
    internal var running = false
        private set
    private var starting = false

    fun schedule(context: Context, userInitiated: Boolean = false) {
        val app = context.applicationContext
        scope.launch {
            var data = Store.snapshot(app)
            val ready = data.sources.any { it.configured(app) }
            val scheduler = app.getSystemService(JobScheduler::class.java)
            val period = data.period(JobInfo.getMinPeriodMillis())
            restricted.value = try {
                when {
                    !ready -> {
                        scheduler?.cancel(JOB_ID)
                        false
                    }
                    scheduler == null -> true
                    scheduler.getPendingJob(JOB_ID)?.intervalMillis == period -> false
                    else -> {
                        // Offline detection also needs a tick when no network is available.
                        val job = JobInfo.Builder(JOB_ID, ComponentName(app, RefreshJob::class.java))
                            .setPeriodic(period).setPersisted(true).build()
                        scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS
                    }
                }
            } catch (_: RuntimeException) {
                ready
            }
            val intent = Intent(app, MonitorService::class.java)
            if (ready && userInitiated && data.continuous && !running && !starting) {
                starting = try {
                    app.startForegroundService(intent) != null
                } catch (_: IllegalStateException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            }
            if (data.continuous && (!ready || (!running && !starting))) {
                data = Store.change(app) { it.standard() }
            }
            if (!data.continuous && (running || starting)) {
                starting = false
                app.stopService(intent)
            }
            publish(app, data)
            QuotaWidgets.update(app)
        }
    }

    internal fun started(context: Context) {
        starting = false
        running = true
        context.getSystemService(NotificationManager::class.java)?.cancel(STATUS_ID)
    }

    internal fun stopped(context: Context) {
        starting = false
        running = false
        val data = Store.change(context) { if (it.continuous) it.standard() else it }
        scope.launch { publish(context.applicationContext, data) }
        QuotaWidgets.update(context)
    }

    fun refresh(context: Context, id: String? = null) {
        val app = context.applicationContext
        scope.launch { tick(app, id) }
    }

    internal suspend fun tick(context: Context, id: String? = null) {
        if (!refreshing.compareAndSet(false, true)) return
        try {
            withContext(Dispatchers.IO) {
                val targets = Store.snapshot(context).sources.filter {
                    (id == null || it.id == id) && it.configured(context)
                }
                if (targets.isEmpty()) return@withContext
                val online = context.online()
                val readings = targets.map { source ->
                    async(if (source.phoneCodex) codexRequests else requests) {
                        runInterruptible { query(context, source, online) }?.let { source.id to it }
                    }
                }.awaitAll().filterNotNull().toMap()
                currentCoroutineContext().ensureActive()
                val accepted = mutableMapOf<String, Issue?>()
                val data = Store.change(context) { it.merge(readings, accepted) }
                if (accepted.isEmpty()) return@withContext
                Alerts.process(context, data, accepted)
                QuotaWidgets.update(context)
                try {
                    for (source in data.sources) {
                        if (source.id in accepted && accepted[source.id] == null) History.record(context, source)
                    }
                    if (data.rawDays >= 0) History.compact(context, data.rawDays, data.hourDays, data.dayDays)
                } catch (_: SQLiteException) {
                    // Local storage pressure must not turn a successful upstream balance into a failure.
                }
            }
            publish(context, Store.snapshot(context))
        } finally {
            refreshing.value = false
        }
    }

    private suspend fun publish(context: Context, data: Dashboard) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val service = running && data.continuous
        val standalone = !service && data.island && data.main?.configured(context) == true
        if (!standalone) manager.cancel(STATUS_ID)
        if ((!service && !standalone) || !manager.areNotificationsEnabled()) return
        val hyper = Build.VERSION.SDK_INT < 36 && data.freshStatus(System.currentTimeMillis()) && withContext(Dispatchers.IO) {
            context.canShowHyperIsland()
        }
        if (data != Store.snapshot(context) || service != (running && data.continuous)) return
        try {
            val id = if (service) SERVICE_ID else STATUS_ID
            try {
                manager.notify(id, status(context, data, service, hyper))
            } catch (_: RuntimeException) {
                manager.notify(id, status(context, data.copy(island = false), service))
            }
        } catch (_: SecurityException) {
            // The user can revoke POST_NOTIFICATIONS between checking and posting.
        }
    }
}

private fun Source.readingLabel(): String {
    val metric = current
    return when {
        error.isNotBlank() -> "更新失败"
        metric == null -> "等待更新"
        !metric.monitorable -> "${metric.name} ${metric.display()}"
        metric.unit == "%" -> "${metric.name} 剩余${metric.display()}"
        else -> "剩余 ${metric.display()}"
    }
}

private fun Source.line(zone: ZoneId): String {
    val time = if (updated > 0 && error.isBlank()) {
        " | " + DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(Instant.ofEpochMilli(updated))
    } else ""
    return "$name | ${readingLabel()}$time"
}

private fun Source.detail(context: Context, zone: ZoneId): CharSequence {
    val date = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(zone)
    val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val ink = if (night) 0xFFF4F6FA.toInt() else 0xFF171A20.toInt()
    val text = SpannableStringBuilder()
    fun line(label: String, suffix: String = "", bold: Boolean = true) {
        if (text.isNotEmpty()) text.append('\n')
        val start = text.length
        text.append(label)
        if (bold) text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.append(suffix)
        text.setSpan(ForegroundColorSpan(ink), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    if (error.isNotBlank()) line(error)
    for (m in metrics.filter { it.monitorable || it == current }.sortedByDescending { it == current }) {
        val total = m.total?.takeIf { it > 0 && m.unit != "%" }?.let { " / ${m.copy(value = it).display()}" }.orEmpty()
        val reset = m.resetAt?.let { " · ${date.format(Instant.ofEpochMilli(it))} 重置" }.orEmpty()
        line("${m.name} ${m.display()}$total", reset)
    }
    if (updated > 0) line("上次更新 ${date.format(Instant.ofEpochMilli(updated))}", bold = false)
    return text
}

internal fun status(context: Context, data: Dashboard, service: Boolean, hyper: Boolean = false): Notification {
    context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
        NotificationChannel(CHANNEL, "监看状态", NotificationManager.IMPORTANCE_LOW)
    )
    val main = data.main?.takeIf { it.configured(context) }
    val zone = ZoneId.systemDefault()
    val metric = main?.current?.takeIf { main.error.isBlank() }
    val open = Intent(context, MainActivity::class.java)
        .setAction("${context.packageName}.status")
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    if (main != null) open.putExtra("source", main.id)
    val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    val alert = Notification.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_status)
        .setCategory(Notification.CATEGORY_STATUS)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(context, 0, open, flags))
        .setShowWhen(false)
        .setContentTitle(main?.line(zone) ?: "于额 · 连续监控")
    if (Build.VERSION.SDK_INT >= 31 && service) {
        alert.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }
    if (main != null) {
        val details = main.detail(context, zone)
        // Keep the main reading in the system title even on skins that strip body spans.
        val heading = "${main.readingLabel()} · ${main.title}"
        alert.setColorized(false).setStyle(Notification.BigTextStyle().setBigContentTitle(heading).bigText(details))
        if (metric != null && data.island) alert.applyLiveStatus(context, data, service, hyper, heading,
            metric.islandText(), details.toString().replace("\n", " · "))
    }
    if (service) {
        val stop = Intent(context, MonitorService::class.java).setAction(STOP)
        alert.addAction(Notification.Action.Builder(
            null, "停止连续监控", PendingIntent.getService(context, 0, stop, flags)
        ).build())
    }
    return alert.build()
}

class RefreshJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (Monitoring.running) return false
        work = scope.launch {
            try {
                if (Store.snapshot(this@RefreshJob).continuous) Monitoring.schedule(this@RefreshJob)
                Monitoring.tick(applicationContext)
            } finally {
                if (isActive) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

class MonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Monitoring.running) Monitoring.schedule(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val data = Store.snapshot(this)
        if (intent == null || intent.action == STOP || !data.continuous || data.sources.none { it.configured(this) }) {
            return finish()
        }
        val notification = status(this, data, service = true)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(SERVICE_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(SERVICE_ID, notification)
            }
        } catch (_: IllegalStateException) {
            return finish()
        } catch (_: SecurityException) {
            return finish()
        }
        Monitoring.started(this)
        if (data.island) Monitoring.schedule(this)
        if (loop?.isActive != true) loop = scope.launch {
            while (isActive) {
                val current = Store.snapshot(applicationContext)
                if (!current.continuous || current.sources.none { it.configured(applicationContext) }) break
                Monitoring.tick(applicationContext)
                withTimeoutOrNull(current.period(0L)) {
                    Store.state.first { it?.minutes != current.minutes || !it.continuous }
                }
            }
            finish()
        }
        return START_NOT_STICKY
    }

    private fun finish(): Int {
        loop?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Stop immediately; do not wait for I/O or restart the foreground service.
        finish()
    }

    override fun onDestroy() {
        scope.cancel()
        Monitoring.stopped(applicationContext)
        super.onDestroy()
    }
}
