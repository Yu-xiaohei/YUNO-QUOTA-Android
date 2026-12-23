package io.yuno.quota

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.MathContext
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class QueryException(val issue: Issue, val hint: String) : Exception(hint)

object QuotaClient {
    private const val MAX_BYTES = 1024 * 1024
    private const val TIMEOUT_MS = 8_000
    private val segment = Regex("[A-Za-z0-9_~.-]+")
    private val githubLogin = Regex("[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)*")

    private fun validPath(path: String): Boolean = path.split('/').all {
        it != "." && it != ".." && segment.matches(it)
    }

    fun validate(source: Source, requireUserId: Boolean = true): String? {
        val base = runCatching { URI(source.base.trim()) }.getOrNull()
        if (base == null || !base.scheme.equals("https", true) || base.host.isNullOrBlank() ||
            base.port !in -1..65535 || base.port == 0 || base.rawAuthority.endsWith(':') ||
            base.rawUserInfo != null || base.rawQuery != null || base.rawFragment != null
        ) return "请填写 HTTPS 地址，不要包含登录信息、查询参数或片段"

        val path = base.rawPath.orEmpty().removeSuffix("/")
        if (path.isNotEmpty() && !validPath(path.removePrefix("/"))) return "服务地址路径无效"
        val adapter = source.adapter.resolve(base.host)
        if (adapter.isSubscription) {
            if (!requireUserId && source.legacyDocument && source.base in setOf("https://chatgpt.com", "https://claude.ai"))
                return null
            if (!localBridge(base) || source.path != adapter.usagePath) return "请重新配对只读连接"
        }
        if (adapter.host != null) {
            if (!base.host.equals(adapter.host, true) || base.port !in setOf(-1, 443) ||
                path !in setOf("", "/v1")
            ) return "${adapter.label} 仅支持 https://${adapter.host}"
        }
        if (adapter == Adapter.COPILOT && (source.account.length !in 1..39 || !githubLogin.matches(source.account))) {
            return "请填写 GitHub 用户名，不含 @"
        }
        if (adapter == Adapter.NEW_API_USER && requireUserId) {
            val id = source.newApiUserId
            if (id.toLongOrNull()?.takeIf { it > 0 }?.toString() != id) return "请填写有效的数字用户 ID"
        }
        if (source.adapter == Adapter.CUSTOM) {
            if (!validPath(source.path.trim().removePrefix("/"))) return "请填写同站相对路径，例如 /balance"
            if (source.field.isBlank() || source.field.trim().split('.').any { it.isBlank() }) {
                return "请填写有效的字段路径，例如 data.balance"
            }
            if (source.unit.isBlank()) return "请填写额度单位"
        }
        if (source.adapter == Adapter.NEW_API || source.adapter == Adapter.CUSTOM) {
            if (!source.divisor.isFinite() || source.divisor <= 0) return "换算除数必须大于 0"
        }
        return null
    }

    fun query(source: Source, secret: String): List<Metric> {
        if (source.adapter.isSubscription) return subscription(source, secret).metrics
        return load(source) { uri, authorized ->
            val headers = headers(source, secret, authorized)
            request(uri, headers, if (source.adapter == Adapter.ARK) ArkUsage.body else null)
        }
    }

    internal fun subscription(source: Source, code: String): UsageSnapshot {
        validate(source)?.let { fail(it, Issue.AUTH) }
        val pair = UsagePairing.parse(code)
        if (!source.adapter.isSubscription || source.base != pair.base) fail("配对地址不匹配", Issue.AUTH)
        val (status, body) = request(URI("${pair.base}/${source.adapter.usagePath}"),
            mapOf("Authorization" to "Bearer ${pair.token}"), null, pair.factory)
        when (status) {
            401, 403 -> fail("配对已失效，请重新配对", Issue.AUTH)
            503 -> fail(if (source.adapter == Adapter.CLAUDE_USAGE) "尚未收到 Claude Code 状态栏额度"
                else "未取得 Codex 订阅额度，请检查电脑端登录状态", Issue.SERVICE)
        }
        checkStatus(status, null)
        return parseUsage(source.adapter, body, System.currentTimeMillis(), source.updated)
    }

    internal fun headers(source: Source, secret: String, authorized: Boolean): Map<String, String> {
        if (!authorized) return emptyMap()
        val adapter = source.adapter.resolve(URI(source.base.trim()).host)
        if (adapter == Adapter.ARK) return ArkUsage.headers(secret, Instant.now())
        if (secret.isBlank() || secret.any { it !in '!'..'~' }) fail("请检查查询凭据", Issue.AUTH)
        if (adapter == Adapter.MIMO_PLAN && !secret.startsWith("tp-")) fail("套餐查询需要 tp- 开头的专用 Key", Issue.AUTH)
        if (adapter == Adapter.MIMO && !secret.startsWith("sk-")) fail("余额查询需要 sk- 开头的普通 API Key", Issue.AUTH)
        return buildMap {
            put("Authorization", if (adapter == Adapter.GLM) secret else "Bearer $secret")
            if (adapter == Adapter.NEW_API_USER) put("New-Api-User", source.newApiUserId)
        }
    }

    // Keep the transport separate: endpoint selection and interpretation need no credentials.
    internal fun load(source: Source, get: (URI, Boolean) -> Pair<Int, String>): List<Metric> {
        validate(source)?.let { fail(it) }
        val base = source.base.trim().removeSuffix("/")
        val root = base.removeSuffix("/v1")
        val auto = source.adapter == Adapter.AUTO
        val adapter = source.adapter.resolve(URI(base).host)
        val url = when (adapter) {
            Adapter.DEEPSEEK -> "$root/user/balance"
            Adapter.KIMI -> "$root/v1/users/me/balance"
            Adapter.MINIMAX -> "$root/backend/account/token_plan/remains_percent"
            Adapter.GLM -> "$root/api/monitor/usage/quota/limit"
            Adapter.COPILOT -> "$root/users/${source.account}/settings/billing/ai_credit/usage"
            Adapter.SUB2 -> "$root/v1/usage"
            Adapter.NEW_API -> "$root/api/usage/token/"
            Adapter.NEW_API_USER -> "$root/api/user/self"
            Adapter.ARK -> ArkUsage.url
            Adapter.MIMO -> "$root/v1/platform/balance"
            Adapter.MIMO_PLAN -> "$root/v1/platform/token_plan"
            Adapter.CUSTOM -> "$base/${source.path.trim().removePrefix("/")}"
            Adapter.CODEX_USAGE, Adapter.CLAUDE_USAGE -> fail("请使用只读配对连接")
            Adapter.AUTO -> fail("请选择适配模板")
        }
        val (code, body) = get(URI(url), true)
        val data = try { JSONObject(body) } catch (_: JSONException) { null }
        // A site can return its HTML homepage for a missing API. Never retry a rejected credential.
        if (auto && adapter == Adapter.SUB2 && (code == 404 || code == 405 ||
                (code == 200 && data == null && body.trimStart().startsWith("<")))) {
            return load(source.copy(adapter = Adapter.NEW_API), get)
        }
        checkStatus(code, data)
        if (adapter == Adapter.NEW_API_USER && data?.opt("success") == false) {
            fail("账户查询被拒绝，请核对用户 ID、用户访问令牌及查询权限", Issue.AUTH)
        }
        if (data == null || data.opt("success") == false) fail("查询未成功，请检查模板和查询权限")
        val metrics = when (adapter) {
            Adapter.CUSTOM -> custom(source, data)
            Adapter.DEEPSEEK -> deepSeek(data)
            Adapter.KIMI -> kimi(data)
            Adapter.MINIMAX -> miniMax(data)
            Adapter.GLM -> glm(data)
            Adapter.COPILOT -> copilot(source.account, data)
            Adapter.ARK -> ArkUsage.metrics(data)
            Adapter.MIMO -> mimoWallet(data)
            Adapter.MIMO_PLAN -> mimoPlan(data)
            Adapter.NEW_API, Adapter.NEW_API_USER -> newApi(source, data) {
                val (status, json) = get(URI("$root/api/status"), false)
                if (status == 200) JSONObject(json) else null
            }
            Adapter.SUB2 -> sub2(data)
            Adapter.AUTO, Adapter.CODEX_USAGE, Adapter.CLAUDE_USAGE -> emptyList()
        }
        if (metrics.isEmpty() || (adapter != Adapter.COPILOT && metrics.none { it.monitorable }) ||
            metrics.any { !it.value.isFinite() }) {
            fail("未取得可识别的剩余额度，请核对模板或字段")
        }
        return metrics
    }

    private fun mimoWallet(response: JSONObject): List<Metric> = buildList {
        if (response.optString("object") != "balance") return@buildList
        val rows = response.optJSONArray("balance_infos") ?: return@buildList
        if (rows.length() != 1) return@buildList
        val wallet = rows.optJSONObject(0) ?: return@buildList
        val unit = wallet.currency("currency") ?: return@buildList
        val total = wallet.amount("total_available") ?: return@buildList
        val frozen = wallet.amount("frozen_balance")?.takeIf { it >= 0 } ?: return@buildList
        val available = total.toBigDecimal() - frozen.toBigDecimal()
        add(Metric("可用余额", available.toDouble(), unit))
        for ((field, name) in listOf("cash_balance" to "现金余额", "gift_balance" to "赠金余额",
            "frozen_balance" to "冻结金额", "credit_available" to "可用授信")) {
            wallet.amount(field)?.let { add(Metric(name, it, unit, monitorable = false)) }
        }
    }

    private fun mimoPlan(response: JSONObject): List<Metric> = buildList {
        if (response.optString("object") != "token_plan") return@buildList
        val quota = response.optJSONObject("quota") ?: return@buildList
        val total = quota.amount("total_credits")?.takeIf { it > 0 } ?: return@buildList
        val left = quota.amount("remaining_credits")?.takeIf { it in 0.0..total } ?: return@buildList
        val reset = response.optJSONObject("period")?.optString("end_at")?.let {
            runCatching { LocalDateTime.parse(it.replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli() }
                .getOrNull()?.takeIf { time -> time in 1..253402300799999L }
        }
        add(Metric("剩余积分", left, "积分", total, reset))
        add(Metric("套餐", left / total * 100, "%", 100.0, reset))
        quota.amount("used_credits")?.takeIf { it >= 0 }?.let {
            add(Metric("已用积分", it, "积分", monitorable = false))
        }
    }

    private fun glm(response: JSONObject): List<Metric> = buildList {
        if (response.has("code") && response.optInt("code") !in setOf(0, 200)) fail("智谱额度查询失败")
        val limits = response.optJSONObject("data")?.optJSONArray("limits") ?: return@buildList
        val entries = (0 until limits.length()).mapNotNull { limits.optJSONObject(it) }
        // GLM returns multiple TOKENS_LIMIT objects; the unit, not their order, identifies a window.
        for ((kind, unit, name) in listOf(Triple("TOKENS_LIMIT", 3, "5H"),
            Triple("TOKENS_LIMIT", 6, "7D"), Triple("TIME_LIMIT", 5, "MCP 月度"))) {
            val pool = entries.singleOrNull {
                it.optString("type") == kind && it.optInt("unit") == unit &&
                    it.optInt("number") == (if (unit == 3) 5 else 1)
            } ?: continue
            val used = pool.amount("percentage")?.takeIf { it in 0.0..100.0 } ?: continue
            val reset = pool.optLong("nextResetTime").takeIf { it in 1_000_000_000_000L..253402300799999L }
            add(Metric(name, 100.0 - used, "%", 100.0, reset))
            if (kind == "TIME_LIMIT") {
                val total = pool.amount("usage")?.takeIf { it > 0 } ?: continue
                val left = pool.amount("remaining")?.takeIf { it in 0.0..total } ?: continue
                add(Metric("MCP 剩余", left, "次", total, reset))
            }
        }
    }

    private fun copilot(login: String, response: JSONObject): List<Metric> = buildList {
        if (!login.equals(response.optString("user"), ignoreCase = true)) fail("账单账户与 GitHub 用户名不一致")
        val rows = response.optJSONArray("usageItems") ?: fail("未收到个人用量账单")
        val items = (0 until rows.length()).map { rows.optJSONObject(it) ?: fail("账单数据不完整") }
            .filter { it.optString("product").equals("Copilot AI Credits", ignoreCase = true) }
        if (items.isEmpty()) fail("本月没有个人 Copilot 用量明细")
        if (items.any { it.optString("unitType") != "ai-credits" }) fail("未识别账单单位")
        fun total(field: String): Double? {
            var sum = 0.0
            for (item in items) sum += item.amount(field)?.takeIf { it >= 0 } ?: return null
            return sum
        }
        val credits = total("grossQuantity") ?: fail("账单缺少已用点数")
        add(Metric("本月已用", credits, "Credits", monitorable = false))
        for ((key, name) in listOf("tokenInput" to "本月输入", "tokenOutput" to "本月输出",
            "tokenCacheRead" to "缓存读取", "tokenCacheWrite" to "缓存写入")) {
            total(key)?.let { add(Metric(name, it, "Token", monitorable = false)) }
        }
    }

    private fun custom(source: Source, data: JSONObject): List<Metric> {
        var node: Any? = data
        for (part in source.field.trim().split('.')) {
            node = when (val parent = node) {
                is JSONObject -> parent.opt(part)
                is JSONArray -> parent.opt(part.toIntOrNull() ?: fail("数组字段需要数字索引"))
                else -> null
            }
        }
        val value = number(node) ?: fail("找不到有效数值，请核对字段路径")
        return listOf(Metric("余额", value / source.divisor, source.unit.trim()))
    }

    private fun deepSeek(data: JSONObject): List<Metric> = buildList {
        val balances = data.optJSONArray("balance_infos") ?: return@buildList
        for (index in 0 until balances.length()) {
            val info = balances.optJSONObject(index) ?: continue
            val unit = info.currency("currency") ?: continue
            val balance = info.amount("total_balance") ?: continue
            val name = if (balances.length() > 1) "余额 $unit" else "余额"
            add(Metric(name, balance, unit))
        }
    }

    private fun kimi(response: JSONObject): List<Metric> = buildList {
        if (response.optInt("code", -1) != 0 || response.opt("status") == false) {
            fail("Kimi 余额查询失败，请核对开放平台凭据")
        }
        val data = response.optJSONObject("data") ?: return@buildList
        val available = data.amount("available_balance") ?: return@buildList
        add(Metric("可用余额", available, "CNY"))
        data.amount("cash_balance")?.let { add(Metric("现金余额", it, "CNY", monitorable = false)) }
        data.amount("voucher_balance")?.let { add(Metric("代金券", it, "CNY", monitorable = false)) }
    }

    private fun miniMax(response: JSONObject): List<Metric> = buildList {
        when (response.optJSONObject("base_resp")?.optInt("status_code", -1)) {
            0 -> Unit
            1003, 1016 -> fail("订阅 Key 无效或无查询权限", Issue.AUTH)
            else -> fail("MiniMax 订阅额度查询失败")
        }
        val pools = response.optJSONArray("model_remains") ?: return@buildList
        val pool = (0 until pools.length()).firstNotNullOfOrNull { index ->
            pools.optJSONObject(index)?.takeIf { it.optString("model_name") == "general" }
        } ?: return@buildList
        fun percent(field: String): Double? = pool.optString(field).trim().removeSuffix("%")
            .toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100.0 }
        for ((window, label, reset) in listOf(
            Triple("current_interval", "5H", "end_time"), Triple("current_weekly", "7D", "weekly_end_time")
        )) {
            val left = when (pool.optInt("${window}_status")) {
                1 -> {
                    val total = percent("${window}_total_percent") ?: continue
                    val used = percent("${window}_used_percent") ?: continue
                    if (total <= 0 || used > total) continue
                    (total - used) * 100 / total
                }
                2 -> 0.0
                else -> continue // Status 3 means there is no cap, not that the budget ran out.
            }
            val resetAt = pool.optLong(reset).takeIf { it in 1..253402300799999L }
            add(Metric(label, left, "%", 100.0, resetAt))
        }
    }

    private fun newApi(source: Source, response: JSONObject, status: () -> JSONObject?): List<Metric> {
        val data = response.optJSONObject("data") ?: fail("未收到 New API 额度数据")
        val wallet = source.adapter == Adapter.NEW_API_USER
        val amount = if (wallet) {
            if (response.opt("success") != true) fail("未确认账户查询成功")
            if (data.optString("id") != source.newApiUserId) fail("返回的用户 ID 不匹配", Issue.AUTH)
            if (data.optInt("status", 1) != 1) fail("账户状态异常，请在站点核实", Issue.ACCOUNT)
            data.amount("quota") ?: fail("未收到账户余额")
        } else {
            when (data.opt("unlimited_quota")) {
                true -> fail("此密钥不限量。查询账户余额需另填用户访问令牌和用户 ID")
                false -> Unit
                else -> fail("无法确认此密钥是否限额")
            }
            data.amount("total_available") ?: data.amount("remain_quota") ?: fail("未收到密钥剩余额度")
        }
        val (unit, divisor, multiplier) = if (!wallet && source.divisor > 1 && source.unit.isNotBlank()) {
            Triple(source.unit, source.divisor, 1.0)
        } else {
            // A raw quota is not a currency. Public display settings may be unavailable.
            val settings = try {
                status()?.takeIf { it.opt("success") == true }?.optJSONObject("data")
            } catch (_: QueryException) { null } catch (_: JSONException) { null }
            val display = settings?.currency("quota_display_type")
            val perUnit = settings?.amount("quota_per_unit")?.takeIf { it > 0 }
            val rate = settings?.amount("usd_exchange_rate")?.takeIf { it > 0 }
            when {
                perUnit != null && display == "USD" -> Triple("USD", perUnit, 1.0)
                perUnit != null && rate != null && display == "CNY" -> Triple("CNY", perUnit, rate)
                else -> Triple("额度", 1.0, 1.0)
            }
        }
        fun convert(raw: Double) = raw.toBigDecimal().multiply(multiplier.toBigDecimal())
            .divide(divisor.toBigDecimal(), MathContext.DECIMAL128).toDouble()
        if (wallet) return buildList {
            add(Metric("账户余额", convert(amount), unit))
            data.amount("used_quota")?.takeIf { it >= 0 }?.let {
                add(Metric("累计已用", convert(it), unit, monitorable = false))
            }
            data.amount("request_count")?.takeIf { it >= 0 && it % 1.0 == 0.0 }?.let {
                add(Metric("累计请求", it, "次", monitorable = false))
            }
        }
        val total = data.amount("total_granted")?.takeIf { it > 0 }?.let(::convert)
        return listOf(Metric("密钥额度", convert(amount), unit, total?.takeIf { it.isFinite() }))
    }

    private fun sub2(data: JSONObject): List<Metric> = buildList {
        if (data.opt("isValid") == false || data.optString("status") == "expired") {
            fail("查询凭据已失效，请重新授权", Issue.AUTH)
        }
        when (data.optString("mode")) {
            "quota_limited" -> {
                val quota = data.optJSONObject("quota")
                val available = quota?.amount("remaining") ?: data.amount("remaining")
                val unit = quota?.currency("unit") ?: data.currency("unit")
                if (available != null && available >= 0 && unit != null) {
                    add(Metric("密钥额度", available, unit, quota?.amount("limit")?.takeIf { it > 0 }))
                }
                val windows = data.optJSONArray("rate_limits")
                for (index in 0 until (windows?.length() ?: 0)) {
                    val window = windows?.optJSONObject(index) ?: continue
                    val name = window.optString("window").uppercase()
                    if (name !in setOf("5H", "1D", "7D")) continue
                    val limit = window.amount("limit")?.takeIf { it > 0 } ?: continue
                    val remaining = window.amount("remaining") ?: continue
                    if (remaining !in 0.0..limit) continue
                    val reset = window.optString("reset_at").takeIf { it.isNotBlank() }?.let {
                        runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
                    }
                    add(Metric(name, remaining / limit * 100, "%", 100.0, reset))
                }
            }
            "unrestricted" -> {
                val sub = data.optJSONObject("subscription")
                if (sub == null) {
                    val balance = data.amount("balance") ?: return@buildList
                    add(Metric("余额", balance, data.currency("unit") ?: return@buildList))
                } else {
                    // Top-level remaining is the minimum across windows, or -1 if unlimited.
                    for ((key, name) in listOf("daily" to "1D", "weekly" to "7D", "monthly" to "月度")) {
                        val limit = sub.amount("${key}_limit_usd")?.takeIf { it > 0 } ?: continue
                        val used = sub.amount("${key}_usage_usd")?.takeIf { it >= 0 } ?: continue
                        add(Metric(name, (limit - used).coerceAtLeast(0.0) / limit * 100, "%", 100.0))
                    }
                }
            }
            else -> fail("未识别 Sub2API 的用量格式，请检查模板")
        }
        val stats = data.optJSONObject("usage") ?: return@buildList
        for ((key, label) in listOf("today" to "今日", "total" to "累计")) {
            val usage = stats.optJSONObject(key) ?: continue
            usage.amount("total_tokens")?.let { add(Metric("${label}用量", it, "Token", monitorable = false)) }
            usage.amount("requests")?.let { add(Metric("${label}请求", it, "次", monitorable = false)) }
            usage.amount("actual_cost")?.let { add(Metric("${label}消费", it, "USD", monitorable = false)) }
        }
        stats.amount("rpm")?.let { add(Metric("请求速率", it, "RPM", monitorable = false)) }
        stats.amount("tpm")?.let { add(Metric("用量速率", it, "TPM", monitorable = false)) }
    }

    private fun JSONObject.currency(key: String) = optString(key).takeIf { it == "CNY" || it == "USD" }
    private fun JSONObject.amount(key: String) = number(opt(key))
    private fun number(value: Any?) = when (value) {
        is Number -> value.toDouble()
        is String -> value.toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }

    private fun checkStatus(status: Int, data: JSONObject?) {
        if (status in 200..299) return
        val error = data?.optJSONObject("error")
        val reason = error?.opt("code") ?: error?.opt("type") ?: data?.opt("code") ?: data?.opt("error")
        when {
            status in 300..399 -> fail("已阻止重定向，请核对服务地址")
            (status == 401 || status == 403) && reason == "USER_INACTIVE" ->
                fail("服务商报告账户已停用", Issue.ACCOUNT)
            status == 401 || status == 403 -> fail("凭据无效或缺少查询权限", Issue.AUTH)
            status == 429 -> fail("查询过于频繁，请稍后再试")
            status in 500..599 -> fail("上游查询服务异常", Issue.SERVICE)
            else -> fail("无法查询，请核对地址和适配模板")
        }
    }

    private fun request(uri: URI, headers: Map<String, String>, body: String?,
        paired: SSLSocketFactory? = null): Pair<Int, String> {
        try {
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                if (paired != null) connection.sslSocketFactory = paired
                connection.requestMethod = if (body == null) "GET" else "POST"
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = if (paired == null) TIMEOUT_MS else 23_000
                connection.useCaches = false
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", "YUNO-QUOTA/${BuildConfig.VERSION_NAME}")
                headers.forEach(connection::setRequestProperty)
                if (body != null) {
                    val bytes = body.toByteArray()
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }
                val code = connection.responseCode
                if (code in 300..399) return code to ""
                if (connection.contentLengthLong > MAX_BYTES) fail("查询响应过大")
                val stream = if (code >= 400) connection.errorStream else connection.inputStream
                if (stream == null) return code to ""
                val started = System.nanoTime()
                val output = ByteArrayOutputStream()
                stream.use {
                    val buffer = ByteArray(8192)
                    while (true) {
                        if ((System.nanoTime() - started) / 1_000_000 >= TIMEOUT_MS) throw SocketTimeoutException()
                        val count = it.read(buffer)
                        if (count == -1) break
                        if (output.size() + count > MAX_BYTES) fail("查询响应过大")
                        output.write(buffer, 0, count)
                    }
                }
                return code to output.toString("UTF-8")
            } finally {
                connection.disconnect()
            }
        } catch (_: SSLException) {
            fail("无法建立安全连接，请检查服务地址和证书")
        } catch (_: NoRouteToHostException) {
            fail("网络连接不可用", Issue.NETWORK)
        } catch (_: SocketTimeoutException) {
            fail("查询超时，请稍后重试")
        } catch (_: IOException) {
            fail("无法连接查询接口，请检查地址和网络")
        } catch (_: SecurityException) {
            fail("系统不允许连接查询接口")
        }
    }

    private fun fail(hint: String, issue: Issue = Issue.QUERY): Nothing = throw QueryException(issue, hint)
}
