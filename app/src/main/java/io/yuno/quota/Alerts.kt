package io.yuno.quota

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle

private const val HOUR = "io.yuno.quota.MUTE_HOUR"
private const val TODAY = "io.yuno.quota.MUTE_TODAY"

class SnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val group = intent.data?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: return
        when (intent.action) {
            HOUR -> Alerts.mute(context, group, today = false)
            TODAY -> Alerts.mute(context, group, today = true)
        }
    }
}

object Alerts {
    private const val LOW = "quota.low"
    private const val ISSUES = "quota.issues"
    private const val LOW_ID = 1101
    private const val ISSUE_ID = 1102
    private const val OFFLINE_ID = 1103
    private const val GROUP = "io.yuno.quota.group"
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    private fun update(
        context: Context,
        lowAllowed: Boolean = true,
        issuesAllowed: Boolean = true,
        work: (AlertPolicy) -> Unit
    ) {
        val prefs = context.getSharedPreferences("alert_state", Context.MODE_PRIVATE)
        val saved = prefs.all
        val state = saved.mapValues { it.value as Long }.toMutableMap()
        work(AlertPolicy(state, System.currentTimeMillis(), lowAllowed, issuesAllowed))
        if (saved == state) return
        val editor = prefs.edit()
        (saved.keys - state.keys).forEach { editor.remove(it) }
        state.forEach { (key, value) -> if (saved[key] != value) editor.putLong(key, value) }
        editor.apply()
    }

    @Synchronized
    fun process(context: Context, dashboard: Dashboard, results: Map<String, Issue?>) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val attempted = dashboard.sources.filter { it.id in results }
        manager.createNotificationChannels(listOf(
            NotificationChannel(LOW, "余额和额度预警", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(ISSUES, "查询异常", NotificationManager.IMPORTANCE_DEFAULT)
        ))
        val allowed = manager.areNotificationsEnabled()
        fun enabled(channel: String) = allowed &&
            manager.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE

        try {
            update(context, enabled(LOW), enabled(ISSUES)) { policy ->
                val networkEnabled = Issue.NETWORK in dashboard.enabledIssues && dashboard.sources.isNotEmpty()
                val attemptedIssues = attempted.map { results[it.id] }
                if (policy.offline(attemptedIssues, dashboard.offlineMinutes, networkEnabled)) {
                    val source = attempted.first()
                    val alert = notification(context, source, ISSUES, "手机网络不可用", "余额和额度暂时无法更新")
                    manager.notify(OFFLINE_ID, alert.build())
                } else if (!networkEnabled || attemptedIssues.any { it != Issue.NETWORK }) {
                    manager.cancel(OFFLINE_ID)
                }
                for (source in attempted) {
                    val id = source.id
                    val issue = results[id]
                    val label = listOf(source.name, source.account).filter { it.isNotBlank() }.joinToString(" · ")
                    if (policy.issue(id, issue, dashboard.enabledIssues, dashboard.failures)) {
                        val message = when (issue) {
                            Issue.AUTH -> "请检查查询凭据或访问权限"
                            Issue.ACCOUNT -> "服务商报告账户异常，请检查账户状态"
                            Issue.SERVICE -> "服务商连续返回异常，暂时无法更新"
                            Issue.QUERY -> "连续查询失败，请检查查询设置"
                            Issue.NETWORK, null -> continue
                        }
                        val alert = notification(context, source, ISSUES, "$label · 查询异常", message)
                        manager.notify(id, ISSUE_ID, alert.build())
                    } else if (!policy.hasIssue(id)) {
                        manager.cancel(id, ISSUE_ID)
                    }
                    // A failed refresh may still carry the last good balance.
                    if (issue != null) continue
                    val due = policy.low(
                        id, source.groupId, source.metrics, dashboard.resolvedLimits(source, AlertScope.ACCOUNT),
                        source.limits, dashboard.repeatMinutes
                    )
                    if (due.isNotEmpty()) {
                        val message = due.joinToString("，") { "${it.name} ${it.display()}" }
                        val alert = notification(context, source, LOW, "$label · 低于预警值", message)
                            .addExtras(Bundle().apply { putString(GROUP, source.groupId) })
                            .addAction(action(context, source.groupId, HOUR, "1 小时内不再提醒"))
                            .addAction(action(context, source.groupId, TODAY, "今日不再提醒"))
                        manager.notify(id, LOW_ID, alert.build())
                    } else if (!policy.hasLow(id)) {
                        manager.cancel(id, LOW_ID)
                    }
                }
            }
        } catch (_: SecurityException) {
            // Notification access changed mid-refresh. Do not mark undelivered alerts as sent.
        }
    }

    private fun notification(
        context: Context, source: Source, channel: String, title: String, text: String
    ): Notification.Builder {
        val intent = Intent(context, MainActivity::class.java)
            .setAction("${context.packageName}.alert.${source.id}")
            .putExtra("source", source.id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_status)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(context, 0, intent, FLAGS))
            .setAutoCancel(true)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
    }

    private fun action(context: Context, group: String, action: String, label: String): Notification.Action {
        val intent = Intent(context, SnoozeReceiver::class.java)
            .setAction(action)
            .setData(Uri.fromParts("quota", group, null))
        return Notification.Action.Builder(null, label, PendingIntent.getBroadcast(context, 0, intent, FLAGS)).build()
    }

    @Synchronized
    internal fun mute(context: Context, group: String, today: Boolean) {
        update(context) { it.mute(group, today) }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.activeNotifications.filter {
            it.id == LOW_ID && it.notification.extras.getString(GROUP) == group
        }.forEach { manager.cancel(it.tag, it.id) }
    }

    @Synchronized
    fun clear(context: Context, id: String) {
        update(context) { it.clear(id) }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(id, LOW_ID)
        manager.cancel(id, ISSUE_ID)
    }
}
