package io.yuno.quota

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GitHubUpdateTest {
    private val content = "example apk".toByteArray()
    private val hash = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
    private val json = """{"tag_name":"v1.10.0","draft":false,"prerelease":false,
        "assets":[{"name":"notes.txt"},{"name":"YUNO-QUOTA-1.10.0.apk","size":${content.size},
        "state":"uploaded","digest":"sha256:$hash"}]}"""

    @Test fun stableVersionsCompareNumericallyAndMatchOneArtifact() {
        val release = GitHubUpdate.parse(json)
        assertTrue(release.newerThan("1.9.9"))
        assertFalse(release.newerThan("1.10.0"))
        assertFalse(release.newerThan("2.0.0"))
        assertEquals("https://github.com/Yu-xiaohei/YUNO-QUOTA-Android/releases/download/v1.10.0/YUNO-QUOTA-1.10.0.apk",
            release.url.toString())
        assertEquals(release, GitHubUpdate.parse(JSONObject(json).put("body", "Notes").toString()))
    }

    @Test fun noDownloadWhenThePublishedVersionIsAlreadyInstalled() {
        val release = GitHubUpdate.parse(json)
        assertFalse(release.newerThan("1.10.0-preview"))
        assertFalse(release.newerThan("1.10.1"))
        assertTrue(release.newerThan("1.9.10-preview"))
    }

    @Test fun rejectUnpublishedOrUnexpectedDownloads() {
        for (bad in listOf(json.replace("false", "true"), json.replace("v1.10.0", "v1.10.0-beta"),
            json.replace("1.10.0.apk", "1.11.0.apk"), json.replace(hash, "123"),
            json.replace("uploaded", "starter"), json.replace(":${content.size},", ":0,"))) {
            assertThrows(IllegalArgumentException::class.java) { GitHubUpdate.parse(bad) }
        }
        assertTrue(GitHubUpdate.trusted(URI("https://release-assets.githubusercontent.com/resource?trusted=1")))
        for (url in listOf("http://github.com/x", "https://github.com.invalid/x", "https://a@github.com/x",
            "https://github.com:81/x", "https://not-github.com/x")) assertFalse(GitHubUpdate.trusted(URI(url)))
    }

    @Test fun exactLengthAndDigestRequiredBeforeOpening() {
        val release = GitHubUpdate.parse(json)
        val output = ByteArrayOutputStream()
        release.copyVerified(ByteArrayInputStream(content), output) {}
        assertArrayEquals(content, output.toByteArray())
        for (bad in listOf(content + 0, content.copyOf(2), ByteArray(content.size))) {
            assertThrows(IllegalArgumentException::class.java) {
                release.copyVerified(ByteArrayInputStream(bad), ByteArrayOutputStream()) {}
            }
        }
    }
}
