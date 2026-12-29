package app.quietrelay.android

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.core.*
import android.graphics.Bitmap
import java.io.File
import org.junit.Rule
import org.junit.Test
import ui.feice.mochi.nothing.MochiNothingTheme

class PowerStateTest {
    @get:Rule val ui = createComposeRule()

    @Test fun dashboardStatesAndActionLabels() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        check(ctx.packageName.endsWith(".localtest.mochi149v3") && android.os.Build.MODEL.contains("sdk",true))
        val relay = RelayManager(ctx, object : RelayTransport {
            override fun send(encoded: String, ringing: Boolean, register: (() -> Unit) -> Boolean): SubmitResult =
                error("No transport allowed")
        })
        val c = relay.view.value.config.copy(enabled = false)
        check(c.ready)
        val paused = RelayView(c, granted = true, connected = true, statsPeriod = StatsPeriod.WEEK,
            history = HistoryStore(ctx).use { it.snapshot(System.currentTimeMillis(),1) })
        val running = paused.copy(config = c.copy(enabled = true))
        val issue = running.copy(connected = false)
        var state by mutableStateOf(paused)
        val dark = (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        lateinit var session: RelaySession
        val styles = relayTextStyles(ctx.resources)
        repeat(20) { check(styles === relayTextStyles(ctx.resources)) }
        ui.setContent {
            val jobs = rememberCoroutineScope()
            session = remember { RelaySession(relay,jobs,{ false },{ false }).apply { step = 0 } }
            MochiNothingTheme(isDark = dark, textStyles = styles) {
                RelaySystemBars { key(state, dark) { session.Dashboard(state, rememberLazyListState()) {} } }
            }
        }
        val frames = File(ctx.cacheDir, "qrframes").apply { mkdirs() }
        fun checkState(next: RelayView, title: String, verb: String, name: String) {
            ui.runOnIdle { state = next }
            ui.waitForIdle()
            val button = ui.onNodeWithTag("power")
            button.assertHasClickAction().assertContentDescriptionEquals(verb)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, title))
                .assertWidthIsEqualTo(44.dp).assertHeightIsEqualTo(44.dp)
            ui.onNodeWithTag("power-status").assertTextEquals(title)
            if (next == issue) ui.onNodeWithTag("fix").assertIsDisplayed().assertHasClickAction().assertTextContains("检查监听连接")
            ui.mainClock.advanceTimeBy(1200)
            ui.waitForIdle()
            Thread.sleep(650)
            val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
            File(frames, "power-" + (if (dark) "dark-" else "light-") + name + ".png").outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
        run {
            checkState(paused, "已暂停", "开启转发", "paused")
            checkState(running, "转发中", "暂停转发", "running")
            checkState(issue, "转发异常", "暂停转发", "issue")
        }
        val hour = System.currentTimeMillis() / 3600000L
        for ((name, counts) in listOf("zero" to emptyMap(), "one" to mapOf(hour to 1),
            "few" to mapOf(hour to 2, hour - 24 to 1))) {
            val sample = paused.copy(history = HistoryState(hourlyStats = counts, count = counts.values.sum()))
            checkState(sample, "已暂停", "开启转发", name)
        }
        ui.runOnIdle { state = paused }
        ui.onNodeWithTag("power").performClick()
        ui.runOnIdle { check(session.decision?.title == "开启转发？") }
    }
}
