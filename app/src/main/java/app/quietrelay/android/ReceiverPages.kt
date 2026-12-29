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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

@Composable internal fun RelaySession.Settings(state: RelayView, list: LazyListState) {
    val c = state.config
    MochiLazyCompactTitleScaffold("设置", listState = list) {
        group("转发") {
            MochiListRow("转发规则", value = if (c.lockedOnly) "仅锁屏" else "始终", onClick = { go(RULES) }, chevron = true)
            MochiListRow("通知过滤", value = "${c.filters.keywords.size + c.filters.blockedSenders.size} 项", onClick = { go(FILTERS) }, chevron = true)
            MochiListRow("来电识别", value = if (state.phoneStateGranted) "已授权" else "仅通知", onClick = { go(CALLER) }, chevron = true)
        }
        group("外观与记录") {
            MochiListRow("应用图标", subtitle = "接收端按需获取图标", trailing = {
                MochiSwitch(c.logosEnabled, { submit { relay.setLogos(it) } })
            })
            MochiListRow("记录与清理", subtitle = if (state.history.failed) "读取失败" else "共 ${state.history.count} 条",
                value = if (c.retentionDays == 0) "手动清理" else "${c.retentionDays} 天", onClick = { go(RETENTION) }, chevron = true)
        }
        group("运行与维护") {
            MochiListRow("转发自检", onClick = { go(CHECK) }, chevron = true)
            MochiListRow("通知使用权", value = if (state.granted) "已开启" else "未开启", onClick = { access() }, trailing = { ExternalLinkIcon() })
            MochiListRow("后台运行", onClick = { go(BACKGROUND) }, chevron = true)
        }
        group("帮助") {
            MochiListRow("重播引导", onClick = { testResult = ""; testId = ""; step = 1 })
            MochiListRow("关于 Quiet Relay", onClick = { go(ABOUT) }, chevron = true)
        }
        tabEnd()
    }
}

internal fun Destination.type() = if (route == RelayTarget.WATCH) "手表" else "手机"

@Composable internal fun RelaySession.Receivers(state: RelayView, key: String, focus: String = "") {
    val c = state.config
    val devices = c.book.devices
    val valid = devices.filter { it.available && it.id !in state.credentialIssues }.map { it.id }.toSet()
    // Keep only the user's edits across unrelated changes (e.g. adding another device).
    // A disabled/deleted target must never rejoin solely because an old draft selected it.
    var additions by rememberSaveable(key) { mutableStateOf(emptyList<String>()) }
    var removals by rememberSaveable(key) { mutableStateOf(emptyList<String>()) }
    val ids by rememberUpdatedState((c.selectedIds - removals.toSet()) + additions.filter { it in valid })
    var expanded by rememberSaveable(key) { mutableStateOf(focus) }
    LaunchedEffect(valid, c.selectedIds) {
        additions = additions.filter { it in valid && it !in c.selectedIds }
        removals = removals.filter { it in c.selectedIds }
    }
    TrackDraft(key, ids != c.selectedIds)
    fun done(saved: Set<String>) {
        pop()
        if (step == 2 && saved.isNotEmpty()) {
            testId = testId.takeIf { it in saved } ?: saved.first()
            step = 3
        }
    }
    fun save() {
        if (busy) return
        // A toolbar callback can outlive the lazy rows. Snapshot the latest draft
        // on click, then keep that exact selection through confirmation and save.
        val chosen = ids
        if (chosen == c.selectedIds && c.selection?.review != true) return done(chosen)
        val commit = { submit({ done(chosen) }) { relay.selectRecipients(chosen, c.revision, true) } }
        if (chosen.isEmpty() && c.enabled) ask("暂停转发并清空选择？", "包括专属应用在内，所有自动转发都将暂停。",
            "暂停并清空", destructive = true, confirm = commit)
        else commit()
    }
    // The page slides in with its heading and first complete card. Mount subsequent
    // cards once each, instead of relaying out every visible card for its actions.
    val stage by entryStage(2)
    val full = devices.size >= DeviceBook.Limit
    Panel("接收设备", save = if (devices.isEmpty()) null else "完成", action = { save() }) {
        if (devices.isNotEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Caption("已选 ${ids.size} 台")
                StatNote(if (ids.isEmpty()) "未选默认设备时，所有自动转发都会暂停。"
                    else "勾选默认接收设备，点完成生效。专属应用只发给指定设备。")
            }
        }
        val ordered = devices.sortedByDescending { it.id == focus }
        val visible = if (stage < 2) ordered.take(stage + 1) else ordered
        visible.forEach { device ->
            val id = device.id
            val checked = id in ids
            val active = id in valid
            val bindings = c.bindingsTo(id)
            val status = when {
                id in state.credentialIssues -> "凭据需修复"
                !device.available -> "已停用"
                id in additions -> "待加入默认接收"
                id in removals -> "待移出默认接收"
                checked -> "默认接收"
                bindings > 0 -> "仅专属接收"
                else -> "未选为默认"
            }
            val open = expanded == id
            item(key = "device-$id") {
                MochiListCard(Modifier.fillMaxWidth().testTag("device-$id")) {
                    Column {
                        MochiListRow(devices.displayName(device), Modifier.testTag("receiver-$id"),
                            enabled = !busy && (active || checked),
                            subtitle = if (bindings > 0) "$status，专属 $bindings 项" else status,
                            value = device.type(),
                            leading = { MochiLucideIcon(if (device.route == RelayTarget.WATCH) "watch" else "smartphone") },
                            toggleableState = androidx.compose.ui.state.ToggleableState(checked),
                            role = androidx.compose.ui.semantics.Role.Checkbox,
                            onClick = {
                                val next = if (checked) ids - id else ids + id
                                additions = (next - c.selectedIds).toList()
                                removals = (c.selectedIds - next).toList()
                            }, trailing = { MochiCheckbox(checked, null) })
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            MochiButton({
                                ask("测试一下？", "只发给 ${device.name}，请在接收端确认。", "发送测试") { test(id) }
                            }, Modifier.testTag(if (open) "send-test" else "send-test-$id"),
                                enabled = !busy && testingId == null && active,
                                style = MochiButtonStyle.Tonal, minHeight = 36.dp,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
                                if (testingId == id) {
                                    MochiActivityIndicator(size = 16.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text("发送中…")
                                } else Text("发送测试")
                            }
                            MochiButton({ expanded = if (open) "" else id }, Modifier.testTag("expand-$id"),
                                enabled = !busy, style = MochiButtonStyle.Text,
                                colors = MochiButtonDefaults.colors(MochiButtonStyle.Text).copy(content = MochiTheme.colorScheme.onSurface),
                                minHeight = 36.dp, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) {
                                Text(if (open) "收起" else if (id in state.credentialIssues) "修复" else "编辑")
                                Spacer(Modifier.width(4.dp))
                                MochiLucideIcon(if (open) "chevron-up" else "chevron-down", size = 16.dp)
                            }
                        }
                        if (testingId == id) MochiListRow("正在提交测试，请勿重复点击")
                        if (open) DeviceControls(state, device) {
                            expanded = ""
                            if (focus == id) pop()
                        }
                    }
                }
            }
        }
        if (visible.size == devices.size) group(footer = if (devices.isEmpty()) "添加后请勾选默认接收设备。" else null) {
            MochiListRow("添加接收设备", Modifier.testTag("add"), enabled = !busy && !full,
                subtitle = if (full) "已达 ${DeviceBook.Limit} 台上限" else null,
                leading = { MochiLucideIcon("plus") }, onClick = { go(ADD) })
        }
    }
}

@Composable private fun RelaySession.DeviceControls(state: RelayView, device: Destination, removed: () -> Unit) {
    val c = state.config
    val id = device.id
    var rename by remember { mutableStateOf(false) }
    var name by remember(device.name) { mutableStateOf(device.name) }
    var copyingIndex by remember { mutableStateOf<Int?>(null) }
    val cs = MochiTheme.colorScheme
    val tonalColors = MochiButtonDefaults.colors(MochiButtonStyle.Tonal).let {
        if (cs.isDark) it.copy(container = cs.surfaceContainerHighest) else it
    }
    val bound = c.appTargets.filterValues { it == id }.keys + listOfNotNull(c.sms.provider?.takeIf { c.smsTargetId == id })
    val impact = "涉及 ${c.bindingsTo(id)} 个专属来源，移出后还剩 ${(c.selectedIds - id).size} 台默认设备。没有默认设备时会暂停所有自动转发。"
    MochiListRow("允许使用", subtitle = if (device.available) "可接收通知" else "所有接收已暂停",
        trailing = {
            MochiSwitch(device.available, { on ->
                val verb = if (on) "启用" else "停用"
                ask("$verb ${device.name}？", if (on) "原有专属绑定会恢复，默认接收仍需勾选。" else impact, verb, destructive = !on) {
                    submit { relay.setAvailable(id, on, c.revision) }
                }
            }, enabled = !busy && (device.available || id !in state.credentialIssues))
        })
    MochiListRow("重命名", value = device.name, trailing = { EditIcon() },
        onClick = { name = device.name; rename = true })
    MochiListPickerRow("设备类型", persistentListOf("手表", "手机"), device.route.ordinal, { choice ->
        val type = RelayTarget.entries[choice]
        if (type != device.route) ask("更换设备类型？", "需重新启用并选择设备。$impact", "更换", destructive = true) {
            submit { relay.saveDevice(id, type, device.name, null, null, c.revision) == SaveDeviceResult.SAVED }
        }
    }, enabled = !busy)
    listOf("Bark 密钥", "加密密码").forEachIndexed { index, title ->
        val copying = copyingIndex == index
        MochiListRow(title, subtitle = "••••••••",
            trailing = {
                MochiButton({
                    if (busy || copyingIndex != null) return@MochiButton
                    copyingIndex = index
                    submit({ copyingIndex = null }) {
                        try {
                            val secret = withContext(Dispatchers.IO) { relay.revealCredentials(id) } ?: return@submit false
                            relay.copySecret(if (index == 0) secret.routeKey else secret.contentKey).also { if (it) error = "已复制" }
                        } finally {
                            copyingIndex = null
                        }
                    }
                }, Modifier.testTag("copy-cred-$index").semantics { contentDescription = "复制$title" },
                    enabled = !busy && id !in state.credentialIssues,
                    style = MochiButtonStyle.Tonal,
                    colors = tonalColors,
                    minHeight = 36.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
                    if (copying) MochiActivityIndicator(size = 14.dp, color = tonalColors.disabledContent)
                    else Text("复制")
                }
            })
    }
    MochiListRow("更换 Bark 密钥", Modifier.testTag("edit-cred-0"), onClick = { go(KEYS, "$id:0") }, trailing = { EditIcon() })
    MochiListRow("更换加密密码", Modifier.testTag("edit-cred-1"), onClick = { go(KEYS, "$id:1") }, trailing = { EditIcon() })
    if (id in state.credentialIssues) MochiListRow("修复凭据（密钥与密码）", Modifier.testTag("edit-cred-2"), onClick = { go(KEYS, "$id:2") }, trailing = { EditIcon() })
    MochiListRow("专属接收", value = "${c.bindingsTo(id)} 项")
    bound.forEach { pkg ->
        if (pkg.endsWith(SourceKey.CLONE_SUFFIX)) {
            MochiListRow("解除旧双开绑定", destructive = true, subtitle = SourceKey.basePackage(pkg), onClick = {
                ask("解除旧双开绑定？", "无法唯一确定实例。解除后继续阻断旧来源，需在应用列表逐项启用。", "解除绑定", destructive = true) {
                    submit { relay.setAppTarget(pkg, null, c.revision) }
                }
            })
        } else MochiListRow(label(pkg, c), onClick = { go(APP, pkg) }, chevron = true)
    }
    MochiListRow("删除设备", destructive = true, enabled = !busy, onClick = {
        if (c.bindingsTo(id) > 0) error = "请先逐项解除专属绑定。"
        else ask("删除 ${device.name}？", impact, "删除设备", destructive = true) {
            submit(removed) { relay.forgetDevice(id, c.revision) }
        }
    })
    if (rename) MochiDialog(true, { rename = false }, "重命名",
        persistentListOf(MochiDialogAction("取消") { rename = false },
            MochiDialogAction("保存", MochiDialogActionRole.Primary, enabled = name.isNotBlank() && !busy) {
                submit({ rename = false }) { relay.saveDevice(id, device.route, name, null, null, c.revision) == SaveDeviceResult.SAVED }
            })) { MochiTextField(name, { name = it }, maxLength = 36, colors = relayFieldColors()) }
}

internal fun RelaySession.test(id: String) {
    if (busy || testingId != null) return
    testingId = id
    submit({ testingId = null }) {
        try {
            error = relay.sendTest(id)
            true
        } finally {
            testingId = null
        }
    }
}

@Composable internal fun RelaySession.Credentials(state: RelayView, id: String, key: String) {
    val c = state.config
    val device = c.book.find(id.substringBefore(':'))
    val expected = remember { c.revision }
    val mode = id.substringAfter(':').toIntOrNull() ?: 2
    var name by remember { mutableStateOf(device?.name.orEmpty()) }
    var type by remember { mutableStateOf(device?.route ?: RelayTarget.WATCH) }
    var token by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var tokenError by remember { mutableStateOf<String?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var formError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val previous = c.book.devices.map { it.id }
    val modeLabel = when (mode) {
        0 -> "更换 Bark 密钥"
        1 -> "更换加密密码"
        else -> "修复推送凭据（密钥与密码）"
    }
    val boundKeys = if (device == null) emptyList() else
        c.appTargets.filterValues { it == device.id }.keys + listOfNotNull(c.sms.provider?.takeIf { c.smsTargetId == device.id })
    val boundCount = if (device == null) 0 else c.bindingsTo(device.id)
    val boundLabels = boundKeys.map { if (it.endsWith(SourceKey.CLONE_SUFFIX)) "旧双开（${SourceKey.basePackage(it)}）" else label(it, c) }
    val selected = device != null && device.id in c.selectedIds
    val remainCount = if (device == null) c.selectedIds.size else (c.selectedIds - device.id).size
    TrackDraft(key, token.isNotEmpty() || password.isNotEmpty() || name != device?.name.orEmpty() || type != (device?.route ?: RelayTarget.WATCH))
    fun validate(): Boolean {
        tokenError = null
        passwordError = null
        formError = null
        if (device == null && previous.size >= DeviceBook.Limit) { formError = "最多添加 ${DeviceBook.Limit} 台接收设备"; return false }
        if (id.isNotEmpty() && device == null) { formError = "设备已移除"; return false }
        if (mode != 1 && BarkCodec.parseRouteKey(token) == null) { tokenError = "请填写官方 Bark 链接或密钥"; return false }
        if (mode != 0 && !BarkCodec.validContentKey(password)) { passwordError = "请填写 32 位加密密码"; return false }
        return true
    }
    fun save() {
        if (busy || saving || !validate()) return
        saving = true
        submit({
            saving = false
            pop()
            if (device == null) {
                testId = relay.view.value.config.book.devices.firstOrNull { it.id !in previous }?.id.orEmpty()
                if (step == 2 && route != "RECEIVERS/") go(RECEIVERS)
                else if (step != 2 && testId.isNotEmpty()) ask("已添加，尚未选中", "只向新设备发送测试。可稍后在接收设备页测试。", "测试一下") { test(testId) }
            }
        }, fallbackError = false) {
            try {
                when (relay.saveDevice(device?.id, type, name, token.takeIf { mode != 1 }, password.takeIf { mode != 0 }, expected)) {
                    SaveDeviceResult.SAVED -> true
                    SaveDeviceResult.DUPLICATE -> { tokenError = "该密钥已被其他设备使用"; false }
                    else -> { formError = "保存未完成，请核对配置后重试。"; false }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                formError = "保存未完成，请核对配置后重试。"
                false
            } finally {
                saving = false
            }
        }
    }
    MochiPrivacyScreen {
        Panel(if (device == null) "添加接收设备" else "编辑凭据", true, "保存", {
            if (busy || saving || !validate()) return@Panel
            if (device == null) save()
            else ask(
                "更新凭据？",
                "将停用 ${device.name}（${device.type()}）${if (selected) "，移出接收范围" else ""}，涉及 $boundCount 个专属来源。请重新核对后启用。",
                "更新",
                destructive = true, confirm = ::save
            )
        }, saving = saving, subtitle = device?.let { c.book.devices.displayName(it) }) {
            item {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (device == null) {
                        MochiTextField(name, { name = it; formError = null }, Modifier.testTag("device-name"),
                            colors = relayFieldColors(), placeholder = "设备名称", enabled = !busy && !saving, maxLength = 36)
                        MochiListCard {
                            MochiListPickerRow("设备类型", persistentListOf("手表", "手机"), type.ordinal,
                                { type = RelayTarget.entries[it] }, modifier = Modifier.testTag("new-device-type"), enabled = !busy && !saving)
                        }
                        Caption("同类型可添加多台，共限 ${DeviceBook.Limit} 台。每台使用独立的 Bark 密钥。")
                    } else {
                        MochiListCard(Modifier.fillMaxWidth().testTag("credential-target"), showDividers = false) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    MochiLucideIcon(if (device.route == RelayTarget.WATCH) "watch" else "smartphone", size = 20.dp)
                                    Text(device.name, Modifier.weight(1f),
                                        style = MochiTheme.textStyles.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                        color = MochiTheme.colorScheme.onSurface)
                                    Text(device.type(), style = MochiTheme.textStyles.footnote,
                                        color = MochiTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("$modeLabel", style = MochiTheme.textStyles.footnote,
                                    color = MochiTheme.colorScheme.onSurface)
                                Text("保存后将停用此设备，${if (selected) "移出默认接收（剩余 $remainCount 台）" else "当前未参与默认接收"}。",
                                    style = MochiTheme.textStyles.footnote, color = MochiTheme.colorScheme.onSurfaceVariant)
                                val sourceLine = when {
                                    boundCount == 0 -> "当前无专属来源绑定。"
                                    boundLabels.isNotEmpty() -> "受影响的专属来源（$boundCount 项）：${boundLabels.joinToString("、")}。更新后这些来源将暂停，需重新核对并启用设备后恢复。"
                                    else -> "受影响的专属来源：$boundCount 项。更新后这些来源将暂停，需重新核对并启用设备后恢复。"
                                }
                                Text(sourceLine, style = MochiTheme.textStyles.footnote, color = MochiTheme.colorScheme.onSurfaceVariant)
                                Text("不回显旧密钥或旧密码。",
                                    style = MochiTheme.textStyles.footnote, color = MochiTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (mode != 1) MochiTextField(token, { token = it; tokenError = null; formError = null },
                        Modifier.testTag("device-key"), colors = relayFieldColors(), placeholder = "Bark 链接或密钥",
                        enabled = !busy && !saving, error = tokenError, secure = true)
                    if (mode != 0) {
                        MochiTextField(password, { password = it; passwordError = null; formError = null },
                            Modifier.testTag("password"), colors = relayFieldColors(), placeholder = "32 位加密密码",
                            enabled = !busy && !saving, error = passwordError, secure = true)
                        MochiButton({
                            password = relay.generateContentKey()
                            passwordError = null
                            formError = null
                            error = if (relay.copySecret(password)) "已复制" else "复制失败"
                        }, style = MochiButtonStyle.Tonal, enabled = !busy && !saving) { Text("生成并复制密码") }
                    }
                    if (formError != null) {
                        Text(formError.orEmpty(), style = MochiTheme.textStyles.footnote, color = MochiTheme.colorScheme.error)
                    }
                    if (saving) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MochiActivityIndicator(size = 16.dp)
                            Text("正在保存并校验凭据…", style = MochiTheme.textStyles.footnote, color = MochiTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            group { MochiListRow("Bark 配置说明", onClick = { go(HELP) }, chevron = true) }
        }
    }
}

@Composable internal fun RelaySession.Pin(state: RelayView, id: String, key: String) {
    val c = state.config
    val sms = apps.find { it.pkg == id }?.defaultSms ?: (state.defaultSmsPackage == id)
    val expected = remember(c.book.devices) { c.revision }
    val old = if (sms) c.smsTargetId else c.appTargets[id]
    var pin by rememberSaveable(old) { mutableStateOf(old) }
    TrackDraft(key, pin != old)
    Panel("专属接收", true, "完成", {
        submit(::pop) { if (sms) relay.setSmsTarget(pin, expected) else relay.setAppTarget(id, pin, expected) }
    }) {
        group(label(id, c)) {
            MochiListRow("跟随接收设备", subtitle = c.summary(), onClick = { pin = null }, trailing = { MochiRadioButton(pin == null, null) })
            if (old != null && (c.book.find(old)?.available != true || old in state.credentialIssues)) {
                MochiListRow("专属接收已暂停", subtitle = "原设备已停用、移除或凭据异常，不会改投其他设备。")
            } else if (!c.ready || c.selectedIds.none { it !in state.credentialIssues }) {
                MochiListRow("自动转发已暂停", subtitle = "请先在首页选择可用的默认设备。")
            }
            c.book.devices.forEach { d ->
                val valid = d.available && d.id !in state.credentialIssues
                MochiListRow(c.book.devices.displayName(d), enabled = valid, subtitle = when {
                    d.id in state.credentialIssues -> "凭据需修复"
                    !d.available -> "已停用"
                    else -> "仅发往此设备"
                }, onClick = { pin = d.id },
                    trailing = { MochiRadioButton(pin == d.id, null) })
            }
            if (c.book.devices.isEmpty()) MochiListRow("添加接收设备", leading = { MochiLucideIcon("plus") }, onClick = { go(ADD) })
        }
    }
}
