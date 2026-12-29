package app.quietrelay.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.DestinationPage.*
import app.quietrelay.android.core.*
import org.junit.Rule
import org.junit.Test
import ui.feice.mochi.navigation.*

abstract class RelayUiFixture {
    @get:Rule val ui = createComposeRule()
    internal lateinit var session: RelaySession
    lateinit var tabs: MochiTabScaffoldState
    fun launch(firstRun: Boolean = false) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".localtest.mochi149v3") && android.os.Build.MODEL.contains("sdk",true))
        val relay = RelayManager(ctx, object : RelayTransport {
            override fun send(encoded: String, ringing: Boolean, register: (() -> Unit) -> Boolean): SubmitResult =
                error("No external transport in UI tests")
        })
        ui.setContent {
            val jobs = rememberCoroutineScope()
            session = remember {
                RelaySession(relay, jobs, { false }, { false }).apply { if (!firstRun) step = 0 }
            }
            tabs = rememberMochiTabScaffoldState()
            RelayContent(session, tabs)
        }
        ui.waitUntil(10000) { session.apps.isNotEmpty() }
        ui.waitForIdle()
    }
    internal fun show(page: DestinationPage, id: String = "") {
        ui.runOnIdle { session.go(page,id) }
        ui.waitForIdle()
    }
    fun back() { ui.runOnIdle { session.back() }; ui.waitForIdle() }
}
