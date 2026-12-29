package app.quietrelay.android

import android.accessibilityservice.AccessibilityService
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test

class GuideJourneyTest : RelayUiFixture() {
    private fun tap(text: String) {
        ui.onNodeWithText(text).assertIsDisplayed().performTouchInput { click() }
        ui.waitForIdle()
    }

    private fun at(number: Int) {
        ui.waitForIdle()
        ui.runOnIdle { check(session.step == number) { "Expected step $number, got ${session.step}" } }
        if (number > 0) ui.onNodeWithText("$number / 7", substring = true).assertIsDisplayed()
    }

    private fun systemBack() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    @Test fun welcomeToFinishAndReplay() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val store = RelayStore(ctx)
        check(store.setOnboardingDone(false))
        launch(firstRun = true)
        at(1)
        tap("开始")
        at(2)
        check(session.guided)
        systemBack()
        ui.waitUntil(5000) { !session.guided }
        at(2)
        tap("稍后设置")
        at(3)
        systemBack()
        ui.waitUntil(5000) { session.step == 2 && session.guided }
        at(2)
        systemBack()
        ui.waitUntil(5000) { !session.guided }
        tap("稍后设置")
        at(3)
        tap("稍后再测")
        at(4)
        check(session.guided)
        systemBack()
        ui.waitUntil(5000) { !session.guided }
        tap("跳过")
        at(5)
        val original = session.relay.view.value.config.lockedOnly
        tap("下一步")
        at(6)
        check(original == session.relay.view.value.config.lockedOnly)
        tap("保持暂停")
        at(7)
        tap("留在首页")
        ui.waitUntil(5000) { session.step == 0 && session.relay.view.value.config.onboardingDone }
        ui.runOnIdle { tabs.select(2) }
        ui.waitForIdle()
        ui.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("tab-end"))
        ui.onNodeWithTag("tab-end").performScrollTo()
        ui.onNodeWithText("重播引导").assertIsDisplayed().performTouchInput { click() }
        at(1)
        tap("跳过")
        ui.waitUntil(5000) { session.step == 0 && !session.busy }
        check(!session.relay.view.value.config.enabled)
    }
}
