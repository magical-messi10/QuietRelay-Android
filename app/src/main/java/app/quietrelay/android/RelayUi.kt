package app.quietrelay.android

import java.text.SimpleDateFormat
import java.util.*

internal enum class SetupEntry { NORMAL, ADD, REPAIR, CHOOSE }
internal data class HistoryRange(val start: Long, val end: Long, val label: String, val issues: Boolean = false)
internal fun stamp(at: Long) = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(at))
