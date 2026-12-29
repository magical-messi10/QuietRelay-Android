package app.quietrelay.android

import android.graphics.Bitmap
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.DestinationPage.*
import app.quietrelay.android.core.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import ui.feice.mochi.navigation.MochiTabScaffoldState
import ui.feice.mochi.navigation.rememberMochiTabScaffoldState

class MochiCatalogTest {
    @get:Rule val ui = createComposeRule()

    @Test fun catalog() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        check(ctx.packageName.endsWith(".localtest.mochi149v3") && android.os.Build.MODEL.contains("sdk", true))
        val relay = RelayManager(ctx, object : RelayTransport {
            override fun send(encoded: String, ringing: Boolean, register: (() -> Unit) -> Boolean): SubmitResult =
                error("No transport allowed during rendering")
        })
        val device = relay.view.value.config.book.devices.first().id
        var pkg = "com.google.android.calendar"
        val entry = runBlocking { relay.historyPage(null, null, 0, System.currentTimeMillis()) }
            .entries.first { it.sealedContent != null && it.success }
        lateinit var session: RelaySession
        lateinit var tabs: MochiTabScaffoldState
        ui.setContent {
            val scope = rememberCoroutineScope()
            session = remember { RelaySession(relay, scope, { false }, { false }).apply { step = 0 } }
            tabs = rememberMochiTabScaffoldState()
            RelayContent(session, tabs)
        }
        val folder = File(ctx.cacheDir,"catalog-" + InstrumentationRegistry.getArguments().getString("profile", "base")).apply { mkdirs() }
        fun frame(name: String) {
            ui.waitForIdle()
            Thread.sleep(380)
            val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
            File(folder,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        fun visit(name: String, page: DestinationPage, id: String = "") {
            ui.runOnIdle { session.go(page,id) }
            if (page == ICON) ui.waitUntil(10000) {
                ui.onAllNodesWithTag("icon-$pkg").fetchSemanticsNodes().isNotEmpty() ||
                    ui.onAllNodesWithText("仅本机可用").fetchSemanticsNodes().isNotEmpty()
            }
            frame(name)
            ui.runOnIdle { check(session.route == page.name + "/" + id); session.back() }
            ui.waitForIdle()
        }
        ui.waitUntil(10000) { session.apps.any { it.limit == SourceLimit.NONE && !it.defaultSms } }
        pkg = session.apps.first { it.limit == SourceLimit.NONE && !it.defaultSms }.pkg
        relay.setStatsPeriod(StatsPeriod.WEEK)
        ui.waitForIdle()
        frame("P01")
        val chart = ui.onNodeWithTag("trend")
        chart.performTouchInput { click(center) }
        ui.waitForIdle()
        ui.onNodeWithTag("selected-hour").assertExists()
        frame("trend-selected")
        chart.performTouchInput { click(center) }
        ui.waitForIdle()
        ui.onNodeWithTag("selected-hour").assertDoesNotExist()
        chart.performTouchInput { swipe(centerLeft, centerRight, 500) }
        ui.waitForIdle()
        ui.onNodeWithTag("selected-hour").assertExists()
        frame("trend-drag")
        relay.setStatsPeriod(StatsPeriod.TODAY)
        ui.waitForIdle()
        ui.onNodeWithTag("selected-hour").assertDoesNotExist()
        frame("trend-reset")
        ui.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("tab-end"))
        ui.onNodeWithTag("tab-end").performScrollTo()
        ui.onNodeWithTag("history").performScrollTo().assertIsDisplayed().assertHasClickAction()
        frame("recent")
        ui.runOnIdle { tabs.select(1) }
        frame("P02")
        ui.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("source-$pkg"))
        ui.onNodeWithTag("source-$pkg").performScrollTo().performClick()
        frame("P03")
        visit("A03", PIN, pkg)
        ui.runOnIdle { session.go(REMOTE,pkg) }
        frame("P04")
        visit("A06", ICON, "remote")
        ui.runOnIdle { session.back() }
        visit("P05", LOCAL,pkg)
        ui.runOnIdle { session.back(); tabs.select(2) }
        frame("P07")
        visit("P08", DEVICE, device)
        visit("A01", RECEIVERS)
        visit("A02", ADD)
        visit("A05", KEYS, "$device:2")
        visit("A09", HELP)
        visit("P06", RULES)
        ui.runOnIdle { session.go(HISTORY) }
        ui.waitUntil(6000) { ui.onAllNodesWithTag("history-more").fetchSemanticsNodes().isNotEmpty() }
        frame("P09")
        ui.onNodeWithTag("history-more").performClick()
        frame("history-menu")
        ui.onNodeWithText("清空全部记录").performClick()
        frame("clear-scope")
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { check(session.decision == null); session.back() }
        ui.waitForIdle()
        ui.runOnIdle { session.show(entry) }
        frame("A04")
        ui.onNodeWithText("查看正文").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("明天上午去公园", substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { session.go(APP,pkg) }
        ui.waitForIdle()
        ui.runOnIdle { session.back() }
        ui.waitForIdle()
        ui.onNodeWithText("明天上午去公园", substring = true).assertDoesNotExist()
        ui.onNodeWithText("查看正文").assertExists()
        ui.runOnIdle { session.back() }
        visit("P10", FILTERS)
        visit("A07", FILTERED)
        visit("A08", EDIT, "keywords")
        visit("P11", CALLER)
        visit("P12", RETENTION)
        visit("P13", CHECK)
        visit("P14", BACKGROUND)
        visit("P15", ABOUT)
        for (step in 1..7) {
            ui.runOnIdle { session.step = step }
            if (step == 2 || step == 4) {
                ui.waitForIdle()
                ui.onNodeWithTag("fix").assertIsDisplayed()
            }
            frame("tour-$step")
        }
    }
}
