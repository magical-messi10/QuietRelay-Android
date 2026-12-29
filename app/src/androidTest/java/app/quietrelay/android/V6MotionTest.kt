package app.quietrelay.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Test

/** Actual Compose frames sampled with the test clock. No duration or frame-rate inference. */
class V6MotionTest : RelayUiFixture() {
    private fun frames(name: String, start: () -> Unit) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val dir = File(inst.targetContext.cacheDir, "motion").apply { mkdirs() }
        ui.waitForIdle()
        val image = Bitmap.createBitmap(4 * 360, 2 * 808, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        ui.mainClock.autoAdvance = false
        try {
            repeat(8) { index ->
                if (index == 1) start()
                if (index > 0) ui.mainClock.advanceTimeBy(if (index == 7) 600L else 48L)
                ui.waitForIdle()
                val bmp = checkNotNull(inst.uiAutomation.takeScreenshot())
                val x = index % 4 * 360
                val y = index / 4 * 808
                canvas.drawBitmap(bmp, null, Rect(x, y, x + 360, y + 808), paint)
                bmp.recycle()
            }
            File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            ui.mainClock.autoAdvance = true
            image.recycle()
        }
        ui.waitForIdle()
    }

    @Test fun transitionsAndSelection() {
        launch()
        session.relay.setStatsPeriod(StatsPeriod.WEEK)
        ui.waitForIdle()
        frames("chart") { ui.onNodeWithTag("trend").performTouchInput { click(center) } }
        ui.onNodeWithTag("selected-hour").assertExists()
        frames("drag") { ui.onNodeWithTag("trend").performTouchInput { swipe(center, centerRight, 280) } }
        frames("side") { ui.onNodeWithTag("receivers").performTouchInput { click() } }
        ui.runOnIdle { check(session.route == "RECEIVERS/") }
        ui.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("add"))
        ui.onNodeWithTag("add").performScrollTo()
        frames("bottom") { ui.onNodeWithTag("add").performTouchInput { click() } }
        ui.runOnIdle { check(session.route == "ADD/") }
        frames("dismiss") { ui.runOnIdle { session.back() } }
        back()
        ui.onNodeWithTag("selected-hour").assertExists()
        frames("tabs") { ui.runOnIdle { tabs.select(2) } }
        ui.runOnIdle { tabs.select(0) }
        ui.waitForIdle()
        ui.runOnIdle { session.step = 2 }
        ui.waitForIdle()
        frames("guide") { ui.onRoot().performTouchInput { click(center) } }
        ui.onNodeWithText("稍后设置").assertIsDisplayed()
    }
}
