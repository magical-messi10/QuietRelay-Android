package app.quietrelay.android

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.DestinationPage.*
import java.io.File
import org.junit.Test

/** Exercises the real entry points, with RelayUiFixture's local data and blocked transport. */
class V6AcceptanceTest : RelayUiFixture() {
    private fun shot(name: String) {
        ui.waitForIdle()
        Thread.sleep(320)
        val inst = InstrumentationRegistry.getInstrumentation()
        val image = checkNotNull(inst.uiAutomation.takeScreenshot())
        val dir = File(inst.targetContext.cacheDir, "v6-" + InstrumentationRegistry.getArguments().getString("profile", "base")).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    private fun scrollTo(tag: String) {
        ui.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag(tag))
        ui.onNodeWithTag(tag).performScrollTo()
    }

    @Test fun commonTasksDoNotNeedAnIntermediatePage() {
        launch()
        val id = session.relay.view.value.config.book.devices.first().id
        val before = session.relay.view.value.config.selectedIds
        check(!RECEIVERS.sheet && !ENTRY.sheet && !FILTERED.sheet && !HELP.sheet)
        check(ADD.sheet && PIN.sheet && KEYS.sheet && EDIT.sheet && ICON.sheet)
        ui.runOnIdle { tabs.select(2) }
        ui.onNodeWithText("接收设备").assertDoesNotExist()
        ui.runOnIdle { tabs.select(0) }
        scrollTo("tab-end")
        ui.onNodeWithTag("receivers").performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("receivers").performClick()
        ui.runOnIdle { check(session.stack == listOf("ROOT/", "RECEIVERS/")) }
        shot("manage")
        ui.onNodeWithTag("send-test-$id").performClick()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithTag("expand-$id").performClick()
        shot("expanded")
        ui.runOnIdle { check(session.stack.size == 2) }
        ui.onNodeWithTag("edit-cred-1").performScrollTo().performClick()
        ui.runOnIdle { check(session.stack.size == 3 && session.route == "KEYS/$id:1") }
        ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("password")), useUnmergedTree = true)
            .performScrollTo().performClick()
        Thread.sleep(650)
        shot("edit-ime")
        val target = ui.onAllNodesWithText("日常手表", substring = true)
        check(target.fetchSemanticsNodes().indices.any { target[it].isDisplayed() })
        back()
        ui.onNodeWithTag("expand-$id").performScrollTo().performClick()
        ui.onNodeWithTag("receiver-$id").performScrollTo().performClick()
        back()
        ui.onNodeWithText("放弃修改？").assertIsDisplayed()
        shot("discard")
        ui.onNodeWithText("放弃修改").performClick()
        ui.runOnIdle { check(session.relay.view.value.config.selectedIds == before && session.stack.size == 1) }
    }

    @Test fun chartAndRecordsShareDeviceAndPeriod() {
        launch()
        val devices = session.relay.view.value.config.book.devices
        val phone = devices.single { it.name == "备用手机" }
        session.relay.setStatsPeriod(StatsPeriod.WEEK)
        ui.waitForIdle()
        shot("summary")
        ui.onNodeWithTag("trend-device").performTouchInput { click() }
        shot("device-menu")
        ui.onNodeWithText(phone.name).performTouchInput { click() }
        ui.waitForIdle()
        ui.onNode(hasText(phone.name) and hasAnyAncestor(hasTestTag("trend-device")), useUnmergedTree = true).assertExists()
        shot("device-trend")
        scrollTo("tab-end")
        ui.onNodeWithTag("history").performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("history").performClick()
        ui.runOnIdle {
            check(session.historyDevice == phone.id && session.range?.label == StatsPeriod.WEEK.label)
            check(session.route == "HISTORY/")
        }
        ui.onNode(hasText(phone.name) and hasAnyAncestor(hasTestTag("records-device")), useUnmergedTree = true).assertExists()
        ui.onNodeWithTag("history-more").assertDoesNotExist()
        ui.waitUntil(8000) { ui.onAllNodesWithText("找到 ", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shot("device-history")
        ui.onNodeWithText("异常").performClick()
        ui.waitUntil(8000) { ui.onAllNodesWithText("未提交").fetchSemanticsNodes().isNotEmpty() }
        shot("device-failures")
        ui.onNodeWithText("未提交").performClick()
        ui.runOnIdle { check(session.route.startsWith("ENTRY/")) }
        ui.waitUntil(8000) { ui.onAllNodesWithText("部分成功").fetchSemanticsNodes().isNotEmpty() }
        shot("entry")
        back()
        back()
        scrollTo("trend-device")
        ui.onNode(hasText(phone.name) and hasAnyAncestor(hasTestTag("trend-device")), useUnmergedTree = true).assertExists()
        ui.runOnIdle { check(session.stack.size == 1 && session.dashboardDevice == phone.id) }
        ui.runOnIdle { tabs.select(1) }
        ui.waitForIdle()
        ui.runOnIdle { tabs.select(0) }
        scrollTo("trend-device")
        ui.onNode(hasText(phone.name) and hasAnyAncestor(hasTestTag("trend-device")), useUnmergedTree = true).assertExists()
        shot("back-to-trend")
    }
}
