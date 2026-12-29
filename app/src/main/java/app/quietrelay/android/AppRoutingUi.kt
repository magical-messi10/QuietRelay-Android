package app.quietrelay.android

import app.quietrelay.android.core.*
import java.text.Normalizer
import java.util.Locale

private val aliasControlRegex = Regex("""[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]""")
private val aliasWordRegex = Regex("""[\p{L}\p{M}\p{N} ._·（）()\-]+""")
private val aliasReservedRegex = Regex("""(?:android|system(?:ui)?|apple|bark|quietrelay|settings|sms|otp|系统|官方|短信|验证码|安全中心|设置|紧急警报|银行|支付)""")

internal fun aliasValidationError(raw: String): String? {
    if (AppAliases.normalize(raw) != null) return null
    if (aliasControlRegex.containsMatchIn(raw)) return "包含不可见或控制字符，请删除后重试"
    if (raw.length > 96) return "输入过长，请精简后再试"
    val value = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
    if (value.isEmpty()) return null
    if (value.codePointCount(0, value.length) > AppAliases.maxLength) {
        return "名称不能超过 ${AppAliases.maxLength} 个字符"
    }
    if (!aliasWordRegex.matches(value)) return "仅支持中英文、数字、空格及 ._·（）()-"
    if (value.none { it.isLetterOrDigit() && Character.getType(it) != Character.NON_SPACING_MARK.toInt() }) {
        return "请至少包含一个汉字、字母或数字"
    }
    val compact = value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
    if (aliasReservedRegex.containsMatchIn(compact)) {
        return "不能包含系统、官方、短信、验证码、银行、支付或设置等保留词"
    }
    return "名称格式不支持，请换一个名称"
}

internal enum class RouteStatus {
    FOLLOW_DEFAULT, EXCLUSIVE_OK, EXCLUSIVE_DISABLED, EXCLUSIVE_BROKEN, NO_DEVICE
}

internal data class RoutePreview(
    val status: RouteStatus,
    val valueLabel: String,
    val summary: String,
    val detail: String,
    val targets: List<Destination>,
    val alert: Boolean
)

internal fun resolveRoutePreview(
    cfg: RelayConfig,
    sourceKey: String,
    isSms: Boolean,
    credentialIssues: Set<String>
): RoutePreview {
    val pin = if (isSms) cfg.smsTargetId else cfg.appTargets[sourceKey]
    val ids = resolveRecipients(cfg.book, cfg.selectedIds, pin, true, credentialIssues)
    val targets = ids.keys.mapNotNull(cfg.book::find)
    val status = when {
        pin != null && pin in credentialIssues -> RouteStatus.EXCLUSIVE_BROKEN
        pin != null && cfg.book.find(pin)?.available == false -> RouteStatus.EXCLUSIVE_DISABLED
        targets.isEmpty() -> RouteStatus.NO_DEVICE
        pin != null -> RouteStatus.EXCLUSIVE_OK
        else -> RouteStatus.FOLLOW_DEFAULT
    }
    val names = targets.joinToString("、") { it.name }
    val summary = when {
        targets.isEmpty() -> if (pin != null) "专属接收不可用，不会改投" else "尚无可用接收设备"
        pin == null -> "跟随 " + names
        else -> "仅发给 " + names
    }
    return RoutePreview(status, names, summary, summary, targets, targets.isEmpty())
}
