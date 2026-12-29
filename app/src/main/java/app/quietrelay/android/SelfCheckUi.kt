package app.quietrelay.android

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import app.quietrelay.android.core.SourceKey

internal enum class CheckSeverity { BLOCKING, ADVISORY, READY }

internal data class CheckItem(
    val id: String,
    val severity: CheckSeverity,
    val title: String,
    val summary: String,
    val suggestion: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null
)

internal fun isIgnoringBatteryOptimizations(context: Context): Boolean? = runCatching {
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
}.getOrNull()

internal fun openBatteryOptimizationSettings(context: Context, fallback: () -> Boolean): Boolean = try {
    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    true
} catch (_: ActivityNotFoundException) {
    fallback()
} catch (_: SecurityException) {
    fallback()
}

internal fun buildSelfCheckItems(
    state: RelayView,
    batteryUnrestricted: Boolean?,
    openAccess: () -> Unit = {},
    rebindListener: () -> Unit = {},
    openSetup: (SetupEntry) -> Unit = {},
    openFanout: () -> Unit = {},
    openCaller: () -> Unit = {},
    openRetention: () -> Unit = {},
    openApps: () -> Unit = {},
    openHome: () -> Unit = {},
    openBattery: () -> Unit = {},
    enableHealth: () -> Unit = {},
    openClearHistory: () -> Unit = {}
): List<CheckItem> {
    val cfg = state.config
    val brokenExtras = cfg.selectedIds.filter { id ->
        val dev = cfg.book.find(id)
        dev == null || !dev.available || id in state.credentialIssues
    }
    val brokenAppBindings = cfg.appTargets.entries.filter { (_, devId) ->
        val dev = cfg.book.find(devId)
        dev == null || !dev.available || devId in state.credentialIssues
    }
    val brokenSmsBinding = cfg.smsTargetId?.let { devId ->
        val dev = cfg.book.find(devId)
        dev == null || !dev.available || devId in state.credentialIssues
    } == true

    return buildList {
        add(
            if (!state.granted) CheckItem(
                "access", CheckSeverity.BLOCKING, "通知使用权未开启",
                "系统不会将新通知传递给 Quiet Relay",
                "前往系统「通知使用权」开启 Quiet Relay。",
                "去授权", openAccess
            ) else CheckItem("access", CheckSeverity.READY, "通知使用权", "已获系统授权", "")
        )
        add(
            when {
                !state.granted -> CheckItem(
                    "listener", CheckSeverity.ADVISORY, "通知监听连接",
                    "需先开启通知使用权后建立连接",
                    "完成授权后返回此处点刷新确认连接。",
                    "去授权", openAccess
                )
                !state.connected -> CheckItem(
                    "listener", CheckSeverity.BLOCKING, "通知监听未连接",
                    "断开期间不会接收或补发新通知",
                    "尝试重新绑定监听；若仍未恢复，请确认未强行停止应用。",
                    "重试连接", rebindListener
                )
                else -> CheckItem("listener", CheckSeverity.READY, "通知监听连接", "实时连接正常", "")
            }
        )
        add(when {
            cfg.book.devices.isEmpty() -> CheckItem("fanout", CheckSeverity.BLOCKING, "尚未添加接收设备", "添加后需要选择接收设备", "", "添加") { openSetup(SetupEntry.ADD) }
            !cfg.ready || cfg.selection?.review == true || brokenExtras.isNotEmpty() ->
                CheckItem("fanout", CheckSeverity.BLOCKING, "请核对接收设备", "需要至少一台可用设备", "检查设备选择与密钥。", "管理", openFanout)
            else -> CheckItem("fanout", CheckSeverity.READY, "接收设备", cfg.summary(), "")
        })
        val brokenBindingCount = brokenAppBindings.size + (if (brokenSmsBinding) 1 else 0)
        val totalBindings = cfg.appTargets.size + (if (cfg.smsTargetId != null) 1 else 0)
        add(
            if (brokenBindingCount > 0) {
                val sample = brokenAppBindings.firstOrNull()?.key?.let { pkg ->
                    if (SourceKey.isClone(pkg)) "分身 ${SourceKey.basePackage(pkg)}" else SourceKey.basePackage(pkg)
                } ?: "短信"
                CheckItem(
                    "routing", CheckSeverity.BLOCKING, "专属路由目标异常",
                    "$brokenBindingCount 项专属路由指向已停用或密钥异常设备（如 $sample）",
                    "前往应用列表将异常来源改回「跟随默认」或切换可用设备。",
                    "去查看", openApps
                )
            } else CheckItem(
                "routing", CheckSeverity.READY, "专属接收路由",
                if (totalBindings == 0) "全部来源跟随默认路由" else "$totalBindings 项专属路由目标正常", ""
            )
        )
        add(
            when {
                !cfg.hasForwardingRules -> CheckItem(
                    "rules", CheckSeverity.BLOCKING, "尚未选择转发应用",
                    "白名单为空，新通知均会被跳过",
                    "至少开启一个普通应用或短信转发。",
                    "去选择", openApps
                )
                !cfg.enabled -> CheckItem(
                    "enabled", CheckSeverity.ADVISORY, "转发总开关已暂停",
                    "基础规则已保留，当前不会向外发送通知",
                    "确认接收范围后回首页打开总开关。",
                    "回首页", openHome
                )
                else -> CheckItem(
                    "enabled", CheckSeverity.READY, "转发总开关",
                    if (cfg.lockedOnly) "转发中 · 仅锁屏时发送" else "转发中 · 始终发送", ""
                )
            }
        )
        add(
            when (batteryUnrestricted) {
                false -> CheckItem(
                    "battery", CheckSeverity.ADVISORY, "电池优化未放开",
                    "系统可能在息屏后限制后台，延后或断开监听",
                    "在系统电池优化中将 Quiet Relay 设为「无限制 / 不优化」，并按需开启自启动。",
                    "去设置", openBattery
                )
                true -> CheckItem("battery", CheckSeverity.READY, "电池优化", "已加入不受限制白名单", "")
                null -> CheckItem(
                    "battery", CheckSeverity.ADVISORY, "未能读取电池优化状态",
                    "系统未返回耗电限制状态",
                    "建议手动检查系统电池设置，确保允许后台运行。",
                    "去检查", openBattery
                )
            }
        )
        add(
            when {
                !state.healthEnabled -> CheckItem(
                    "health", CheckSeverity.ADVISORY, "断线重连已关闭",
                    "监听意外断开后不会自动定期尝试恢复",
                    "建议开启断线重连以提升后台稳定性。",
                    "立即开启", enableHealth
                )
                state.granted && !state.healthScheduled -> CheckItem(
                    "health", CheckSeverity.ADVISORY, "定期检查任务尚未调度",
                    "系统尚未登记后台健康检查任务",
                    "可在刷新或重开总开关后再次核对。",
                    "重试连接", rebindListener
                )
                else -> CheckItem(
                    "health", CheckSeverity.READY, "断线重连",
                    if (state.healthScheduled) "已调度系统定期检查" else "已开启（待授权/转发时调度）", ""
                )
            }
        )
        add(
            when {
                !state.phoneStateGranted -> CheckItem(
                    "caller", CheckSeverity.ADVISORY, "未授电话状态权限",
                    "仅能依靠拨号器通知识别来电，可能错过响铃",
                    "可选授权「电话状态」以便响铃时即刻触发提醒。",
                    "去管理", openCaller
                )
                !state.numberGranted || !state.contactsGranted -> CheckItem(
                    "caller", CheckSeverity.ADVISORY, "来电身份识别未满配",
                    when {
                        !state.numberGranted && !state.contactsGranted -> "已可响铃提醒，未授响铃号码与联系人匹配"
                        !state.numberGranted -> "已可响铃提醒，未授响铃号码权限"
                        else -> "可显示号码，未授通讯录匹配联系人姓名"
                    },
                    "若希望显示更完整的来电人信息，可按需开启可选权限。",
                    "去管理", openCaller
                )
                else -> CheckItem("caller", CheckSeverity.READY, "来电识别权限", "电话状态、号码与联系人均已就绪", "")
            }
        )
        val smsMismatch = cfg.sms.hasRemote && state.defaultSmsPackage != null && cfg.sms.provider != state.defaultSmsPackage
        add(
            if (smsMismatch) CheckItem(
                "sms-clone", CheckSeverity.ADVISORY, "默认短信应用已变化",
                "当前默认短信与已保存规则不一致，可能漏转短信",
                "前往应用列表找到短信并重新保存开关。",
                "去查看", openApps
            ) else CheckItem(
                "sms-clone", CheckSeverity.READY, "系统短信",
                if (cfg.sms.hasRemote) "短信已开启" else "短信未开启",
                ""
            )
        )
        add(
            when {
                state.history.failed -> CheckItem(
                    "history", CheckSeverity.BLOCKING, "本机记录读写异常",
                    "SQLite 记录库读取或写入失败",
                    "检查手机剩余存储空间，再尝试重新读取。",
                    "去处理", openClearHistory
                )
                cfg.retentionDays == 0 && state.history.count >= 5000 -> CheckItem(
                    "history", CheckSeverity.ADVISORY, "历史记录已积累 ${state.history.count} 条",
                    "当前未开启自动清理，长期可能占用较多存储",
                    "可按需设置保留 30 / 90 / 180 天以保持轻快。",
                    "去设置", openRetention
                )
                else -> CheckItem(
                    "history", CheckSeverity.READY, "本机记录库",
                    if (cfg.retentionDays == 0) "读写正常 · 手动清理（共 ${state.history.count} 条）"
                    else "读写正常 · 保留 ${cfg.retentionDays} 天",
                    ""
                )
            }
        )
    }
}

internal fun quickSelfCheckCounts(context: Context, state: RelayView): Pair<Int, Int> {
    val items = buildSelfCheckItems(state, isIgnoringBatteryOptimizations(context))
    return items.count { it.severity == CheckSeverity.BLOCKING } to
        items.count { it.severity == CheckSeverity.ADVISORY }
}

