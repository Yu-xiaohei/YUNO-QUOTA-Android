package io.yuno.quota

import java.net.URI
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import org.json.JSONException
import org.json.JSONObject

internal data class UsageSnapshot(val at: Long, val metrics: List<Metric>)

internal fun parseUsage(adapter: Adapter, raw: String, now: Long, previous: Long = 0L): UsageSnapshot {
    fun invalid(): Nothing = throw QueryException(Issue.QUERY, "未取得有效的 ${adapter.label} 额度")
    fun JSONObject.number(field: String) = (opt(field) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: invalid()
    fun JSONObject.epoch(field: String): Long {
        val seconds = number(field)
        if (seconds !in 1.0..253402300799.0 || seconds % 1 != 0.0) invalid()
        return seconds.toLong() * 1000
    }
    val root = try { JSONObject(raw) } catch (_: JSONException) { invalid() }
    val at = root.epoch("capturedAt")
    if (at > now + 60_000 || at < previous) throw QueryException(Issue.QUERY, "采样时间异常，请检查两端设备时间")
    val codex = adapter == Adapter.CODEX_USAGE
    if (!adapter.isSubscription) invalid()
    val data = root.optJSONObject(if (codex) "rateLimits" else "rate_limits") ?: invalid()
    val windows = if (codex) listOf("primary", "secondary") else listOf("five_hour", "seven_day")
    val metrics = windows.mapNotNull { key ->
        if (data.isNull(key)) return@mapNotNull null
        val window = data.optJSONObject(key) ?: invalid()
        val used = window.number(if (codex) "usedPercent" else "used_percentage")
        if (used !in 0.0..100.0) invalid()
        val label = if (!codex) {
            if (key == "five_hour") "5H" else "7D"
        } else {
            val duration = window.number("windowDurationMins")
            if (duration !in 1.0..525600.0 || duration % 1 != 0.0) invalid()
            val minutes = duration.toInt()
            when {
                minutes % 1440 == 0 -> "${minutes / 1440}D"
                minutes % 60 == 0 -> "${minutes / 60}H"
                else -> "${minutes}min"
            }
        }
        val reset = window.epoch(if (codex) "resetsAt" else "resets_at")
        Metric(label, 100.0 - used, "%", 100.0, reset)
    }
    if (metrics.isEmpty() || metrics.distinctBy { it.key }.size != metrics.size) invalid()
    val live = metrics.filter { it.resetAt!! > now }.toMutableList()
    if (live.isEmpty()) throw QueryException(Issue.QUERY, "额度窗口已结束，请检查客户端是否在线")
    if (codex && !root.isNull("credits")) {
        val value = root.number("credits").takeIf { it >= 0 } ?: invalid()
        live += Metric("可用积分", value, "积分", monitorable = false)
    }
    if (codex && !root.isNull("resetCount")) {
        val count = root.number("resetCount").takeIf { it >= 0 && it % 1 == 0.0 } ?: invalid()
        live += Metric("可用重置", count, "次", monitorable = false)
    }
    return UsageSnapshot(at, live)
}

internal fun localBridge(uri: URI): Boolean {
    if (uri.scheme != "https" || uri.port != 8767 || uri.rawUserInfo != null ||
        uri.rawQuery != null || uri.rawFragment != null || uri.rawPath != "") return false
    val parts = uri.host?.split('.')?.map { it.toIntOrNull() ?: return false } ?: return false
    if (parts.size != 4 || parts.any { it !in 0..255 }) return false
    return parts[0] == 10 || (parts[0] == 172 && parts[1] in 16..31) ||
        (parts[0] == 192 && parts[1] == 168) || (parts[0] == 100 && parts[1] in 64..127)
}

// The paired, device-specific certificate is the only trust anchor for this connection.
// HttpsURLConnection still verifies the host against the certificate's IP SAN.
internal class UsagePairing private constructor(
    val base: String, val token: String, val factory: SSLSocketFactory
) {
    companion object {
        fun parse(code: String): UsagePairing = try {
            require(code.length in 100..4096)
            val parts = code.split('|')
            require(parts.size == 4 && parts[0] == "YQ1" && localBridge(URI(parts[1])))
            require(parts[3].matches(Regex("[A-Za-z0-9_-]{43}")))
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(Base64.getDecoder().decode(parts[2]).inputStream()) as X509Certificate
            cert.checkValidity()
            cert.verify(cert.publicKey)
            require(cert.basicConstraints == -1)
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("bridge", cert)
            }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            val ssl = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
            UsagePairing(parts[1], parts[3], ssl.socketFactory)
        } catch (_: Exception) {
            throw QueryException(Issue.AUTH, "配对码无效或已过期，请从自己的电脑重新获取")
        }
    }
}
