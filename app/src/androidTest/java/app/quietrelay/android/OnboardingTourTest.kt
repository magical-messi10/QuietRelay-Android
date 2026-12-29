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

class OnboardingTourTest : RelayUiFixture() {
    @Test fun skipAndReplayPreserveSettings() {
        launch()
        val before = session.relay.view.value.config
        repeat(2) {
            ui.runOnIdle { session.step=1 }
            ui.onNodeWithText("跳过").performClick()
            ui.waitUntil(5000) { session.step==0 }
            check(session.relay.view.value.config == before.copy(onboardingDone=true))
        }
    }
}
