package io.yuno.quota

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import org.json.JSONArray

data class Bucket(
    val start: Long, val first: Double, val last: Double,
    val high: Double, val low: Double, val count: Int
)

internal fun List<Bucket>.timePosition(row: Bucket): Float {
    val span = last().start - first().start
    return if (span == 0L) .5f else (row.start - first().start).toFloat() / span
}

internal fun List<Bucket>.nearestPoint(fraction: Float): Int =
    indices.minByOrNull { kotlin.math.abs(timePosition(this[it]) - fraction) } ?: -1

private const val RAW = 0
private const val HOUR = 1
private const val DAY = 2
private const val MONTH = 3

private fun boundary(time: Long, tier: Int, zone: ZoneId): Long {
    val local = Instant.ofEpochMilli(time).atZone(zone)
    return when (tier) {
        HOUR -> local.truncatedTo(ChronoUnit.HOURS)
        DAY -> local.toLocalDate().atStartOfDay(zone)
        MONTH -> local.toLocalDate().withDayOfMonth(1).atStartOfDay(zone)
        else -> return time
    }.toInstant().toEpochMilli()
}

// Keep original sample timestamps even when the visible bucket spans a month.
internal data class HistoryRow(
    val id: String, val name: String, val unit: String, val tier: Int,
    val firstAt: Long, val lastAt: Long, val bucket: Bucket
) {
    fun coarsen(target: Int, zone: ZoneId): HistoryRow {
        require(target in tier..MONTH)
        if (tier == target) return this
        return copy(tier = target, bucket = bucket.copy(start = boundary(firstAt, target, zone)))
    }

    fun sameBucket(other: HistoryRow) = id == other.id && name == other.name &&
        unit == other.unit && tier == other.tier && bucket.start == other.bucket.start

    fun combine(other: HistoryRow): HistoryRow {
        require(sameBucket(other))
        return copy(
            firstAt = minOf(firstAt, other.firstAt), lastAt = maxOf(lastAt, other.lastAt),
            bucket = Bucket(
                bucket.start,
                if (firstAt <= other.firstAt) bucket.first else other.bucket.first,
                if (lastAt >= other.lastAt) bucket.last else other.bucket.last,
                maxOf(bucket.high, other.bucket.high), minOf(bucket.low, other.bucket.low),
                Math.addExact(bucket.count, other.bucket.count)
            )
        )
    }

    fun encode(): JSONArray = JSONArray().put(name).put(unit).put(tier).put(bucket.start)
        .put(firstAt).put(lastAt).put(bucket.first).put(bucket.last)
        .put(bucket.high).put(bucket.low).put(bucket.count)

    companion object {
        fun sample(id: String, metric: Metric, time: Long) = HistoryRow(
            id, metric.name, metric.unit, RAW, time, time,
            Bucket(time, metric.value, metric.value, metric.value, metric.value, 1)
        )

        fun decode(id: String, row: JSONArray): HistoryRow {
            require(row.length() == 11 && row.get(0) is String && row.get(1) is String)
            require((2..10).all { row.get(it) is Number && row.getDouble(it).isFinite() })
            val name = row.getString(0)
            val unit = row.getString(1)
            val tier = row.getInt(2)
            val firstAt = row.getLong(4)
            val lastAt = row.getLong(5)
            val bucket = Bucket(
                row.getLong(3), row.getDouble(6), row.getDouble(7),
                row.getDouble(8), row.getDouble(9), row.getInt(10)
            )
            require(name.isNotBlank() && name.length <= 128 && unit.isNotBlank() && unit.length <= 64)
            require(tier in RAW..MONTH && tier.toDouble() == row.getDouble(2))
            require(bucket.start in 0..firstAt && lastAt in firstAt..253402300799999L)
            require(bucket.count > 0 && bucket.count.toDouble() == row.getDouble(10))
            require(bucket.first in bucket.low..bucket.high && bucket.last in bucket.low..bucket.high)
            if (tier == RAW) require(bucket.start == firstAt && bucket.count == 1)
            if (bucket.count == 1) require(firstAt == lastAt && bucket.low == bucket.high)
            return HistoryRow(id, name, unit, tier, firstAt, lastAt, bucket)
        }
    }
}

// Rows for a series are contiguous and ordered by time, in either direction.
internal fun Iterable<HistoryRow>.rollup(tier: Int, zone: ZoneId): Sequence<HistoryRow> = sequence {
    var previous: HistoryRow? = null
    for (row in this@rollup) {
        val next = row.coarsen(tier, zone)
        previous = if (previous != null && previous.sameBucket(next)) {
            previous.combine(next)
        } else {
            if (previous != null) yield(previous)
            next
        }
    }
    if (previous != null) yield(previous)
}

internal data class HistoryPage(val rows: List<Bucket>, val hasOlder: Boolean, val newerOffset: Int)

internal fun Iterable<HistoryRow>.page(tier: Int, zone: ZoneId, offset: Int): HistoryPage {
    val size = when (tier) {
        HOUR -> 24
        DAY -> 30
        MONTH -> 12
        else -> error("未知的历史统计周期")
    }
    val rows = rollup(tier, zone).drop(offset).take(size + 1).map(HistoryRow::bucket).toList()
    return HistoryPage(rows.take(size).asReversed(), rows.size > size, maxOf(0, offset - size))
}

private const val DB_NAME = "quota_history.db"
private const val COLUMNS =
    "source_id,metric,unit,tier,start_at,first_at,last_at,opening,closing,highest,lowest,samples"

private class HistoryDb(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE history(
                source_id TEXT NOT NULL, metric TEXT NOT NULL, unit TEXT NOT NULL,
                tier INTEGER NOT NULL, start_at INTEGER NOT NULL,
                first_at INTEGER NOT NULL, last_at INTEGER NOT NULL,
                opening REAL NOT NULL, closing REAL NOT NULL, highest REAL NOT NULL,
                lowest REAL NOT NULL, samples INTEGER NOT NULL,
                PRIMARY KEY(source_id,metric,unit,tier,start_at)
            ) WITHOUT ROWID"""
        )
        db.execSQL("CREATE INDEX history_expiry ON history(tier,last_at)")
        db.execSQL("CREATE INDEX history_latest ON history(source_id,last_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("历史数据库版本不匹配")
    }
}

private fun Cursor.row() = HistoryRow(
    getString(0), getString(1), getString(2), getInt(3), getLong(5), getLong(6),
    Bucket(getLong(4), getDouble(7), getDouble(8), getDouble(9), getDouble(10), getInt(11))
)

private fun Cursor.rows() = generateSequence { if (moveToNext()) row() else null }.asIterable()

private inline fun <T> SQLiteDatabase.write(block: SQLiteDatabase.() -> T): T {
    beginTransaction()
    try {
        val result = block()
        setTransactionSuccessful()
        return result
    } finally {
        endTransaction()
    }
}

private fun SQLiteDatabase.insertRow(row: HistoryRow) = with(row) {
    execSQL(
        "INSERT INTO history ($COLUMNS) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
        arrayOf<Any>(id, name, unit, tier, bucket.start, firstAt, lastAt, bucket.first,
            bucket.last, bucket.high, bucket.low, bucket.count)
    )
}

object History {
    private var helper: HistoryDb? = null

    @Synchronized private fun db(context: Context): SQLiteDatabase {
        val instance = helper ?: HistoryDb(context.applicationContext).also { helper = it }
        return instance.writableDatabase
    }

    fun record(context: Context, source: Source) {
        if (source.id.isBlank() || source.updated <= 0L || source.metrics.isEmpty()) return
        db(context).write {
            // Check while holding the database writer lock so deletion cannot race a late response.
            if (Store.snapshot(context).sources.none { it.id == source.id && it.rev == source.rev }) return@write
            // Never reinsert a stale refresh, even if its raw samples were already compacted.
            val recent = rawQuery(
                "SELECT 1 FROM history WHERE source_id=? AND last_at>=? LIMIT 1",
                arrayOf(source.id, source.updated.toString())
            ).use { it.moveToFirst() }
            if (recent) return@write
            source.metrics.filter { it.value.isFinite() }.distinctBy { it.name to it.unit }.forEach {
                insertRow(HistoryRow.sample(source.id, it, source.updated))
            }
        }
    }

    internal fun load(context: Context, id: String, metric: Metric, period: String, offset: Int = 0): HistoryPage {
        val tier = when (period) {
            "hour" -> HOUR
            "day" -> DAY
            "month" -> MONTH
            else -> throw IllegalArgumentException("未知的历史统计周期")
        }
        return db(context).rawQuery(
            "SELECT $COLUMNS FROM history WHERE source_id=? AND metric=? AND unit=? AND tier<=? ORDER BY last_at DESC",
            arrayOf(id, metric.name, metric.unit, tier.toString())
        ).use { it.rows().page(tier, ZoneId.systemDefault(), offset) }
    }

    fun delete(context: Context, id: String?, before: Long = Long.MAX_VALUE) {
        // A compressed row spanning the cutoff must survive; its newer samples cannot be split out.
        if (id == null) db(context).delete("history", "last_at<?", arrayOf(before.toString()))
        else db(context).delete("history", "source_id=? AND last_at<?", arrayOf(id, before.toString()))
    }

    fun count(context: Context, id: String? = null, before: Long = Long.MAX_VALUE): Long {
        val query = "SELECT COUNT(*) FROM history WHERE last_at<?"
        val cursor = if (id == null) db(context).rawQuery(query, arrayOf(before.toString()))
        else db(context).rawQuery("$query AND source_id=?", arrayOf(before.toString(), id))
        return cursor.use { it.moveToFirst(); it.getLong(0) }
    }

    fun bytes(context: Context): Long {
        val path = context.getDatabasePath(DB_NAME).absolutePath
        return listOf("", "-wal", "-shm", "-journal").sumOf { File(path + it).length() }
    }

    fun compact(context: Context, rawDays: Int, hourDays: Int, dayDays: Int) {
        if (rawDays < 0) return
        val zone = ZoneId.systemDefault()
        val now = Instant.now().atZone(zone)
        val limits = listOf(rawDays, hourDays, dayDays)
        db(context).write {
            for ((from, days) in limits.withIndex()) {
                if (days < 0) break
                val target = from + 1
                val cutoff = boundary(now.minusDays(days.toLong()).toInstant().toEpochMilli(), target, zone)
                val filter = "tier=? AND last_at<?"
                val args = arrayOf(from.toString(), cutoff.toString())
                val merged = rawQuery(
                    "SELECT $COLUMNS FROM history WHERE $filter ORDER BY source_id,metric,unit,first_at", args
                ).use { it.rows().rollup(target, zone).toList() }
                if (merged.isEmpty()) continue
                // Only completed intervals move, so one source row cannot be counted by two tiers.
                delete("history", filter, args)
                for (row in merged) {
                    val where = "source_id=? AND metric=? AND unit=? AND tier=? AND start_at=?"
                    val key = arrayOf(row.id, row.name, row.unit, target.toString(), row.bucket.start.toString())
                    val old = rawQuery("SELECT $COLUMNS FROM history WHERE $where", key).use {
                        if (it.moveToFirst()) it.row() else null
                    }
                    if (old != null) delete("history", where, key)
                    insertRow(old?.combine(row) ?: row)
                }
            }
        }
    }

    fun export(context: Context, id: String): JSONArray {
        val rows = JSONArray()
        db(context).rawQuery(
            "SELECT $COLUMNS FROM history WHERE source_id=? ORDER BY metric,unit,first_at", arrayOf(id)
        ).use { cursor ->
            while (cursor.moveToNext()) rows.put(cursor.row().encode())
        }
        return rows
    }

    fun restore(context: Context, id: String, rows: JSONArray): Int {
        require(id.isNotBlank())
        return db(context).write {
            val occupied = rawQuery("SELECT 1 FROM history WHERE source_id=? LIMIT 1", arrayOf(id))
                .use { it.moveToFirst() }
            if (occupied) return@write 0
            val last = mutableMapOf<Pair<String, String>, Long>()
            for (i in 0 until rows.length()) {
                val row = HistoryRow.decode(id, rows.getJSONArray(i))
                val series = row.name to row.unit
                require(row.firstAt > (last[series] ?: -1L))
                last[series] = row.lastAt
                insertRow(row)
            }
            rows.length()
        }
    }
}
