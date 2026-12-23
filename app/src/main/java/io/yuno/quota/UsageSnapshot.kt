package io.yuno.quota

import org.json.JSONException
import org.json.JSONObject

internal data class UsageSnapshot(val at: Long, val metrics: List<Metric>)

internal fun parseUsage(adapter: Adapter, raw: String, now: Long, previous: Long = 0L): UsageSnapshot {
    fun invalid(): Nothing = throw QueryException(Issue.QUERY, "未取得有效的 ${adapter.label} 额度")
    fun JSONObject.number(field: String) = (opt(field) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: invalid()
    fun JSONObject.epoch(field: String): Long {
        val seconds = number(field)
        if (seconds !in 1.0..253402300799.0 || seconds % 1 != 0.0) invalid()
        return seconds.toLong() * 1000
    }
    val root = try { JSONObject(raw) } catch (_: JSONException) { invalid() }
    val codex = adapter == Adapter.CODEX_USAGE
    if (!codex && adapter != Adapter.CLAUDE_USAGE) invalid()
    val at = if (codex && !root.has("capturedAt")) now else root.epoch("capturedAt")
    if (at > now + 60_000 || at < previous) throw QueryException(Issue.QUERY, "采样时间异常，请检查手机时间")
    val data = if (codex) root.optJSONObject("rateLimitsByLimitId")?.optJSONObject("codex")
        ?: root.optJSONObject("rateLimits") ?: invalid() else root.optJSONObject("rate_limits") ?: invalid()
    val windows = if (codex) listOf("primary", "secondary") else listOf("five_hour", "seven_day")
    val metrics = windows.mapNotNull { key ->
        if (data.isNull(key)) return@mapNotNull null
        val window = data.optJSONObject(key) ?: invalid()
        val used = window.number(if (codex) "usedPercent" else "used_percentage")
        if (used !in 0.0..100.0) invalid()
        val label = if (!codex) {
            if (key == "five_hour") "5H" else "7D"
        } else {
            val duration = window.number("windowDurationMins")
            if (duration !in 1.0..525600.0 || duration % 1 != 0.0) invalid()
            val minutes = duration.toInt()
            when {
                minutes % 1440 == 0 -> "${minutes / 1440}D"
                minutes % 60 == 0 -> "${minutes / 60}H"
                else -> "${minutes}min"
            }
        }
        val reset = window.epoch(if (codex) "resetsAt" else "resets_at")
        Metric(label, 100.0 - used, "%", 100.0, reset)
    }
    if (metrics.isEmpty() || metrics.distinctBy { it.key }.size != metrics.size) invalid()
    val live = metrics.filter { it.resetAt!! > now }.toMutableList()
    if (live.isEmpty()) throw QueryException(Issue.QUERY, "额度窗口已结束，请稍后刷新")
    val credits = data.optJSONObject("credits")
    val value = if (!root.isNull("credits")) root.number("credits")
        else credits?.takeIf { it.opt("unlimited") == false }?.optString("balance")?.toDoubleOrNull()
    if (codex && value != null && value.isFinite() && value >= 0) {
        live += Metric("可用积分", value, "积分", monitorable = false)
    }
    val count = if (!root.isNull("resetCount")) root.number("resetCount")
        else (root.optJSONObject("rateLimitResetCredits")?.opt("availableCount") as? Number)?.toDouble()
    if (codex && count != null && count >= 0 && count % 1 == 0.0) {
        live += Metric("可用重置", count, "次", monitorable = false)
    }
    return UsageSnapshot(at, live)
}

internal fun localWindows(adapter: Adapter, text: String): List<Metric> {
    fun invalid(): Nothing = throw QueryException(Issue.QUERY, "请核对周期、百分比和已用或剩余标记")
    if (!adapter.isSubscription || text.length !in 1..4096) invalid()
    val labels = Regex("""(?i)(?<!\d)(5\s*(?:h(?:our)?s?|小时)|当前会话|current session|7\s*(?:d(?:ay)?s?|天)|weekly|每周|本周|所有模型|all models|daily|每日|今日)""")
    val percent = Regex("""(?<![\d.,+-])(\d{1,3}(?:\.\d+)?)\s*[%％]""")
    val result = linkedMapOf<String, Metric>()
    var window: String? = null
    for (line in text.lineSequence()) {
        if (line.isBlank() || line.trimStart().startsWith("Resets", true) || line.trimStart().startsWith("重置")) continue
        val kinds = labels.findAll(line).map {
            val kind = it.value.lowercase()
            when {
                kind.startsWith("5") || kind.contains("会话") || kind.contains("session") -> "5H"
                kind in setOf("每日", "今日", "daily") -> "1D"
                else -> "7D"
            }
        }.distinct().toList()
        if (kinds.size > 1) invalid()
        if (kinds.isNotEmpty()) window = kinds.single()
        if ('%' !in line && '％' !in line) continue
        val key = window ?: invalid()
        if (key == "1D" && adapter != Adapter.GEMINI_USAGE) invalid()
        val match = percent.findAll(line).singleOrNull() ?: invalid()
        val n = match.groupValues[1].toDouble().takeIf { it in 0.0..100.0 } ?: invalid()
        val used = Regex("""(?i)已用|已使用|已消耗|\bused\b""").containsMatchIn(line)
        val left = Regex("""(?i)剩余|可用|\bleft\b|\bremaining\b""").containsMatchIn(line)
        if (used == left || key in result) invalid()
        result[key] = Metric(key, if (used) 100 - n else n, "%", 100.0)
        window = null
    }
    return result.values.toList().ifEmpty { invalid() }
}
