package app.quietrelay.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.quietrelay.android.core.*
import kotlinx.collections.immutable.*
import kotlinx.coroutines.*
import ui.feice.mochi.basic.*
import ui.feice.mochi.chart.*
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.effect.privacy.MochiPrivacyScreen
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.list.*
import ui.feice.mochi.navigation.*
import ui.feice.mochi.nothing.*
import ui.feice.mochi.theme.MochiTheme

internal fun AppOption.active(c: RelayConfig) = when {
    defaultSms -> c.sms.provider == pkg && c.sms.hasRemote
    limit != SourceLimit.NONE || !c.allowsInstance(pkg) -> false
    c.filterMode == FilterMode.ALLOWLIST -> pkg in c.rules
    else -> c.filterMode == FilterMode.ALL || pkg !in c.blockedApps
}

internal fun RelayConfig.summary() = book.devices.filter { it.id in selectedIds }.joinToString("、") { it.name }.ifEmpty { "尚未选择" }

internal fun List<Destination>.displayName(device: Destination): String {
    val matches = filter { it.name == device.name }
    return if (matches.size == 1) device.name else "${device.name} · ${device.type()} ${matches.indexOf(device) + 1}"
}

@Composable internal fun DeviceFilter(devices: List<Destination>, selectedId: String?, tag: String, choose: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val labels = listOf("全部设备") + devices.map { devices.displayName(it) }
    val selected = devices.indexOfFirst { it.id == selectedId } + 1
    val cs = MochiTheme.colorScheme
    MochiDropdown(open, { open = it }, labels.map { MochiItem(it) }.toPersistentList(),
        { index -> open = false; choose(devices.getOrNull(index - 1)?.id) },
        selectedIndex = selected, modifier = Modifier.testTag(tag),
        buttonPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        buttonMinHeight = 36.dp,
        colors = MochiDropdownDefaults.dropdownColors(buttonColor = cs.surfaceContainerHigh, buttonContentColor = cs.onSurface)) {
        BasicText(labels[selected], Modifier.weight(1f, fill = false), maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            style = MochiTheme.textStyles.footnote.copy(color = cs.onSurface))
        Spacer(Modifier.width(4.dp))
        MochiLucideIcon("chevron-down", size = 16.dp)
    }
}

private enum class FixAction { PAGE, ADD, PERMISSION, TAB }
private class HomeFix(val title: String, val action: FixAction, val open: () -> Unit)

@Composable internal fun RelaySession.Dashboard(state: RelayView, list: LazyListState, sources: () -> Unit) {
    val c = state.config
    // Replaying the guide may restore a list scrolled past its repair row.
    LaunchedEffect(step, list) {
        if (step == 2 || step == 4) list.scrollToItem(0)
    }
    val period = state.statsPeriod
    val now by produceState(System.currentTimeMillis()) {
        while (true) { value = System.currentTimeMillis(); delay(60000 - value % 60000) }
    }
    val day = statsRange(StatsPeriod.TODAY, now, -1).first
    val devices = c.book.devices
    val deviceId = dashboardDevice?.takeIf { devices.size > 1 && c.book.find(it) != null }
    LaunchedEffect(deviceId, devices) { if (deviceId == null) dashboardDevice = null }
    val selected = if (bucketDay == day && bucketPeriod == period && dashboardDevice == deviceId) selectedBucket else -1
    fun selectBucket(index: Int) {
        bucketDay = day
        bucketPeriod = period
        selectedBucket = index
    }
    val (start,end) = statsRange(period, now, selected)
    // produceState retains its previous result while restarting. Key the state itself
    // so a new cursor position cannot display or open a row from the previous slice.
    val recent = key(start, end, deviceId) {
        produceState<HomeHistory?>(null, now, state.history.revision) {
            value = relay.homeHistory(start, end, System.currentTimeMillis(), deviceId)
        }.value
    }
    val hours = if (deviceId == null) state.history.hourlyStats else key(day, deviceId) {
        produceState<Map<Long, Int>?>(null, state.history.revision) {
            value = relay.deviceHours(deviceId, now)
        }.value
    }
    val bins = remember(period, hours, now) {
        statsBins(period, hours.orEmpty(), now).take(statsDefaultIndex(period, now) + 1)
    }
    val name = if (selected < 0) period.label else statsBucketLabel(period, now, selected)
    var menu by remember { mutableStateOf(false) }
    val fix = when {
        c.storageBlocked -> HomeFix("配置无法读取，请重启并核对", FixAction.PAGE) { go(DestinationPage.CHECK) }
        step == 2 -> HomeFix(if (devices.isEmpty()) "添加接收设备" else "选择接收设备",
            if (devices.isEmpty()) FixAction.ADD else FixAction.PAGE) {
            guided = false
            go(if (c.book.devices.isEmpty()) DestinationPage.ADD else DestinationPage.RECEIVERS)
        }
        step == 4 -> HomeFix("通知使用权", FixAction.PERMISSION) { guided = false; access(); Unit }
        c.book.devices.isEmpty() -> HomeFix("添加接收设备", FixAction.ADD) { go(DestinationPage.ADD) }
        c.selection?.review == true || !c.ready -> HomeFix("核对接收范围", FixAction.PAGE) { go(DestinationPage.RECEIVERS) }
        state.credentialIssues.any { it in c.selectedIds } -> HomeFix("修复接收设备", FixAction.PAGE) { go(DestinationPage.DEVICE, state.credentialIssues.first { it in c.selectedIds }) }
        !state.granted -> HomeFix("开启通知使用权", FixAction.PERMISSION) { access(); Unit }
        !state.connected -> HomeFix("检查监听连接", FixAction.PAGE) { go(DestinationPage.CHECK) }
        !c.hasForwardingRules -> HomeFix("选择转发应用", FixAction.TAB, sources)
        else -> null
    }
    val running = c.enabled && fix == null && state.granted && state.connected && c.ready
    val status = when {
        running -> "转发中"
        c.enabled -> "转发异常"
        else -> "已暂停"
    }
    val verb = if (c.enabled) "暂停转发" else fix?.title ?: "开启转发"
    MochiLazyCompactTitleScaffold("Quiet Relay", listState = list, actions = {
        MochiBarIconButton(onClick = {
            if (step == 6) guided = false
            if (c.enabled) submit { relay.setEnabled(false) }
            else if (fix != null) fix.open()
            else ask("开启转发？", "已开启 ${apps.count { it.active(c) }} 个来源，接收设备为 ${c.summary()}。\n" +
                (if (c.filterMode == FilterMode.ALLOWLIST) "仅转发所选应用。" else "新装普通应用默认转发。") +
                "专属指定单独生效。", "开启") {
                submit({ if (step == 6) step = 7 }) { relay.setEnabled(true, c.revision) }
            }
        }, modifier = Modifier.size(44.dp).testTag("power").mochiGuideAnchor("power").semantics {
            stateDescription = if (busy) "处理中" else status
            contentDescription = verb
        }, enabled = !busy && decision == null, contentKey = verb) {
            MochiLucideIcon("power", size = 23.dp, tint = if (running) MochiTheme.colorScheme.primary
                else MochiTheme.colorScheme.onSurfaceVariant)
        }
    }) {
        if (fix != null) group { MochiListRow(fix.title, Modifier.testTag("fix").mochiGuideAnchor("fix"),
            onClick = fix.open, chevron = fix.action == FixAction.PAGE,
            trailing = when (fix.action) {
                FixAction.PERMISSION -> ({ ExternalLinkIcon() })
                FixAction.ADD -> ({ MochiLucideIcon("plus", size = 18.dp) })
                FixAction.TAB -> ({ MochiLucideIcon("layout-grid", size = 18.dp) })
                else -> null
            }, leading = { MochiLucideIcon("circle-alert") }) }
        if (state.hasLocalSmsCode) group { MochiListRow("复制本机验证码", onClick = { if (!relay.copyLocalSmsCode()) error = "验证码已过期" }) }
        item(key = "trend-card") {
            var chartReset by remember { mutableIntStateOf(0) }
            MochiListCard(Modifier.fillMaxWidth().testTag("trend-card"), showDividers = false, animateHeight = false) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Caption("已转发")
                            BasicText(status, Modifier.testTag("power-status"),
                                style = MochiTheme.textStyles.footnote.copy(color = if (c.enabled && !running) MochiTheme.colorScheme.primary else MochiTheme.colorScheme.onSurfaceVariant))
                        }
                        MochiDropdown(menu, { menu = it }, StatsPeriod.entries.map { MochiItem(it.label) }.toPersistentList(),
                            { selectBucket(-1); chartReset++; relay.setStatsPeriod(StatsPeriod.entries[it]); menu = false }, modifier = Modifier.testTag("period"), selectedIndex = period.ordinal) {
                            Caption(period.label)
                            MochiLucideIcon("chevron-down", size = 16.dp)
                        }
                    }
                    if (devices.size > 1) DeviceFilter(devices, deviceId, "trend-device") {
                        if (deviceId != it) { selectBucket(-1); chartReset++; dashboardDevice = it }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (hours == null || state.history.failed) {
                            BasicText("—", Modifier.weight(1f), style = MochiTheme.textStyles.displayLarge.copy(color = MochiTheme.colorScheme.onSurface))
                        } else MochiCounterText((bins.getOrNull(selected) ?: bins.sum()).toLong(), Modifier.weight(1f),
                            style = MochiTheme.textStyles.displayLarge, color = MochiTheme.colorScheme.onSurface)
                        if (recent != null && !state.history.failed)
                            Caption(recent.lastSent?.let { "上次 " + stamp(it) } ?: if (recent.legacy > 0) "时间未知" else "暂无提交")
                    }
                    if (recent != null && recent.partial > 0) StatNote("含 ${recent.partial} 条部分成功")
                    if (recent != null && recent.legacy > 0) StatNote("含 ${recent.legacy} 条旧版汇总，无明细")
                    if (recent?.missingTargets == true) StatNote("旧记录缺少设备信息，仅计入全部设备")
                    val points = remember(day, period, bins) {
                        val formatter = java.text.SimpleDateFormat("M/d", java.util.Locale.CHINA)
                        bins.mapIndexed { index, count ->
                            val label = if (period == StatsPeriod.TODAY) "${index}时" else
                                formatter.format(java.util.Date(statsBucketRange(period, now, index).first))
                            MochiChartPoint(label, count.toFloat())
                        }.toPersistentList()
                    }
                    val largeType = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f
                    LaunchedEffect(largeType, selected >= 0) {
                        if (largeType && selected >= 0) {
                            val card = list.layoutInfo.visibleItemsInfo.find { it.key == "trend-card" }
                            if (card != null && card.offset > 0) list.animateScrollToItem(card.index)
                        }
                    }
                    if (hours == null) Box(Modifier.fillMaxWidth().height(if (largeType) 150.dp else 188.dp),
                        contentAlignment = Alignment.Center) { MochiActivityIndicator() }
                    else key(day, period, deviceId, chartReset) {
                        MochiLineChart(
                            points, Modifier.fillMaxWidth()
                                .padding(top = if (largeType && selected >= 0) 72.dp else 0.dp)
                                .height(if (largeType) 150.dp else 188.dp).testTag("trend"),
                            smooth = true, includeZero = true, showArea = true, showPoints = bins.size == 1,
                            yTickCount = ((bins.maxOrNull() ?: 0) + 1).coerceIn(2, 5),
                            axisValueFormatter = { if (it % 1f == 0f) it.toInt().toString() else "" },
                            behavior = MochiChartDefaults.behavior(keepSelection = true, annotationAboveChart = largeType),
                            onSelectionChange = { if (stack.size == 1) selectBucket(it ?: -1) }
                        )
                    }
                    if (hours != null && bins.all { it == 0 }) Caption(if (state.history.failed) "记录暂不可读" else "此周期暂无转发")
                    if (selected >= 0) MochiRemovableChip(name, { selectBucket(-1); chartReset++ }, Modifier.testTag("selected-hour"))
                }
            }
        }
        group {
            val onlyWatch = devices.isNotEmpty() && devices.all { it.route == RelayTarget.WATCH }
            val exclusive = devices.count { it.id !in c.selectedIds && c.bindingsTo(it.id) > 0 && it.available && it.id !in state.credentialIssues }
            val summary = when {
                devices.isEmpty() -> "添加第一台设备"
                c.selectedIds.isEmpty() -> "未选默认设备，自动转发已暂停"
                exclusive > 0 -> "默认 ${c.selectedIds.size} 台，另有 $exclusive 台仅接收专属通知"
                else -> "默认发往${c.summary()}"
            }
            MochiListRow("接收设备", Modifier.testTag("receivers"), subtitle = summary, value = "${devices.size} 台",
                onClick = { go(DestinationPage.RECEIVERS) },
                leading = { MochiLucideIcon(if (onlyWatch) "watch" else "smartphone") }, chevron = true)
            if (recent != null && recent.failures > 0) MochiListRow("近 24 小时有 ${recent.failures} 条异常", onClick = {
                val until = System.currentTimeMillis()
                historyDevice = deviceId
                range = HistoryRange(until - 24 * HOUR + 1, until + 1, "近 24 小时", true)
                go(DestinationPage.HISTORY)
            }, chevron = true)
        }
        item { Column {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Caption("最近记录") }
                val cs = MochiTheme.colorScheme
                MochiButton({
                    range = HistoryRange(start, end, name)
                    historyDevice = deviceId
                    go(DestinationPage.HISTORY)
                }, Modifier.testTag("history"), style = MochiButtonStyle.Text,
                    colors = MochiButtonDefaults.colors(MochiButtonStyle.Text).copy(content = cs.onSurfaceVariant),
                    minHeight = 48.dp, contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Text(if (selected < 0) "全部" else "查看该时段", style = MochiTheme.textStyles.footnote)
                    Spacer(Modifier.width(4.dp))
                    MochiLucideIcon("chevron-right", size = 16.dp, tint = cs.onSurfaceVariant)
                }
            }
            MochiListCard { Column {
                when {
                    state.history.failed -> MochiListRow("记录暂不可读", onClick = { relay.retryHistory() })
                    recent == null -> Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
                        MochiActivityIndicator(size = 18.dp)
                    }
                    recent.entries.isNotEmpty() -> recent.entries.forEach { RecordRow(it, c) }
                    recent.legacy > 0 -> MochiListRow("仅有旧版汇总，无记录明细")
                    else -> MochiListRow("此时段暂无记录")
                }
            } }
        } }
        tabEnd()
    }
}

@Composable internal fun StatNote(message: String) {
    BasicText(message, style = MochiTheme.textStyles.footnote.copy(color = MochiTheme.colorScheme.onSurfaceVariant))
}

@Composable internal fun RelaySession.RecordRow(entry: ActivityEntry, c: RelayConfig) {
    MochiListRow(label(entry.source, c), subtitle = entry.result, value = stamp(entry.at),
        leading = { PackageIcon(entry.source) }, onClick = { show(entry) }, chevron = true)
}

@Composable internal fun RelaySession.Sources(state: RelayView, list: LazyListState) {
    val c = state.config
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    val catalog = apps
    val rows by produceState(emptyList<AppOption>(), catalog, c, query, filter) {
        value = withContext(Dispatchers.Default) {
            catalog.filter { it.matchesApp(query, c) && (filter == 0 || it.active(c) == (filter == 1)) }
        }
    }
    MochiLazyLargeTitleScaffold("应用", listState = list, actions = {
        MochiBarIconDropdown(menu, { menu = it }, persistentListOf(MochiItem("全选"), MochiItem("全不选")), { i ->
            menu = false
            val normal = catalog.filter { it.limit == SourceLimit.NONE }
            val verb = if (i == 0) "开启" else "关闭"
            ask("全部$verb？", "将$verb ${normal.size} 个普通来源，含 ${normal.count { it.isClone }} 个双开。搜索不限制范围，不含短信和受限服务。", verb, destructive = verb == "关闭") {
                submit { relay.changeSources(normal.map { it.pkg }.toSet(), i == 0, c.revision) }
            }
        }) { MochiLucideIcon("ellipsis", contentDescription = "更多") }
    }) {
        item {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MochiSearchBar(query, { query = it }, Modifier.testTag("source-search"), placeholder = "搜索应用或包名")
                MochiSegmentedControl(filter, { filter = it }, persistentListOf("全部", "已开启", "未开启"), Modifier.fillMaxWidth())
                Caption((if (query.isBlank()) listOf("全部应用", "已开启", "未开启")[filter] else "搜索结果") + " · ${rows.size} 项")
                BasicText(if (c.filterMode == FilterMode.ALLOWLIST) "新应用默认关闭转发" else "新应用默认开启转发",
                    style = MochiTheme.textStyles.footnote.copy(color = MochiTheme.colorScheme.onSurfaceVariant))
            }
        }
        if (catalogFailed) group { MochiListRow("应用读取失败，点按重试", onClick = { catalogRetry++ }) }
        else if (rows.isEmpty()) group { MochiListRow("没有匹配的应用", onClick = { query = ""; filter = 0 }) }
        mochiListSection("sources") {
            rows(rows, key = { it.pkg }) { app ->
                MochiListRow(label(app.pkg, c), Modifier.testTag("source-" + app.pkg),
                    onClick = { go(DestinationPage.APP, app.pkg) },
                    subtitle = when {
                        app.defaultSms -> "系统短信"
                        app.limit != SourceLimit.NONE -> "仅本机外观"
                        app.pkg in c.appTargets -> "专属接收设备"
                        (c.rules[app.pkg] ?: RelayRules.defaultModeFor(app.pkg, c.defaultMode)) == Mode.FULL -> "全文"
                        else -> "隐藏正文"
                    }, leading = { PackageIcon(app.pkg) },
                    trailing = { if (app.limit == SourceLimit.NONE || app.defaultSms) SourceSwitch(app, c) })
            }
        }
        tabEnd()
    }
}

@Composable internal fun RelaySession.SourceSwitch(app: AppOption, c: RelayConfig) {
    MochiSwitch(app.active(c), { on ->
        submit {
            if (app.defaultSms) {
                val sms = c.sms.takeIf { it.provider == app.pkg } ?: SmsPreferences()
                relay.setSms(on, sms.localCode, on && sms.encryptedCode, sms.limited, c.revision, app.pkg)
            }
            else relay.changeSources(setOf(app.pkg), on, c.revision)
        }
    }, enabled = !busy)
}

@Composable internal fun RelaySession.SourceDetail(state: RelayView, id: String) {
    val c = state.config
    val app = apps.find { it.pkg == id }
    Panel(label(id, c)) {
        if (app == null) group { MochiListRow("来源不可用", onClick = ::back) }
        else {
            val normal = app.limit == SourceLimit.NONE
            group {
                MochiListRow(app.name, leading = { PackageIcon(id) }, subtitle = SourceKey.basePackage(id).replace(".", ".\u200B"))
                if (normal || app.defaultSms) MochiListRow("转发", trailing = { SourceSwitch(app, c) })
            }
            if (normal || app.defaultSms) group("转发规则") {
                if (normal) Mode.entries.forEach { mode ->
                    val checked = (c.rules[id] ?: RelayRules.defaultModeFor(id, c.defaultMode)) == mode
                    MochiListRow(if (mode == Mode.FULL) "全文" else "隐藏正文", enabled = app.active(c),
                        onClick = { submit { relay.setRule(id, mode, c.revision) } }, trailing = { MochiRadioButton(checked, null) })
                } else {
                    val sms = c.sms.takeIf { it.provider == app.pkg } ?: SmsPreferences()
                    MochiListRow("普通短信", trailing = { MochiSwitch(sms.ordinaryText, {
                        submit { relay.setSms(it, sms.localCode, sms.encryptedCode, sms.limited, c.revision, app.pkg) }
                    }) })
                    MochiListRow("本机验证码", trailing = { MochiSwitch(sms.localCode, {
                        submit { relay.setSms(sms.ordinaryText, it, sms.encryptedCode, sms.limited, c.revision, app.pkg) }
                    }) })
                    MochiListRow("加密转发验证码", trailing = { MochiSwitch(sms.encryptedCode, {
                        submit { relay.setSms(sms.ordinaryText, sms.localCode, it, sms.limited, c.revision, app.pkg) }
                    }) })
                }
                val preview = resolveRoutePreview(c, id, app.defaultSms, state.credentialIssues)
                MochiListRow("接收设备", subtitle = preview.summary,
                    onClick = { go(DestinationPage.PIN, id) }, trailing = { EditIcon() })
            }
            group("外观") {
                if (normal || app.defaultSms) MochiListRow("接收端外观", chevron = true, onClick = { go(DestinationPage.REMOTE, id) })
                MochiListRow("本机外观", chevron = true, onClick = { go(DestinationPage.LOCAL, id) })
            }
        }
    }
}
