package app.quietrelay.android

import app.quietrelay.android.core.DisplayMessage
import app.quietrelay.android.core.MessageInput
import app.quietrelay.android.core.Mode
import app.quietrelay.android.core.RelayRules
import org.junit.Assert.*
import org.junit.Test

class HistoryContentPolicyTest {
    private val body = MessageInput("合成测试", "会议改到下午。", null)
    private val sent = DisplayMessage("合成测试", "会议改到下午。")

    @Test fun onlyAcceptedFullNormalMessagesEnterHistory() {
        val recorded = HistoryContentPolicy.accepted(Mode.FULL, false, false, true, body, sent)
        assertEquals(sent.title, recorded?.title)
        assertEquals(sent.body, recorded?.body)
        assertNull(HistoryContentPolicy.accepted(Mode.REMINDER, false, false, true, body, sent))
        assertNull(HistoryContentPolicy.accepted(Mode.FULL, false, false, false, body, sent))
        assertNull(HistoryContentPolicy.accepted(Mode.FULL, false, true, true, body, sent))
        assertNull(HistoryContentPolicy.accepted(Mode.FULL, true, false, true, body, sent))
        assertNull(HistoryContentPolicy.accepted(Mode.FULL, false, false, true, body, RelayRules.generic))
    }

    @Test fun likelyCodesAreNeverCopiedEvenWhenOtherAppsForwardThem() {
        listOf("验证码 码样", "Verification required", "Your code is ０００－１１１", "000111").forEach { raw ->
            assertNull(HistoryContentPolicy.accepted(Mode.FULL, false, false, true, MessageInput("", raw, null), sent))
        }
        val clippedSensitiveSuffix = "测试提示".repeat(100) + "校验码"
        assertNull(HistoryContentPolicy.accepted(Mode.FULL, false, false, true, MessageInput("", clippedSensitiveSuffix, null), sent))
    }

    @Test fun usesSubmittedTextInsteadOfRawTextAndBoundsCopy() {
        val copy = HistoryContentPolicy.accepted(Mode.FULL, false, false, true,
            body, DisplayMessage("甲".repeat(90), "乙".repeat(500), appLogo = "https://fixture.example/logo"))
        assertEquals(80, copy?.title?.length)
        assertEquals(380, copy?.body?.length)
    }
}
