package app.quietrelay.android.core

data class Selection(val ids: Set<String>, val review: Boolean = false)

fun migrateSelection(book: DeviceBook, extras: Set<String>, invalid: Set<String>): Selection {
    val gate = book.selectedForDelivery()?.takeUnless { it.id in invalid }
        ?: return Selection(emptySet(), book.devices.isNotEmpty() || extras.isNotEmpty())
    val ids = resolveRecipients(book, extras + gate.id, null, true, invalid).keys
    return Selection(ids, !ids.containsAll(extras))
}

// Empty means blocked. An explicit, even missing, binding never falls through.
fun resolveRecipients(book: DeviceBook, selected: Set<String>, pin: String?, enabled: Boolean,
                      invalid: Set<String> = emptySet()): Map<String, Long> {
    if (!enabled) return emptyMap()
    val available = book.devices.filter { it.available && it.id !in invalid }
    if (available.none { it.id in selected }) return emptyMap()
    return available.filter { if (pin != null) it.id == pin else it.id in selected }
        .associate { it.id to it.keyVersion }
}

fun Map<String, Long>.matchesDelivery(live: Map<String, Long>, captured: Long, revision: Long) =
    isNotEmpty() && captured == revision && this == live

fun cloneAllowed(key: String, default: Boolean, grants: Set<String>) =
    !SourceKey.isClone(key) || (key.contains("@clone:") && (default || key in grants))
