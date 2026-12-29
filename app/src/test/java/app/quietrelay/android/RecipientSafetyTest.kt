package app.quietrelay.android

import app.quietrelay.android.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*

class RecipientSafetyTest {
    private val a = Destination("a", RelayTarget.WATCH, "A")
    private val b = Destination("b", RelayTarget.PHONE, "B")
    private val book = DeviceBook(listOf(a,b), "a")
    private val both = setOf("a","b")

    @Test fun migrationPreservesGateAndSelection() {
        assertEquals(setOf("a"), migrateSelection(book, emptySet(), emptySet()).ids)
        assertEquals(both, migrateSelection(book, both, emptySet()).ids)
        assertTrue(migrateSelection(book, both, setOf("a")).review)
        assertTrue(migrateSelection(book.copy(primaryId=null), both, emptySet()).ids.isEmpty())
        assertEquals(setOf("a"), migrateSelection(book, both, setOf("b")).ids)
    }

    @Test fun pinsNeverFallBackOrJoin() {
        assertEquals(setOf("b"), resolveRecipients(book, setOf("a"), "b", true).keys)
        assertTrue(resolveRecipients(book, both, "missing", true).isEmpty())
        assertTrue(resolveRecipients(book, both, "b", true, setOf("b")).isEmpty())
        assertTrue(resolveRecipients(book, both, "b", false).isEmpty())
        assertTrue(resolveRecipients(book, emptySet(), "b", true).isEmpty())
    }

    @Test fun disabledClonesRequireIndividualConsent() {
        val first = SourceKey.instance("test.chat", 11)
        val second = SourceKey.instance("test.chat", 13)
        assertTrue(SourceKey.validKey(first))
        assertFalse(cloneAllowed(first, false, emptySet()))
        assertTrue(cloneAllowed(first, false, setOf(first)))
        assertFalse(cloneAllowed(second, false, setOf(first)))
        assertFalse(cloneAllowed("test.chat@clone", true, emptySet()))
    }

    @Test fun pendingRetryCannotAdoptNewRecipientOrCredential() = runBlocking {
        val original = resolveRecipients(book, setOf("a"), null, true)
        val next = CompletableDeferred<Map<String, Long>>()
        val sends = mutableListOf<String>()
        val retry = launch {
            val live = next.await()
            if (original.matchesDelivery(live, 4, 5)) sends.addAll(live.keys)
        }
        next.complete(resolveRecipients(book, both, null, true))
        retry.join()
        assertTrue(sends.isEmpty())
        assertFalse(original.matchesDelivery(mapOf("a" to 2L), 4, 4))
        assertTrue(original.matchesDelivery(original, 4, 4))
    }
}
