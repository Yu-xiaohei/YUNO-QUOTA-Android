package io.yuno.quota

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QuotaClientTest {
    private val site = Source(
        id = "test", name = "服务商", account = "个人",
        base = "https://example.invalid/gateway/v1/", adapter = Adapter.AUTO
    )
    private val custom = site.copy(
        adapter = Adapter.CUSTOM, path = "/balance", field = "data.items.0.balance",
        divisor = 100.0, unit = "CNY"
    )

    @Test fun rejectsUnsafeTargetsBeforeSendingCredentials() {
        listOf(
            "http://example.invalid", "https://user@example.invalid", "https://example.invalid:70000",
            "https://example.invalid?x=y", "https://example.invalid/#x", "https://example.invalid/g/../v1",
            "https://example.invalid/%2fadmin", "https:////example.invalid"
        ).forEach { base -> assertNotNull(base, QuotaClient.validate(site.copy(base = base))) }
        listOf(
            "", "/", "//other.invalid/path", "https://other.invalid", "../bill", "/b/./a", "x\\y",
            "bill?key=value", "%2e%2e/bill", "/%2Fother.invalid", "bill#data",
            "//", "/balance//", "a//b/", "/a/../", "/./", "//other.invalid/path/", "/%2e%2e/"
        ).forEach { path -> assertNotNull(path, QuotaClient.validate(custom.copy(path = path))) }
        for (adapter in Adapter.entries.filter { it.host != null }) {
            assertNotNull(QuotaClient.validate(site.copy(adapter = adapter)))
            val official = site.copy(adapter = adapter, base = "https://${adapter.host}", account = "test-user")
            assertNull(QuotaClient.validate(official))
            assertNotNull(QuotaClient.validate(official.copy(base = "${official.base}:8443")))
            assertNotNull(QuotaClient.validate(official.copy(base = "${official.base}/unexpected")))
        }
        assertNotNull(QuotaClient.validate(custom.copy(field = "data..price")))
        assertNotNull(QuotaClient.validate(custom.copy(divisor = Double.NaN)))
        assertNotNull(QuotaClient.validate(custom.copy(divisor = 0.0)))
        assertNull(QuotaClient.validate(custom))
    }

    @Test fun customUsesRelativePathAndFieldMapping() {
        val result = QuotaClient.load(custom) { uri, authorized ->
            assertEquals("https://example.invalid/gateway/v1/balance", uri.toString())
            assertTrue(authorized)
            200 to """{"data":{"items":[{"balance":"1385"}]}}"""
        }
        assertEquals(listOf(Metric("余额", 13.85, "CNY")), result)
    }

    @Test fun customKeepsOneFinalSlashAndDoesNotFollowRedirects() {
        for (path in listOf("/balance/", "balance/")) {
            val source = custom.copy(path = path)
            var calls = 0
            val error = assertThrows(QueryException::class.java) {
                QuotaClient.load(source) { uri, authorized ->
                    calls++
                    assertEquals("https://example.invalid/gateway/v1/balance/", uri.toString())
                    assertTrue(authorized)
                    302 to ""
                }
            }
            assertEquals(1, calls)
            assertEquals(Issue.QUERY, error.issue)
        }
    }

    private val rain = site.copy(base = "https://api.v2.rainyun.com/")

    @Test fun rainBalanceUsesTheCanonicalEndpointAndPointsRatherThanCash() {
        assertEquals(Adapter.RAINYUN, Adapter.AUTO.resolve("api.v2.rainyun.com"))
        val result = QuotaClient.load(rain) { uri, authorized ->
            assertEquals("https://api.v2.rainyun.com/product/rca/raindrop/", uri.toString())
            assertTrue(authorized)
            200 to """{"code":200,"data":12.3456}"""
        }
        assertEquals(listOf(Metric("余额", 12.3456, "雨点")), result)
        assertEquals(mapOf("Authorization" to "Bearer example"), QuotaClient.headers(rain, "example", true))
        val explicit = rain.copy(adapter = Adapter.RAINYUN)
        assertEquals(result, QuotaClient.load(explicit) { uri, _ ->
            assertEquals("https://api.v2.rainyun.com/product/rca/raindrop/", uri.toString())
            200 to """{"code":200,"data":12.3456}"""
        })
    }

    @Test fun rainCustomPathAcceptsEitherSpellingAndKeepsTheMapping() {
        val path = "/product/rca/raindrop"
        for (suffix in listOf("", "/")) {
            for ((base, relative) in listOf(rain.base to path, rain.base + "product/rca/" to "raindrop")) {
                val source = custom.copy(base = base, path = relative + suffix, field = "data", unit = "雨点", divisor = 1.0)
                val result = QuotaClient.load(source) { uri, _ ->
                    assertEquals("$path/", uri.rawPath)
                    200 to """{"code":200,"data":0}"""
                }
                assertEquals(listOf(Metric("余额", 0.0, "雨点")), result)
            }
        }
        QuotaClient.load(custom.copy(base = "https://api.v2.rainyun.com.example.invalid", path = path, field = "data")) { uri, _ ->
            assertEquals(path, uri.rawPath)
            200 to """{"data":22}"""
        }
    }

    @Test fun rainErrorsNeverBecomeZeroOrTriggerASecondRequest() {
        val manual = rain.copy(adapter = Adapter.CUSTOM, path = "product/rca/raindrop", field = "data", unit = "雨点")
        for (source in listOf(rain, rain.copy(adapter = Adapter.RAINYUN), manual)) {
            for ((status, body) in listOf(200 to """{"code":30002,"data":0}""", 200 to """{"code":200,"data":null}""",
                200 to """{"code":200,"data":"NaN"}""", 403 to "private-marker", 302 to "", 404 to "")) {
                var calls = 0
                val error = assertThrows(QueryException::class.java) {
                    QuotaClient.load(source) { _, _ ->
                        calls++
                        status to body
                    }
                }
                assertEquals(1, calls)
                assertFalse(error.hint.contains("private-marker"))
                if (status == 403) {
                    assertEquals(Issue.AUTH, error.issue)
                    assertTrue(error.hint.contains("rca:credit:read"))
                }
            }
        }
    }

    @Test fun invalidOrFailedResponsesNeverBecomeZeroBalance() {
        listOf(
            """{"data":{}}""", """{"data":{"items":[{"balance":"NaN"}]}}""",
            """{"data":{"items":[{"balance":null}]}}""",
            """{"success":false,"data":{"items":[{"balance":0}]}}""",
            "not json"
        ).forEach { body ->
            assertThrows(QueryException::class.java) { QuotaClient.load(custom) { _, _ -> 200 to body } }
        }
    }

    @Test fun deepSeekRetainsSeparateCurrenciesAndReadsTotalOnly() {
        val result = QuotaClient.load(site.copy(base = "https://api.deepseek.com/v1")) { uri, authorized ->
            assertEquals("https://api.deepseek.com/user/balance", uri.toString())
            assertTrue(authorized)
            200 to """{"is_available":true,"balance_infos":[
                {"currency":"CNY","total_balance":"5.10","granted_balance":"3.00","topped_up_balance":"2.10"},
                {"currency":"USD","total_balance":"0.00"}]}"""
        }
        assertEquals(mapOf("CNY" to 5.1, "USD" to 0.0), result.associate { it.unit to it.value })
        assertEquals(2, result.map { it.name }.distinct().size)
    }

    @Test fun kimiDoesNotDoubleCountCashOrVouchers() {
        val source = site.copy(base = "https://api.moonshot.cn/v1")
        val results = QuotaClient.load(source) { uri, authorized ->
            assertEquals("https://api.moonshot.cn/v1/users/me/balance", uri.toString())
            assertTrue(authorized)
            200 to """{"code":0,"status":true,"data":{"available_balance":7.5,
                "cash_balance":-1,"voucher_balance":7.5}}"""
        }
        assertEquals(Metric("可用余额", 7.5, "CNY"), results.single { it.monitorable })
        assertEquals(3, results.size)
        assertThrows(QueryException::class.java) {
            QuotaClient.load(source) { _, _ -> 200 to """{"code":1,"data":{"available_balance":0}}""" }
        }
    }

    @Test fun miniMaxConvertsUsedToRemainingAndPreservesResetTimes() {
        val result = QuotaClient.load(site.copy(base = "https://api.minimax.cn")) { uri, authorized ->
            assertEquals("https://api.minimax.cn/backend/account/token_plan/remains_percent", uri.toString())
            assertTrue(authorized)
            200 to """{"base_resp":{"status_code":0},"model_remains":[{"model_name":"general",
                "current_interval_status":1,"current_interval_used_percent":"58%",
                "current_interval_total_percent":"100%","end_time":1797976800000,
                "current_weekly_status":2,"weekly_end_time":1798509600000}]}"""
        }
        assertEquals(listOf(Metric("5H", 42.0, "%", 100.0, 1797976800000L),
            Metric("7D", 0.0, "%", 100.0, 1798509600000L)), result)
    }

    @Test fun miniMaxOmitsUnlimitedOrInvalidWindowsAndRejectsExpiredKeys() {
        val source = site.copy(base = "https://api.minimax.cn/v1/")
        assertThrows(QueryException::class.java) {
            QuotaClient.load(source) { _, _ ->
                200 to """{"base_resp":{"status_code":0},"model_remains":[{"model_name":"general",
                  "current_interval_status":3,"current_weekly_status":1,
                  "current_weekly_total_percent":"100%","current_weekly_used_percent":"102%"}]}"""
            }
        }
        for (code in listOf(1003, 1016)) {
            val error = assertThrows(QueryException::class.java) {
                QuotaClient.load(source) { _, _ -> 200 to """{"base_resp":{"status_code":$code}}""" }
            }
            assertEquals(Issue.AUTH, error.issue)
        }
    }

    @Test fun glmConvertsUsageAndSeparatesMcpFromModelQuota() {
        val results = QuotaClient.load(site.copy(base = "https://open.bigmodel.cn")) { uri, authorized ->
            assertEquals("https://open.bigmodel.cn/api/monitor/usage/quota/limit", uri.toString())
            assertTrue(authorized)
            200 to """{"code":200,"success":true,"data":{"limits":[
                {"type":"TIME_LIMIT","unit":5,"number":1,"percentage":23,"usage":100,"remaining":77},
                {"type":"TOKENS_LIMIT","unit":6,"number":1,"percentage":82},
                {"type":"TOKENS_LIMIT","unit":3,"number":5,"percentage":58,"nextResetTime":1797976800000},
                {"type":"OTHER","percentage":50}]}}"""
        }
        assertEquals(listOf(Metric("5H", 42.0, "%", 100.0, 1797976800000L),
            Metric("7D", 18.0, "%", 100.0), Metric("MCP 月度", 77.0, "%", 100.0),
            Metric("MCP 剩余", 77.0, "次", 100.0)), results)
    }

    @Test fun glmDoesNotGuessInvalidOrAmbiguousWindows() {
        val source = site.copy(base = "https://open.bigmodel.cn")
        for (limits in listOf("""{"type":"TOKENS_LIMIT","unit":3,"number":5,"percentage":101}""",
            """{"type":"TOKENS_LIMIT","unit":9,"number":5,"percentage":30}""",
            """{"type":"TOKENS_LIMIT","percentage":10},{"type":"TOKENS_LIMIT","percentage":88}""")) {
            assertThrows(QueryException::class.java) {
                QuotaClient.load(source) { _, _ -> 200 to """{"success":true,"data":{"limits":[$limits]}}""" }
            }
        }
    }

    @Test fun copilotReportsUsageOnlyWithoutInventingAnAllowance() {
        val source = site.copy(base = "https://api.github.com", account = "test-user")
        val metrics = QuotaClient.load(source) { uri, authorized ->
            assertEquals("https://api.github.com/users/test-user/settings/billing/ai_credit/usage", uri.toString())
            assertTrue(authorized)
            200 to """{"user":"Test-User","timePeriod":{"year":2026,"month":12},"usageItems":[
                {"product":"Copilot AI Credits","unitType":"ai-credits","grossQuantity":12.5,
                  "netQuantity":2,"tokenInput":55,"tokenOutput":22},
                {"product":"Copilot AI Credits","unitType":"ai-credits","grossQuantity":1,
                  "netQuantity":0,"tokenInput":15,"tokenOutput":9},
                {"product":"Other","unitType":"ai-credits","grossQuantity":100}]}"""
        }
        assertEquals(13.5, source.succeeded(metrics, 1L).current!!.value, 0.0)
        assertEquals(listOf(70.0, 31.0), metrics.filter { it.unit == "Token" }.map { it.value })
        assertFalse(metrics.any { it.monitorable })
    }

    @Test fun copilotChecksUserAndRejectsIncompleteData() {
        val github = site.copy(base = "https://api.github.com")
        listOf("", "../me", "test?foo", "a/b", "AA--z", "a".repeat(40)).forEach {
            assertNotNull(QuotaClient.validate(github.copy(account = it)))
        }
        assertThrows(QueryException::class.java) {
            QuotaClient.load(github.copy(account = "user")) { _, _ ->
                200 to """{"user":"other","usageItems":[{"product":"Copilot AI Credits",
                    "unitType":"ai-credits","grossQuantity":42}]}"""
            }
        }
    }

    @Test fun sub2WalletAndUsageStatsDoNotShareAlertPolicy() {
        val result = QuotaClient.load(site) { uri, _ ->
            assertEquals("https://example.invalid/gateway/v1/usage", uri.toString())
            200 to """{"mode":"unrestricted","balance":12,"remaining":12,"unit":"USD",
                "usage":{"today":{"total_tokens":42,"actual_cost":1.5},"total":{"total_tokens":78},
                "rpm":1,"tpm":100}}"""
        }
        assertEquals(listOf(Metric("余额", 12.0, "USD")), result.filter { it.monitorable })
        assertEquals(listOf(42.0, 78.0), result.filter { it.unit == "Token" }.map { it.value })
        assertEquals(6, result.size)
    }

    @Test fun sub2QuotaAndWindowsUseRemainingPercentAndEpochMillis() {
        val result = QuotaClient.load(site.copy(adapter = Adapter.SUB2)) { _, _ ->
            200 to """{"mode":"quota_limited","quota":{"limit":80,"remaining":32,"unit":"USD"},
                "remaining":32,"unit":"USD","rate_limits":[
                {"window":"5h","limit":40,"remaining":10,"reset_at":"2026-12-23T01:00:00+08:00"},
                {"window":"7d","limit":300,"remaining":0},{"window":"1d","limit":0,"remaining":0}]}"""
        }
        assertEquals(3, result.size)
        assertEquals(32.0, result.single { it.unit == "USD" }.value, 0.0)
        val five = result.single { it.name == "5H" }
        assertEquals(25.0, five.value, 0.0)
        assertEquals("%", five.unit)
        assertEquals(Instant.parse("2026-12-22T17:00:00Z").toEpochMilli(), five.resetAt)
        assertEquals(0.0, result.single { it.name == "7D" }.value, 0.0)
    }

    @Test fun sub2SubscriptionDoesNotUseNegativeUnlimitedSentinelAsMoney() {
        val sub = site.copy(adapter = Adapter.SUB2)
        val result = QuotaClient.load(sub) { _, _ ->
            200 to """{"mode":"unrestricted","unit":"USD","remaining":20,"subscription":{
                "daily_limit_usd":50,"daily_usage_usd":30,
                "weekly_limit_usd":200,"weekly_usage_usd":50,"monthly_limit_usd":null}}"""
        }
        assertEquals(mapOf("1D" to 40.0, "7D" to 75.0), result.associate { it.name to it.value })
        assertThrows(QueryException::class.java) {
            QuotaClient.load(sub) { _, _ ->
                200 to """{"mode":"unrestricted","unit":"USD","remaining":-1,"subscription":{}}"""
            }
        }
    }

    @Test fun automaticDetectionTriesOnlyKnownRoutesAndOmitsAuthorizationOnPublicStatus() {
        val paths = mutableListOf<String>()
        val result = QuotaClient.load(site) { uri, authorized ->
            assertEquals("example.invalid", uri.host)
            paths.add(uri.path)
            when (uri.path) {
                "/gateway/v1/usage" -> 404 to ""
                "/gateway/api/usage/token/" -> 200 to """{"success":true,"data":{
                    "object":"token_usage","total_available":12500,"unlimited_quota":false}}"""
                "/gateway/api/status" -> {
                    assertFalse(authorized)
                    200 to """{"success":true,"data":{"quota_per_unit":1000,"quota_display_type":"USD"}}"""
                }
                else -> throw AssertionError(uri.path)
            }
        }
        assertEquals(3, paths.size)
        assertEquals(12.5, result.first().value, 0.0)
        assertEquals("USD", result.first().unit)
    }

    @Test fun newApiDoesNotInventCurrencyOrBalanceForUnlimitedKeys() {
        val source = site.copy(adapter = Adapter.NEW_API)
        val result = QuotaClient.load(source) { _, authorized ->
            if (!authorized) 404 to "" else 200 to
                """{"success":true,"data":{"total_available":12,"unlimited_quota":false}}"""
        }
        assertEquals("额度", result.first().unit)
        assertEquals(12.0, result.first().value, 0.0)
        listOf("""{"total_available":0,"unlimited_quota":true}""", """{"total_available":0}""").forEach {
            assertThrows(QueryException::class.java) {
                QuotaClient.load(source) { _, _ -> 200 to """{"success":true,"data":$it}""" }
            }
        }
    }

    @Test fun unlimitedKeyExplainsHowToUseAccountModeWithoutSendingTheKeyAgain() {
        val failure = assertThrows(QueryException::class.java) {
            QuotaClient.load(site.copy(adapter = Adapter.NEW_API)) { uri, _ ->
                assertEquals("/gateway/api/usage/token/", uri.path)
                200 to """{"success":true,"data":{"unlimited_quota":true}}"""
            }
        }
        assertTrue(failure.hint.contains("用户访问令牌") && failure.hint.contains("用户 ID"))
    }

    private fun newApiAccount(id: String) = sourceFromJson(
        site.toJson().put("adapter", "NEW_API_USER").put("newApiUserId", id)
    )

    @Test fun newApiAccountReadsWalletAndUsageWithoutCountingSpendAsBalance() {
        val source = newApiAccount("123")
        assertEquals(mapOf("New-Api-User" to "123", "Authorization" to "Bearer example"),
            QuotaClient.headers(source, "example", authorized = true))
        assertTrue(QuotaClient.headers(source, "example", authorized = false).isEmpty())
        assertFalse(QuotaClient.headers(site, "example", authorized = true).containsKey("New-Api-User"))
        val result = QuotaClient.load(sourceFromJson(source.toJson())) { uri, authorized ->
            if (authorized) {
                assertEquals("https://example.invalid/gateway/api/user/self", uri.toString())
                200 to """{"success":true,"data":{"id":123,"status":1,"quota":250000,
                    "used_quota":1000000,"request_count":52,"email":"unused@example.invalid"}}"""
            } else {
                assertEquals("/gateway/api/status", uri.path)
                200 to """{"success":true,"data":{"quota_per_unit":500000,"quota_display_type":"CNY","usd_exchange_rate":7}}"""
            }
        }
        assertEquals(listOf(Metric("账户余额", 3.5, "CNY"), Metric("累计已用", 14.0, "CNY", monitorable = false),
            Metric("累计请求", 52.0, "次", monitorable = false)), result)
    }

    @Test fun arkUsesTheFixedReadOnlyActionAndDoesNotExposeItsSecret() {
        val headers = ArkUsage.headers("demo\nexample-only", Instant.parse("2026-12-23T01:02:03Z"))
        assertEquals("20261223T010203Z", headers["X-Date"])
        assertEquals("f897728abc142d0a0f8c9005805a0327821c6a9ee5ba2c3a265583efc1a317c8",
            headers.getValue("Authorization").substringAfter("Signature="))
        assertFalse(headers.values.any { "example-only" in it })
        assertThrows(QueryException::class.java) { ArkUsage.headers("demo", Instant.EPOCH) }
        assertThrows(QueryException::class.java) { ArkUsage.headers("demo\ninvalid\nmore", Instant.EPOCH) }
    }

    @Test fun newApiAccountRequiresMatchingIdAndSuccessAndValidQuota() {
        for (id in listOf("", "0", "-1", "12\n3", " 7", "0123", "9".repeat(30))) {
            assertNotNull(QuotaClient.validate(newApiAccount(id)))
        }
        for (body in listOf("""{"success":false,"data":{"id":123,"quota":5}}""",
            """{"success":true,"data":{"id":124,"quota":5}}""",
            """{"success":true,"data":{"id":123,"status":2,"quota":5}}""",
            """{"success":true,"data":{"id":123,"used_quota":123}}""",
            """{"success":true,"data":{"quota":0}}""")) {
            assertThrows(QueryException::class.java) {
                QuotaClient.load(newApiAccount("123")) { uri, authorized ->
                    assertTrue(authorized && uri.path.endsWith("/api/user/self"))
                    200 to body
                }
            }
        }
        val raw = QuotaClient.load(newApiAccount("123")) { _, authorized ->
            if (authorized) 200 to """{"success":true,"data":{"id":"123","quota":0}}""" else 404 to ""
        }
        assertEquals(listOf(Metric("账户余额", 0.0, "额度")), raw)
    }

    @Test fun mimoUsesSpendableAmountAndKeepsFrozenFundsSeparate() {
        val source = site.copy(base = "https://api.xiaomimimo.com/v1")
        val metrics = QuotaClient.load(source) { uri, authorized ->
            assertEquals("https://api.xiaomimimo.com/v1/platform/balance", uri.toString())
            assertTrue(authorized)
            200 to """{"object":"balance","balance_infos":[{"currency":"CNY","total_available":"12.50",
                "frozen_balance":"2.10","gift_balance":"1.00","cash_balance":"11.50"}]}"""
        }
        assertEquals(Metric("可用余额", 10.4, "CNY"), metrics.single { it.monitorable })
        assertEquals(2.1, metrics.single { it.name == "冻结金额" }.value, 0.0)
    }

    @Test fun mimoUsesPersonalPlanCreditsAndUtcEndTime() {
        val source = site.copy(base = "https://token-plan-cn.xiaomimimo.com")
        val metrics = QuotaClient.load(source) { uri, authorized ->
            assertTrue(authorized)
            assertEquals("${source.base}/v1/platform/token_plan", uri.toString())
            200 to """{"object":"token_plan","period":{"end_at":"2026-12-31 16:00:00"},
                "quota":{"total_credits":1000,"used_credits":580,"remaining_credits":420}}"""
        }
        assertEquals(Metric("剩余积分", 420.0, "积分", 1000.0,
            Instant.parse("2026-12-31T16:00:00Z").toEpochMilli()), metrics.first())
        assertEquals(42.0, metrics.single { it.unit == "%" }.value, 0.0)
        assertThrows(QueryException::class.java) {
            QuotaClient.load(source) { _, _ -> 200 to """{"object":"token_plan","quota":{"used_credits":100}}""" }
        }
    }

    @Test fun arkAccountReadsOnlyVerifiedAgentPlanWindows() {
        val source = sourceFromJson(site.toJson().put("adapter", "ARK")
            .put("base", "https://ark.cn-beijing.volcengineapi.com"))
        val metrics = QuotaClient.load(source) { uri, authorized ->
            assertTrue(authorized)
            assertEquals("${source.base}/?Action=GetAFPUsage&Version=2024-01-01", uri.toString())
            200 to """{"Result":{"AFPFiveHour":{"Quota":"50","Used":"12.5","ResetTime":1797976800000},
                "AFPDaily":{"Quota":"0","Used":"0"},"AFPWeekly":{"Quota":"500","Used":"500"},
                "AFPMonthly":{"Quota":"100","Used":"-5"}}}"""
        }
        assertEquals(listOf(Metric("5H", 75.0, "%", 100.0, 1797976800000),
            Metric("7D", 0.0, "%", 100.0)), metrics)
        assertThrows(QueryException::class.java) {
            QuotaClient.load(source) { _, _ -> 200 to """{"ResponseMetadata":{"Error":{"Code":"AccessDenied"}}}""" }
        }
    }

    @Test fun rejectsRedirectsAndNeverEchoesServerContent() {
        mapOf(302 to Issue.QUERY, 401 to Issue.AUTH, 503 to Issue.SERVICE, 429 to Issue.QUERY)
            .forEach { (status, expected) ->
                var calls = 0
                val failure = assertThrows(QueryException::class.java) {
                    QuotaClient.load(site) { _, _ ->
                        calls++
                        status to """{"error":{"message":"private-marker"}}"""
                    }
                }
                assertEquals(1, calls)
                assertEquals(expected, failure.issue)
                assertFalse(failure.hint.contains("private-marker"))
            }
        val inactive = assertThrows(QueryException::class.java) {
            QuotaClient.load(site) { _, _ -> 401 to """{"error":{"code":"USER_INACTIVE"}}""" }
        }
        assertEquals(Issue.ACCOUNT, inactive.issue)
    }
}
