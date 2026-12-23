package io.yuno.quota

import org.junit.Assert.*
import org.junit.Test

class QuotaModelTest {
    @Test fun notificationSettingsUseTheIslandPageName() {
        assertEquals("通知与悬浮岛", Page.STATUS.title)
    }

    @Test fun compactReadingsOmitLabelsAndPreserveMagnitude() {
        fun chip(value: Double, unit: String) = Metric("账户余额", value, unit).islandText()
        assertEquals("13.85$", chip(13.85, "USD"))
        assertEquals("¥123.46", chip(123.4567, "CNY"))
        assertEquals("42%", chip(42.0, "%"))
        assertEquals("0.00$", chip(0.0, "USD"))
        assertEquals("1200", chip(1200.0, "剩余积分"))
        assertEquals("-2.46$", chip(-2.46, "USD"))
        assertEquals("1.2E8$", chip(123456789.0, "USD"))
        assertEquals("¥1E-6", chip(0.000001, "CNY"))
    }

    @Test fun persistedDashboardRetainsIndependentSettings() {
        val first = Source("one", "测试", "主账户", "https://example.org", Adapter.CUSTOM,
            path = "/balance", field = "data.amount", limits = mapOf("USD" to 1.5), pinned = true,
            metrics = listOf(Metric("余额", 2.5, "USD"), Metric("5H", 0.0, "%", 100.0, 42L)),
            selected = 1, preferred = "5H:%")
        val extra = first.copy(id = "two", rev = "other", keyName = "额外", active = false)
        val state = Dashboard(listOf(first, extra), "one", minutes = 7, continuous = true,
            lock = true, limits = emptyMap(), enabledIssues = setOf(Issue.AUTH), rawDays = 120)
        assertEquals(state, dashboardFromJson(state.encode()))
    }

    @Test fun acceptsOnlyWholeMinutes() {
        listOf("1", "7", "120").forEach { assertEquals(it.toInt(), refreshMinutes(it)) }
        listOf("0", "121", "-1", "1.5", "", "１", " 5", "+1", "99999999999").forEach {
            assertNull(refreshMinutes(it))
        }
    }

    @Test fun sharedQuotaIsNotAddedAcrossKeys() {
        val source = Source("a", "测试服务", "主账号", "https://example.org", Adapter.AUTO,
            metrics = listOf(Metric("余额", 13.85, "USD")))
        val extra = source.copy(id = "b", groupId = source.groupId)
        val dashboard = Dashboard(sources = listOf(source, extra), primary = extra.id)
        assertEquals(listOf(extra), dashboard.accounts())
        assertEquals("13.85$", extra.current?.display())
    }

    @Test fun liveKeysRepresentAnAccountBeforePausedImports() {
        val paused = Source("a", "测试服务", "", "https://example.org", Adapter.AUTO, active = false)
        val live = paused.copy(id = "b", active = true)
        val d = Dashboard(sources = listOf(paused, live), primary = paused.id)
        assertEquals(live, d.main)
        assertEquals(listOf(live), d.accounts())
        assertEquals(paused, d.copy(sources = listOf(paused)).main)
    }

    @Test fun missingAndFailedResultsDoNotMasqueradeAsZero() {
        val source = Source("a", "甲", "", "https://example.org", Adapter.AUTO)
        assertNull(source.current)
        val result = source.succeeded(listOf(Metric("5H", 42.0, "%")), 12L)
        val failure = result.copy(error = "超时")
        assertEquals(12L, failure.updated)
        assertEquals("42%", failure.current?.display())
    }

    @Test fun liveNotificationRequiresAnExplicitSessionAndFreshReadings() {
        val now = 1_800_000_000_000L
        val initial = Source("a", "测试", "", "https://example.org", Adapter.AUTO)
            .succeeded(listOf(Metric("5H", 42.0, "%", 100.0, now + 10_000)), now)
        val session = Dashboard(listOf(initial), continuous = true, island = true)
        assertTrue(session.requestLiveUpdate(now))
        assertFalse(session.copy(island = false).requestLiveUpdate(now))
        assertFalse(session.copy(continuous = false).requestLiveUpdate(now))
        assertFalse(session.copy(sources = listOf(initial.copy(error = "网络不可用"))).requestLiveUpdate(now))
        assertFalse(session.requestLiveUpdate(now + 11_000))
        val wallet = session.copy(sources = listOf(initial.copy(metrics = listOf(Metric("余额", 2.0, "USD")))))
        assertTrue(wallet.requestLiveUpdate(now))
        assertFalse(wallet.requestLiveUpdate(now + 60 * 60_000))
    }

    @Test fun islandPayloadKeepsTheSelectedValueAndEscapesNames() {
        val title = "测试\"账户\""
        val envelope = islandParams(title, "42%", "5H 42% · 7D 16%").getJSONObject("param_v2")
        assertEquals("quota_monitor", envelope.getString("business"))
        assertEquals(title, envelope.getJSONObject("baseInfo").getString("title"))
        assertEquals("42%", envelope.getJSONObject("param_island").getJSONObject("bigIslandArea")
            .getJSONObject("imageTextInfoLeft").getJSONObject("textInfo").getString("title"))
        assertFalse(envelope.getBoolean("enableFloat"))
    }

    @Test fun selectedWindowFollowsNameAndUnitNotNewOrdering() {
        val five = Metric("5H", 42.0, "%")
        val week = Metric("7D", 12.0, "%")
        val source = Source("a", "乙", "", "https://example.org", Adapter.AUTO,
            metrics = listOf(five, week), selected = 1)
        assertEquals(week, source.succeeded(listOf(week, five), 30L).current)
        assertNull(source.succeeded(listOf(five), 30L).current)
    }
}
