package io.yuno.quota

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

// Only the read-only GetAFPUsage action on the official Beijing endpoint can be signed.
internal object ArkUsage {
    private const val query = "Action=GetAFPUsage&Version=2024-01-01"
    private const val signed = "content-type;host;x-content-sha256;x-date"
    private val timestamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
    const val body = "{}"
    val url = "https://${Adapter.ARK.host}/?$query"

    private fun digest(value: String) =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).toHexString()

    private fun mac(key: ByteArray, value: String) = try {
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(value.toByteArray())
        }
    } finally { key.fill(0) }

    fun headers(credential: String, now: Instant): Map<String, String> {
        val parts = credential.split('\n')
        if (parts.size != 2 || parts.any { it.isBlank() || it.any { c -> c !in '!'..'~' } } ||
            !parts[0].matches(Regex("[A-Za-z0-9_-]+"))) {
            throw QueryException(Issue.AUTH, "请核对火山引擎 Access Key ID 和 Secret Access Key")
        }
        val date = timestamp.format(now)
        val scope = "${date.take(8)}/cn-beijing/ark/request"
        val hash = digest(body)
        val canonical = "POST\n/\n$query\ncontent-type:application/json\nhost:${Adapter.ARK.host}\n" +
            "x-content-sha256:$hash\nx-date:$date\n\n$signed\n$hash"
        val signing = scope.split('/').fold(parts[1].toByteArray(), ::mac)
        val signature = mac(signing, "HMAC-SHA256\n$date\n$scope\n${digest(canonical)}").toHexString()
        return mapOf("Content-Type" to "application/json", "X-Content-Sha256" to hash, "X-Date" to date,
            "Authorization" to "HMAC-SHA256 Credential=${parts[0]}/$scope, SignedHeaders=$signed, Signature=$signature")
    }

    fun metrics(response: JSONObject): List<Metric> = buildList {
        if (response.optJSONObject("ResponseMetadata")?.has("Error") == true) {
            throw QueryException(Issue.QUERY, "火山方舟查询失败，请检查套餐和 GetAFPUsage 权限")
        }
        val result = response.optJSONObject("Result") ?: return@buildList
        for ((field, label) in listOf("AFPFiveHour" to "5H", "AFPDaily" to "1D",
            "AFPWeekly" to "7D", "AFPMonthly" to "月度")) {
            val window = result.optJSONObject(field) ?: continue
            val quota = window.optDouble("Quota").takeIf { it.isFinite() && it > 0 } ?: continue
            val used = window.optDouble("Used").takeIf { it.isFinite() && it >= 0 } ?: continue
            val reset = window.optLong("ResetTime").takeIf { it in 1_000_000_000_000L..253402300799999L }
            add(Metric(label, (quota - used).coerceAtLeast(0.0) / quota * 100.0, "%", 100.0, reset))
        }
    }
}
