package app.quietrelay.android.core

import java.security.MessageDigest
import java.util.Base64
import java.util.Properties

enum class SourceLimit { NONE, SMS, SENSITIVE, SYSTEM }

/** Runtime SMS metadata, not a guess at any device brand or model. */
object SourcePolicy {
    const val MMS_SERVICE = "com.android.mms.service"
    internal val knownSms = setOf("com.android.mms", MMS_SERVICE, "com.android.messaging", "com.google.android.apps.messaging")
    private val coreSystem = setOf("android", "com.android.systemui", "com.android.phone",
        "com.android.dialer", "com.google.android.dialer", "com.android.providers.telephony")
    fun isSelf(packageName: String) = packageName.startsWith("app.quietrelay.")
    fun classify(packageName: String, systemSms: Set<String>): SourceLimit = when {
        packageName in systemSms || packageName in knownSms -> SourceLimit.SMS
        packageName.isBlank() || isSelf(packageName) || packageName in coreSystem -> SourceLimit.SYSTEM
        else -> SourceLimit.NONE
    }
}

/** Shared Delta index. Lookup is offline and never enumerates or uploads installed packages. */
object AppLogos {
    private const val root = "https://raw.githubusercontent.com/Delta-Icons/android/"
    private class Index(val base: String, val entries: Properties, val names: Set<Any>)

    private val index: Index? by lazy {
        // A missing catalog must not interrupt notification delivery.
        runCatching {
            val entries = Properties()
            AppLogos::class.java.getResourceAsStream("/quietrelay/delta.properties")
                ?.use { entries.load(it) } ?: return@lazy null
            val revision = entries.remove("revision") as String
            require(revision.matches(Regex("[0-9a-f]{40}")))
            val names = entries.values.toHashSet()
            val pngName = Regex("[a-z0-9_]+")
            require(names.all { it is String && pngName.matches(it) })
            Index("$root$revision/app/src/main/res/drawable-nodpi/", entries, names)
        }.getOrNull()
    }

    internal fun warmUp() { index }

    fun urlFor(packageName: String?, enabled: Boolean, sms: Boolean = false): String? {
        if (!enabled) return null
        val pkg = if (sms || packageName in SourcePolicy.knownSms) "com.android.mms" else packageName ?: return null
        val catalog = index ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(pkg.toByteArray(Charsets.UTF_8))
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        val name = catalog.entries.getProperty(key) ?: return null
        return catalog.base + name + ".png"
    }

    fun accepts(url: String): Boolean {
        val catalog = index ?: return false
        if (!url.startsWith(catalog.base) || !url.endsWith(".png")) return false
        return url.removePrefix(catalog.base).removeSuffix(".png") in catalog.names
    }
}
