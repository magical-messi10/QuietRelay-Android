package app.quietrelay.android

import android.graphics.Bitmap
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.DestinationPage.*
import app.quietrelay.android.core.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Test
import ui.feice.mochi.navigation.rememberMochiTabScaffoldState

class V5ChecksTest : RelayUiFixture() {
    private fun shot(name: String) {
        ui.waitForIdle()
        Thread.sleep(320)
        val inst = InstrumentationRegistry.getInstrumentation()
        val bmp = checkNotNull(inst.uiAutomation.takeScreenshot())
        val dir = File(inst.targetContext.cacheDir, "v5").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun assertNotEllipsized(substring: String) {
        val node = ui.onNodeWithText(substring, substring = true).fetchSemanticsNode()
        val getLayout = node.config[SemanticsActions.GetTextLayoutResult].action
        val results = mutableListOf<TextLayoutResult>()
        check(getLayout?.invoke(results) == true && results.isNotEmpty()) {
            "Could not get text layout for '$substring'"
        }
        val layout = results.first()
        if (layout.isLineEllipsized(0) || layout.didOverflowHeight) {
            error("Text '$substring' truncated (lineCount=${layout.lineCount}, didOverflowHeight=${layout.didOverflowHeight}, didOverflowWidth=${layout.didOverflowWidth}, w=${layout.size.width}, maxW=${layout.layoutInput.constraints.maxWidth})")
        }
        for (line in 0 until layout.lineCount) {
            check(!layout.isLineEllipsized(line)) {
                "Text '$substring' is ellipsized on line $line"
            }
        }
        check(layout.lineCount == 1 || !layout.didOverflowWidth) {
            "Text '$substring' overflowed width (lineCount=${layout.lineCount}, w=${layout.size.width}, maxW=${layout.layoutInput.constraints.maxWidth})"
        }
        if (layout.didOverflowWidth) {
            val right = layout.getLineRight(layout.lineCount - 1)
            check(right <= layout.layoutInput.constraints.maxWidth + 2f) {
                "Text '$substring' visibly clipped horizontally (right=$right, maxW=${layout.layoutInput.constraints.maxWidth}, text=${layout.layoutInput.text})"
            }
        }
    }

    @Test fun credentialsTargetAndInlineValidation() {
        launch()
        val device = session.relay.view.value.config.book.devices.first()
        val expectedType = device.type()

        // A05 mode 0: replace Bark key
        show(DEVICE, device.id)
        ui.onNodeWithTag("copy-cred-0", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithTag("copy-cred-1", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithTag("edit-cred-0").performScrollTo().performClick()
        ui.waitForIdle()
        ui.onNodeWithTag("credential-target").assertIsDisplayed()
        ui.onNode(hasText(device.name) and hasAnyAncestor(hasTestTag("credential-target")), useUnmergedTree = true).assertIsDisplayed()
        ui.onNode(hasText(expectedType) and hasAnyAncestor(hasTestTag("credential-target")), useUnmergedTree = true).assertIsDisplayed()
        ui.onNode(hasText("更换 Bark 密钥", substring = true) and hasAnyAncestor(hasTestTag("credential-target")), useUnmergedTree = true).assertIsDisplayed()
        ui.onNode(hasText("不回显旧密钥或旧密码", substring = true) and hasAnyAncestor(hasTestTag("credential-target")), useUnmergedTree = true).assertIsDisplayed()
        shot("A05-key")

        // Inline validation before confirm dialog
        if (ui.onAllNodesWithContentDescription("保存").fetchSemanticsNodes().isNotEmpty()) {
            ui.onNodeWithContentDescription("保存").performClick()
        } else {
            ui.onNodeWithText("保存").performClick()
        }
        ui.waitForIdle()
        check(session.decision == null) { "Should validate inline before opening confirmation dialog" }
        ui.onNodeWithText("请填写官方 Bark 链接或密钥").assertIsDisplayed()
        shot("A05-key-error")
        back()

        // A05 mode 1: replace encryption password
        ui.onNodeWithTag("edit-cred-1").performScrollTo().performClick()
        ui.waitForIdle()
        ui.onNode(hasText("更换加密密码", substring = true) and hasAnyAncestor(hasTestTag("credential-target")), useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithTag("password").assertIsDisplayed()
        shot("A05-password")
        back()

        // A05 mode 2: repair both
        show(KEYS, "${device.id}:2")
        ui.waitForIdle()
        ui.onNode(hasText("修复推送凭据（密钥与密码）", substring = true) and hasAnyAncestor(hasTestTag("credential-target")), useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithTag("device-key").assertIsDisplayed()
        ui.onNodeWithTag("password").assertIsDisplayed()
        shot("A05-both")
        back()

        // A02 duplicate key inline error (no generic modal)
        show(ADD)
        ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("device-name")), useUnmergedTree = true)
            .performTextInput("重复测试")
        ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("device-key")), useUnmergedTree = true)
            .performTextInput("synthetic_device_A")
        ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("password")), useUnmergedTree = true)
            .performTextInput("Z".repeat(32))
        if (ui.onAllNodesWithContentDescription("保存").fetchSemanticsNodes().isNotEmpty()) {
            ui.onNodeWithContentDescription("保存").performClick()
        } else {
            ui.onNodeWithText("保存").performClick()
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("该密钥已被其他设备使用").fetchSemanticsNodes().isNotEmpty()
        }
        check(session.error.isEmpty()) { "Duplicate key should not trigger generic error modal: ${session.error}" }
        shot("A02-duplicate-error")
    }

    @Test fun slowTestSubmissionDisablesDoubleTap() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".localtest.mochi149v3") && android.os.Build.MODEL.contains("sdk", true))
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        val calls = AtomicInteger(0)
        val relay = RelayManager(ctx, object : RelayTransport {
            override fun send(encoded: String, ringing: Boolean, register: (() -> Unit) -> Boolean): SubmitResult {
                check(register({}))
                calls.incrementAndGet()
                started.countDown()
                check(gate.await(10, TimeUnit.SECONDS))
                return SubmitResult(SubmitKind.ACCEPTED)
            }
        })
        ui.setContent {
            val jobs = rememberCoroutineScope()
            session = remember { RelaySession(relay, jobs, { false }, { false }).apply { step = 0 } }
            tabs = rememberMochiTabScaffoldState()
            RelayContent(session, tabs)
        }
        ui.waitUntil(10000) { session.apps.isNotEmpty() }
        val device = relay.view.value.config.book.devices.first()
        show(DEVICE, device.id)
        // Confirm copy button does not navigate away
        ui.onNodeWithTag("copy-cred-0", useUnmergedTree = true).performScrollTo().performClick()
        ui.waitUntil(5000) { !session.busy }
        check(session.route == "DEVICE/${device.id}") { "Copy should stay on P08" }
        // Scroll back to top and start slow test
        ui.onNodeWithTag("send-test").performScrollTo().performClick()
        ui.waitForIdle()
        ui.onNodeWithText("测试一下？").assertIsDisplayed()
        ui.onAllNodesWithText("发送测试").onLast().performClick()
        check(started.await(5, TimeUnit.SECONDS))
        ui.waitForIdle()
        ui.onNodeWithTag("send-test").assertIsNotEnabled()
        ui.onNodeWithText("发送中…").assertIsDisplayed()
        ui.onNodeWithText("请勿重复点击", substring = true).assertIsDisplayed()
        shot("P08-slow-test")
        // Verify direct duplicate call is ignored
        ui.runOnIdle { session.test(device.id) }
        gate.countDown()
        ui.waitUntil(5000) { !session.busy && session.testingId == null }
        check(calls.get() == 1) { "Expected 1 send call, got ${calls.get()}" }
        check(session.error.contains("已提交")) { "Unexpected test result: ${session.error}" }
        ui.onNodeWithText("知道了").performClick()
        ui.waitForIdle()
        ui.onNodeWithTag("send-test").assertIsEnabled()
        ui.onNodeWithText("发送测试").assertIsDisplayed()
    }

    @Test fun fullUntruncatedInfoTexts() {
        launch()
        // P11
        show(CALLER)
        ui.waitForIdle()
        shot("P11-full")
        assertNotEllipsized("未识别姓名仍可提醒")
        assertNotEllipsized("只取响铃携带的号码，不查询历史通话")
        back()

        // P13
        show(CHECK)
        ui.waitForIdle()
        if (ui.onAllNodesWithText("前往系统「通知使用权」开启 Quiet Relay。").fetchSemanticsNodes().isNotEmpty()) {
            assertNotEllipsized("前往系统「通知使用权」开启 Quiet Relay。")
        }
        shot("P13-top")
        // Scroll to battery row if needed
        ui.onNodeWithText("电池优化", substring = true).performScrollTo()
        ui.waitForIdle()
        val hasBatteryAdvice = ui.onAllNodesWithText("无限制", substring = true).fetchSemanticsNodes().isNotEmpty()
        if (hasBatteryAdvice) assertNotEllipsized("无限制")
        shot("P13-battery")
        back()

        // P15
        show(ABOUT)
        ui.waitForIdle()
        assertNotEllipsized("已提交不代表手表已显示。")
        shot("P15-full")
    }

    @Test fun recordsLoadingStateDoesNotFlashZero() {
        launch()
        var sawZero = false
        ui.runOnIdle { session.go(HISTORY) }
        // Sample quickly while coroutine reads SQLite
        repeat(8) {
            if (ui.onAllNodesWithText("共 0 条").fetchSemanticsNodes().isNotEmpty()) sawZero = true
            Thread.sleep(25)
        }
        ui.waitUntil(8000) {
            ui.onAllNodesWithText("共 1", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        check(!sawZero) { "P09 flashed '共 0 条' during entry!" }
        shot("P09-loaded")
    }
}
