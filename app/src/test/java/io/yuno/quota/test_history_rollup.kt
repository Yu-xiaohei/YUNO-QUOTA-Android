package io.yuno.quota

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class HistoryRollupTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun ms(value: String) = Instant.parse(value).toEpochMilli()
    private fun point(at: String, value: Double) = HistoryRow.sample("original", Metric("余额", value, "USD"), ms(at))

    @Test fun chartPageReadsOnlyTheRequestedBucketsAndOneLookahead() {
        val start = ms("2026-02-01T17:01:00Z")
        var consumed = 0
        val rows = (0..10_000).asSequence().map {
            consumed++
            HistoryRow.sample("id", Metric("余额", it.toDouble(), "USD"), start - it * 3_600_000L)
        }.asIterable()
        val first = rows.page(1, zone, 0)
        assertEquals(26, consumed)
        assertEquals((23 downTo 0).map(Int::toDouble), first.rows.map { it.last })
        assertEquals(true, first.hasOlder)
        val second = rows.page(1, zone, 24)
        assertEquals(0, second.newerOffset)
        assertEquals((47 downTo 24).map(Int::toDouble), second.rows.map { it.last })
        val oldest = rows.take(51).page(1, zone, 48)
        assertEquals(24, oldest.newerOffset)
        assertFalse(oldest.hasOlder)
        assertEquals(30, rows.page(2, zone, 0).rows.size)
        assertEquals(12, rows.page(3, zone, 0).rows.size)
    }

    @Test fun descendingPagesKeepOpeningClosingAndCountsAcrossGaps() {
        val rows = listOf(point("2026-02-04T17:01:00Z", 9.0), point("2026-02-01T17:51:00Z", 1.0),
            point("2026-02-01T17:01:00Z", 8.0))
        assertEquals(rows.reversed().rollup(1, zone).map { it.bucket }.toList(), rows.page(1, zone, 0).rows)
    }

    @Test fun chartHitsFollowActualTimeIncludingGapsAndClampedEdges() {
        val rows = listOf(0L, 10L, 100L).map { Bucket(it, 2.0, 2.0, 2.0, 2.0, 1) }
        assertEquals(0, rows.nearestPoint(-.1f))
        assertEquals(1, rows.nearestPoint(.09f))
        assertEquals(1, rows.nearestPoint(.54f))
        assertEquals(2, rows.nearestPoint(.56f))
        assertEquals(2, rows.nearestPoint(1.1f))
        assertEquals(0, rows.take(1).nearestPoint(.99f))
        assertEquals(-1, emptyList<Bucket>().nearestPoint(0f))
    }

    @Test fun repeatedCompactionMatchesDirectAggregationWithoutLosingExtremes() {
        val rows = listOf(
            point("2026-02-01T17:01:00Z", 8.0), point("2026-02-01T17:02:00Z", 31.0),
            point("2026-02-01T17:12:00Z", 3.0), point("2026-02-01T17:14:00Z", 6.0),
            point("2026-02-01T18:10:00Z", 4.0), point("2026-02-02T18:11:00Z", 12.0)
        )
        val hourly = rows.rollup(1, zone).toList()
        val daily = hourly.rollup(2, zone).toList()
        val monthly = daily.rollup(3, zone).toList()
        assertEquals(3, hourly.size)
        assertEquals(2, daily.size)
        assertEquals(rows.rollup(3, zone).toList(), monthly)
        assertEquals(monthly, monthly.rollup(3, zone).toList())
        assertEquals(Bucket(ms("2026-01-31T16:00:00Z"), 8.0, 12.0, 31.0, 3.0, 6), monthly.single().bucket)
    }

    @Test fun separatesCurrencySourcesAndLocalCalendarDays() {
        val first = point("2026-02-01T15:59:00Z", 10.0)
        val second = point("2026-02-01T16:00:00Z", 22.0)
        val days = listOf(first, second).rollup(2, zone).toList()
        assertEquals(2, days.size)
        val item = first.coarsen(2, zone)
        assertFalse(item.sameBucket(item.copy(unit = "CNY")))
        assertFalse(item.sameBucket(item.copy(name = "密钥额度")))
        assertFalse(item.sameBucket(item.copy(id = "other")))
        assertThrows(IllegalArgumentException::class.java) { item.coarsen(1, zone) }
    }

    @Test fun distinctInstantsDuringAutumnClockChangeStaySeparate() {
        val rows = listOf(
            point("2024-11-03T05:05:00Z", 8.0), point("2024-11-03T06:05:00Z", 7.0)
        )
        val newYork = ZoneId.of("America/New_York")
        assertEquals(2, rows.rollup(1, newYork).count())
        assertEquals(1, rows.rollup(2, newYork).count())
    }

    @Test fun mergeUsesOriginalTimesRegardlessOfInputOrder() {
        val a = point("2026-02-01T17:01:00Z", 42.0).coarsen(1, zone)
        val b = point("2026-02-01T17:59:00Z", 13.0).coarsen(1, zone)
        assertEquals(a.combine(b), b.combine(a))
        assertEquals(-29.0, b.combine(a).bucket.run { last - first }, 0.0)
    }

    @Test fun backupOmitsOldIdentityAndRejectsInvalidAggregates() {
        val row = point("2026-02-01T17:01:00Z", 42.0).coarsen(1, zone)
        val encoded = row.encode()
        assertFalse(encoded.toString().contains("original"))
        assertEquals(row.copy(id = "new"), HistoryRow.decode("new", encoded))
        encoded.put(encoded.length() - 1, -2)
        assertThrows(IllegalArgumentException::class.java) { HistoryRow.decode("new", encoded) }
    }
}
