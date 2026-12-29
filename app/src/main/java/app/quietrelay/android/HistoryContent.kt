package app.quietrelay.android

import app.quietrelay.android.core.DisplayMessage
import app.quietrelay.android.core.MessageInput
import app.quietrelay.android.core.Mode
import app.quietrelay.android.core.RelayRules
import java.text.Normalizer

internal class HistoryContent(val title: String, val body: String)

internal object HistoryContentPolicy {
    // Local history is intentionally stricter than forwarding; an unrecognized source
    // or an authentication-looking message must not gain an extra copy.
    private val authentication = Regex(
        """(?iu)(验证码|驗證碼|認證碼|认证码|动态码|動態碼|校验码|安全码|核验码|動態密碼|一次性|口令|登录码|登錄碼|登陆码|密码|密碼|授权码|授權碼|请勿泄露|勿告知|verification|passcode|password|one[ -]?time|your\s+(?:access\s+|login\s+|sign[ -]?in\s+)?code\b|use\s+(?:this\s+)?code\b|访问码|激活码|do not share|\botp\b|\bpin\b|security\s+code|confirmation\s+code|authentication|access\s+token|device\s+key)"""
    )
    private val formatChars = Regex("""\p{Cf}""")
    private val probableCode = Regex("""(?<![\p{L}\p{N}])(?:\p{Nd}[\p{Zs}\-]?){4,8}(?![\p{L}\p{N}])""")
    private val longSensitiveNumber = Regex("""(?:\p{Nd}[\p{Zs}\-]?){14,}""")

    fun accepted(mode: Mode, isSms: Boolean, alertIsPrivate: Boolean, outcomeAccepted: Boolean,
                 original: MessageInput, sent: DisplayMessage): HistoryContent? {
        if (!outcomeAccepted || isSms || alertIsPrivate || mode != Mode.FULL ||
            sent == RelayRules.generic || sent.body.isBlank()) return null
        val combined = Normalizer.normalize(
            listOf(original.sender.orEmpty(), original.title, original.text, sent.title, sent.body).joinToString("\n"),
            Normalizer.Form.NFKC
        ).replace(formatChars, "")
        if (authentication.containsMatchIn(combined) || probableCode.containsMatchIn(combined) ||
            longSensitiveNumber.containsMatchIn(combined)) return null
        return HistoryContent(sent.title.take(80), sent.body.take(380))
    }
}
