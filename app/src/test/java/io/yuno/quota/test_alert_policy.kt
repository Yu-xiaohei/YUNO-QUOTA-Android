package io.yuno.quota

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertPolicyTest {
    private val history = mutableMapOf<String, Long>()
    private val all = Issue.values().toSet()
    private val usd = Metric("余额", 3.0, "USD")
    private val calls = Metric("剩余次数", 4.0, "次")
    private val defaults = mapOf("USD" to 5.0, "次" to 10.0)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val start = ZonedDateTime.of(2026, 12, 22, 23, 40, 0, 0, zone)
        .toInstant().toEpochMilli()

    private fun at(minutes: Int) = AlertPolicy(history, start + minutes * 60_000L)

    @Test fun providerAccountAndKeyLimitsCanInheritOrOptOutIndependently() {
        val first = Source("one", "测试", "主", "https://example.invalid/v1", Adapter.AUTO)
        val second = first.copy(id = "two", rev = "two")
        val other = Source("three", "测试", "副", "https://example.invalid/", Adapter.AUTO)
        val outside = Source("four", "测试", "主", "https://other.invalid", Adapter.AUTO)
        val original = Dashboard(listOf(first, second, other, outside), limits = defaults)
        val edited = original.setLimit(first, AlertScope.PROVIDER, "USD", 10.0)
            .setLimit(first, AlertScope.ACCOUNT, "USD", 8.0)
            .setLimit(first, AlertScope.KEY, "USD", -1.0)
        val loaded = dashboardFromJson(edited.encode())
        assertEquals(listOf(-1.0, 8.0, 10.0, 5.0), loaded.sources.map { loaded.resolvedLimits(it)["USD"] })
        val inherited = loaded.setLimit(first, AlertScope.KEY, "USD", null)
            .setLimit(first, AlertScope.ACCOUNT, "USD", null)
        assertEquals(10.0, inherited.resolvedLimits(inherited.sources.first())["USD"])
        assertEquals(defaults["次"], inherited.resolvedLimits(inherited.sources.first())["次"])
    }

    @Test fun onlyRemainingAmountsStrictlyBelowEnabledLimitsQualify() {
        val metrics = listOf(
            usd, calls, Metric("已用", 1.0, "USD", monitorable = false), Metric("余额", 0.0, "CNY"),
            Metric("剩余额度", 5.0, "USD"), Metric("无效值", Double.NaN, "USD")
        )
        assertEquals(listOf(calls), at(0).low("a", "g", metrics, defaults, mapOf("USD" to -1.0), 0))
        assertEquals(listOf(usd, calls), at(0).low("b", "g", metrics, defaults, emptyMap(), 0))
        assertTrue(at(0).low("c", "g", listOf(usd), defaults, mapOf("USD" to 2.0), 0).isEmpty())
    }

    @Test fun recoveryRearmsOnlyRecoveredMetricAndRepeatUsesLastAlert() {
        fun refresh(minute: Int, amount: Double, repeat: Int = 0) = at(minute).low(
            "a", "g", listOf(usd.copy(value = amount), calls), defaults, emptyMap(), repeat
        )
        assertEquals(listOf(usd, calls), refresh(0, 3.0))
        assertTrue(refresh(60, 2.0).isEmpty())
        assertTrue(refresh(61, 5.0).isEmpty())
        assertEquals(listOf(usd), refresh(62, 3.0))
        assertEquals(listOf(calls), refresh(63, 3.0, 10))
        assertTrue(refresh(71, 3.0, 10).isEmpty())
        assertEquals(listOf(usd), refresh(72, 3.0, 10))
    }

    @Test fun muteCoversEverySourceInOneAccountButNeverItsErrors() {
        fun refresh(minute: Int, id: String, group: String) =
            at(minute).low(id, group, listOf(usd, calls), defaults, emptyMap(), 5)

        assertEquals(2, refresh(0, "a", "shared").size)
        at(0).mute("shared", today = false, zone)
        assertTrue(refresh(59, "a", "shared").isEmpty())
        assertTrue(refresh(59, "b", "shared").isEmpty())
        assertTrue(at(59).issue("a", Issue.AUTH, all, 3))
        assertEquals(2, refresh(59, "c", "other").size)
        assertEquals(2, refresh(60, "b", "shared").size)
    }

    @Test fun todayEndsAtLocalMidnight() {
        at(0).mute("g", today = true, zone)
        assertTrue(at(19).low("a", "g", listOf(usd), defaults, emptyMap(), 0).isEmpty())
        assertEquals(listOf(usd), at(20).low("a", "g", listOf(usd), defaults, emptyMap(), 0))
    }

    @Test fun blockedChannelsDoNotConsumeAnAlert() {
        val blocked = AlertPolicy(history, start, lowAllowed = false, issuesAllowed = false)
        assertTrue(blocked.low("a", "g", listOf(usd), defaults, emptyMap(), 0).isEmpty())
        assertFalse(blocked.issue("a", Issue.AUTH, all, 2))
        assertFalse(blocked.offline(listOf(Issue.NETWORK), 0, true))

        assertEquals(listOf(usd), at(1).low("a", "g", listOf(usd), defaults, emptyMap(), 0))
        assertTrue(at(1).issue("a", Issue.AUTH, all, 2))
        assertTrue(at(1).offline(listOf(Issue.NETWORK), 0, true))
        at(2).clear("a")
        assertFalse(at(2).hasLow("a"))
        assertEquals(listOf(usd), at(2).low("a", "g", listOf(usd), defaults, emptyMap(), 0))
    }

    @Test fun serviceAndQueryNeedConsecutiveFailuresPerSourceAndIncident() {
        fun check(id: String, issue: Issue?) = at(0).issue(id, issue, all, 2)
        assertFalse(check("a", Issue.SERVICE))
        assertFalse(check("b", Issue.SERVICE))
        assertFalse(check("a", Issue.QUERY))
        assertTrue(check("a", Issue.QUERY))
        assertFalse(check("a", Issue.QUERY))
        assertTrue(check("b", Issue.SERVICE))
        assertFalse(check("b", null))
        assertFalse(check("b", Issue.SERVICE))
        assertTrue(check("b", Issue.SERVICE))
    }

    @Test fun immediateIssuesRespectEnabledSetAndClearOnlyOneSource() {
        assertFalse(at(0).issue("a", Issue.AUTH, emptySet(), 3))
        assertTrue(at(1).issue("a", Issue.AUTH, all, 3))
        assertFalse(at(2).issue("a", Issue.AUTH, all, 3))
        assertTrue(at(3).issue("a", Issue.ACCOUNT, all, 3))
        assertTrue(at(3).issue("b", Issue.AUTH, all, 3))
        at(4).clear("a")
        assertTrue(at(5).issue("a", Issue.ACCOUNT, all, 3))
        assertFalse(at(5).issue("b", Issue.AUTH, all, 3))
        assertFalse(at(6).issue("b", Issue.NETWORK, all, 1))
    }

    @Test fun newFailureStreakDoesNotRetainAnObsoleteNotification() {
        assertTrue(at(0).issue("a", Issue.AUTH, all, 2))
        assertTrue(at(0).hasIssue("a"))
        assertFalse(at(1).issue("a", Issue.SERVICE, all, 2))
        assertFalse(at(1).hasIssue("a"))
        assertTrue(at(2).issue("a", Issue.SERVICE, all, 2))
        assertTrue(at(2).hasIssue("a"))
        assertFalse(at(3).issue("a", null, all, 2))
        assertFalse(at(3).hasIssue("a"))
    }

    @Test fun networkIsOneTimedEventRegardlessOfSourceCountAndEmptyRefreshes() {
        val down = listOf(Issue.NETWORK, Issue.NETWORK)
        assertFalse(at(0).offline(down, 5, true))
        assertFalse(at(4).offline(emptyList(), 5, true))
        assertTrue(at(5).offline(listOf(Issue.NETWORK), 5, true))
        assertFalse(at(12).offline(down, 5, true))
        assertFalse(at(13).offline(listOf(Issue.NETWORK, null), 5, true))
        assertFalse(at(14).offline(down, 5, true))
        assertFalse(at(20).offline(down, 5, false))
        assertFalse(at(21).offline(down, 5, true))
        assertTrue(at(26).offline(down, 5, true))
    }
}
