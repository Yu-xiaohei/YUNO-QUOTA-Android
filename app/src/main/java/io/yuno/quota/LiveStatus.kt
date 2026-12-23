package io.yuno.quota

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import org.json.JSONObject

private const val BUSINESS = "quota_monitor"
private const val PICTURE = "miui.focus.pic_quota"

internal fun Dashboard.freshStatus(now: Long): Boolean {
    val source = main ?: return false
    val metric = source.current ?: return false
    return island && source.active && source.error.isBlank() && source.updated > 0 &&
        now - source.updated in 0..minutes * 60_000L + 60_000L &&
        (metric.resetAt == null || metric.resetAt > now)
}

// Passive balances are not Android Live Updates. Request promotion only for an active user-started session.
internal fun Dashboard.requestLiveUpdate(now: Long) = continuous && freshStatus(now)

// Some skins use the collapsed notification title instead of the Android 16 chip.
internal fun Metric.islandText(): String {
    val amount = BigDecimal.valueOf(value)
    val currency = unit == "USD" || unit == "CNY"
    fun format(number: String) = when (unit) {
        "USD" -> "$number$"
        "CNY" -> "¥$number"
        "%" -> "$number%"
        else -> number
    }
    for (scale in (if (unit == "%") 1 else 4) downTo 0) {
        val rounded = amount.setScale(scale, RoundingMode.HALF_UP)
        if (rounded.signum() == 0 && amount.signum() != 0) break
        val trimmed = rounded.stripTrailingZeros()
        val precision = if (currency) minOf(2, scale) else 0
        val text = format(trimmed.setScale(maxOf(precision, trimmed.scale())).toPlainString())
        if (text.length <= 7) return text
    }
    // Keep the magnitude for exceptional values instead of cutting off digits.
    fun scientific(digits: Int): String {
        val short = amount.round(MathContext(digits, RoundingMode.HALF_UP)).stripTrailingZeros()
        val exponent = short.precision() - short.scale() - 1
        return "${short.movePointLeft(exponent)}E$exponent"
    }
    val number = scientific(2)
    return format(number).takeIf { it.length <= 7 } ?: number.takeIf { it.length <= 7 } ?: scientific(1)
}

internal fun islandParams(title: String, value: String, details: String): JSONObject {
    val icon = JSONObject().put("pic", PICTURE).put("type", 1)
    val imageText = JSONObject().put("picInfo", icon).put("type", 1)
        .put("textInfo", JSONObject().put("title", value))
    val island = JSONObject().put("business", BUSINESS)
        .put("smallIslandArea", JSONObject().put("picInfo", icon))
        .put("bigIslandArea", JSONObject().put("imageTextInfoLeft", imageText))
    val params = JSONObject().put("business", BUSINESS).put("enableFloat", false)
        .put("picInfo", icon).put("param_island", island)
        .put("baseInfo", JSONObject().put("title", title.take(60)).put("content", details.take(160)))
    return JSONObject().put("param_v2", params)
}

internal fun Context.canShowHyperIsland(): Boolean {
    if (Build.VERSION.SDK_INT >= 36 || !Build.MANUFACTURER.equals("Xiaomi", true)) return false
    return try {
        // System UI decides whether this package and its registered business may show a focus notification.
        val args = Bundle().apply { putString("package", packageName); putString("business", BUSINESS) }
        val result = contentResolver.call(Uri.parse("content://miui.statusbar.notification.public"),
            "canShowFocus", null, args)
        result?.getBoolean("canShowFocus", false) == true
    } catch (_: RuntimeException) {
        false
    }
}

internal fun Context.allowsLiveUpdates(): Boolean = Build.VERSION.SDK_INT >= 36 && try {
    getSystemService(NotificationManager::class.java)?.canPostPromotedNotifications() == true
} catch (_: RuntimeException) {
    false
}

internal fun Notification.Builder.applyLiveStatus(
    context: Context, dashboard: Dashboard, service: Boolean, hyper: Boolean, title: String, value: String, details: String
) {
    val now = System.currentTimeMillis()
    if (!dashboard.freshStatus(now)) return
    if (Build.VERSION.SDK_INT >= 36) {
        if (!service || !dashboard.requestLiveUpdate(now) || !context.allowsLiveUpdates()) return
        // The platform setter was added in 36.1. AndroidX exposes the same request extra on 36.0.
        addExtras(Bundle().apply { putBoolean(NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        setShortCriticalText(value)
        setContentTitle(value)
    } else if (hyper) {
        setContentTitle(value)
        val images = Bundle().apply { putParcelable(PICTURE, Icon.createWithResource(context, R.drawable.logo_mark)) }
        addExtras(Bundle().apply {
            putBundle("miui.focus.pics", images)
            putString("miui.focus.param", islandParams(title, value, details).toString())
        })
    }
}
