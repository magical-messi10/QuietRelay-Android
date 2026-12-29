package app.quietrelay.android.core

import java.text.Normalizer
import java.util.Locale

internal object AppAliases {
    private val control = Regex("""[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]""")
    private val words = Regex("""[\p{L}\p{M}\p{N} ._·（）()\-]+""")
    private val reserved = Regex("""(?:android|system(?:ui)?|apple|bark|quietrelay|settings|sms|otp|系统|官方|短信|验证码|安全中心|设置|紧急警报|银行|支付)""")
    const val maxLength = 24

    // Empty means reset; null means invalid. Aliases are labels, never app identities.
    fun normalize(raw: String): String? {
        if (control.containsMatchIn(raw) || raw.length > 96) return null
        val value = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
        if (value.isEmpty()) return ""
        if (value.codePointCount(0, value.length) > maxLength || !words.matches(value) ||
            value.none { it.isLetterOrDigit() && Character.getType(it) != Character.NON_SPACING_MARK.toInt() }) return null
        val compact = value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
        return value.takeUnless { reserved.containsMatchIn(compact) }
    }

    fun label(message: DisplayMessage, alias: String?, protectedSource: Boolean): DisplayMessage {
        val name = if (protectedSource) null else alias?.let(::normalize)?.takeIf(String::isNotEmpty)
        return if (name == null) message else message.copy(subtitle = "转发来源 · $name")
    }

    fun applyCustomName(message: DisplayMessage, alias: String?, protectedSource: Boolean): DisplayMessage {
        val name = if (protectedSource) null else alias?.let(::normalize)?.takeIf(String::isNotEmpty)
        if (name == null) return message
        return if (message == RelayRules.generic) {
            message.copy(title = name)
        } else {
            message.copy(subtitle = name)
        }
    }
}