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

class HistorySettingsTest : RelayUiFixture() {
    @Test fun clearingRequiresConfirmationAndCanBeCancelled() {
        launch()
        show(RETENTION)
        val before = session.relay.view.value.history.count
        ui.onNodeWithText("清空全部记录").performScrollTo().performClick()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { check(before == session.relay.view.value.history.count) }
        ui.onNodeWithText("7 天").performClick()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { check(session.relay.view.value.config.retentionDays == 0) }
    }
}
