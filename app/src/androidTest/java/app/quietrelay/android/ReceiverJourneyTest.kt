package app.quietrelay.android

import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.DestinationPage.*
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Test

class ReceiverJourneyTest : RelayUiFixture() {
    @Test fun createThenExplicitlySelectAndReopen() {
        launch()
        val relay = session.relay
        val before = relay.view.value.config
        check(!before.enabled)
        val name = "验收" + UUID.randomUUID().toString().take(6)
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        fun fill(tag: String, text: String) {
            ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)),useUnmergedTree=true)
                .performTextInput(text)
        }
        try {
            show(ADD)
            fill("device-name", name)
            fill("device-key", "synthetic_device_" + name.takeLast(6))
            fill("password", "N".repeat(32))
            ui.onNodeWithText("保存").performClick()
            ui.waitUntil(8000) { session.decision != null }
            ui.onNodeWithText("取消").performClick()
            val added = relay.view.value.config.book.devices.single { it.name == name }
            check(RelayStore(ctx).read().selectedIds == before.selectedIds)
            show(RECEIVERS)
            ui.onNode(hasScrollAction() and hasAnyDescendant(hasTestTag("receiver-" + before.selectedIds.first()))).performScrollToNode(hasTestTag("add"))
            ui.onNodeWithTag("add").performScrollTo()
            val row = ui.onNodeWithTag("receiver-" + added.id)
            row.performScrollTo().assertIsDisplayed().assertIsOff().performTouchInput { click() }
            row.assertIsOn()
            ui.runOnIdle { check(session.route in session.dirty) }
            ui.onNodeWithText("完成").performClick()
            ui.waitUntil(8000) { !session.busy && session.stack.size == 1 }
            val reopened = RelayStore(ctx).read()
            check(reopened.selectedIds == before.selectedIds + added.id)
            check(!reopened.enabled)
        } finally {
            val synthetic = relay.view.value.config.book.devices.find { it.name == name }
            if (synthetic != null && before.book.find(synthetic.id) == null) {
                runBlocking { check(relay.forgetDevice(synthetic.id)) }
            }
        }
    }
}
