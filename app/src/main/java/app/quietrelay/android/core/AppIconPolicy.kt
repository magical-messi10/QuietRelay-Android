package app.quietrelay.android.core

import org.json.JSONObject

/** Per-source preference. Missing settings keep the behavior of existing installations. */
enum class AppIconChoice { FOLLOW_GLOBAL, APP_ICON, RECEIVER_DEFAULT }

internal object AppIconPolicy {
    const val LIMIT = 120

    fun canConfigure(source: String): Boolean =
        (source == "android" || SourceKey.validKey(source)) && !SourcePolicy.isSelf(SourceKey.basePackage(source))

    fun hasLogo(pkg: String): Boolean =
        AppLogos.urlFor(SourceKey.basePackage(pkg), enabled = true, sms = false) != null

    fun read(raw: String?): Map<String, AppIconChoice> = runCatching {
        val data = JSONObject(raw ?: "{}")
        data.keys().asSequence().take(LIMIT).mapNotNull { source ->
            if (!canConfigure(source)) return@mapNotNull null
            val choice = runCatching { AppIconChoice.valueOf(data.getString(source)) }.getOrNull()
            choice?.takeUnless { it == AppIconChoice.FOLLOW_GLOBAL }?.let { source to it }
        }.toMap()
    }.getOrDefault(emptyMap())

    fun write(choices: Map<String, AppIconChoice>): String = JSONObject().also { out ->
        choices.forEach { (pkg, choice) -> out.put(pkg, choice.name) }
    }.toString()

    // Keep a previous choice even when the current public pack lacks its icon.
    // Never substitute the real source icon for an unavailable override.
    fun readOverrides(raw: String?): Map<String, String> = runCatching {
        val data = JSONObject(raw ?: "{}")
        data.keys().asSequence().take(LIMIT).mapNotNull { source ->
            val target = SourceKey.basePackage(data.optString(source))
            if (canConfigure(source) && canConfigure(target) && !SourceKey.isClone(target)) source to target else null
        }.toMap()
    }.getOrDefault(emptyMap())

    fun attach(
        message: DisplayMessage,
        source: String,
        sms: Boolean,
        defaultAppIcon: Boolean,
        choice: AppIconChoice,
        iconOverridePkg: String? = null
    ): DisplayMessage {
        if (choice == AppIconChoice.RECEIVER_DEFAULT) {
            return message.copy(appLogo = null)
        }
        val baseSource = SourceKey.basePackage(source)
        if (!iconOverridePkg.isNullOrBlank()) {
            return message.copy(appLogo = AppLogos.urlFor(SourceKey.basePackage(iconOverridePkg), true))
        }
        val appLogo = AppLogos.urlFor(baseSource, defaultAppIcon || choice == AppIconChoice.APP_ICON, sms)
        return message.copy(appLogo = appLogo)
    }
}
