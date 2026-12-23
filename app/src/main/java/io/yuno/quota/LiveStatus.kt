package io.yuno.quota

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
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

internal fun islandParams(title: String, value: String, details: String): JSONObject {
    val icon = JSONObject().put("pic", PICTURE).put("type", 1)
    val imageText = JSONObject().put("picInfo", icon).put("type", 1)
        .put("textInfo", JSONObject().put("title", value.take(12)))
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
        if (value.length <= 7) setShortCriticalText(value)
    } else if (hyper) {
        val images = Bundle().apply { putParcelable(PICTURE, Icon.createWithResource(context, R.drawable.logo_mark)) }
        addExtras(Bundle().apply {
            putBundle("miui.focus.pics", images)
            putString("miui.focus.param", islandParams(title, value, details).toString())
        })
    }
}
