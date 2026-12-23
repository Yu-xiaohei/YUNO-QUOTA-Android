package io.yuno.quota

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.RemoteViews
import android.widget.Toast
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

internal object WidgetSelection {
    fun valid(ids: List<String>, multi: Boolean): Boolean =
        (if (multi) ids.size in 2..6 else ids.size == 1) &&
            ids.all { it.isNotBlank() } && ids.distinct().size == ids.size

    fun resolve(available: List<String>, saved: List<String>, multi: Boolean): List<String> {
        val selected = saved.distinct().filter { it in available }.take(if (multi) 6 else 1)
        return if (valid(selected, multi)) selected else emptyList()
    }

    fun percent(value: Double, total: Double?, unit: String): Int? {
        val limit = if (unit == "%") 100.0 else total ?: return null
        if (!value.isFinite() || !limit.isFinite() || limit <= 0) return null
        return ((value / limit).coerceIn(0.0, 1.0) * 100).roundToInt()
    }
}

private fun Context.widgetPrefs() = getSharedPreferences("quota_widget_sources", Context.MODE_PRIVATE)

private fun Context.savedIds(widgetId: Int): List<String> {
    val encoded = widgetPrefs().getString(widgetId.toString(), null) ?: return emptyList()
    val array = runCatching { JSONArray(encoded) }.getOrNull() ?: return emptyList()
    return List(array.length()) { array.optString(it) }
}

class SingleQuotaWidget : QuotaWidgetProvider()
class MultiQuotaWidget : QuotaWidgetProvider()
class ToolsQuotaWidget : QuotaWidgetProvider()

abstract class QuotaWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        QuotaWidgets.update(context)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val editor = context.widgetPrefs().edit()
        ids.forEach { editor.remove(it.toString()) }
        editor.apply()
    }

    override fun onRestored(context: Context, oldIds: IntArray, newIds: IntArray) {
        val prefs = context.widgetPrefs()
        val editor = prefs.edit()
        oldIds.forEach { editor.remove(it.toString()) }
        oldIds.zip(newIds).forEach { (old, new) ->
            editor.putString(new.toString(), prefs.getString(old.toString(), null))
        }
        editor.apply()
    }
}

object QuotaWidgets {
    fun update(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val snapshot by lazy { Store.snapshot(context) }
        fun render(type: Class<out AppWidgetProvider>, build: (Int) -> RemoteViews) {
            manager.getAppWidgetIds(ComponentName(context, type)).forEach { id ->
                manager.updateAppWidget(id, build(id))
            }
        }
        render(SingleQuotaWidget::class.java) { readings(context, it, snapshot.sources, false) }
        render(MultiQuotaWidget::class.java) { readings(context, it, snapshot.sources, true) }
        render(ToolsQuotaWidget::class.java) { tools(context, it, snapshot.continuous, snapshot.island) }
    }

    private fun pending(context: Context, id: Int, slot: String, intent: Intent): PendingIntent {
        // Slots keep intents distinct even when two entries point at the same screen.
        intent.action = "${context.packageName}.widget.$slot"
        return PendingIntent.getActivity(
            context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun readings(context: Context, id: Int, sources: List<Source>, multi: Boolean): RemoteViews {
        val configure = pending(
            context, id, "configure",
            Intent(context, WidgetConfigActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        )
        val byId = sources.associateBy { it.id }
        val selected = WidgetSelection.resolve(byId.keys.toList(), context.savedIds(id), multi)
            .mapNotNull { byId[it] }
        if (selected.isEmpty()) {
            return RemoteViews(context.packageName, R.layout.widget_empty).apply {
                val label = if (multi) R.string.widget_choose_many else R.string.widget_choose_single
                setTextViewText(R.id.widget_choose, context.getString(label))
                setOnClickPendingIntent(R.id.widget_choose, configure)
            }
        }
        fun details(source: Source, index: Int) = pending(
            context, id, "details.$index",
            Intent(context, MainActivity::class.java).putExtra("source", source.id)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        if (!multi) {
            val source = selected.first()
            return single(context, source).apply {
                setOnClickPendingIntent(R.id.widget_card, details(source, 0))
                setOnClickPendingIntent(R.id.widget_edit, configure)
            }
        }
        return RemoteViews(context.packageName, R.layout.widget_multi).apply {
            setOnClickPendingIntent(R.id.widget_edit, configure)
            removeAllViews(R.id.widget_rows)
            val columns = if (selected.size == 3) 1 else 2
            selected.chunked(columns).forEachIndexed { rowIndex, sourcesInRow ->
                val row = RemoteViews(context.packageName, R.layout.widget_multi_row)
                sourcesInRow.forEachIndexed { columnIndex, source ->
                    val metric = source.current
                    val cell = RemoteViews(context.packageName, R.layout.widget_multi_entry)
                    val name = if (selected.count { it.name == source.name } > 1) {
                        source.widgetLabel()
                    } else source.name
                    val value = when {
                        source.error.isNotBlank() -> context.getString(R.string.widget_error)
                        metric == null -> context.getString(R.string.widget_waiting)
                        else -> metric.display()
                    }
                    cell.setTextViewText(R.id.widget_name, name)
                    cell.setTextViewText(R.id.widget_value, value)
                    val ratio = metric?.takeIf { source.error.isBlank() }
                        ?.let { WidgetSelection.percent(it.value, it.total, it.unit) }
                    cell.setViewVisibility(R.id.widget_progress, if (ratio == null) View.INVISIBLE else View.VISIBLE)
                    if (ratio != null) cell.setProgressBar(R.id.widget_progress, 100, ratio, false)
                    if (source.error.isNotBlank()) cell.setTextColor(R.id.widget_value, context.getColor(R.color.widget_warn))
                    cell.setOnClickPendingIntent(
                        R.id.widget_entry, details(source, rowIndex * columns + columnIndex)
                    )
                    row.addView(R.id.widget_row, cell)
                }
                addView(R.id.widget_rows, row)
            }
        }
    }

    private fun single(context: Context, source: Source): RemoteViews =
        RemoteViews(context.packageName, R.layout.widget_single).apply {
            val metric = source.current
            val ratio = metric?.let { WidgetSelection.percent(it.value, it.total, it.unit) }
            setTextViewText(R.id.widget_name, source.widgetLabel())
            setTextViewText(R.id.widget_value, metric?.display() ?: context.getString(R.string.widget_waiting))
            val label = if (metric != null && metric.monitorable && metric.unit == "%")
                context.getString(R.string.widget_left, metric.name) else metric?.name.orEmpty()
            setTextViewText(R.id.widget_metric, label)
            if (source.error.isNotBlank()) setTextColor(R.id.widget_value, context.getColor(R.color.widget_warn))
            setViewVisibility(R.id.widget_progress, if (ratio == null) View.GONE else View.VISIBLE)
            if (ratio != null) setProgressBar(R.id.widget_progress, 100, ratio, false)
            val reset = metric?.resetAt
            val stamp = when {
                source.error.isNotBlank() -> context.getString(R.string.widget_error)
                source.manual && source.updated > 0 -> context.getString(R.string.widget_manual,
                    SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(Date(source.updated)))
                reset != null && reset > System.currentTimeMillis() -> context.getString(
                    R.string.widget_reset, SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(Date(reset))
                )
                reset != null -> context.getString(R.string.widget_reset_due)
                source.updated > 0 -> context.getString(
                    R.string.widget_updated, SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(source.updated))
                )
                else -> ""
            }
            setTextViewText(R.id.widget_time, stamp)
        }

    internal fun tools(context: Context, id: Int, continuous: Boolean, island: Boolean): RemoteViews =
        RemoteViews(context.packageName, R.layout.widget_tools).apply {
            fun action(view: Int, name: String) {
                val target = Intent(context, MainActivity::class.java).putExtra("action", name)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                setOnClickPendingIntent(view, pending(context, id, name, target))
            }
            action(R.id.widget_refresh, "refresh")
            action(R.id.widget_switch, "switch")
            action(R.id.widget_monitor, "monitor")
            action(R.id.widget_island, "island")
            for ((view, active) in listOf(R.id.widget_monitor to continuous, R.id.widget_island to island)) {
                setInt(view, "setBackgroundResource", if (active) R.drawable.widget_active else 0)
                setTextColor(view, context.getColor(if (active) R.color.widget_accent else R.color.widget_text))
            }
            setTextViewText(R.id.widget_monitor, context.getString(if (continuous) R.string.widget_stop else R.string.widget_start))
            setTextViewText(R.id.widget_island, context.getString(if (island) R.string.widget_hide else R.string.widget_show))
        }
}

private fun Source.widgetLabel() = title

class WidgetConfigActivity : Activity() {
    private var picker: AlertDialog? = null
    private val widgetId get() = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)

    private fun isMulti(): Boolean? =
        when (AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider) {
            ComponentName(this, SingleQuotaWidget::class.java) -> false
            ComponentName(this, MultiQuotaWidget::class.java) -> true
            else -> null
        }

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (isMulti() == null) return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Store.snapshot(this).lock) {
            val request = getSystemService(KeyguardManager::class.java)
                ?.createConfirmDeviceCredentialIntent(getString(R.string.widget_unlock), null)
                ?: return finish()
            startActivityForResult(request, 1)
        } else {
            showPicker(false)
        }
    }

    @Deprecated("Uses the platform device credential prompt on API 28+.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) showPicker(true) else finish()
    }

    private fun showPicker(unlocked: Boolean) {
        val multi = isMulti() ?: return finish()
        val snapshot = Store.snapshot(this)
        if (snapshot.lock && !unlocked) return finish()
        val sources = snapshot.sources
        val builder = AlertDialog.Builder(this)
            .setTitle(if (multi) R.string.widget_choose_many else R.string.widget_choose_single)
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { finish() }
        if (sources.size < if (multi) 2 else 1) {
            picker = builder.setMessage(R.string.widget_add_first)
                .setPositiveButton(R.string.widget_open) { _, _ ->
                    startActivity(Intent(this, MainActivity::class.java))
                }.show()
            return
        }
        val ids = sources.map { it.id }
        val labels = sources.map { it.widgetLabel() }.toTypedArray()
        val selected = savedIds(widgetId).filter { it in ids }.toMutableSet()
        fun enableSave() {
            picker?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = WidgetSelection.valid(selected.toList(), multi)
        }
        if (multi) {
            builder.setMultiChoiceItems(labels, BooleanArray(ids.size) { ids[it] in selected }) { dialog, i, checked ->
                if (checked && selected.size == 6) {
                    (dialog as AlertDialog).listView.setItemChecked(i, false)
                    Toast.makeText(this, R.string.widget_limit, Toast.LENGTH_SHORT).show()
                } else if (checked) {
                    selected.add(ids[i])
                } else {
                    selected.remove(ids[i])
                }
                enableSave()
            }
        } else {
            if (selected.isEmpty() && snapshot.primary in ids) selected.add(snapshot.primary)
            builder.setSingleChoiceItems(labels, ids.indexOfFirst { it in selected }) { _, i ->
                selected.clear()
                selected.add(ids[i])
                enableSave()
            }
        }
        picker = builder.setPositiveButton(R.string.widget_save) { _, _ ->
            val latest = Store.snapshot(this)
            if (latest.lock && !unlocked || isMulti() != multi) return@setPositiveButton
            val chosen = selected.toList()
            if (WidgetSelection.resolve(latest.sources.map { it.id }, chosen, multi) != chosen) {
                Toast.makeText(this, R.string.widget_changed, Toast.LENGTH_SHORT).show()
                return@setPositiveButton
            }
            widgetPrefs().edit().putString(widgetId.toString(), JSONArray(chosen).toString()).apply()
            QuotaWidgets.update(this)
        }.show()
        enableSave()
    }

    override fun onStop() {
        super.onStop()
        if (picker != null && Store.snapshot(this).lock) finish()
    }

    override fun onDestroy() {
        picker?.dismiss()
        super.onDestroy()
    }
}
