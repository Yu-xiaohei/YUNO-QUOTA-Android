package io.yuno.quota

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageSnapshotTest {
    private val now = 1800000000000L
    private val codex = """{"capturedAt":1799999970,"rateLimits":{"primary":{
        "usedPercent":58,"windowDurationMins":300,"resetsAt":1800000600},
        "secondary":{"usedPercent":100,"windowDurationMins":10080,"resetsAt":1800030000}}}"""
    private val claude = """{"capturedAt":1799999970,"rate_limits":{
        "five_hour":{"used_percentage":23.5,"resets_at":1800000600},
        "seven_day":{"used_percentage":0,"resets_at":1800030000}}}"""

    @Test fun codexShowsRemainingInsteadOfUsedAndKeepsCaptureTime() {
        val snapshot = parseUsage(Adapter.CODEX_USAGE, codex, now)
        assertEquals(1799999970000L, snapshot.at)
        assertEquals(listOf(Metric("5H", 42.0, "%", 100.0, 1800000600000),
            Metric("7D", 0.0, "%", 100.0, 1800030000000)), snapshot.metrics)
        assertEquals("15min", parseUsage(Adapter.CODEX_USAGE,
            codex.replace(":300,", ":15,"), now).metrics.first().name)
    }

    @Test fun claudeSupportsFractionsMissingWindowsAndExpiredResets() {
        val snapshot = parseUsage(Adapter.CLAUDE_USAGE, claude, now)
        assertEquals(listOf("76.5%", "100%"), snapshot.metrics.map { it.display() })
        assertEquals("7D", parseUsage(Adapter.CLAUDE_USAGE, claude, now + 600000).metrics.single().name)
        assertEquals("5H", parseUsage(Adapter.CLAUDE_USAGE,
            claude.replace("seven_day", "unrelated"), now).metrics.single().name)
        assertThrows(QueryException::class.java) { parseUsage(Adapter.CLAUDE_USAGE, claude, now + 30000000) }
    }

    @Test fun rejectsWrongProviderInvalidPercentageFutureAndRegressingSnapshots() {
        for (raw in listOf("[]", "{}", codex, claude.replace("23.5", "101"), claude.replace("23.5", "null"),
            claude.replace("23.5", "-1"), claude.replace("1799999970", "1800050000"))) {
            assertThrows(QueryException::class.java) { parseUsage(Adapter.CLAUDE_USAGE, raw, now) }
        }
        assertThrows(QueryException::class.java) { parseUsage(Adapter.CODEX_USAGE, codex, now, now) }
    }

    @Test fun cannotSendDocumentPermissionToAnApi() {
        val source = Source("id", "Codex", "", "https://chatgpt.com", Adapter.CODEX_USAGE)
        assertThrows(QueryException::class.java) { QuotaClient.load(source) { _, _ -> error("Network") } }
        assertEquals(Adapter.SUB2, Adapter.AUTO.resolve("chatgpt.com"))
    }

    @Test fun obsoleteFileAndComputerConnectionsStopWithoutLosingHistory() {
        val old = Source("id", "Codex", "", "https://chatgpt.com", Adapter.CODEX_USAGE, updated = now)
        val migrated = sourceFromJson(old.toJson())
        assertFalse(migrated.active)
        assertEquals(old.id, migrated.id)
        assertEquals(old.updated, migrated.updated)
        assertTrue(migrated.error.contains("手机"))
        val connected = old.copy(base = "https://192.168.1.23:8767", path = "v1/codex")
        val converted = sourceFromJson(connected.toJson())
        assertFalse(converted.active)
        assertEquals(connected.updated, converted.updated)
        assertEquals(connected.id, converted.id)
        assertTrue(QuotaClient.validate(connected) != null)
        assertThrows(QueryException::class.java) { QuotaClient.query(connected, "content://local/doc") }
    }

    @Test fun phoneCodexUsesTheCodexBucketAndKeepsTheOfficialCounters() {
        val raw = org.json.JSONObject(codex)
        val bucket = raw.getJSONObject("rateLimits")
            .put("credits", org.json.JSONObject("""{"hasCredits":true,"balance":"16.75","unlimited":false}"""))
        raw.put("rateLimitsByLimitId", org.json.JSONObject().put("codex", bucket))
        raw.put("rateLimits", org.json.JSONObject())
        raw.put("rateLimitResetCredits", org.json.JSONObject().put("availableCount", 2))
        raw.remove("capturedAt")
        val sample = parseUsage(Adapter.CODEX_USAGE, raw.toString(), now)
        assertEquals(now, sample.at)
        assertEquals(listOf(42.0, 0.0, 16.75, 2.0), sample.metrics.map { it.value })
    }

    @Test fun phoneSubscriptionIsNotSentToTheGenericApiTransport() {
        val source = Source("id", "Codex", "", "https://chatgpt.com", Adapter.CODEX_USAGE, path = "phone/codex")
        assertEquals(source, sourceFromJson(source.toJson()))
        assertEquals(null, QuotaClient.validate(source))
        assertThrows(QueryException::class.java) { QuotaClient.load(source) { _, _ -> error("Network") } }
    }

    @Test fun codexShowsAvailableCreditsWithoutMakingUpAMonetaryBalance() {
        val result = parseUsage(Adapter.CODEX_USAGE, codex.replaceFirst("{",
            """{"credits":12.5,"resetCount":2,"""), now)
        assertEquals(listOf("5H", "7D", "可用积分", "可用重置"), result.metrics.map { it.name })
        assertEquals("积分", result.metrics[2].unit)
        assertFalse(result.metrics.last().monitorable)
    }
}
