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

class QuietRelayUiTest : RelayUiFixture() {
    @Test fun receiverDraftCanBeCancelledAndDiscarded() {
        launch()
        val before = session.relay.view.value.config.selectedIds
        check(before.isNotEmpty())
        show(RECEIVERS)
        ui.onNodeWithTag("receiver-" + before.first()).performClick()
        back()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("已选 " + (before.size-1) + " 台").assertExists()
        back()
        ui.onNodeWithText("放弃修改").performClick()
        ui.runOnIdle { check(session.relay.view.value.config.selectedIds == before) }
    }
    @Test fun invalidCredentialsDoNotCreateDevice() {
        launch()
        val before = session.relay.view.value.config.book
        show(ADD)
        ui.onNodeWithText("保存").performClick()
        ui.onNodeWithText("请填写官方 Bark 链接或密钥").assertExists()
        ui.runOnIdle { check(before == session.relay.view.value.config.book) }
    }
    @Test fun helpPreservesNonSecretDraft() {
        launch()
        show(ADD)
        ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("device-name")), useUnmergedTree = true).performTextInput("演示设备")
        show(HELP)
        back()
        ui.onNodeWithText("演示设备").assertExists()
    }
    @Test fun filterRejectsLongLineAndReturnsWithDraft() {
        launch()
        show(EDIT,"keywords")
        ui.onNode(hasSetTextAction()).performTextInput("a".repeat(101))
        ui.onNodeWithText("第 1 行超过 100 字").assertExists()
        back()
        ui.onNodeWithText("放弃修改？").assertExists()
    }
    @Test fun historyRetainsRangeAndSearch() {
        launch()
        ui.runOnIdle { session.range = HistoryRange(0,Long.MAX_VALUE,"测试时段") }
        show(HISTORY)
        ui.onNode(hasSetTextAction()).performTextInput("synthetic")
        show(APP,"com.android.calendar")
        back()
        ui.onNodeWithText("测试时段").assertExists()
        ui.onNodeWithText("synthetic").assertExists()
    }
}
