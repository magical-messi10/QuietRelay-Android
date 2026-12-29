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

class AppearanceUiTest : RelayUiFixture() {
    @Test fun systemLabelsKeepPunctuationAndHideRedundantSuffix() {
        launch()
        val cfg = RelayConfig()
        val id = SourceKey.instance("example.chat",11)
        ui.runOnIdle {
            val primary = AppOption("微信","example.chat")
            val clone = AppOption("微信·II",id,isClone=true)
            session.apps = listOf(primary,clone)
            check(session.label(id,cfg) == "微信·II")
            session.apps = listOf(primary,clone.copy(name="微信"))
            check(session.label(id,cfg) == "微信 双开")
            check(session.label(id,cfg.copy(localAppearance=mapOf(id to LocalAppearance("工作号"))))=="工作号")
        }
    }
    @Test fun localAppearanceDraftDoesNotWriteThrough() {
        launch()
        val before = session.relay.view.value.config
        val pkg = session.apps.first {
            it.limit == SourceLimit.NONE && !it.defaultSms && it.pkg !in before.localAppearance
        }.pkg
        show(LOCAL, pkg)
        ui.waitUntil(5000) { ui.onAllNodesWithTag("follow-remote").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("follow-remote").assertIsOn().performClick()
        ui.onNodeWithText("恢复本机原貌").assertExists()
        back()
        ui.onNodeWithText("放弃修改").performClick()
        ui.runOnIdle { check(before == session.relay.view.value.config) }
    }
}
