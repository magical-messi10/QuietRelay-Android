package app.quietrelay.android.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android can announce the same call via PHONE_STATE and several dialer notifications.
 * Claim it before dispatch, including while the first network request is in flight.
 * No phone number, contact or notification key is needed.
 */
internal class SystemRings {
    class Ring(val started: Long, val fromPhoneState: Boolean) {
        private var queued = false
        private val ready = CompletableDeferred<Unit>()
        @Volatile private var fallback: MessageInput? = null
        private val identity = CompletableDeferred<MessageInput?>()

        @Synchronized fun offer(input: MessageInput): Boolean {
            val person = input.sender?.trim().orEmpty()
            val title = person.ifBlank { input.title.trim() }
            val number = Regex("""[+]?[0-9][0-9 ()-]{4,}[0-9]""").find(input.text)?.value
            val caller = title.takeUnless { it.isBlank() || it.lowercase() in setOf(
                "来电", "电话", "正在来电", "未知来电", "来电提醒", "incoming call", "unknown", "电话来电"
            ) } ?: number
            if (caller != null) {
                val candidate = input.copy(title = caller)
                if (caller.matches(Regex("""[+0-9][0-9 ()-]{4,}"""))) fallback = candidate
                else identity.complete(candidate)
                ready.complete(Unit)
            }
            if (queued) return false
            queued = true
            return true
        }

        suspend fun resolve(timeout: Long): MessageInput? = try {
            // A number can precede the dialer's contact label. Both waits share one deadline.
            withTimeoutOrNull(timeout) {
                ready.await()
                withTimeoutOrNull(320L) { identity.await() }
            } ?: fallback
        } finally { finish() }

        fun finish() { ready.complete(Unit); identity.complete(null) }
    }

    @Synchronized fun pending(now: Long): Ring? = active?.takeIf { now - it.started in 0L..1_200L }

    private var active: Ring? = null
    private var ended: Long? = null

    @Synchronized fun claim(now: Long, fromPhoneState: Boolean): Ring? {
        // Some dialers post a final stale CallStyle update just after disconnect.
        // A real RINGING edge always wins, even on an immediate redial.
        if (!fromPhoneState && ended?.let { now - it in 0L..2_000L } == true) return null
        // Recover even if an OEM omitted the last IDLE broadcast.
        if (active?.let { now - it.started in 0L..120_000L } == true) return null
        return Ring(now, fromPhoneState).also { active = it }
    }

    @Synchronized fun abandon(ring: Ring) {
        if (active === ring) {
            ring.finish()
            active = null
        }
    }

    @Synchronized fun end(now: Long) {
        active?.finish()
        active = null
        ended = now
    }

    @Synchronized fun current(ring: Ring) = active === ring
}
