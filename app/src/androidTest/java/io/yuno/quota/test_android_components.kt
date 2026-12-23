package io.yuno.quota

import android.app.Activity
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import java.io.File
import java.util.UUID
import org.json.JSONArray

// Only run via am instrument against a disposable emulator without real accounts.
class QuotaDeviceTests : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val outcome = runCatching {
            check(Build.HARDWARE.startsWith("ranchu") || Build.HARDWARE.startsWith("goldfish"))
            val app = targetContext
            check(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            val original = Store.snapshot(app)
            check(!original.lock && original.sources.none { it.active })
            val manager = app.getSystemService(NotificationManager::class.java)!!
            check(manager.areNotificationsEnabled()) { "Notification permission required on test emulator" }
            val source = Source(UUID.randomUUID().toString(), "测试账户", "", "https://example.invalid",
                Adapter.SUB2).succeeded(listOf(Metric("5H", 42.0, "%", 100.0), Metric("7D", 16.0, "%", 100.0)),
                System.currentTimeMillis())
            try {
                val ephemeral = UUID.randomUUID().toString()
                Store.add(app, source, ephemeral)
                check(Store.secret(app, source) == ephemeral)
                check(runCatching { Store.secret(app, source.copy(base = "https://other.invalid")) }.isFailure)
                val dashboard = Store.snapshot(app)
                check(dashboard.main == source)
                History.record(app, source)
                History.record(app, source)
                check(History.count(app, source.id) == 2L)
                check(History.load(app, source.id, source.current!!, "hour").rows.single().last == 42.0)
                for (i in 1..50) {
                    History.record(app, source.copy(updated = source.updated + i * 3_600_000L,
                        metrics = listOf(source.current!!.copy(value = i.toDouble()))))
                }
                val recent = History.load(app, source.id, source.current!!, "hour").rows
                check(recent.size == 24 && recent.first().last == 27.0 && recent.last().last == 50.0) {
                    "Expected only the latest 24 hourly buckets, got ${recent.size}"
                }
                val earliest = History.load(app, source.id, source.current!!, "hour", 48)
                check(!earliest.hasOlder && earliest.rows.map { it.last } == listOf(42.0, 1.0, 2.0))
                val status = status(app, dashboard, service = false)
                check(status.extras.getCharSequence(Notification.EXTRA_TITLE).toString().startsWith("测试账户 | 5H 剩余42% | "))
                check("7D 16%" in status.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
                for (night in listOf(false, true)) {
                    val config = Configuration(app.resources.configuration).apply {
                        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                            (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    }
                    val themed = app.createConfigurationContext(config)
                    val big = status(themed, dashboard, service = false).extras
                    check("5H 剩余42%" in big.getCharSequence(Notification.EXTRA_TITLE_BIG).toString())
                    val text = big.getCharSequence(Notification.EXTRA_BIG_TEXT) as Spanned
                    val start = text.indexOf("7D 16%")
                    check(text.getSpans(start, start + 6, StyleSpan::class.java).any { it.style == Typeface.BOLD })
                    val color = text.getSpans(start, start + 6, ForegroundColorSpan::class.java).first().foregroundColor
                    val contrast = androidx.core.graphics.ColorUtils.calculateContrast(
                        color, if (night) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                    check(contrast >= 7.0) { "Low contrast for expanded text: $contrast" }
                }
                check(status.contentIntent != null)
                val session = dashboard.copy(continuous = true, island = true)
                val xiaomi = status(app, session, service = true, hyper = true)
                if (Build.VERSION.SDK_INT >= 36) {
                    check(!xiaomi.extras.containsKey("miui.focus.param"))
                    check(!xiaomi.extras.containsKey("miui.focus.pics"))
                    check(xiaomi.hasPromotableCharacteristics())
                    val requested = xiaomi.extras.getBoolean("android.requestPromotedOngoing")
                    check(requested == manager.canPostPromotedNotifications())
                    check(!status.extras.getBoolean("android.requestPromotedOngoing"))
                    check(!status(app, session.copy(continuous = false), false).extras.getBoolean("android.requestPromotedOngoing"))
                    if (requested) {
                        check(xiaomi.shortCriticalText == "42%")
                        check(xiaomi.extras.getCharSequence(Notification.EXTRA_TITLE).toString() == "42%")
                        check("测试账户" in xiaomi.extras.getCharSequence(Notification.EXTRA_TITLE_BIG).toString())
                        val wallet = source.copy(metrics = listOf(Metric("余额", 123.4567, "CNY")))
                        val balance = status(app, session.copy(sources = listOf(wallet)), service = true)
                        check(balance.shortCriticalText == "¥123.46")
                        check(balance.extras.getCharSequence(Notification.EXTRA_TITLE).toString() == "¥123.46")
                        check("¥123.4567" in balance.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
                    }
                    val testId = 43781
                    try {
                        manager.notify(testId, xiaomi)
                        val end = android.os.SystemClock.elapsedRealtime() + 3000
                        var posted: Notification?
                        do {
                            android.os.SystemClock.sleep(100)
                            posted = manager.activeNotifications.firstOrNull { it.id == testId }?.notification
                        } while (posted == null && android.os.SystemClock.elapsedRealtime() < end)
                        val promoted = checkNotNull(posted).flags and Notification.FLAG_PROMOTED_ONGOING != 0
                        sendStatus(0, Bundle().apply { putString("stream", "Android requested: $requested, promoted: $promoted\n") })
                    } finally { manager.cancel(testId) }
                } else {
                    check(xiaomi.extras.getString("miui.focus.param")?.contains("42%") == true)
                    check(xiaomi.extras.getBundle("miui.focus.pics")?.size() == 1)
                }
                check(!status.extras.containsKey("miui.focus.param"))
                if (Build.VERSION.SDK_INT >= 36 && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
                    val live = status(app, session, service = true)
                    check(!status.isRequestPromotedOngoing)
                    check(live.isRequestPromotedOngoing == manager.canPostPromotedNotifications())
                    if (live.isRequestPromotedOngoing) check(live.shortCriticalText == "42%")
                    sendStatus(0, Bundle().apply { putString("stream", "Android promoted request: ${live.isRequestPromotedOngoing}\n") })
                }
                Alerts.process(app, dashboard, mapOf(source.id to null))
                val low = manager.activeNotifications.single { it.tag == source.id }.notification
                check(low.actions.map { it.title.toString() } == listOf("1 小时内不再提醒", "今日不再提醒"))
                check("7D 16%" in low.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
                check("5H" !in low.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
                verifyWidgets(app, source)
            } finally {
                Alerts.clear(app, source.id)
                History.delete(app, source.id)
                Store.change(app) { original }
            }
            check(!Store.hasSecret(app, source))
            History.record(app, source)
            check(History.count(app, source.id) == 0L)
        }
        finish(if (outcome.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("stream", outcome.exceptionOrNull()?.stackTraceToString()
                ?: "PASS: AndroidKeyStore, SQLite, notifications, single/2/6/tools RemoteViews")
        })
    }

    private fun verifyWidgets(app: Context, source: Source) {
        val id = -72814
        val prefs = app.getSharedPreferences("quota_widget_sources", Context.MODE_PRIVATE)
        val sources = List(6) { source.copy(id = "test-$it", name = "服务商 $it") }
        val density = app.resources.displayMetrics.density
        val previews = Bitmap.createBitmap((340 * density).toInt(), (535 * density).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(previews).apply { drawColor(0xFF8596AB.toInt()) }
        fun render(views: RemoteViews, height: Int, width: Int = 300, x: Int = 20, top: Int = -1): List<String> {
            val labels = mutableListOf<String>()
            var failure: Throwable? = null
            runOnMainSync {
                failure = runCatching {
                    val root = views.apply(app, FrameLayout(app))
                    fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(
                        (dp * app.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY)
                    root.measure(exact(width), exact(height))
                    root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                    if (top >= 0) {
                        canvas.save()
                        canvas.translate(x * density, top * density)
                        root.draw(canvas)
                        canvas.restore()
                    }
                    fun visit(view: View) {
                        if (view is TextView && view.text.isNotBlank()) {
                            check(view.height > 0 && view.width > 0 && view.layout.lineCount > 0)
                            check(view.layout.getEllipsisCount(0) == 0) { "Truncated: ${view.text}" }
                            labels.add(view.text.toString())
                        }
                        if (view is ViewGroup) repeat(view.childCount) { visit(view.getChildAt(it)) }
                    }
                    visit(root)
                }.exceptionOrNull()
            }
            failure?.let { throw it }
            return labels
        }
        try {
            for (size in 1..6) {
                val chosen = sources.take(size)
                prefs.edit().putString(id.toString(), JSONArray(chosen.map { it.id }).toString()).apply()
                val views = QuotaWidgets.readings(app, id, sources, size > 1)
                val labels = render(views, 204, top = if (size == 6) 182 else -1)
                check(labels.count { it == "42%" } == size && chosen.all { it.name in labels })
                if (size > 1) render(views, 204, 246) else {
                    val compact = render(views, 148, 140, top = 18)
                    check("5H 剩余" in compact)
                    val wallet = sources.first().succeeded(listOf(Metric("余额", 13.85, "USD")), source.updated)
                        .copy(selected = 0)
                    render(QuotaWidgets.readings(app, id, listOf(wallet), false), 148, 140, x = 180, top = 18)
                }
            }
            val actions = render(QuotaWidgets.tools(app, id, continuous = false, island = false), 56, 246)
            check(actions == listOf("刷新", "切换", "开启监控", "上岛"))
            val enabled = render(QuotaWidgets.tools(app, id, continuous = true, island = true), 72, top = 400)
            check(enabled == listOf("刷新", "切换", "停止监控", "下岛"))
            val time = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
            val image = File(app.getExternalFilesDir(null), "tmp_quota_widgets_$time.png")
            image.outputStream().use { previews.compress(Bitmap.CompressFormat.PNG, 100, it) }
            sendStatus(0, Bundle().apply { putString("stream", "Widget preview: ${image.absolutePath}\n") })
        } finally {
            previews.recycle()
            prefs.edit().remove(id.toString()).apply()
        }
    }
}
