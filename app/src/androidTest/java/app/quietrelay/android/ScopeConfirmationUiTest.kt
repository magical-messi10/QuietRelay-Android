package app.quietrelay.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.*
import org.junit.Rule
import org.junit.Test
import androidx.compose.runtime.*
import ui.feice.mochi.nothing.MochiNothingTheme
import ui.feice.mochi.basic.*
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch

class ScopeConfirmationUiTest {
    @get:Rule val ui = createComposeRule()
    @Test fun failedSaveLeavesOriginalScopeAndRetryCanComplete() {
        var attempts = 0
        var scope by mutableStateOf("仅所选应用")
        ui.setContent { MochiNothingTheme {
            val jobs = rememberCoroutineScope()
            var status by remember { mutableStateOf(WriteState.READY) }
            Caption(scope)
            if (status != WriteState.DONE) MochiDialog(true, {}, "扩大转发范围？",
                persistentListOf(MochiDialogAction("确认更改", enabled = status != WriteState.SAVING) {
                    jobs.launch {
                        status = WriteState.SAVING
                        status = confirmWrite { ++attempts > 1 }
                        if (status == WriteState.DONE) scope = "全部普通应用"
                    }
                }), message = if (status == WriteState.FAILED) "保存失败" else "请确认")
        } }
        ui.onNodeWithText("确认更改").performClick()
        ui.onNodeWithText("保存失败").assertExists()
        ui.runOnIdle { check(scope == "仅所选应用") }
        ui.onNodeWithText("确认更改").performClick()
        ui.onNodeWithText("全部普通应用").assertExists()
    }
}
