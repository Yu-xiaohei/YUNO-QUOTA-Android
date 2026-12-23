package io.yuno.quota

import org.junit.Assert.*
import org.junit.Test

class PhoneUsageTest {
    @Test fun openingTheBrowserOrLockingDoesNotAbandonTheLogin() {
        assertTrue(keepPhoneLogin(locked = true, rotating = false))
        assertTrue(keepPhoneLogin(locked = false, rotating = true))
        assertFalse(keepPhoneLogin(locked = false, rotating = false))
    }

    @Test fun neverSendADeviceCodeToAnUnexpectedPage() {
        assertTrue(isOfficialDevicePage("https://auth.openai.com/codex/device"))
        assertFalse(isOfficialDevicePage("https://auth.openai.com.example.invalid/codex/device"))
        assertFalse(isOfficialDevicePage("https://auth.openai.com/codex/device?redirect=elsewhere"))
    }
    @Test fun onlyTheOfficialPhoneSourceCanUseTheLocalRuntime() {
        val source = Source("id", "Codex", "", "https://chatgpt.com", Adapter.CODEX_USAGE, path = "phone/codex")
        assertTrue(source.phoneCodex)
        for (base in listOf("http://chatgpt.com", "https://chatgpt.com.example.invalid",
            "https://127.0.0.1", "https://chatgpt.com:8767")) {
            assertFalse(source.copy(base = base).phoneCodex)
            assertNotNull(QuotaClient.validate(source.copy(base = base)))
        }
    }

    @Test fun aManualReadingNeverResumesNetworkPolling() {
        for (a in listOf(Adapter.CLAUDE_USAGE, Adapter.GEMINI_USAGE, Adapter.CODEX_USAGE)) {
            val source = Source("id", a.label, "", a.officialBase, a, path = "phone/manual", updated = 5000L)
            val restored = sourceFromJson(source.toJson())
            assertFalse(restored.active)
            assertTrue(restored.manual)
            assertEquals(5000L, restored.updated)
            assertEquals(null, QuotaClient.validate(restored))
            assertThrows(QueryException::class.java) { QuotaClient.load(restored) { _, _ -> error("Network") } }
        }
    }

    @Test fun rejectAmbiguousOrUnsupportedPastedRecords() {
        for (invalid in listOf("5h or 7d 30% left", "daily 10% used", "5h 15% used, 69% left", "5h 1,5% used")) {
            assertThrows(QueryException::class.java) { localWindows(Adapter.CLAUDE_USAGE, invalid) }
        }
        assertEquals("1D", localWindows(Adapter.GEMINI_USAGE, "每日 剩余 54%").single().name)
    }
    @Test fun recognizedClaudeWindowsConvertUsedToRemaining() {
        val text = "Current session\nResets in 3 hours\n26% used\nWeekly limits\nAll models\n45.5% used"
        assertEquals(listOf(74.0, 54.5), localWindows(Adapter.CLAUDE_USAGE, text).map { it.value })
        assertEquals(listOf("5H", "7D"), localWindows(Adapter.CLAUDE_USAGE,
            "当前会话 已用 25%\n所有模型 · 7 天 剩余 19%").map { it.name })
    }

    @Test fun neverGuessWindowOrPercentageDirection() {
        for (text in listOf("91%", "5h 20%", "5h -2% used", "7d 181% left", "Current session\n29% used\n32% used")) {
            assertThrows(QueryException::class.java) { localWindows(Adapter.CLAUDE_USAGE, text) }
        }
        assertEquals(0.0, localWindows(Adapter.CODEX_USAGE, "5h limit: 0% left").single().value, 0.0)
        assertEquals(95.0, localWindows(Adapter.CODEX_USAGE, "Weekly limit: 95% left").single().value, 0.0)
    }
}
