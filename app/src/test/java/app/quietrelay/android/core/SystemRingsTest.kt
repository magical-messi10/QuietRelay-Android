package app.quietrelay.android.core

import org.junit.Assert.*
import org.junit.Test

class SystemRingsTest {
    @Test fun firstSignalWinsEvenBeforeTheRequestCompletes() {
        for (phoneFirst in listOf(true, false)) {
            val rings = SystemRings()
            val first = rings.claim(100L, phoneFirst)!!
            assertTrue(rings.current(first))
            assertEquals(phoneFirst, first.fromPhoneState)
            assertNull(rings.claim(101L, !phoneFirst))
            assertNull(rings.claim(102L, true))
            assertNull(rings.claim(45_000L, false))
        }
    }

    @Test fun answerOrHangupInvalidatesPendingWorkAndAllowsImmediateRedial() {
        val rings = SystemRings()
        val first = rings.claim(100L, true)!!
        rings.end(500L)
        assertFalse(rings.current(first))
        assertNull(rings.claim(501L, false))
        val redial = rings.claim(502L, true)!!
        assertTrue(rings.current(redial))
        assertFalse(rings.current(first))
        assertNull(rings.claim(503L, false))
        rings.end(600L)
        assertNotNull(rings.claim(3000L, false))
    }

    @Test fun missingIdleIsBoundedAndDisabledCallsNeverPassAsOrdinaryNotifications() {
        val rings = SystemRings()
        val first = rings.claim(100L, true)!!
        assertNotNull(rings.claim(130_000L, true))
        assertFalse(rings.current(first))
        val call = NoticeHeader("k", "com.android.incallui", false, false, null, incomingCall = true)
        assertFalse(RelayRules.safeHeader(call, skipOngoing = false, allowIncomingCall = false))
        assertFalse(RelayRules.safeHeader(call.copy(category = "missed_call")))
        assertEquals("有一通来电", IncomingCallDetector.message(Mode.REMINDER, "", "", null).body)
    }
}
