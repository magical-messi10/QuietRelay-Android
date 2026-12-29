package app.quietrelay.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.quietrelay.android.core.*
import kotlinx.collections.immutable.*
import kotlinx.coroutines.*
import ui.feice.mochi.basic.*
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.anim.MochiMotionTokens
import androidx.compose.animation.core.Animatable
import ui.feice.mochi.chart.*
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.effect.privacy.MochiPrivacyScreen
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.list.*
import ui.feice.mochi.navigation.*
import ui.feice.mochi.nothing.*
import ui.feice.mochi.theme.MochiTheme

@Composable internal fun RelaySession.Guide(state: RelayView, tabs: MochiTabScaffoldState, content: @Composable () -> Unit) {
    val c = state.config
    var lockOnly by rememberSaveable(c.lockedOnly, step == 0) { mutableStateOf(c.lockedOnly) }
    val visible = step > 0 && stack.size == 1 && decision == null && error.isEmpty()
    // Resolve the guide presentation before composing a dialog for a new step.
    val defaultTip = step == 2 || step == 4 && !state.granted || step == 6 && !c.enabled && c.ready && state.connected
    var presentedStep by remember { mutableIntStateOf(-1) }
    val showTip = if (step != presentedStep) defaultTip else guided
    SideEffect {
        if (step != presentedStep) {
            presentedStep = step
            guided = defaultTip
        }
    }
    LaunchedEffect(step) { if (step > 0) tabs.select(0) }
    val tip = if (!visible || !showTip) null else when (step) {
        2 -> MochiGuideStep("fix", "2 / 7  接收设备", "添加或勾选默认设备，点完成生效。关闭提示可稍后设置。")
        4 -> MochiGuideStep("fix", "4 / 7  通知使用权", "请自行在系统设置中授权。返回后重新检查。")
        6 -> MochiGuideStep("power",  "6 / 7  点右上角电源按钮", "接收设备为 " + c.summary())
        else -> null
    }
    // Keep the native guide fade. Let its exit finish before opening the dialog.
    val reduce = mochiReduceMotion()
    var exiting by remember { mutableStateOf(false) }
    MochiGuideHost(tip, {
        exiting = !reduce
        guided = false
    }) { content() }
    LaunchedEffect(exiting, reduce) {
        if (exiting && !reduce) Animatable(1f).animateTo(0f, MochiMotionTokens.FadeOut)
        exiting = false
    }
    if (!visible || tip != null || exiting) return
    fun finish(index: Int) {
        submit({ step = 0; tabs.select(index) }) { relay.setOnboardingDone(true) }
    }
    val target = c.book.find(testId) ?: c.book.devices.firstOrNull { it.id in c.selectedIds }
    val title = listOf("", "欢迎使用 Quiet Relay","接收设备","测试接收","通知使用权","转发时机","开启转发","完成设置")[step]
    val detail = when (step) {
        1 -> "一起设置接收设备、通知权限和转发时机。可随时跳过。"
        2 -> "添加后需要明确勾选。当前接收设备为 " + c.summary()
        3 -> if (target == null) "还没有选择测试设备" else "仅测试 " + target.name + "。请自行核对接收端。\n" + testResult
        4 -> if (state.granted) "通知使用权已开启" else "没有通知使用权时无法转发，可以稍后开启。"
        5 -> "普通应用默认" + (if (c.defaultMode == Mode.FULL) "全文" else "隐藏正文")
        6 -> "接收设备为 " + c.summary() + "。已开启 " + apps.count { it.active(c) } + " 个来源。"
        else -> if (c.enabled && state.connected) "转发已开启，接收设备为 " + c.summary() else "自动转发已暂停或监听尚未连接，可回首页继续设置。"
    }
    val fromAction = remember { booleanArrayOf(false) }
    val actions = buildList {
        fun action(text: String, run: () -> Unit) {
            add(MochiDialogAction(text, role = if (text in setOf("开始", "下一步", "继续", "确认收到", "留在首页"))
                MochiDialogActionRole.Primary else MochiDialogActionRole.Default, enabled = !busy, onClick = {
                if (busy) return@MochiDialogAction
                fromAction[0] = true
                try {
                    run()
                } catch (t: Throwable) {
                    fromAction[0] = false
                    throw t
                }
            }))
        }
        when (step) {
            1 -> { action("跳过") { finish(0) }; action("开始") { step = 2 } }
            2 -> {
                action("添加接收设备") { go(DestinationPage.ADD) }
                if (c.book.devices.isNotEmpty()) action("选择设备") { go(DestinationPage.RECEIVERS) }
                action("稍后设置") { step = 3 }
            }
            3 -> {
                if (target != null && target.available) action(if (testResult.isEmpty()) "测试一下" else "重新测试") {
                    submit { testResult = relay.sendTest(target.id); true }
                }
                if (testResult.contains("已提交")) action("确认收到") { step = 4 }
                action("稍后再测") { step = 4 }
            }
            4 -> {
                if (!state.granted) action("打开系统设置") { access() }
                action(if (state.granted) "继续" else "跳过") { step = 5 }
            }
            5 -> {
                action("下一步") {
                    if (lockOnly == c.lockedOnly) step = 6
                    else submit({ step = 6 }) { relay.setLockOnly(lockOnly) }
                }
            }
            6 -> {
                when {
                    !c.ready -> action("选择设备") { step = 2 }
                    !state.granted -> action("检查权限") { step = 4 }
                    !state.connected -> action("重试监听") { relay.reconnectListener() }
                    !c.enabled -> action("定位电源按钮") { guided = true }
                }
                action(if (c.enabled) "继续" else "保持暂停") { step = 7 }
            }
            7 -> { action("去应用") { finish(1) }; action("留在首页") { finish(0) } }
        }
    }
    MochiDialog(true, {
        if (fromAction[0]) {
            fromAction[0] = false
        } else if (step > 1) step-- else finish(0)
    }, "$step / 7  $title",
        actions.toPersistentList(), message = detail, dismissOnBack = !busy,
        content = if (step != 5) null else ({
            listOf(true, false).forEach { choice ->
                Row(Modifier.fillMaxWidth().selectable(lockOnly == choice, enabled = !busy, role = androidx.compose.ui.semantics.Role.RadioButton) { lockOnly = choice }
                    .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    MochiRadioButton(lockOnly == choice, null)
                    Caption(if (choice) "仅锁屏" else "始终", Modifier.padding(start = 12.dp))
                }
            }
        }))
}
