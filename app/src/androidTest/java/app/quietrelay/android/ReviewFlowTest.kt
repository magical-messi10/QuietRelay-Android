package app.quietrelay.android

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.DestinationPage.*
import java.io.File
import org.junit.Test

class ReviewFlowTest : RelayUiFixture() {
    private fun shot(name: String) {
        ui.waitForIdle()
        Thread.sleep(500)
        val inst = InstrumentationRegistry.getInstrumentation()
        val bmp = checkNotNull(inst.uiAutomation.takeScreenshot())
        val dir = File(inst.targetContext.cacheDir, "flows").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    @Test fun threeTabEnds() {
        launch()
        for (tab in 0..2) {
            ui.runOnIdle { tabs.select(tab) }
            ui.waitForIdle()
            ui.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("tab-end"))
            ui.waitForIdle()
            ui.onAllNodesWithTag("tab-end").onFirst().assertIsDisplayed()
            shot("bottom-$tab")
            if (tab == 2) {
                ui.onNodeWithText("关于 Quiet Relay").performTouchInput { click() }
                ui.runOnIdle { check(session.route == "ABOUT/") }
            }
        }
    }

    @Test fun sourceScopeCancel() {
        launch()
        val before = session.relay.view.value.history.count
        show(HISTORY)
        ui.waitUntil(6000) { ui.onAllNodesWithTag("history-more").fetchSemanticsNodes().isNotEmpty() }
        shot("before-source")
        ui.onNodeWithTag("filter-source-com.android.settings").performTouchInput { click() }
        shot("after-source")
        ui.waitUntil(5000) { ui.onAllNodesWithText("找到 ", substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("history-more").performClick()
        ui.onNodeWithText("清空此来源记录").performClick()
        ui.runOnIdle {
            check(session.decision?.detail?.contains("所有时段") == true)
            check(session.decision?.title?.contains("Settings") == true)
        }
        shot("clear-source")
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("找到 ", substring = true).assertExists()
        check(session.relay.view.value.history.count == before)
    }

    @Test fun choices() {
        launch()
        ui.runOnIdle { session.step = 5 }
        val original = session.relay.view.value.config.lockedOnly
        fun choose(lock: Boolean) {
            val option = ui.onNodeWithText(if (lock) "仅锁屏" else "始终")
            option.performClick().assertIsSelected()
            ui.onNodeWithText("下一步").performClick()
            ui.waitUntil(5000) { session.step == 6 }
            check(session.relay.view.value.config.lockedOnly == lock)
        }
        choose(!original)
        ui.runOnIdle { session.step = 5 }
        ui.onNodeWithText(if (!original) "仅锁屏" else "始终").assertIsSelected()
        shot("choice-return")
        choose(original)
    }

    @Test fun filters() {
        launch()
        for (id in listOf("keywords", "senders")) {
            show(EDIT, id)
            val input = ui.onNode(hasSetTextAction())
            input.performTextReplacement("alpha\nbeta")
            ui.onNodeWithText("2 / 100 项", substring = true).assertExists()
            shot(id)
            input.performTextReplacement((0..100).joinToString("\n"))
            ui.onNodeWithText("第 101 项超出限制").assertExists()
            input.performTextClearance()
            ui.onNodeWithText("保存").performClick()
            ui.waitUntil(5000) { session.stack.size == 1 }
        }
    }

    @Test fun appFiltersAndDevice() {
        launch()
        ui.runOnIdle { tabs.select(1) }
        for (label in listOf("已开启","未开启","全部")) {
            ui.onNode(hasText(label) and hasClickAction()).performClick()
            ui.onNodeWithText(if (label == "全部") "全部应用 ·" else "$label ·", substring = true).assertExists()
        }
        ui.onNode(hasSetTextAction()).performTextInput("calendar")
        ui.onNodeWithText("搜索结果 ·", substring = true).assertExists()
        shot("search")
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        Thread.sleep(600)
        ui.runOnIdle { tabs.select(0) }
        ui.onNodeWithTag("receivers").performScrollTo().performClick()
        ui.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("add"))
        ui.onNodeWithTag("add").performClick()
        ui.onNodeWithText("设备类型").assertIsDisplayed()
        ui.onNode(hasAnyAncestor(hasTestTag("new-device-type")) and hasClickAction(), useUnmergedTree = true)
            .performClick()
        shot("picker")
        ui.onNodeWithText("手机").performTouchInput { click() }
        ui.waitUntil(5000) { session.route in session.dirty }
        shot("picked")
        back()
        ui.onNodeWithText("放弃修改").performClick()
        val id = session.relay.view.value.config.book.devices.first().id
        ui.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("send-test-$id"))
        ui.onNodeWithTag("send-test-$id").performClick()
        shot("test-confirm")
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { check(session.decision == null) }
    }
}
