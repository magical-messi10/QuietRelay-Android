package app.quietrelay.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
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

import app.quietrelay.android.DestinationPage.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import ui.feice.mochi.effect.privacy.MochiPrivacyBox

internal fun LazyListScope.paging(total: Int, index: Int, move: (Int) -> Unit) {
    val last = lastPage(total)
    if (last > 0) item {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            MochiButton({ move(index - 1) }, enabled = index > 0) { Caption("上一页") }
            Caption("${index + 1} / ${last + 1}")
            MochiButton({ move(index + 1) }, enabled = index < last) { Caption("下一页") }
        }
    }
}

private sealed interface ClearScope {
    data object All : ClearScope
    data class Source(val id: String) : ClearScope { init { require(id.isNotBlank()) } }
}

private fun RelaySession.clear(scope: ClearScope) {
    val source = (scope as? ClearScope.Source)?.id
    val target = source?.let { label(it, relay.view.value.config) } ?: "全部来源"
    ask("清空${target}的记录？", "包含所有时段的正文和统计，无法恢复。设备、搜索和日期筛选不限制清除范围。", "清空记录", destructive = true) {
        if (busy || relay.view.value.history.failed) return@ask
        busy = true
        relay.clearHistory(source) { ok -> busy = false; if (!ok) error = "清空失败，请重试" }
    }
}

@Composable internal fun RelaySession.Records(state: RelayView, page: DestinationPage, key: String) {
    val c = state.config
    val failed = state.history.failed
    if (page == RETENTION) {
        Panel("记录与清理") {
            group { MochiListRow(if (failed) "无法读取，点按重试" else "本机共 ${state.history.count} 条", onClick = { relay.retryHistory() }) }
            group("保留期限") {
                retentionOptions.forEach { days ->
                    MochiListRow(if (days == 0) "手动清理" else "$days 天", enabled = !failed && !busy,
                        onClick = {
                            val save = { submit { relay.setRetention(days) } }
                            if (days > 0 && (c.retentionDays == 0 || c.retentionDays > days))
                                ask("立即清理？", "将删除 $days 天以前的记录和正文，无法恢复。", "清理并保存", destructive = true, confirm = save)
                            else save()
                        }, trailing = { MochiRadioButton(days == c.retentionDays, null) })
                }
            }
            group { MochiListRow("清空全部记录", destructive = true, enabled = !failed, onClick = { clear(ClearScope.All) }) }
        }
        return
    }
    if (page == ENTRY) {
        val entryId = key.substringAfter('/').toLongOrNull()
        val entry = record?.takeIf { it.id == entryId }
        LaunchedEffect(route, state.history.revision) {
            if (route == key && entryId != null && !failed) {
                val loaded = relay.historyEntry(entryId)
                if (route == key) {
                    record = loaded
                    if (loaded == null) { pop(); error = "记录已移除或暂时无法读取" }
                }
            }
        }
        var body by remember(key) { mutableStateOf<HistoryContent?>(null) }
        var reveal by remember(key) { mutableStateOf(false) }
        var active by remember { mutableStateOf(false) }
        LifecycleResumeEffect(key) {
            active = true
            onPauseOrDispose { active = false; reveal = false; body = null }
        }
        val visible = active && route == key
        LaunchedEffect(visible, reveal, entry) {
            if (!visible || entry == null) { body = null; reveal = false }
            else if (reveal) {
                body = relay.historyContent(entry)
                if (body == null) { reveal = false; error = "正文不可用" }
            } else body = null
        }
        MochiPrivacyScreen(onBackgroundPrivacyChange = { if (it) { reveal = false; body = null } }) {
            Panel("记录详情") {
                if (entry == null) group { MochiListRow("记录不可用", onClick = ::back) }
                else {
                    group(label(entry.source, c)) {
                        MochiListRow(entry.result, value = stamp(entry.at))
                        if (entry.source.isBlank()) MochiListRow("测试通知不计入转发统计")
                        MochiListSectionFooter(entry.details, Modifier.padding(bottom = 12.dp))
                        entry.millis?.let { MochiListRow("耗时", value = "$it ms") }
                    }
                    if (entry.sealedContent != null) group("正文") {
                        val text = body?.takeIf { visible && reveal }?.let { it.title + "\n" + it.body }
                        if (text == null) MochiListRow("查看正文", onClick = { reveal = true })
                        else {
                            MochiPrivacyBox(hidden = !visible) { Caption(text, Modifier.padding(16.dp)) }
                            MochiListRow("复制正文", onClick = { error = if (relay.copySecret(text)) "已复制" else "复制失败" })
                            MochiListRow("隐藏正文", onClick = { reveal = false; body = null })
                        }
                    } else group { MochiListRow("未保留正文") }
                    group {
                        if (apps.any { it.pkg == entry.source }) MochiListRow("前往应用", onClick = {
                            reveal = false; body = null; go(APP, entry.source)
                        }, chevron = true)
                        else MochiListRow("无法定位应用", subtitle = "该来源没有可用的应用条目")
                    }
                }
            }
        }
        return
    }
    var query by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf<String?>(null) }
    var kind by rememberSaveable { mutableStateOf(if (range?.issues == true) HistoryKind.ISSUES else HistoryKind.ALL) }
    var index by rememberSaveable { mutableIntStateOf(0) }
    val filter = range
    var snapshot by rememberSaveable { mutableLongStateOf(-1L) }
    val deviceId = historyDevice
    var result by remember(query, source, kind, index, filter, deviceId) { mutableStateOf<HistoryPage?>(null) }
    var loading by remember { mutableStateOf(!failed) }
    var chartEnd by remember { mutableLongStateOf(0L) }
    LaunchedEffect(query, source, kind, index, filter, deviceId, state.history.revision, failed) {
        if (failed) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        if (query.isNotBlank()) delay(120)
        if (index == 0 || snapshot < 0) snapshot = relay.historyWatermark()
        val now = System.currentTimeMillis()
        val loaded = relay.historyPage(filter, source, index, now, kind, query, snapshot, deviceId)
        chartEnd = now
        result = loaded
        loading = false
        if (index != loaded.index) index = loaded.index
    }
    val stage by entryStage(7)
    val current = if (stage >= 4) result else null
    val count = current?.count(source) ?: 0
    var menu by remember { mutableStateOf(false) }
    val filtered = filter != null || deviceId != null || source != null || kind != HistoryKind.ALL || query.isNotBlank()
    fun clearFilters() { source = null; query = ""; index = 0; kind = HistoryKind.ALL; range = null; historyDevice = null }
    Panel("转发记录", subtitle = when {
        failed -> "读取失败"
        current == null -> "正在读取…"
        filtered -> "找到 $count 条记录"
        else -> "共 $count 条记录"
    }, more = {
        if (deviceId == null && !failed && current != null && source?.isBlank() != true && count > 0 && !busy) {
            val scope = source?.let { ClearScope.Source(it) } ?: ClearScope.All
            MochiBarIconDropdown(menu, { menu = it }, persistentListOf(MochiItem(
                if (source == null) "清空全部记录" else "清空此来源记录"
            )), { menu = false; clear(scope) }, modifier = Modifier.testTag("history-more")) {
                MochiLucideIcon("ellipsis", contentDescription = "更多")
            }
        }
    }) {
        if (filter != null || c.book.devices.size > 1 || deviceId != null) item {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (filter != null) MochiRemovableChip(filter.label, { range = null; index = 0 }, Modifier)
                if (deviceId != null && c.book.find(deviceId) == null) {
                    MochiRemovableChip("已移除的设备", { historyDevice = null; index = 0 }, Modifier)
                } else if (c.book.devices.size > 1 || deviceId != null) {
                    DeviceFilter(c.book.devices, deviceId, "records-device") {
                        historyDevice = it; index = 0; source = null
                    }
                }
            }
        }
        if (stage == 0) return@Panel
        item {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MochiSearchBar(query, { query = it; index = 0 }, placeholder = "包名、结果或设备")
                if (stage >= 2) MochiSegmentedControl(kind.ordinal, { kind = HistoryKind.entries[it]; index = 0 },
                    HistoryKind.entries.map { it.label }.toPersistentList(), Modifier.fillMaxWidth())
            if (stage >= 3) MochiChipGroup(contentPadding = PaddingValues(0.dp)) {
                MochiChip("全部", source == null, { source = null; index = 0 })
                current?.groups?.keys?.forEach { pkg -> MochiChip(label(pkg,c), source == pkg, { source = pkg; index = 0 }, Modifier.testTag("filter-source-$pkg")) }
            }
            }
        }
        if (stage < 4) return@Panel
        if (current != null && !failed && (current.missingTargets || current.legacy > 0 || current.partial > 0)) item {
            Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (current.missingTargets) StatNote("旧记录缺少设备信息，仅计入全部设备")
                if (current.legacy > 0) StatNote("另有 ${current.legacy} 条旧版汇总，无明细")
                if (current.partial > 0) StatNote("${if (filter == null) "近 24 小时" else filter.label}内 ${current.partial} 条部分成功，同时列入已提交和异常")
            }
        }
        if (failed) group { MochiListRow("读取失败，点按重试", onClick = { relay.retryHistory() }) }
        else if (current == null) item {
            MochiListCard(Modifier.fillMaxWidth().testTag("history-loading"), showDividers = false) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MochiActivityIndicator(size = 18.dp)
                    Text("正在读取记录…", style = MochiTheme.textStyles.body, color = MochiTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else if (count == 0) item {
            if (filtered) {
                MochiEmptyState("暂无匹配的记录", message = "当前筛选条件下没有找到记录。",
                    action = { MochiButton(::clearFilters, style = MochiButtonStyle.Tonal) { Text("清除筛选") } })
            } else {
                MochiEmptyState("暂无记录", message = "开启转发后，提交与过滤记录会显示在这里。")
            }
        } else {
            if (loading) item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MochiActivityIndicator(size = 14.dp)
                    Text("正在更新记录…", style = MochiTheme.textStyles.footnote, color = MochiTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (query.isBlank() && kind == HistoryKind.ALL) item {
                MochiListCard(Modifier.fillMaxWidth(), showDividers = false) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Caption((filter?.label ?: "近 24 小时") + "  已转发 ${current.forwarded + current.legacy}")
                        if (filter == null) {
                            val clock = java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
                            val day = java.text.SimpleDateFormat("dd", java.util.Locale.CHINA)
                            MochiBarChart(current.bins.mapIndexed { i, n ->
                                val end = chartEnd - (23-i) * 3600000L
                                val prefix = if (day.format(end) == day.format(chartEnd)) "" else "昨"
                                MochiChartPoint(prefix + clock.format(end), n.toFloat())
                            }.toPersistentList(), Modifier.fillMaxWidth().height(155.dp),
                                xLabelStride = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f) 9 else 6,
                                yTickCount = ((current.bins.maxOrNull() ?: 0) + 1).coerceIn(2, 5),
                                axisValueFormatter = { if (it % 1f == 0f) it.toInt().toString() else "" })
                        }
                    }
                }
            }
            if (stage < 5) return@Panel
            val dayFormat = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
            val visibleRows = if (stage < 7) current.entries.take(2 * (stage - 4)) else current.entries
            visibleRows.groupBy { dayFormat.format(java.util.Date(it.at)) }.forEach { (date, entries) ->
                mochiListSection("records-$date", header = date) {
                    rows(entries, key = { it.id }) { entry -> RecordRow(entry, c) }
                }
            }
            if (stage == 7) paging(count, index) { index = it }
        }
    }
}
