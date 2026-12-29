package app.quietrelay.android

import app.quietrelay.android.core.*
import org.junit.Assert.*
import org.junit.Test

class SelfCheckReviewTest {
    @Test fun noPermissionIsBlockingAndNavigationIsExplicit() {
        var opened = false
        val checks = buildSelfCheckItems(RelayView(), null, openAccess = { opened = true })
        assertEquals(checks.size, checks.distinctBy { it.id }.size)
        assertFalse(opened)
        val access = checks.single { it.id == "access" }
        assertEquals(CheckSeverity.BLOCKING, access.severity)
        access.onAction!!.invoke()
        assertTrue(opened)
    }

    @Test fun brokenBindingAndStorageAreNotReportedHealthy() {
        val phone = Destination("a", RelayTarget.PHONE, "A")
        val watch = Destination("b", RelayTarget.WATCH, "B")
        val cfg = RelayConfig(book = DeviceBook(listOf(phone, watch), "a"),
            extraReceivers = setOf("b"), smsTargetId = "b", appTargets = mapOf("test.chat@clone" to "b"))
        val state = RelayView(config = cfg, granted = true, connected = true,
            credentialIssues = setOf("b"), history = HistoryState(failed = true))
        val checks = buildSelfCheckItems(state, true).associateBy { it.id }
        assertEquals(CheckSeverity.BLOCKING, checks.getValue("routing").severity)
        assertNotEquals(CheckSeverity.READY, checks.getValue("history").severity)
        assertNotEquals(CheckSeverity.READY, checks.getValue("fanout").severity)
        val repaired = buildSelfCheckItems(state.copy(credentialIssues = emptySet()), true)
        assertEquals(CheckSeverity.READY, repaired.single { it.id == "routing" }.severity)
    }
}
