package app.quietrelay.android

import app.quietrelay.android.core.FilterMode
import kotlinx.coroutines.CancellationException

internal fun FilterMode.scopeLabel() = when (this) {
    FilterMode.ALLOWLIST -> "仅所选应用"
    FilterMode.BLOCKLIST -> "除已禁止外"
    FilterMode.ALL -> "全部普通应用"
}

internal fun expandsScope(previous: FilterMode, next: FilterMode): Boolean =
    previous != next && (next == FilterMode.ALL || previous == FilterMode.ALLOWLIST)

internal enum class WriteState { READY, SAVING, FAILED, DONE }

internal suspend fun confirmWrite(write: suspend () -> Boolean): WriteState =
    try {
        if (write()) WriteState.DONE else WriteState.FAILED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        WriteState.FAILED
    }

