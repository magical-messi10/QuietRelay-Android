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

class ReleaseReviewUiTest : RelayUiFixture() {
    @Test fun diagnosticsAndBackPreserveSettings() {
        launch()
        val before = session.relay.view.value.config
        show(CHECK)
        ui.onNodeWithText("刷新").performClick()
        show(BACKGROUND)
        back()
        ui.onNodeWithText("转发自检").assertExists()
        ui.runOnIdle { check(before == session.relay.view.value.config) }
    }
}
