package app.quietrelay.android

import app.quietrelay.android.core.*

internal fun AppOption.displayLabel(cfg: RelayConfig) = cfg.localName(pkg) ?: name

internal fun AppOption.matchesApp(query: String, cfg: RelayConfig): Boolean =
    query.isBlank() || name.contains(query, true) || pkg.contains(query, true) ||
        cfg.localName(pkg)?.contains(query, true) == true ||
        cfg.appAliases[pkg]?.contains(query, true) == true ||
        (limit == SourceLimit.SMS && "短信 信息 SMS Messages".contains(query, true)) ||
        (isClone && "分身 双开".contains(query))

internal fun AppOption.remoteIconPackage(): String? {
    val base = SourceKey.basePackage(pkg)
    return when {
        AppIconPolicy.hasLogo(base) -> base
        limit == SourceLimit.SMS -> "com.android.mms"
        else -> null
    }
}
