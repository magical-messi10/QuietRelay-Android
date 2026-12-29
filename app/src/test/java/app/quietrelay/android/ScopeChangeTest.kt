package app.quietrelay.android

import app.quietrelay.android.core.FilterMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ScopeChangeTest {
    @Test fun broaderScopesRequireConfirmation() {
        assertTrue(expandsScope(FilterMode.ALLOWLIST, FilterMode.BLOCKLIST))
        assertTrue(expandsScope(FilterMode.ALLOWLIST, FilterMode.ALL))
        assertTrue(expandsScope(FilterMode.BLOCKLIST, FilterMode.ALL))
        assertFalse(expandsScope(FilterMode.ALL, FilterMode.BLOCKLIST))
        assertFalse(expandsScope(FilterMode.BLOCKLIST, FilterMode.ALLOWLIST))
        assertFalse(expandsScope(FilterMode.ALL, FilterMode.ALL))
    }

    @Test fun writesReportFailureWithoutOptimisticallyChangingUI() = runBlocking {
        assertEquals(WriteState.FAILED, confirmWrite { false })
        assertEquals(WriteState.FAILED, confirmWrite { error("Synthetic write failure") })
        assertEquals(WriteState.DONE, confirmWrite { true })
    }
}
