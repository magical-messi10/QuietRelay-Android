package app.quietrelay.android.core

enum class ProfileKind { PRIMARY, CLONE, EXCLUDED }

/**
 * Classifies Android UserHandle IDs so dual/cloned apps (e.g. OriginOS/MIUI/ColorOS user 999,
 * Samsung 95, Huawei/Honor 128) can be forwarded while privacy/XSpace (user 666) and work
 * profiles remain strictly excluded.
 */
object ProfilePolicy {
    const val XSPACE_USER_ID = 666
    private val cloneUserIds = setOf(999, 95, 128)

    fun classify(
        userId: Int,
        myUserId: Int,
        isCloneType: Boolean = false,
        isExcludedType: Boolean = false
    ): ProfileKind = when {
        userId == myUserId || userId == -1 -> ProfileKind.PRIMARY
        userId == XSPACE_USER_ID || isExcludedType -> ProfileKind.EXCLUDED
        isCloneType || userId in cloneUserIds -> ProfileKind.CLONE
        else -> ProfileKind.EXCLUDED
    }
}

/**
 * Separates primary and cloned/dual-app rule entries while preserving the base package name
 * for Android PackageManager lookups, protection checks, and Bark icon URL resolution.
 */
object SourceKey {
    const val CLONE_SUFFIX = "@clone"
    private val basePkgShape = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

    fun key(pkg: String, isClone: Boolean): String = if (isClone) "$pkg$CLONE_SUFFIX" else pkg
    private val suffix = Regex("@clone(?::[0-9]{1,19})?$")
    fun instance(pkg: String, serial: Long): String {
        require(serial >= 0)
        return "$pkg@clone:$serial"
    }
    fun isClone(sourceKey: String) = suffix.containsMatchIn(sourceKey)
    fun basePackage(sourceKey: String) = sourceKey.replace(suffix, "")
    fun validKey(sourceKey: String): Boolean = sourceKey.length <= 262 && basePkgShape.matches(basePackage(sourceKey))
}

/**
 * Detects actively ringing incoming calls (SIM and VoIP) without letting answered call timers,
 * outgoing calls, or missed-call/contact-sync notifications masquerade as incoming calls.
 */
object IncomingCallDetector {
    const val EXTRA_CALL_TYPE = "android.callType"
    const val CALL_TYPE_INCOMING = 1
    const val CALL_TYPE_SCREENING = 3
    const val LEVEL_TIME_SENSITIVE = "timeSensitive"

    private val systemCallPackages = setOf(
        "com.android.incallui",
        "com.android.server.telecom",
        "com.android.phone",
        "com.android.dialer",
        "com.google.android.dialer"
    )
    private val invisible = Regex("""[\p{Cc}\p{Cf}&&[^\n\t]]""")
    private val unpairedSurrogates = Regex("""[\x{D800}-\x{DFFF}]""")

    fun isSystemCallPackage(pkg: String, defaultDialer: String?, systemDialer: String?): Boolean =
        pkg in systemCallPackages ||
            pkg.lowercase().contains("incallui") ||
            (!defaultDialer.isNullOrBlank() && pkg == defaultDialer) ||
            (!systemDialer.isNullOrBlank() && pkg == systemDialer)

    fun isRinging(
        category: String?,
        callType: Int?,
        hasFullScreenIntent: Boolean,
        hasAnswerIntent: Boolean,
        audioRinging: Boolean,
        isCallPackage: Boolean
    ): Boolean {
        if (category == "missed_call") return false
        if (callType != null) {
            return callType == CALL_TYPE_INCOMING || callType == CALL_TYPE_SCREENING
        }
        val callLike = category == "call" || isCallPackage
        return callLike && (hasFullScreenIntent || hasAnswerIntent || audioRinging)
    }

    fun message(mode: Mode, title: String, text: String, callerPerson: String?): DisplayMessage {
        if (mode == Mode.REMINDER) {
            return DisplayMessage("Quiet Relay", "有一通来电", subtitle = "来电提醒", level = LEVEL_TIME_SENSITIVE)
        }
        val caller = clean(title.ifBlank { callerPerson.orEmpty() }, 72).ifBlank { "未知来电" }
        val body = clean(text, 290).ifBlank { "正在来电" }
        return DisplayMessage(caller, body, subtitle = "来电提醒", level = LEVEL_TIME_SENSITIVE)
    }

    private fun clean(input: String, maxChars: Int): String =
        input.take(maxChars + 2).replace(invisible, "").trim().take(maxChars)
            .replace(unpairedSurrogates, "")
}
