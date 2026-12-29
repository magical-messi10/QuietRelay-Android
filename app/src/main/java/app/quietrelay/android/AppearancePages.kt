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

@Composable internal fun RelaySession.Appearance(state: RelayView, page: DestinationPage, id: String, key: String) {
    val c = state.config
    if (page == ICON) {
        val remote = id == "remote"
        var query by rememberSaveable { mutableStateOf("") }
        val options by produceState(emptyList<AppOption>(), apps) { value = relay.iconPickerOptions(apps) }
        val matches by produceState(emptyList<Pair<AppOption,String?>>(), options, query) {
            value = withContext(Dispatchers.Default) {
                options.filter { it.matchesApp(query, c) }.distinctBy { SourceKey.basePackage(it.pkg) }.map { it to it.remoteIconPackage() }
            }
        }
        Panel("选择图标", true) {
            item { MochiSearchBar(query, { query = it }, Modifier.padding(horizontal = 16.dp), placeholder = if (remote) "搜索接收端图标" else "搜索本机图标") }
            if (matches.isEmpty()) group { MochiListRow(if (options.isEmpty()) "正在读取图标" else "没有匹配的图标") }
            mochiListSection("icons") {
                rows(matches, key = { it.first.pkg }) { (app, icon) ->
                    MochiListRow(app.name, Modifier.testTag("icon-" + app.pkg), leading = { PackageIcon(app.pkg, true) },
                        subtitle = if (icon == null) "仅本机可用" else app.pkg,
                        enabled = !remote || icon != null, onClick = {
                            chosenIcon = if (remote) icon else SourceKey.basePackage(app.pkg)
                            pop()
                        })
                }
            }
        }
        return
    }
    val local = page == LOCAL
    val app = apps.find { it.pkg == id }
    val restricted = app?.limit != SourceLimit.NONE && app?.defaultSms != true
    val original = remember { c }
    val independent = original.localAppearance[id]
    val follows = local && !restricted && independent == null
    val firstName = if (local) independent?.name.orEmpty() else original.appAliases[id].orEmpty()
    val firstIcon = if (local) independent?.icon.orEmpty() else original.appIconOverrides[id].orEmpty()
    val firstChoice = original.appIcons[id] ?: AppIconChoice.FOLLOW_GLOBAL
    var follow by remember { mutableStateOf(follows) }
    var name by remember { mutableStateOf(firstName) }
    var icon by remember { mutableStateOf(firstIcon) }
    var choice by remember { mutableStateOf(firstChoice) }
    LaunchedEffect(route, chosenIcon) {
        if (route == key) chosenIcon?.let { icon = it; if (!local) choice = AppIconChoice.APP_ICON; chosenIcon = null }
    }
    val changed = follow != follows || name != firstName || icon != firstIcon || choice != firstChoice
    TrackDraft(key, changed)
    val normalized = AppAliases.normalize(name)
    val display = if (follow) c.appAliases[id].orEmpty() else name
    val picture = if (follow) c.appIconOverrides[id].orEmpty() else icon
    Panel(if (local) "本机外观" else "接收端外观", save = "保存", action = {
        if (normalized == null && !follow) error = "请检查名称"
        else submit(::pop) {
            if (local) relay.setLocalAppearance(id, if (follow) null else LocalAppearance(normalized.orEmpty(), icon), independent)
            else relay.saveRemote(id, name, choice, icon.ifEmpty { null }, original.revision)
        }
    }) {
        group("预览") {
            MochiListRow(display.ifBlank { app?.name ?: id },
                leading = { if (local || picture.isNotBlank() || choice == AppIconChoice.APP_ICON || choice == AppIconChoice.FOLLOW_GLOBAL && c.logosEnabled)
                    PackageIcon(picture.ifBlank { id }, true) else MochiLucideIcon("bell") },
                subtitle = if (local) id else if ((c.rules[id] ?: c.defaultMode) == Mode.REMINDER) "有新通知" else "这是一条预览消息")
        }
        if (local && !restricted) group {
            MochiListRow("跟随接收端", Modifier.testTag("follow-remote"), subtitle = "保存后生效",
                toggleableState = androidx.compose.ui.state.ToggleableState(follow), role = androidx.compose.ui.semantics.Role.Switch,
                onClick = { follow = !follow }, trailing = { MochiSwitch(follow, null) })
        }
        if (!follow) {
            if (local || app?.defaultSms != true) item {
                MochiTextField(name, { name = it }, Modifier.padding(horizontal = 16.dp), colors = relayFieldColors(),
                    placeholder = "名称，留空恢复原名", error = aliasValidationError(name))
            }
            group("图标", if (local) "仅影响本机列表与记录。" else "接收端按需取图，未收录的替代图标将使用接收端默认图标。") {
                if (!local) AppIconChoice.entries.forEach { option ->
                    MochiListRow(listOf("跟随全局","应用图标","接收端默认")[option.ordinal],
                        onClick = { choice = option; icon = "" }, trailing = { MochiRadioButton(icon.isBlank() && choice == option, null) })
                }
                MochiListRow("其他应用图标", subtitle = icon.ifBlank { null }, onClick = { go(ICON, if (local) "local" else "remote") }, trailing = { EditIcon() })
                if (local) {
                    if (!restricted) MochiListRow("复制接收端外观", onClick = { name = c.appAliases[id].orEmpty(); icon = c.appIconOverrides[id].orEmpty() })
                    MochiListRow("恢复本机原貌", onClick = { name = ""; icon = "" })
                }
            }
        }
    }
}
