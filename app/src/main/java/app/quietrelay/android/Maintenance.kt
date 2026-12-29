package app.quietrelay.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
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

import app.quietrelay.android.DestinationPage.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

@Composable private fun WrappedInfoRow(
    title: String,
    subtitle: String? = null,
    detail: String? = null,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val clickMod = if (onClick != null) Modifier.clickable(
        interactionSource = null,
        indication = ui.feice.mochi.effect.glow.mochiPressIndication(),
        role = Role.Button,
        onClick = onClick,
    ) else Modifier
    Row(
        Modifier.fillMaxWidth().then(clickMod).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MochiTheme.textStyles.bodyLarge.copy(fontWeight = FontWeight.Normal),
                color = MochiTheme.colorScheme.onSurface)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MochiTheme.textStyles.subhead,
                    color = MochiTheme.colorScheme.onSurfaceVariant)
            }
            if (!detail.isNullOrBlank()) {
                Text(detail, style = MochiTheme.textStyles.footnote,
                    color = MochiTheme.colorScheme.onSurface)
            }
        }
        if (trailing != null) trailing()
        else if (value != null) Text(value, style = MochiTheme.textStyles.subhead,
            color = MochiTheme.colorScheme.onSurfaceVariant)

    }
}

@Composable private fun InfoDivider() {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(MochiTheme.colorScheme.outlineVariant))
}

@Composable internal fun RelaySession.Maintenance(state: RelayView, page: DestinationPage, id: String, key: String) {
    val c = state.config
    val ctx = LocalContext.current
    when (page) {
        RULES -> Panel("转发规则") {
            group("转发时机") {
                listOf("仅锁屏","始终").forEachIndexed { i, name ->
                    MochiListRow(name, subtitle = if (i == 0) "已解锁且亮屏时跳过" else "解锁时也转发",
                        onClick = { submit { relay.setLockOnly(i == 0) } },
                        trailing = { MochiRadioButton(c.lockedOnly == (i == 0), null) })
                }
            }
            group("普通应用默认内容", "已单独设置的应用保持原样。") {
                Mode.entries.forEach { mode ->
                    MochiListRow(if (mode == Mode.FULL) "全文" else "隐藏正文",
                        onClick = { submit { relay.setDefaultMode(mode) } }, trailing = { MochiRadioButton(c.defaultMode == mode, null) })
                }
            }
            group(footer = "保留当前应用选择，只影响之后安装的应用。") {
                MochiListRow("新装应用默认转发", trailing = {
                    MochiSwitch(c.filterMode != FilterMode.ALLOWLIST, { on ->
                        val normal = apps.filter { it.limit == SourceLimit.NONE }
                        submit { normal.isNotEmpty() && relay.setAutoEnableNewApps(on, normal.filter { it.active(c) }.map { it.pkg }.toSet(), normal.map { it.pkg }.toSet(), c.revision) }
                    })
                })
            }
        }
        CALLER -> {
            val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { relay.refresh() }
            val permissions = listOf(android.Manifest.permission.READ_PHONE_STATE, android.Manifest.permission.READ_CALL_LOG, android.Manifest.permission.READ_CONTACTS)
            val labels = listOf("电话状态", "响铃号码", "联系人匹配")
            val descriptions = listOf("检测系统来电", "只取响铃携带的号码，不查询历史通话", "在本机匹配姓名")
            val grants = listOf(state.phoneStateGranted, state.numberGranted, state.contactsGranted)
            Panel("来电识别") {
                group(
                    header = "来电权限",
                    footer = if (state.phoneStateGranted) "已授权电话状态，可检测系统来电。若未识别姓名，仍会发送通用来电提醒。"
                    else "当前依赖拨号器通知，未识别姓名仍可提醒。"
                ) {
                    grants.forEachIndexed { i, ok ->
                        if (i > 0) InfoDivider()
                        WrappedInfoRow(
                            title = labels[i],
                            subtitle = descriptions[i],
                            value = if (ok) "已授权" else null,
                            onClick = if (ok) null else ({ request.launch(permissions[i]) }),
                            trailing = if (ok) null else ({
                                MochiButton({ request.launch(permissions[i]) },
                                    style = MochiButtonStyle.Tonal,
                                    minHeight = 36.dp,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
                                    Text("申请")
                                }
                            })
                        )
                    }
                }
                group { MochiListRow("系统权限设置", onClick = { details() }, trailing = { ExternalLinkIcon() }) }
            }
        }
        BACKGROUND -> Panel("后台运行") {
            group {
                MochiListRow(if (state.connected) "监听已连接" else if (state.granted) "重新检查监听" else "开启通知使用权",
                    onClick = { if (!state.granted) access() else { relay.reconnectListener(); error = "已请求重新连接" } })
                MochiListRow("断线重连", subtitle = if (state.healthScheduled) "系统已调度" else "尚未调度",
                    trailing = { MochiSwitch(state.healthEnabled, { submit { relay.setHealthEnabled(it) } }) })
            }
            group {
                MochiListRow("自启动", subtitle = "在系统应用管理中允许后台运行和自启动。", onClick = { details() }, trailing = { ExternalLinkIcon() })
                MochiListRow("电池优化", subtitle = "后台受限时，可将本应用加入不受限制列表。",
                    onClick = { openBatteryOptimizationSettings(ctx, details) }, trailing = { ExternalLinkIcon() })
            }
        }
        CHECK -> {
            val broken = c.appTargets.entries.firstOrNull { c.book.find(it.value)?.available != true || it.value in state.credentialIssues }
            val checks = buildSelfCheckItems(state, isIgnoringBatteryOptimizations(ctx), openAccess = { access() },
                rebindListener = { go(BACKGROUND) }, openSetup = { go(if (c.book.devices.isEmpty()) ADD else RECEIVERS) },
                openFanout = { go(RECEIVERS) }, openCaller = { go(CALLER) }, openRetention = { go(RETENTION) },
                openApps = { if (broken != null) go(APP, broken.key) else { pop(); selectTab(1) } }, openHome = { pop(); selectTab(0) },
                openBattery = { go(BACKGROUND) }, enableHealth = { go(BACKGROUND) }, openClearHistory = { go(RETENTION) })
                .filterNot { it.id in listOf("primary","fanout","clone","clones") }.toMutableList()
            val problem = !c.ready || c.selectedIds.any { it in state.credentialIssues } || c.selection?.review == true
            checks.add(CheckItem("selection", if (problem) CheckSeverity.BLOCKING else CheckSeverity.READY,
                "接收设备", c.summary(), if (problem) "请核对设备选择和密钥" else "", "管理") {
                val missing = c.selectedIds.firstOrNull { it in state.credentialIssues }
                if (missing != null) go(KEYS, "$missing:2") else go(if (c.book.devices.isEmpty()) ADD else RECEIVERS)
            })
            checks.add(CheckItem("instances", CheckSeverity.READY, "双开应用", "已识别 ${apps.count { it.isClone }} 项", "按来源分别设置"))
            val count = checks.count { it.severity == CheckSeverity.READY }
            Panel("转发自检", save = "刷新", action = { relay.checkListener() }) {
                item { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        MochiGauge(count.toFloat(), range = 0f..checks.size.toFloat(), label = "已就绪")
                        StatNote("共 ${checks.size} 项检查")
                    }
                } }
                CheckSeverity.entries.forEach { severity ->
                    val rows = checks.filter { it.severity == severity }
                    if (rows.isNotEmpty()) group(listOf("立即修复","建议优化","已就绪")[severity.ordinal]) {
                        rows.forEachIndexed { idx, row ->
                            if (idx > 0) InfoDivider()
                            WrappedInfoRow(
                                title = row.title,
                                subtitle = row.summary,
                                detail = row.suggestion,
                                onClick = if (row.id == "routing" && broken != null) ({ go(APP, broken.key) }) else row.onAction,
                                trailing = if (row.onAction == null) null else ({
                                    when (row.actionLabel) {
                                        "去授权" -> ExternalLinkIcon()
                                        else -> StatNote(row.actionLabel ?: "查看")
                                    }
                                }),
                            )
                        }
                    }
                }
            }
        }
        ABOUT -> {
            val version = remember { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }
            Panel("关于") {
                item { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(androidx.compose.ui.res.painterResource(R.drawable.ic_relay_mark), "Quiet Relay", Modifier.size(84.dp))
                } }
                group {
                    MochiListRow("Quiet Relay", value = version)
                    InfoDivider()
                    WrappedInfoRow("加密与服务", subtitle = "消息在本机加密，通过 Bark 官方服务提交。已提交不代表手表已显示。")
                    InfoDivider()
                    WrappedInfoRow("应用图标", subtitle = "Delta 公共图标索引，接收端按需取图。")
                    InfoDivider()
                    WrappedInfoRow("开源致谢", subtitle = "Mochi、AndroidX、OkHttp  Apache 2.0")
                    InfoDivider()
                    MochiListRow("Lucide", value = "ISC")
                    MochiListRow("Inter 和思源黑体", value = "SIL OFL")
                }
            }
        }
        FILTERS, FILTERED, EDIT -> Filters(state, page, id, key)
        REMOTE, LOCAL, ICON -> Appearance(state, page, id, key)
        HISTORY, ENTRY, RETENTION -> Records(state, page, key)
        else -> error("Unexpected route")
    }
}

@Composable private fun RelaySession.Filters(state: RelayView, page: DestinationPage, id: String, key: String) {
    val f = state.config.filters
    val senders = id == "senders"
    if (page == EDIT) {
        val expected = remember { state.config.revision }
        val original = remember { (if (senders) f.blockedSenders else f.keywords).joinToString("\n") }
        var text by remember { mutableStateOf(original) }
        val rows = text.lines().map { it.trim() }
        val bad = rows.indexOfFirst { it.length > 100 }
        val values = rows.filter(String::isNotEmpty).toSet()
        val problem = when {
            bad >= 0 -> "第 ${bad+1} 行超过 100 字"
            values.size > 100 -> "第 101 项超出限制"
            else -> null
        }
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        TrackDraft(key, text != original)
        Panel(if (senders) "屏蔽发件人" else "关键词", true, "保存", {
            if (problem == null) submit(::pop) { relay.setFilters(if (senders) f.copy(blockedSenders = values) else f.copy(keywords = values), expected) }
        }) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Caption("每行一项，每项最多 100 字")
                    val shape = ui.feice.mochi.shape.MochiRoundedRectangle(18.dp)
                    Box(Modifier.fillMaxWidth().heightIn(min = 164.dp)
                        .background(MochiTextFieldDefaults.colors().container, shape)
                        .clickable(interactionSource = null, indication = ui.feice.mochi.effect.glow.mochiPressIndication(shape)) {
                            focus.requestFocus()
                        }) {
                        MochiTextField(text, { text = it }, Modifier.testTag("rules-input").focusRequester(focus),
                            singleLine = false, maxLines = 8, shape = shape,
                            colors = MochiTextFieldDefaults.colors(container = androidx.compose.ui.graphics.Color.Transparent, placeholder = MochiTheme.colorScheme.onSurfaceVariant),
                            placeholder = if (senders) "完整名称或号码" else "内容包含即过滤")
                    }
                    if (problem != null) Text(problem, color = MochiTheme.colorScheme.primary)
                    Caption("${values.size} / 100 项，清空后保存即移除")
                }
            }
        }
        return
    }
    var index by rememberSaveable { mutableIntStateOf(0) }
    val day by produceState(statsRange(StatsPeriod.TODAY, System.currentTimeMillis(), -1)) {
        while (true) { delay((value.second - System.currentTimeMillis()).coerceAtLeast(1000)); value = statsRange(StatsPeriod.TODAY, System.currentTimeMillis(), -1) }
    }
    val result by produceState(FilteredHistory(), day, state.history.revision, index) {
        value = relay.filteredHistory(day.first, day.second, if (page == FILTERS) null else index)
    }
    if (page == FILTERED) Panel("今日过滤") {
        item { Caption("今天共 ${result.count} 条", Modifier.padding(horizontal = 16.dp)) }
        if (result.entries.isEmpty()) group { MochiListRow("今天还没有过滤记录") }
        mochiListSection("filtered") {
            rows(result.entries, key = { it.id }) { entry -> MochiListRow(label(entry.source, state.config), subtitle = entry.result, value = stamp(entry.at)) }
        }
        paging(result.count, result.index) { index = it }
    } else Panel("通知过滤") {
        group { MochiListRow("今日已过滤", value = "${result.count} 条", onClick = { go(FILTERED) }, chevron = true) }
        group("内容拦截") {
            MochiListRow("广告过滤", trailing = { MochiSwitch(f.ads, { submit { relay.setFilters(f.copy(ads = it)) } }) })
            MochiListRow("关键词", value = "${f.keywords.size}", onClick = { go(EDIT,"keywords") }, trailing = { EditIcon() })
            MochiListRow("屏蔽发件人", value = "${f.blockedSenders.size}", onClick = { go(EDIT,"senders") }, trailing = { EditIcon() })
        }
        group("去重与常驻") {
            MochiListRow("忽略重复", trailing = { MochiSwitch(f.duplicates, { submit { relay.setFilters(f.copy(duplicates = it)) } }) })
            MochiListRow("忽略常驻", trailing = { MochiSwitch(f.ongoing, { submit { relay.setFilters(f.copy(ongoing = it)) } }) })
        }
    }
}
