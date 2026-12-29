package app.quietrelay.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.rememberTextMeasurer
import ui.feice.mochi.effect.content.MochiBlurCrossfade
import ui.feice.mochi.effect.content.MochiBlurTransitions
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.quietrelay.android.core.*
import kotlinx.collections.immutable.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import ui.feice.mochi.basic.*
import ui.feice.mochi.chart.*
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.effect.privacy.MochiPrivacyScreen
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.list.*
import ui.feice.mochi.navigation.*
import ui.feice.mochi.nothing.*
import ui.feice.mochi.theme.MochiTheme

internal enum class DestinationPage(val sheet: Boolean = false) {
    ROOT, APP, REMOTE, LOCAL, RULES, DEVICE, HISTORY, FILTERS, CALLER, RETENTION, CHECK, BACKGROUND, ABOUT,
    RECEIVERS, ENTRY, FILTERED, HELP, ADD(true), PIN(true), KEYS(true), ICON(true), EDIT(true)
}

private val LocalRelayRoute = staticCompositionLocalOf { "ROOT/" }

internal data class Decision(val title: String, val detail: String, val action: String, val destructive: Boolean, val run: () -> Unit)

@Stable
internal class RelaySession(val relay: RelayManager, val scope: CoroutineScope, val access: () -> Boolean, val details: () -> Boolean) {
    var stack by mutableStateOf(listOf("ROOT/"))
    var apps by mutableStateOf<List<AppOption>>(emptyList())
    var catalogRetry by mutableIntStateOf(0)
    var catalogFailed by mutableStateOf(false)
    var error by mutableStateOf("")
    var busy by mutableStateOf(false)
    var decision by mutableStateOf<Decision?>(null)
    var step by mutableIntStateOf(if (relay.view.value.config.onboardingDone) 0 else 1)
    var testResult by mutableStateOf("")
    var guided by mutableStateOf(false)
    var range by mutableStateOf<HistoryRange?>(null)
    var record by mutableStateOf<ActivityEntry?>(null)
    var chosenIcon by mutableStateOf<String?>(null)
    var testId by mutableStateOf("")
    var testingId by mutableStateOf<String?>(null)
    val dirty = mutableSetOf<String>()
    var historyDevice by mutableStateOf<String?>(null)
    var selectedBucket by mutableIntStateOf(-1)
    var bucketPeriod by mutableStateOf<StatsPeriod?>(null)
    var bucketDay by mutableLongStateOf(0L)
    var dashboardDevice by mutableStateOf<String?>(null)
    var selectTab: (Int) -> Unit = {}
    val route get() = stack.last()
    fun go(page: DestinationPage, id: String = "") {
        val key = page.name + "/" + id
        if (!busy && key != route) stack = stack + key
    }
    fun pop() {
        if (route.startsWith("ENTRY/")) record = null
        dirty.remove(route)
        if (stack.size > 1) stack = stack.dropLast(1)
    }
    fun back() {
        if (busy) return
        if (route in dirty) ask("放弃修改？", "未保存的内容将丢失。", "放弃修改", destructive = true, confirm = ::pop) else pop()
    }
    fun ask(title: String, message: String, action: String, destructive: Boolean = false, confirm: () -> Unit) {
        decision = Decision(title, message, action, destructive, confirm)
    }
    fun submit(done: () -> Unit = {}, fallbackError: Boolean = true, operation: suspend () -> Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val ok = try { operation() } catch (e: CancellationException) { throw e }
                catch (_: Exception) { false } finally { busy = false }
            if (ok) done() else if (fallbackError && error.isEmpty()) error = "操作未完成，请核对配置后重试。"
        }
    }
    fun label(pkg: String, config: RelayConfig): String {
        if (pkg.isBlank()) return "测试通知"
        if (pkg == SourcePolicy.MMS_SERVICE) return "系统短信服务"
        val name = config.localName(pkg) ?: apps.find { it.pkg == pkg }?.name ?: SourceKey.basePackage(pkg)
        return if (SourceKey.isClone(pkg) && apps.any { it.pkg != pkg && it.displayLabel(config) == name }) "$name 双开" else name
    }
    fun show(entry: ActivityEntry) {
        record = entry
        go(DestinationPage.ENTRY, entry.id.toString())
    }
}

@Composable internal fun Caption(text: String, modifier: Modifier = Modifier) {
    BasicText(text, modifier, style = MochiTheme.textStyles.body.copy(color = MochiTheme.colorScheme.onSurface))
}

@Composable internal fun RelayHost(relay: RelayManager, access: () -> Boolean, details: () -> Boolean) {
    val scope = rememberCoroutineScope()
    val saver = androidx.compose.runtime.saveable.listSaver<RelaySession, String>(
        save = { session ->
            val range = session.range
            listOf(session.step.toString(), range?.start?.toString().orEmpty(), range?.end?.toString().orEmpty(),
                range?.label.orEmpty(), (range?.issues == true).toString(), session.historyDevice.orEmpty(), session.dashboardDevice.orEmpty()) + session.stack
        },
        restore = { data ->
            RelaySession(relay, scope, access, details).apply {
                step = data[0].toInt()
                if (data[1].isNotBlank()) range = HistoryRange(data[1].toLong(), data[2].toLong(), data[3], data[4].toBoolean())
                // V5 put the navigation stack immediately after the range.
                if (data.getOrNull(5) == "ROOT/") {
                    stack = data.drop(5).takeWhile { it != "MANAGE/" }
                } else if (data.getOrNull(7) == "ROOT/") {
                    historyDevice = data[5].ifEmpty { null }
                    dashboardDevice = data[6].ifEmpty { null }
                    stack = data.drop(7)
                }
            }
        }
    )
    val session = rememberSaveable(relay, saver = saver) { RelaySession(relay, scope, access, details) }
    RelayContent(session, rememberMochiTabScaffoldState())
}

@Composable internal fun RelayContent(session: RelaySession, tabs: MochiTabScaffoldState) {
    val relay = session.relay
    // Keep tab state while the navigator disposes layers deeper than the back preview.
    val lists = listOf(rememberLazyListState(), rememberLazyListState(), rememberLazyListState())
    val saved = rememberSaveableStateHolder()
    SideEffect { session.selectTab = tabs::select }
    val state by relay.view.collectAsStateWithLifecycle()
    val cfg = state.config
    LaunchedEffect(cfg.knownCloneSources, state.defaultSmsPackage, AppVisualCache.version, session.catalogRetry) {
        try {
            session.apps = relay.options()
            session.catalogFailed = false
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { session.catalogFailed = true }
    }
    val items = remember { persistentListOf(
        MochiTabItem("首页") { MochiLucideIcon("house", Modifier.testTag("tab-home"), size = 24.dp, tint = it, contentDescription = "首页") },
        MochiTabItem("应用") { MochiLucideIcon("layout-grid", Modifier.testTag("tab-apps"), size = 24.dp, tint = it, contentDescription = "应用") },
        MochiTabItem("设置") { MochiLucideIcon("settings", Modifier.testTag("tab-settings"), size = 24.dp, tint = it, contentDescription = "设置") }
    ) }
    val resources = androidx.compose.ui.platform.LocalResources.current
    val styles = remember(resources) { runCatching { relayTextStyles(resources) }.getOrElse { nothingTextStyles(serifDisplay = false) } }
    MochiNothingTheme(textStyles = styles) {
        RelaySystemBars {
        CompositionLocalProvider(LocalDisplayConfig provides cfg) {
            session.Guide(state, tabs) {
                MochiNavDisplay(session.stack, session::back, windowGlass = false,
                    pageTransition = { if (DestinationPage.valueOf(it.substringBefore('/')).sheet)
                        MochiPageTransition.MochiBottomPush else MochiPageTransition.IosPush }) { key ->
                    val page = DestinationPage.valueOf(key.substringBefore('/'))
                    val id = key.substringAfter('/')
                    CompositionLocalProvider(LocalRelayRoute provides key) {
                        // The navigator retains the previous page for interactive back.
                        // Keep its controls out of the active accessibility tree.
                        val pageModifier = if (session.route == key) Modifier else
                            Modifier.clearAndSetSemantics { hideFromAccessibility() }
                        Box(pageModifier.fillMaxSize()) {
                            when (page) {
                                DestinationPage.ROOT -> {
                                    BackHandler(session.stack.size == 1 && tabs.selectedIndex != 0) { tabs.select(0) }
                                    val cs = MochiTheme.colorScheme
                                    Box(Modifier.fillMaxSize().background(ui.feice.mochi.theme.MochiDefaults.groupedBackground())) {
                                        // 0.7.0's tab scaffold deliberately fades both pages near zero.
                                        // Use Mochi's depth replacement, retaining a single native tab bar.
                                        MochiBlurCrossfade(tabs.selectedIndex, Modifier.fillMaxSize(), MochiBlurTransitions.Depth) { index ->
                                            saved.SaveableStateProvider(index) {
                                                when (index) {
                                                    0 -> session.Dashboard(state, lists[0]) { tabs.select(1) }
                                                    1 -> session.Sources(state, lists[1])
                                                    else -> session.Settings(state, lists[2])
                                                }
                                            }
                                        }
                                        if (WindowInsets.ime.getBottom(LocalDensity.current) == 0) MochiTabBar(tabs.selectedIndex, tabs::select, items, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp),
                                            colors = if (cs.isDark) MochiTabBarDefaults.colors(selectedContent = Color(0xFFFF777C))
                                                else MochiTabBarDefaults.colors(),
                                            behavior = MochiTabBarBehavior(showLabels = true, selectedLabelOnly = true),
                                            onReselect = { index -> session.scope.launch { lists[index].animateScrollToItem(0) } })
                                    }
                                }
                                DestinationPage.APP -> session.SourceDetail(state, id)
                                DestinationPage.RECEIVERS, DestinationPage.DEVICE -> session.Receivers(state, key, id)
                                else -> session.Subpage(state, page, id, key)
                            }
                        }
                    }
                }
                // A bottom push lifts the page underneath. Cover only the system strip,
                // without reserving a second inset inside the Mochi title scaffold.
                Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars)
                    .background(ui.feice.mochi.theme.MochiDefaults.groupedBackground()))
            }
            val toast = rememberMochiToastState()
            MochiToastHost(toast, Modifier.padding(top = MochiTitleBarDefaults.Height))
            LaunchedEffect(session.error) {
                if (session.error in setOf("已复制", "已请求重新连接")) {
                    toast.show(session.error)
                    session.error = ""
                }
            }
            val d = session.decision
            if (d != null) MochiDialog(true, { session.decision = null }, d.title,
                persistentListOf(MochiDialogAction("取消") { session.decision = null },
                    MochiDialogAction(d.action, if (d.destructive) MochiDialogActionRole.Destructive else MochiDialogActionRole.Primary) { session.decision = null; d.run() }), message = d.detail)
            if (session.error.isNotBlank() && session.error !in setOf("已复制", "已请求重新连接")) MochiDialog(true, { session.error = "" }, "Quiet Relay",
                persistentListOf(MochiDialogAction("知道了") { session.error = "" }), message = session.error)
        }
        }
    }
}

@Composable internal fun RelaySystemBars(content: @Composable () -> Unit) {
    val window = androidx.activity.compose.LocalActivity.current?.window
    val background = ui.feice.mochi.theme.MochiDefaults.groupedBackground()
    val dark = MochiTheme.colorScheme.isDark
    SideEffect {
        if (window != null) {
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
            window.isNavigationBarContrastEnforced = false
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                .isAppearanceLightNavigationBars = !dark
        }
    }
    Box(Modifier.fillMaxSize().background(background).navigationBarsPadding()) { content() }
}

internal fun LazyListScope.tabEnd() {
    item { Spacer(Modifier.fillMaxWidth().height(64.dp).testTag("tab-end")) }
}

@Composable internal fun RelaySession.Panel(title: String, sheet: Boolean = false,
    save: String? = null, action: () -> Unit = {}, subtitle: String? = null,
    saving: Boolean = false,
    more: (@Composable () -> Unit)? = null, content: LazyListScope.() -> Unit) {
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val ime = WindowInsets.ime
    val owner = LocalRelayRoute.current
    fun closePage() {
        if (ime.getBottom(density) > 0) keyboard?.hide()
        else if (route == owner) back()
    }
    // The official lazy scaffold consumes vertical drags for overscroll.
    // Forward only completed pulls at the top to the same navigation action.
    val modifier = if (!sheet) Modifier else Modifier.pointerInput(list, owner) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (list.canScrollBackward || route != owner || busy) return@awaitEachGesture
            val threshold = 105.dp.toPx()
            var peak = 0f
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pointer = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                val delta = pointer.position - down.position
                peak = maxOf(delta.y, peak)
                if (list.canScrollBackward || delta.y < -viewConfiguration.touchSlop ||
                    kotlin.math.abs(delta.x) > maxOf(30.dp.toPx(), delta.y * 0.65f)) break
                if (!pointer.pressed) {
                    if (delta.y >= threshold && peak - delta.y < 32.dp.toPx()) closePage()
                    break
                }
            }
        }
    }
    val latestAction by rememberUpdatedState(action)
    val width = LocalWindowInfo.current.containerSize.width
    val measure = rememberTextMeasurer()
    val titleStyle = MochiTheme.textStyles.navTitle
    val sideWidth = maxOf(measure.measure("关闭", titleStyle).size.width,
        measure.measure(if (saving) "保存中…" else save.orEmpty(), titleStyle).size.width) + with(density) { 56.dp.roundToPx() }
    val compactActions = sheet && (measure.measure(title, titleStyle).size.width + sideWidth * 2 > width ||
        (subtitle != null && density.fontScale > 1.15f))
    val saveColors = if (save == "刷新") MochiButtonDefaults.barColors() else MochiButtonDefaults.colors(MochiButtonStyle.Filled)
    MochiLazyCompactTitleScaffold(title, modifier.imePadding(), subtitle = subtitle, listState = list, navigationIcon = {
        if (compactActions) {
            MochiBarIconButton(onClick = ::closePage) { MochiLucideIcon("x", contentDescription = "关闭") }
        } else if (sheet) MochiBarButton("关闭", ::closePage) else MochiBackButton(onClick = ::closePage)
    }, actions = {
        more?.invoke()
        if (save != null && compactActions) {
            MochiBarIconButton(onClick = { latestAction() }, enabled = !busy, colors = saveColors) {
                if (saving) MochiActivityIndicator(size = 18.dp, color = saveColors.disabledContent)
                else MochiLucideIcon("check", contentDescription = save,
                    tint = if (!busy) saveColors.content else saveColors.disabledContent)
            }
        } else if (save != null) MochiBarButton(if (saving) "保存中…" else save, { latestAction() }, enabled = !busy, colors = saveColors)
    }, content = content)
}

internal fun LazyListScope.group(header: String? = null, footer: String? = null, rows: @Composable () -> Unit) {
    item { MochiListSection(header = header, footer = footer) { Column { rows() } } }
}

@Composable internal fun RelaySession.TrackDraft(key: String, changed: Boolean) {
    SideEffect { if (changed && key in stack) dirty.add(key) else dirty.remove(key) }
}

@Composable internal fun ExternalLinkIcon() {
    MochiLucideIcon("arrow-up-right", size = 18.dp, tint = MochiTheme.colorScheme.onSurfaceVariant,
        contentDescription = "打开系统设置")
}

@Composable internal fun EditIcon() {
    MochiLucideIcon("pencil", size = 17.dp, tint = MochiTheme.colorScheme.onSurfaceVariant,
        contentDescription = "编辑")
}

@Composable internal fun relayFieldColors(): MochiTextFieldColors {
    val scheme = MochiTheme.colorScheme
    return if (scheme.isDark) MochiTextFieldDefaults.colors(placeholder = scheme.onSurfaceVariant)
        else MochiTextFieldDefaults.colors()
}

/** Mount expensive controls in separate frames after the official slide settles.
 * Keep them mounted once visible, including during interactive back. */
@Composable internal fun entryStage(steps: Int): State<Int> {
    val settled = rememberMochiNavSettled()
    return produceState(0, steps) {
        snapshotFlow { settled.value }.first { it }
        for (step in 1..steps) {
            withFrameNanos { }
            value = step
        }
    }
}
