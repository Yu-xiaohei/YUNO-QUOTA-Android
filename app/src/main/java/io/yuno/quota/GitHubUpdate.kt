package io.yuno.quota

import android.content.Context
import android.content.pm.PackageManager
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

private const val REPO = "Yu-xiaohei/YUNO-QUOTA-Android"
internal const val RELEASES = "https://github.com/$REPO/releases"
private val stableVersion = Regex("""(?:0|[1-9]\d{0,7})(?:\.(?:0|[1-9]\d{0,7})){2}""")

internal data class Release(val version: String, val size: Long, val sha256: String) {
    val filename get() = "YUNO-QUOTA-$version.apk"
    val url get() = URI("$RELEASES/download/v$version/$filename")

    fun newerThan(installed: String): Boolean {
        val current = installed.substringBefore('-')
        require(stableVersion.matches(current))
        val difference = version.split('.').zip(current.split('.'))
            .firstOrNull { (a, b) -> a != b }
        return if (difference == null) '-' in installed else difference.first.toInt() > difference.second.toInt()
    }

    fun copyVerified(input: InputStream, output: OutputStream, progress: (Int) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(n > 0 && total <= size)
            digest.update(buffer, 0, n)
            output.write(buffer, 0, n)
            progress((total * 100 / size).toInt())
        }
        require(total == size && digest.digest().joinToString("") { "%02x".format(it) } == sha256)
    }
}

internal object GitHubUpdate {
    fun parse(raw: String): Release {
        val data = JSONObject(raw)
        require(data.opt("draft") == false && data.opt("prerelease") == false)
        val tag = data.getString("tag_name")
        val version = tag.removePrefix("v")
        require(tag.startsWith("v") && stableVersion.matches(version))
        val assets = data.getJSONArray("assets")
        val asset = (0 until assets.length()).map { assets.getJSONObject(it) }
            .singleOrNull { it.optString("name") == "YUNO-QUOTA-$version.apk" }
        require(asset != null && asset.optString("state") == "uploaded")
        val hash = asset.getString("digest")
        require(hash.matches(Regex("sha256:[0-9a-f]{64}")))
        val size = asset.getLong("size")
        require(size in 1..150L * 1024 * 1024)
        return Release(version, size, hash.substringAfter(':'))
    }

    fun trusted(uri: URI) = uri.scheme == "https" && uri.rawUserInfo == null &&
        uri.port in setOf(-1, 443) && uri.host in setOf("api.github.com", "github.com",
            "release-assets.githubusercontent.com", "objects.githubusercontent.com")

    private fun <T> get(start: URI, read: (InputStream) -> T): T {
        var uri = start
        repeat(5) {
            require(trusted(uri))
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("User-Agent", "YUNO-QUOTA/${BuildConfig.VERSION_NAME}")
                when (connection.responseCode) {
                    200 -> return connection.inputStream.use(read)
                    301, 302, 303, 307, 308 ->
                        uri = uri.resolve(connection.getHeaderField("Location") ?: throw IOException())
                    else -> throw IOException()
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException()
    }

    fun latest(): Release {
        fun manifest(url: String) = get(URI(url)) { stream ->
            val bytes = ByteArray(512 * 1024)
            var used = 0
            while (used < bytes.size) {
                val count = stream.read(bytes, used, bytes.size - used)
                if (count < 0) break
                if (count == 0) throw IOException()
                used += count
            }
            require(used < bytes.size)
            parse(bytes.decodeToString(0, used))
        }
        return try {
            manifest("https://api.github.com/repos/$REPO/releases/latest")
        } catch (_: IOException) {
            // The anonymous REST limit is shared by all users behind a NAT.
            manifest("$RELEASES/latest/download/yuno-release.json")
        }
    }

    @Suppress("DEPRECATION")
    fun verifyArchive(context: Context, apk: File, release: Release) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val packageInfo = requireNotNull(pm.getPackageArchiveInfo(apk.absolutePath, flags))
        require(packageInfo.packageName == context.packageName && packageInfo.versionName == release.version)
        require(packageInfo.longVersionCode > installed.longVersionCode ||
            (packageInfo.longVersionCode == installed.longVersionCode && release.version == installed.versionName))
        val signatures = installed.signingInfo?.apkContentsSigners?.toSet()
        require(!signatures.isNullOrEmpty() && signatures == packageInfo.signingInfo?.apkContentsSigners?.toSet())
    }

    suspend fun download(context: Context, release: Release, progress: (Int) -> Unit): File {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val temp = File.createTempFile("download-", ".apk", directory)
        val file = File(directory, release.filename)
        val coroutine = currentCoroutineContext()
        try {
            get(release.url) { input ->
                temp.outputStream().use { output ->
                    release.copyVerified(input, output) {
                        coroutine.ensureActive()
                        progress(it)
                    }
                }
            }
            verifyArchive(context, temp, release)
            coroutine.ensureActive()
            if (!temp.renameTo(file)) throw IOException()
            return file
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
