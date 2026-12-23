package io.yuno.quota

import java.time.Instant
import java.time.ZoneId

internal enum class AlertScope(val title: String, val parent: String) {
    KEY("密钥", "账户"), ACCOUNT("账户", "服务商"), PROVIDER("服务商", "全局")
}

private val Source.providerScope get() = "provider:" + base.trim().removeSuffix("/").removeSuffix("/v1")
private val Source.accountScope get() = "account:$groupId"

internal fun Dashboard.localLimits(source: Source, scope: AlertScope) = when (scope) {
    AlertScope.PROVIDER -> scopedLimits[source.providerScope].orEmpty()
    AlertScope.ACCOUNT -> scopedLimits[source.accountScope].orEmpty()
    AlertScope.KEY -> source.limits
}

internal fun Dashboard.resolvedLimits(source: Source, scope: AlertScope = AlertScope.KEY): Map<String, Double> {
    val provider = limits + localLimits(source, AlertScope.PROVIDER)
    if (scope == AlertScope.PROVIDER) return provider
    val account = provider + localLimits(source, AlertScope.ACCOUNT)
    return if (scope == AlertScope.ACCOUNT) account else account + source.limits
}

internal fun Dashboard.setLimit(source: Source, scope: AlertScope, unit: String, value: Double?): Dashboard {
    fun updated(values: Map<String, Double>) = if (value == null) values - unit else values + (unit to value)
    if (scope == AlertScope.KEY) return copy(sources = sources.map {
        if (it.id == source.id) it.copy(limits = updated(it.limits)) else it
    })
    val id = if (scope == AlertScope.PROVIDER) source.providerScope else source.accountScope
    val next = updated(scopedLimits[id].orEmpty())
    return copy(scopedLimits = if (next.isEmpty()) scopedLimits - id else scopedLimits + (id to next))
}

internal fun Dashboard.pruneLimits(): Dashboard {
    if (scopedLimits.isEmpty()) return this
    val live = sources.flatMap { listOf(it.providerScope, it.accountScope) }.toSet()
    return copy(scopedLimits = scopedLimits.filterKeys { it in live })
}

internal class AlertPolicy(
    private val history: MutableMap<String, Long>,
    private val now: Long,
    private val lowAllowed: Boolean = true,
    private val issuesAllowed: Boolean = true
) {
    init {
        history.entries.removeAll { it.key.startsWith("mute:") && it.value <= now }
    }

    private fun source(id: String) = "source:${id.length}:$id:"

    fun low(
        id: String,
        group: String,
        metrics: List<Metric>,
        defaults: Map<String, Double>,
        overrides: Map<String, Double>,
        repeatMinutes: Int
    ): List<Metric> {
        val prefix = source(id) + "low:"
        val below = metrics.filter { metric ->
            val threshold = overrides[metric.unit] ?: defaults[metric.unit] ?: return@filter false
            metric.monitorable && metric.value.isFinite() && threshold.isFinite() &&
                threshold >= 0 && metric.value < threshold
        }.associateBy { "$prefix${it.unit.length}:${it.unit}:${it.name}" }
        history.keys.removeAll { it.startsWith(prefix) && it !in below }
        if (!lowAllowed || "mute:$group" in history) return emptyList()

        val due = below.filterKeys { key ->
            val last = history[key]
            last == null || (repeatMinutes > 0 && now - last >= repeatMinutes * 60_000L)
        }
        due.keys.forEach { history[it] = now }
        return due.values.toList()
    }

    fun mute(group: String, today: Boolean, zone: ZoneId = ZoneId.systemDefault()) {
        history["mute:$group"] = if (today) {
            Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1)
                .atStartOfDay(zone).toInstant().toEpochMilli()
        } else {
            now + 3_600_000L
        }
    }

    fun issue(id: String, issue: Issue?, enabled: Set<Issue>, failures: Int): Boolean {
        val prefix = source(id) + "issue:"
        val key = issue?.takeIf { it != Issue.NETWORK && it in enabled }?.let { prefix + it.name }
        history.keys.removeAll { it.startsWith(prefix) && it != key }
        if (key == null) return false

        // A negative count marks a delivered incident until a success or a different error.
        val count = history[key] ?: 0L
        if (count < 0) return false
        val needed = if (issue == Issue.SERVICE || issue == Issue.QUERY) failures else 1
        val due = issuesAllowed && count + 1 >= needed
        history[key] = if (due) -1L else count + 1
        return due
    }

    fun offline(results: Collection<Issue?>, minutes: Int, enabled: Boolean): Boolean {
        if (!enabled || results.any { it != Issue.NETWORK }) {
            history.remove("offline")
            return false
        }
        if (results.isEmpty()) return false
        val since = history.getOrPut("offline") { now }
        if (since < 0 || !issuesAllowed || now - since < minutes * 60_000L) return false
        history["offline"] = -1L
        return true
    }

    fun clear(id: String) {
        val prefix = source(id)
        history.keys.removeAll { it.startsWith(prefix) }
    }

    fun hasLow(id: String): Boolean {
        val prefix = source(id) + "low:"
        return history.keys.any { it.startsWith(prefix) }
    }

    fun hasIssue(id: String): Boolean {
        val prefix = source(id) + "issue:"
        return history.any { (key, count) -> count < 0 && key.startsWith(prefix) }
    }
}
