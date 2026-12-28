package io.yuno.quota

import java.math.BigDecimal
import java.math.RoundingMode
import org.json.JSONArray
import org.json.JSONObject

enum class Adapter(val label: String, val host: String? = null) {
    AUTO("自动识别"), SUB2("Sub2API"), NEW_API("New API 密钥额度"), NEW_API_USER("New API 账户余额"),
    CUSTOM("自定义接口查询"), ARK("豆包 Agent Plan", "ark.cn-beijing.volcengineapi.com"),
    MIMO("小米 MiMo", "api.xiaomimimo.com"),
    MIMO_PLAN("MiMo Token Plan", "token-plan-cn.xiaomimimo.com"),
    DEEPSEEK("DeepSeek", "api.deepseek.com"), KIMI("Kimi", "api.moonshot.cn"),
    RAINYUN("雨云", "api.v2.rainyun.com"),
    MINIMAX("MiniMax", "api.minimax.cn"), GLM("智谱 GLM", "open.bigmodel.cn"),
    COPILOT("GitHub Copilot", "api.github.com"),
    CODEX_USAGE("ChatGPT · Codex"), CLAUDE_USAGE("Claude Code"), GEMINI_USAGE("Gemini");

    val isSubscription get() = this in setOf(CODEX_USAGE, CLAUDE_USAGE, GEMINI_USAGE)
    val officialBase get() = when (this) {
        CODEX_USAGE -> "https://chatgpt.com"
        CLAUDE_USAGE -> "https://claude.ai"
        GEMINI_USAGE -> "https://gemini.google.com"
        else -> error("Not a subscription")
    }

    fun resolve(domain: String): Adapter = if (this != AUTO) this else
        entries.firstOrNull { it != ARK && it.host?.equals(domain, ignoreCase = true) == true } ?: SUB2
}

enum class Issue { NETWORK, AUTH, ACCOUNT, SERVICE, QUERY }

fun refreshMinutes(text: String) = text.takeIf { it.matches(Regex("[0-9]{1,3}")) }
    ?.toIntOrNull()?.takeIf { it in 1..120 }

data class Metric(
    val name: String, val value: Double, val unit: String,
    val total: Double? = null, val resetAt: Long? = null, val monitorable: Boolean = true
) {
    val key get() = "$name:$unit"
    fun display(): String {
        val currency = unit == "USD" || unit == "CNY"
        val scaled = BigDecimal.valueOf(value).setScale(if (unit == "%") 1 else 4, RoundingMode.HALF_UP)
            .stripTrailingZeros()
        val text = if (currency && scaled.scale() < 2) scaled.setScale(2).toPlainString() else scaled.toPlainString()
        return when (unit) {
            "USD" -> "$text$"
            "CNY" -> "¥$text"
            "%", "次" -> text + unit
            else -> "$text $unit"
        }
    }
}

data class Source(
    val id: String, val name: String, val account: String, val base: String, val adapter: Adapter,
    val path: String = "", val field: String = "", val unit: String = "USD", val divisor: Double = 1.0,
    val groupId: String = id, val keyName: String = "", val metrics: List<Metric> = emptyList(),
    val selected: Int = 0, val updated: Long = 0L, val error: String = "",
    val limits: Map<String, Double> = emptyMap(), val preferred: String = "",
    val rev: String = id, val active: Boolean = true, val pinned: Boolean = false,
    val newApiUserId: String = ""
) {
    val legacyDocument get() = adapter.isSubscription && path.isEmpty()
    val phoneCodex get() = adapter == Adapter.CODEX_USAGE && path == "phone/codex" && base == adapter.officialBase
    val manual get() = adapter.isSubscription && path == "phone/manual" && base == adapter.officialBase
    val current get() = metrics.getOrNull(selected)
    val title get() = listOf(name, account, keyName).filter(String::isNotBlank).distinct().joinToString(" · ")
    fun succeeded(values: List<Metric>, now: Long): Source {
        val keep = preferred.ifBlank { current?.key.orEmpty() }
        val index = if (keep.isNotBlank()) values.indexOfFirst { it.key == keep }
            else values.indexOfFirst { it.monitorable }.takeIf { it >= 0 } ?: values.indices.firstOrNull() ?: -1
        return copy(metrics = values, preferred = keep, selected = index, updated = now, error = "")
    }
}

data class Dashboard(
    val sources: List<Source> = emptyList(), val primary: String = "", val minutes: Int = 5,
    val continuous: Boolean = false, val island: Boolean = false, val follow: Boolean = false,
    val lock: Boolean = false, val onboarded: Boolean = false,
    val limits: Map<String, Double> = mapOf("%" to 20.0, "USD" to 5.0, "CNY" to 20.0),
    val repeatMinutes: Int = 0, val failures: Int = 3, val offlineMinutes: Int = 5,
    val enabledIssues: Set<Issue> = Issue.entries.toSet(),
    val rawDays: Int = -1, val hourDays: Int = 365, val dayDays: Int = 1095,
    val scopedLimits: Map<String, Map<String, Double>> = emptyMap()
) {
    val main get() = sources.firstOrNull { it.id == primary && it.active }
        ?: sources.firstOrNull { it.active } ?: sources.firstOrNull { it.id == primary } ?: sources.firstOrNull()
    fun accounts() = sources.groupBy { it.groupId }.values.map { group ->
        group.firstOrNull { it.id == primary && it.active } ?: group.firstOrNull { it.active }
            ?: group.firstOrNull { it.id == primary } ?: group.first()
    }.sortedByDescending { it.pinned }
}

private fun JSONObject.limits(key: String = "limits"): Map<String, Double> {
    val raw = optJSONObject(key) ?: return emptyMap()
    return raw.keys().asSequence().associateWith { raw.getDouble(it).also { n -> require(n.isFinite()) } }
}

fun Source.toJson() = JSONObject().apply {
    put("id", id); put("name", name); put("account", account); put("base", base); put("adapter", adapter.name)
    put("group", groupId); put("keyName", keyName); put("path", path); put("field", field)
    put("unit", unit); put("divisor", divisor); put("preferred", preferred); put("limits", JSONObject(limits))
    put("selected", selected); put("updated", updated); put("rev", rev); put("active", active)
    put("error", error); put("pinned", pinned)
    if (adapter == Adapter.NEW_API_USER) put("newApiUserId", newApiUserId)
    put("metrics", JSONArray(metrics.map { m ->
        JSONObject().put("name", m.name).put("unit", m.unit).put("value", m.value)
            .put("total", m.total).put("resetAt", m.resetAt).put("monitorable", m.monitorable)
    }))
}

fun sourceFromJson(o: JSONObject): Source = with(o) {
    val id = getString("id")
    val rows = optJSONArray("metrics") ?: JSONArray()
    val source = Source(id, getString("name"), optString("account"), getString("base"), Adapter.valueOf(getString("adapter")),
        optString("path"), optString("field"), optString("unit", "USD"), optDouble("divisor", 1.0),
        optString("group", id), optString("keyName"), List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            Metric(row.getString("name"), row.getDouble("value").also { require(it.isFinite()) },
                row.getString("unit"), row.optDouble("total").takeIf { it.isFinite() && it > 0 },
                row.optLong("resetAt").takeIf { it > 0 }, row.optBoolean("monitorable", true))
        }, optInt("selected"), optLong("updated"), optString("error"), limits(), optString("preferred"),
        optString("rev", id), optBoolean("active", false), optBoolean("pinned"), optString("newApiUserId"))
    when {
        !source.adapter.isSubscription || source.phoneCodex -> source
        source.manual -> source.copy(active = false)
        else -> source.copy(active = false, error = "请在手机上重新配置订阅")
    }
}

fun Dashboard.encode(): String = JSONObject().apply {
    put("sources", JSONArray(sources.map { it.toJson() })); put("primary", primary)
    put("minutes", minutes); put("continuous", continuous); put("island", island); put("follow", follow)
    put("onboarded", onboarded); put("lock", lock); put("limits", JSONObject(limits))
    put("repeat", repeatMinutes); put("failures", failures); put("offline", offlineMinutes)
    put("issues", JSONArray(enabledIssues.map { it.name }))
    put("raw", rawDays); put("hour", hourDays); put("day", dayDays)
    put("scopedLimits", JSONObject().also { entries ->
        scopedLimits.forEach { (id, values) -> entries.put(id, JSONObject(values)) }
    })
}.toString()

fun dashboardFromJson(raw: String): Dashboard = with(JSONObject(raw)) {
    val entries = getJSONArray("sources")
    val issues = getJSONArray("issues")
    Dashboard(List(entries.length()) { sourceFromJson(entries.getJSONObject(it)) },
        optString("primary"), optInt("minutes", 5).coerceIn(1, 120), optBoolean("continuous"),
        optBoolean("island"), optBoolean("follow"), optBoolean("lock"), optBoolean("onboarded"),
        limits(), optInt("repeat"), optInt("failures", 3), optInt("offline", 5),
        List(issues.length()) { Issue.valueOf(issues.getString(it)) }.toSet(),
        optInt("raw", -1), optInt("hour", 365), optInt("day", 1095),
        optJSONObject("scopedLimits")?.let { scopes ->
            scopes.keys().asSequence().associateWith { scopes.limits(it) }
        }.orEmpty())
}
