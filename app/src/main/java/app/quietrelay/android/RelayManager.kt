package app.quietrelay.android

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.PersistableBundle
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.telecom.TelecomManager
import app.quietrelay.android.core.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppOption(val name: String, val pkg: String, val limit: SourceLimit = SourceLimit.NONE,
    val defaultSms: Boolean = false, val isClone: Boolean = false)
enum class RelayStatus { NONE, SENT, REJECTED, UNCERTAIN, EXPIRED, PAUSED, KEY_PROBLEM }
data class LastResult(val status: RelayStatus, val millis: Long? = null)
data class ActivityEntry(
    val source: String, val at: Long, val result: String, val details: String,
    val millis: Long? = null, val success: Boolean = false,
    internal val sealedContent: String? = null, val id: Long = 0
)
data class RelayView(
    val config: RelayConfig = RelayConfig(), val granted: Boolean = false, val connected: Boolean = false,
    val last: LastResult = LastResult(RelayStatus.NONE), val history: HistoryState = HistoryState(),
    val credentialIssues: Set<String> = emptySet(), val healthEnabled: Boolean = true, val healthScheduled: Boolean = false,
    val defaultSmsPackage: String? = null, val hasLocalSmsCode: Boolean = false,
    val canResumeDirectly: Boolean = false,
    val statsPeriod: StatsPeriod = StatsPeriod.TODAY,
    val phoneStateGranted: Boolean = false, val numberGranted: Boolean = false, val contactsGranted: Boolean = false
)
internal class Capture(val header: NoticeHeader, val revision: Long, val generation: Long, val received: Long, val mode: Mode,
    val sms: Boolean = false, val smsNetwork: Boolean = false, val smsSerial: Long = 0L, val targets: Map<String, Long> = emptyMap(),
    val systemCall: Boolean = false, val ring: SystemRings.Ring? = null)
private class LocalCode(val digits: String, val savedAt: Long, val source: String)
private data class Outstanding(val manual: Boolean, val cancel: () -> Unit)

class RelayManager(private val context: Context, private val transport: RelayTransport = BarkTransport.official()) {
    private val store = RelayStore(context)
    private val healthSettings = context.getSharedPreferences("relay_health", Context.MODE_PRIVATE)
    private val clock get() = SystemClock.elapsedRealtime()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val duplicates = DuplicateGuard(
        expiryMillis = 24 * 60 * 60_000L,
        capacity = 512,
        initialKey = store.dedupKey(),
        initialEntries = store.loadDedupEntries(System.currentTimeMillis())
    )
    private val permits = Semaphore(4)
    private val queue = DeliveryQueue(scope)
    private val systemRings = SystemRings()
    private val ringQueue = DeliveryQueue(scope, capacity = 3)
    private val ringPermits = Semaphore(3)
    private val generation = AtomicLong()
    private val smsSerial = AtomicLong()
    private val stateLock = Any()
    private val history = HistoryStore(context)
    private val historyWriter = Dispatchers.IO.limitedParallelism(1)
    private val outstanding = mutableMapOf<String, Outstanding>()
    private val recentCalls = LinkedHashMap<String, Long>()
    @Volatile private var connected = false
    @Volatile private var grantedLast = false
    @Volatile private var lastRebind = -60_000L
    @Volatile private var smsCandidates: Set<String> = emptySet()
    @Volatile private var manualPauseSignature: String? = null
    private var localCode: LocalCode? = null
    private var latestLocalSerial = 0L
    private val _view = MutableStateFlow(RelayView(
        config = store.read(),
        statsPeriod = store.loadStatsPeriod()
    ))
    val view = _view.asStateFlow()
    val component = ComponentName(context, RelayNotificationListener::class.java)

    init {
        scope.launch { AppLogos.warmUp() }
        RetentionJob.sync(context, store.read().retentionDays)
        scope.launch(historyWriter) {
            runCatching { history.prune(store.read().retentionDays, System.currentTimeMillis()) }
            refreshHistory()
        }
        refresh()
        scope.launch { refreshCredentials() }
    }

    private fun refreshCredentials() {
        val invalid = store.credentialIssues()
        _view.update { it.copy(credentialIssues = invalid) }
        val c = store.read()
        if (c.enabled && c.selectedIds.all { it in invalid }) pauseForKeyProblem(c.revision)
    }

    private fun granted(): Boolean = runCatching {
        context.getSystemService(NotificationManager::class.java)?.isNotificationListenerAccessGranted(component) == true
    }.getOrDefault(false)

    private fun deliverySignature(c: RelayConfig): String = listOf(
        c.selectedIds.sorted().joinToString(),
        c.filterMode.name,
        c.defaultMode.name,
        c.lockedOnly.toString(),
        c.rules.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value.name}" },
        c.blockedApps.sorted().joinToString(","),
        c.sms.provider.orEmpty(),
        c.sms.ordinaryText.toString(),
        c.sms.encryptedCode.toString(),
        c.sms.limited.toString(),
        c.cloneGrants.sorted().joinToString(),
        c.cloneApps.toString(),
        c.appTargets.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" },
        c.smsTargetId.orEmpty(),
        c.appAliases.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" },
        c.appIconOverrides.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }
    ).joinToString("|")

    private fun ensureDefaultSms(provider: String?) {
        if (store.hasSmsConfig()) return
        val cfg = store.read()
        // Never silently expand legacy ALLOWLIST or already-configured upgrades.
        if (cfg.filterMode == FilterMode.ALLOWLIST || cfg.book.devices.isNotEmpty() || cfg.enabled) {
            store.markSmsDefaultApplied()
            return
        }
        val smsPkg = provider ?: return
        val defaults = SmsGuard.configuration(
            provider = smsPkg,
            rawSenders = "",
            ordinaryText = true,
            localCode = false,
            encryptedCode = true,
            limited = false
        ) ?: return
        store.setSms(defaults)
    }

    @Synchronized fun refresh() {
        val has = granted()
        if (!has && (grantedLast || store.read().enabled)) {
            cancelPending(false)
            manualPauseSignature = null
            // Revocation pauses real delivery, requiring explicit re-enable.
            val config = store.read()
            if (config.enabled) store.enable(config.revision, false)
        }
        grantedLast = has
        val provider = defaultSms()
        ensureDefaultSms(provider)
        val config = store.read()
        if (!has || !connected || !config.sms.localCode || config.sms.provider != provider) clearLocalCode()
        val enabled = healthSettings.getBoolean("check", true)
        val scheduled = RelayHealth.sync(context, enabled && has && needsListener(config, provider))
        val directResume = !config.enabled && has && connected &&
            manualPauseSignature != null && manualPauseSignature == deliverySignature(config)
        _view.update { it.copy(config = config, granted = has, connected = has && connected, defaultSmsPackage = provider,
            healthEnabled = enabled, healthScheduled = scheduled, canResumeDirectly = directResume,
            phoneStateGranted = context.hasPhoneStateAccess(), numberGranted = context.allowed(android.Manifest.permission.READ_CALL_LOG),
            contactsGranted = context.allowed(android.Manifest.permission.READ_CONTACTS)) }
    }

    private fun needsListener(config: RelayConfig, provider: String?): Boolean =
        config.enabled || config.sms.localCode && config.sms.provider == provider

    fun checkListener() {
        refresh()
        val state = view.value
        if (state.granted && !state.connected) requestRebind()
    }

    suspend fun setHealthEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        val ok = healthSettings.edit().putBoolean("check", enabled).commit()
        refresh()
        ok
    }

    fun listenerChanged(value: Boolean) {
        if (connected && !value) record("app.quietrelay.android", "监听断开", "已暂停接收新通知，等待系统重新连接")
        connected = value
        if (!value) cancelPending(false)
        refresh()
    }

    @Synchronized fun requestRebind(forceToggle: Boolean = false) {
        refresh()
        if (!_view.value.granted || connected) return
        val now = clock
        if (!forceToggle && now - lastRebind < 15_000L) return
        lastRebind = now
        runCatching { NotificationListenerService.requestRebind(component) }
        scope.launch(Dispatchers.Main) {
            delay(1500L)
            if (!connected && granted()) {
                runCatching {
                    val pm = context.packageManager
                    pm.setComponentEnabledSetting(
                        component,
                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        android.content.pm.PackageManager.DONT_KILL_APP
                    )
                    pm.setComponentEnabledSetting(
                        component,
                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        android.content.pm.PackageManager.DONT_KILL_APP
                    )
                    NotificationListenerService.requestRebind(component)
                }
            }
        }
    }

    private fun screen() = DeviceState(
        runCatching { context.getSystemService(PowerManager::class.java)?.isInteractive }.getOrNull(),
        runCatching { context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked }.getOrNull()
    )

    private fun defaultSms(): String? = runCatching {
        Telephony.Sms.getDefaultSmsPackage(context)
    }.getOrNull()

    private fun dialerPackages(): Pair<String?, String?> {
        val tm = context.getSystemService(TelecomManager::class.java)
        return runCatching { tm?.defaultDialerPackage }.getOrNull() to
            runCatching { tm?.systemDialerPackage }.getOrNull()
    }

    private fun smsProviders(defaultProvider: String? = defaultSms()): Set<String> =
        smsCandidates + SourcePolicy.knownSms + setOfNotNull(defaultProvider, store.read().sms.provider)

    private fun systemBlocklist(): Set<String> = smsProviders()

    private fun policy(c: RelayConfig, extra: Set<String> = systemBlocklist()) =
        Policy(c.enabled, granted(), connected, c.ready, c.lockedOnly, c.rules, extra, c.filters.ongoing,
            c.filterMode, c.blockedApps, c.defaultMode, c.cloneApps)

    private fun record(source: String, result: String, details: String, start: Long? = null,
                       success: Boolean = false, content: HistoryContent? = null,
                       outcomes: Map<String, SubmitKind?> = emptyMap()) {
        val at = System.currentTimeMillis()
        val duration = start?.let { clock - it }
        scope.launch(historyWriter) {
            try {
                val sealed = content?.takeIf { success && source.isNotBlank() }?.let { store.sealHistoryContent(source, at, it) }
                val item = ActivityEntry(source, at, result, details, duration, success, sealed)
                history.append(item, outcomes)
                if (view.value.history.failed) refreshHistory()
                else _view.update { it.copy(history = it.history.appended(item)) }
            } catch (_: Exception) { historyFailed() }
        }
    }

    private fun historyFailed() {
        _view.update { it.copy(history = it.history.copy(failed = true)) }
    }

    private fun refreshHistory() {
        try {
            val current = history.snapshot(System.currentTimeMillis(), view.value.history.revision + 1)
            _view.update { it.copy(history = current) }
        } catch (_: Exception) { historyFailed() }
    }

    private suspend fun <T> readHistory(fallback: T, query: () -> T): T = withContext(Dispatchers.IO) {
        try { query() } catch (_: Exception) {
            historyFailed()
            fallback
        }
    }

    internal suspend fun historyEntry(id: Long) = readHistory<ActivityEntry?>(null) { history.byId(id) }

    internal suspend fun historyContent(item: ActivityEntry): HistoryContent? = readHistory<HistoryContent?>(null) {
        if (history.contains(item)) store.openHistoryContent(item) else null
    }

    internal suspend fun homeHistory(start: Long, end: Long, now: Long, deviceId: String? = null): HomeHistory =
        readHistory(HomeHistory()) { history.home(start, end, now, deviceId) }

    internal suspend fun deviceHours(deviceId: String, now: Long): Map<Long, Int> =
        readHistory(emptyMap()) { history.deviceHours(deviceId, now) }

    internal suspend fun historyWatermark() = readHistory(0L) { history.watermark() }
    fun retryHistory() { scope.launch(historyWriter) { refreshHistory() } }
    internal suspend fun historyPage(range: HistoryRange?, source: String?, page: Int, now: Long,
                                     kind: HistoryKind = HistoryKind.ALL, query: String = "", through: Long = Long.MAX_VALUE,
                                     deviceId: String? = null): HistoryPage =
        readHistory(HistoryPage()) { history.page(range, source, page, now, kind, query, through, deviceId) }

    internal suspend fun filteredHistory(start: Long, end: Long, page: Int?): FilteredHistory =
        readHistory(FilteredHistory()) { history.filtered(start, end, page) }

    fun reconnectListener() {
        scope.launch(Dispatchers.Main) {
            for (wait in listOf(800L, 16_000L, 32_000L)) {
                delay(wait)
                if (connected || !granted()) break
                requestRebind()
            }
        }
    }

    internal fun cleanExpired(done: () -> Unit) {
        scope.launch(historyWriter) {
            try {
                if (history.prune(store.read().retentionDays, System.currentTimeMillis()) > 0) refreshHistory()
            } catch (_: Exception) { historyFailed() }
            finally { withContext(Dispatchers.Main) { done() } }
        }
    }

    suspend fun setRetention(days: Int) = withContext(historyWriter) {
        if (!store.setRetention(days)) return@withContext false
        _view.update { it.copy(config = store.read()) }
        RetentionJob.sync(context, days)
        try {
            history.prune(days, System.currentTimeMillis())
            refreshHistory()
            true
        } catch (_: Exception) { historyFailed(); false }
    }

    suspend fun changeSources(ids: Set<String>, allow: Boolean, expected: Long) = withContext(Dispatchers.IO) {
        val providers = smsProviders()
        val ok = ids.none { RelayRules.blocked(it, providers) } && store.changeSources(ids, allow, expected)
        if (ok) cancelPending(false)
        refresh()
        ok
    }

    suspend fun saveRemote(id: String, name: String, choice: AppIconChoice, icon: String?, expected: Long) = withContext(Dispatchers.IO) {
        val ok = store.saveRemote(id, name, choice, icon, expected)
        if (ok) cancelPending(false)
        refresh()
        ok
    }

    suspend fun selectRecipients(ids: Set<String>, revision: Long, pause: Boolean) = withContext(Dispatchers.IO) {
        val saved = store.selectRecipients(ids, revision, pause)
        if (saved) cancelPending(false)
        refresh()
        saved
    }

    internal fun awaitingCaller() = systemRings.pending(clock) != null

    private suspend fun lookupCaller(input: MessageInput): MessageInput {
        if (!context.allowed(android.Manifest.permission.READ_CONTACTS) ||
            !input.title.matches(Regex("""[+0-9][0-9 ()-]{4,}"""))) return input
        val lookup = scope.async {
            runCatching {
                val uri = android.net.Uri.withAppendedPath(android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    android.net.Uri.encode(input.title))
                context.contentResolver.query(uri, arrayOf(android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME),
                    null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
        }
        val name = try { withTimeoutOrNull(250L) { lookup.await() } } finally { lookup.cancel() }
        return if (name.isNullOrBlank()) input else MessageInput(name, input.title, null, name)
    }

    internal fun phoneRinging(number: String = ""): Job? {
        val c = store.read()
        if (!c.enabled || !context.hasPhoneStateAccess() || !granted()) return null
        val (dialer, system) = dialerPackages()
        val header = NoticeHeader("phone-state", dialer ?: system ?: "com.android.phone",
            summary = false, ongoing = true, category = "call", incomingCall = true)
        val capture = capture(header, System.currentTimeMillis(), fromPhoneState = true) ?: return null
        return offer(capture, MessageInput(number, "", null), excludeFromHistory = true)
    }

    internal fun phoneStoppedRinging() = systemRings.end(clock)

    internal fun capture(header: NoticeHeader, posted: Long): Capture? =
        capture(header, posted, fromPhoneState = false)

    private fun capture(header: NoticeHeader, posted: Long, fromPhoneState: Boolean): Capture? {
        val c = store.read()
        if (!header.currentProfile) return null
        val sourceKey = header.sourceId
        if (header.isClone && header.profileSerial != null && sourceKey !in c.knownCloneSources) {
            scope.launch { if (store.addCloneSource(sourceKey)) refresh() }
        }
        if ((!connected && !fromPhoneState) || (!c.enabled && !c.sms.localCode) || !c.allowsInstance(sourceKey)) return null
        val default = defaultSms()
        val providers = smsProviders(default)
        val sms = !header.isClone && !header.incomingCall && c.sms.applies(header.source, default, providers)
        // Companion service notifications are not an independent default SMS source.
        if (sms && !c.sms.localCode && c.sms.isCompanionOnly(header.source, default)) return null
        val (defaultDialer, systemDialer) = if (header.incomingCall) dialerPackages() else null to null
        val systemCall = header.incomingCall &&
            IncomingCallDetector.isSystemCallPackage(header.source, defaultDialer, systemDialer)
        if (fromPhoneState && (!systemCall || !context.hasPhoneStateAccess())) return null
        val appMode = if (sms) null else if (systemCall) Mode.FULL else RelayRules.modeFor(
            sourceKey,
            policy(c, providers).copy(enabled = true, accessGranted = true, listenerConnected = true, verified = true)
        )
        if (!sms && (!c.enabled || appMode == null)) return null
        if (!granted() || sms && !c.sms.localCode && !(c.enabled && c.sms.hasRemote)) return null
        fun skip(reason: String): Capture? {
            record(sourceKey, if (reason == "手机已解锁") "解锁中，已跳过" else reason, reason)
            return null
        }
        if (posted <= 0 || System.currentTimeMillis() - posted !in -3000L..60_000L) return skip("通知已过期")
        if (!RelayRules.safeHeader(header, c.filters.ongoing, allowIncomingCall = true)) return skip(when {
            header.summary -> "分组摘要"
            header.ongoing -> "常驻通知"
            else -> "通话或系统通知"
        })
        val targets = c.recipients(sourceKey, sms, _view.value.credentialIssues)
        val targetReady = targets.isNotEmpty()
        val callBypassLock = header.incomingCall
        val remote = c.enabled && targetReady && (!sms || c.sms.hasRemote && c.sms.applies(header.source, default)) &&
            (callBypassLock || RelayRules.screenAllowed(policy(c, emptySet()), screen()))
        if (!remote && (!sms || !c.sms.localCode)) return skip(when {
            sms && !c.sms.applies(header.source, default) -> "短信来源已变化"
            !targetReady -> "接收设备不可用，请核对指定设备与密钥"
            else -> "手机已解锁"
        })
        val ring = if (systemCall && !header.isClone && (fromPhoneState || context.hasPhoneStateAccess())) {
            systemRings.claim(clock, fromPhoneState) ?: systemRings.pending(clock) ?: return null
        } else null
        return Capture(header, c.revision, generation.get(), clock, if (sms) Mode.FULL else appMode!!,
            sms, sms && remote, if (sms) smsSerial.incrementAndGet() else 0L, targets, systemCall, ring)
    }

    private fun captureCurrent(c: Capture): Boolean {
        val now = store.read()
        val default = defaultSms()
        return c.revision == now.revision && c.generation == generation.get() && clock - c.received in 0..60_000 &&
            connected && granted() && now.sms.applies(c.header.source, default, smsProviders(default)) &&
            RelayRules.safeHeader(c.header, now.filters.ongoing, allowIncomingCall = true)
    }

    private fun stillEligible(p: Capture): Boolean {
        val c = store.read()
        if (c.revision != p.revision || generation.get() != p.generation || clock - p.received !in 0..60_000) return false
        val sourceKey = p.header.sourceId
        if (!c.allowsInstance(sourceKey)) return false
        val targetOk = p.targets.matchesDelivery(c.recipients(sourceKey, p.sms, _view.value.credentialIssues), p.revision, c.revision)
        return when {
            p.sms -> p.smsNetwork && targetOk && captureCurrent(p) && c.sms.applies(p.header.source, defaultSms()) && c.sms.hasRemote && c.enabled &&
                RelayRules.screenAllowed(policy(c, emptySet()), screen())
            p.header.incomingCall -> targetOk && c.enabled && granted() && c.ready &&
                (if (p.ring?.fromPhoneState == true) context.hasPhoneStateAccess() else connected) &&
                (p.ring == null || systemRings.current(p.ring)) &&
                RelayRules.safeHeader(p.header, c.filters.ongoing, allowIncomingCall = true) &&
                (p.systemCall || RelayRules.modeFor(sourceKey, policy(c)) != null)
            else -> targetOk && RelayRules.canInspect(p.header.copy(source = sourceKey), policy(c), screen())
        }
    }

    internal fun offer(capture: Capture, input: MessageInput,
                       excludeFromHistory: Boolean = false): Job? {
        if (capture.ring?.offer(input) == false) return null
        val sourceKey = capture.header.sourceId
        val token = UUID.randomUUID().toString()
        // Maintain ordering per notification, without stalling other conversations during a retry.
        synchronized(stateLock) {
            if (capture.generation != generation.get()) {
                capture.ring?.let(systemRings::abandon)
                return null
            }
            // Ringing must not queue behind a burst of ordinary notifications.
            val deliveries = if (capture.ring != null) ringQueue else queue
            val job = deliveries.enqueue(capture.ring?.let { "ring-${it.started}" } ?: capture.header.key) {
                try {
                    val caller = if (capture.ring != null && capture.mode == Mode.FULL) {
                        val data = capture.ring.resolve((1_200L - (clock - capture.ring.started)).coerceAtLeast(1))
                        if (data != null && stillEligible(capture)) lookupCaller(data)
                        else MessageInput("", "", null)
                    } else input
                    process(capture, caller, token, excludeFromHistory)
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { record(sourceKey, "处理失败", "未能完成转发", capture.received) }
            }
            if (job == null) {
                capture.ring?.let(systemRings::abandon)
                record(sourceKey, "队列已满", "正在处理其他通知", capture.received)
            }
            return job
        }
    }

    private suspend fun process(p: Capture, input: MessageInput, id: String,
                                excludeFromHistory: Boolean) {
        val c = store.read()
        val source = p.header.source
        val sourceKey = p.header.sourceId
        fun skip(why: String) = record(sourceKey, if (why.length > 12) "已跳过" else why, why, p.received)
        fun changed() = skip(when {
            clock - p.received > 60_000 -> "排队超过 60 秒"
            p.ring != null && !systemRings.current(p.ring) -> "响铃已结束"
            !connected && p.ring?.fromPhoneState != true -> "通知监听已断开"
            !granted() -> "通知权限已关闭"
            !p.header.incomingCall && !RelayRules.screenAllowed(policy(store.read(), emptySet()), screen()) -> "手机已解锁"
            else -> "转发条件已改变"
        })
        if (if (p.sms) !captureCurrent(p) else !stillEligible(p)) return changed()
        if (!p.header.incomingCall && !RelayRules.isMessageFresh(p.header, input.messageTime, System.currentTimeMillis(), p.sms)) {
            return skip("旧消息未变更")
        }
        val activeFilters = if (p.header.incomingCall) c.filters.copy(ads = false) else c.filters
        activeFilters.skip(input)?.let { return skip(it) }
        if (p.header.incomingCall && p.ring == null && isRecentCall(p.header.key)) return skip("来电已提醒")
        if (!p.header.incomingCall && c.filters.duplicates && duplicates.contains(p.header, input, System.currentTimeMillis())) {
            return skip("重复通知")
        }
        val baseMessage = if (p.sms) {
            val allowed = stillEligible(p)
            val decision = SmsGuard.decide(c.sms, input, allowed)
            if (decision.transientCode != null && captureCurrent(p)) rememberLocalCode(decision.transientCode, p)
            decision.body ?: return skip(when {
                !allowed && c.enabled && c.sms.hasRemote -> "手机已解锁或转发条件已改变"
                decision.transientCode != null -> "验证码仅供本机复制"
                else -> decision.reason
            })
        } else if (p.header.incomingCall) {
            IncomingCallDetector.message(if (p.ring != null && input.title.isBlank()) Mode.REMINDER else p.mode, input.title, input.text, input.sender)
        } else RelayRules.message(p.mode, input)
        val alias = if (p.sms || p.header.incomingCall) null else c.appAliases[sourceKey]
        val message = AppAliases.applyCustomName(baseMessage, alias, protectedSource = p.sms || p.header.incomingCall)
        if (!stillEligible(p)) return changed()
        val iconChoice = c.appIcons[sourceKey] ?: AppIconChoice.FOLLOW_GLOBAL
        val iconOverride = c.appIconOverrides[sourceKey]
        val visual = AppIconPolicy.attach(message, source, p.sms, store.read().logosEnabled, iconChoice, iconOverride)
        val targets = p.targets.keys
        val slots = if (p.ring != null) ringPermits else permits
        suspend fun deliver(target: String): SubmitKind? {
            val requestId = "$id/$target"
            if (!stillEligible(p)) return null
            val wire = store.envelope(p.revision, target, visual) ?: return null
            suspend fun submit(): SubmitResult? = slots.withPermit {
                if (!stillEligible(p)) return@withPermit null
                try {
                    transport.send(wire, ringing = p.ring != null) { cancel ->
                        synchronized(stateLock) {
                            if (!stillEligible(p)) false
                            else { outstanding[requestId] = Outstanding(false, cancel); true }
                        }
                    }
                } finally { synchronized(stateLock) { outstanding.remove(requestId) } }
            }
            val first = submit() ?: return null
            val wait = first.retryAfterMillis
            if (!p.header.incomingCall && first.kind == SubmitKind.RETRYABLE_REJECT &&
                wait > 0 && clock - p.received + wait < 59_000L) {
                delay(wait)
                return submit()?.kind
            }
            return first.kind
        }
        val outcomes = coroutineScope {
            targets.map { target -> async {
                val kind = try { deliver(target) } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { SubmitKind.UNCERTAIN }
                target to kind
            } }.awaitAll().toMap()
        }
        if (store.read().revision != p.revision || generation.get() != p.generation) return
        val sent = outcomes.filterValues { it == SubmitKind.ACCEPTED }.keys
        if (sent.isEmpty() && !stillEligible(p) && outcomes.values.all { it == null }) return changed()
        val result = SubmitResult(combineDeliveryResults(outcomes.values))
        if (result.kind == SubmitKind.ACCEPTED && p.header.incomingCall) {
            if (p.ring == null) markRecentCall(p.header.key)
        } else if (result.kind == SubmitKind.ACCEPTED) {
            val wallNow = System.currentTimeMillis()
            duplicates.record(p.header, input, wallNow)
            store.saveDedupEntries(duplicates.snapshot(wallNow))
        }
        if (store.read().revision != p.revision || generation.get() != p.generation) return
        setLast(result.kind.asRelayStatus(), clock - p.received)
        val accepted = result.kind == SubmitKind.ACCEPTED
        val destName = sent.joinToString("、") { c.book.find(it)?.name ?: "Bark" }
        val cloneSuffix = if (p.header.isClone) "（应用分身）" else ""
        val (status, detail) = when (result.kind) {
            SubmitKind.ACCEPTED -> when {
                p.ring?.fromPhoneState == true -> "来电已提交" to "检测到电话响铃，已提交至 $destName"
                p.header.incomingCall -> "来电已提交" to "收到来电通知，已提交至 $destName$cloneSuffix"
                !p.sms && p.mode == Mode.FULL && message == RelayRules.generic ->
                    "仅提醒" to if (input.text.isBlank()) "通知未提供正文（发往 $destName）$cloneSuffix" else "已隐藏敏感内容（发往 $destName）$cloneSuffix"
                else -> "已提交" to when {
                    p.sms -> "按短信规则已提交至 $destName"
                    p.mode == Mode.FULL -> "按「全文」已提交至 $destName$cloneSuffix"
                    else -> "按「仅提醒」已提交至 $destName（仅提示有新通知）$cloneSuffix"
                }
            }
            SubmitKind.UNCERTAIN -> "结果未知" to "网络超时或响应异常，未重复发送"
            SubmitKind.RETRYABLE_REJECT -> "发送受限" to "推送服务限制了发送频率"
            else -> "未提交" to "推送服务拒绝请求，请检查设备 Key"
        }
        val historyText = HistoryContentPolicy.accepted(p.mode, p.sms, excludeFromHistory || p.header.incomingCall, accepted, input, baseMessage)
        val breakdown = outcomes.entries.joinToString("\n") { (target, kind) ->
            val name = c.book.find(target)?.name ?: "Bark"
            name + " · " + when (kind) {
                SubmitKind.ACCEPTED -> "已提交"
                SubmitKind.UNCERTAIN -> "结果未知"
                SubmitKind.RETRYABLE_REJECT -> "发送受限"
                SubmitKind.REJECTED -> "未提交"
                null -> "未发出"
            }
        }
        val partial = accepted && sent.size < targets.size
        val failedKey = !accepted && outcomes.values.all { it == null }
        record(sourceKey, when { partial -> "部分成功"; failedKey -> "加密失败"; else -> status },
            if (targets.size > 1 || failedKey) breakdown else detail, p.received, accepted, historyText, outcomes)
        if (outcomes.values.any { it == null } && stillEligible(p)) refreshCredentials()
    }

    private fun rememberLocalCode(code: String, capture: Capture) {
        val entry = LocalCode(code, clock, capture.header.source)
        synchronized(stateLock) {
            if (!captureCurrent(capture) || !store.read().sms.localCode || capture.smsSerial <= latestLocalSerial) return
            latestLocalSerial = capture.smsSerial
            localCode = entry
            _view.update { it.copy(hasLocalSmsCode = true) }
        }
        scope.launch {
            delay(90_000L)
            synchronized(stateLock) {
                if (localCode === entry) clearLocalCode()
            }
        }
    }

    private fun clearLocalCode() {
        synchronized(stateLock) {
            localCode = null
            _view.update { it.copy(hasLocalSmsCode = false) }
        }
    }

    fun copyLocalSmsCode(): Boolean {
        if (!granted() || screen().deviceLocked != false) return false
        synchronized(stateLock) {
            val entry = localCode ?: return false
            val prefs = store.read().sms
            val default = defaultSms()
            if (clock - entry.savedAt !in 0..90_000L || !prefs.localCode || !prefs.applies(entry.source, default, smsProviders(default))) {
                clearLocalCode()
                return false
            }
            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
            val clip = ClipData.newPlainText("Quiet Relay", entry.digits)
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            val copied = runCatching { clipboard.setPrimaryClip(clip) }.isSuccess
            if (copied) clearLocalCode()
            return copied
        }
    }

    suspend fun setSms(ordinary: Boolean, local: Boolean, transmit: Boolean, limited: Boolean, expected: Long = view.value.config.revision, expectedProvider: String? = view.value.defaultSmsPackage): Boolean = withContext(Dispatchers.IO) {
        val old = store.read().sms
        val provider = defaultSms()
        if (provider != expectedProvider || limited && old.provider != provider) return@withContext false
        val senders = if (limited) old.senders.joinToString("\n") else ""
        val config = SmsGuard.configuration(provider, senders, ordinary, local, transmit, limited) ?: return@withContext false
        if (config == old) return@withContext true
        val result = store.setSms(config, expected)
        clearLocalCode()
        cancelPending(false)
        refresh()
        result
    }

    suspend fun setFilters(value: FilterOptions, expected: Long = view.value.config.revision): Boolean = withContext(Dispatchers.IO) {
        if (value == store.read().filters) return@withContext true
        val result = store.setFilters(value, expected)
        clearLocalCode()
        cancelPending(false)
        refresh()
        result
    }

    private fun pauseForKeyProblem(revision: Long) {
        if (store.read().revision == revision) {
            manualPauseSignature = null
            store.enable(revision, false)
            cancelPending(true)
            refresh()
            setLast(RelayStatus.KEY_PROBLEM)
        }
    }

    private fun cancelPending(includeManual: Boolean) {
        synchronized(stateLock) {
            generation.incrementAndGet()
            val cancelled = queue.cancel() + ringQueue.cancel()
            outstanding.entries.removeAll {
                if (includeManual || !it.value.manual) { it.value.cancel(); true } else false
            }
            if (cancelled > 0) record("app.quietrelay.android", "已取消待发任务", "转发条件改变，已停止处理 $cancelled 项")
        }
    }

    private fun setLast(status: RelayStatus, millis: Long? = null) {
        _view.update { it.copy(last = LastResult(status, millis)) }
    }
    // Serialize clears with inserts so previously queued records cannot reappear after clearing.
    internal fun clearHistory(source: String?, done: (Boolean) -> Unit) {
        scope.launch(historyWriter) {
            val ok = try {
                history.clear(source)
                if (source == null) _view.update { it.copy(last = LastResult(RelayStatus.NONE)) }
                refreshHistory()
                !view.value.history.failed
            } catch (_: Exception) {
                historyFailed()
                false
            }
            withContext(Dispatchers.Main) { done(ok) }
        }
    }

    fun setStatsPeriod(period: StatsPeriod) {
        if (_view.value.statsPeriod == period) return
        store.saveStatsPeriod(period)
        _view.update { it.copy(statsPeriod = period) }
    }

    fun previewCredentials(id: String): DeviceCredentials? = store.previewCredentials(id)
    fun revealCredentials(id: String): DeviceCredentials? = store.readCredentials(id)
    fun copySecret(value: String): Boolean {
        if (value.isBlank()) return false
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText("Quiet Relay", value)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        return runCatching { clipboard.setPrimaryClip(clip) }.isSuccess
    }

    suspend fun saveDevice(id: String?, route: RelayTarget, name: String, deviceKey: String?, key: String?, expected: Long = view.value.config.revision): SaveDeviceResult =
        withContext(Dispatchers.IO) {
            val before = store.read()
            val result = store.saveDevice(id, route, name, deviceKey, key, expected)
            finishDeviceChange(before)
            result
        }

    suspend fun forgetDevice(id: String, expected: Long = view.value.config.revision): Boolean = withContext(Dispatchers.IO) {
        val before = store.read()
        val ok = store.forget(id, expected)
        finishDeviceChange(before)
        ok
    }

    suspend fun setAvailable(id: String, value: Boolean, expected: Long = view.value.config.revision): Boolean = withContext(Dispatchers.IO) {
        val before = store.read()
        val ok = store.available(id, value, expected)
        finishDeviceChange(before)
        ok
    }

    private fun finishDeviceChange(before: RelayConfig) {
        val now = store.read()
        if (before.revision != now.revision || before.enabled && !now.enabled) {
            cancelPending(false)
            setLast(RelayStatus.NONE)
        }
        refreshCredentials()
        refresh()
    }

    suspend fun setEnabled(value: Boolean, expected: Long = view.value.config.revision): Boolean = withContext(Dispatchers.IO) {
        refresh()
        if (value && (store.read().selectedIds.all { it in _view.value.credentialIssues } || !_view.value.granted || !connected ||
                store.read().let {
                    it.filterMode == FilterMode.ALLOWLIST && it.rules.isEmpty() && (!it.sms.hasRemote || it.sms.provider != defaultSms())
                })) return@withContext false
        val ok = store.enable(if (value) expected else store.read().revision, value)
        if (ok) {
            manualPauseSignature = if (!value) deliverySignature(store.read()) else null
        }
        cancelPending(false)
        refresh()
        if (!value) setLast(RelayStatus.PAUSED)
        ok
    }

    suspend fun setDefaultMode(mode: Mode): Boolean = withContext(Dispatchers.IO) {
        if (store.read().defaultMode == mode) return@withContext true
        val ok = store.setDefaultMode(mode)
        cancelPending(false)
        refresh()
        ok
    }

    suspend fun setAutoEnableNewApps(enabled: Boolean, currentAllowedNormal: Set<String>, allNormal: Set<String>, expected: Long = view.value.config.revision): Boolean =
        withContext(Dispatchers.IO) {
            val ok = store.setAutoEnableNewApps(enabled, currentAllowedNormal, allNormal, expected)
            cancelPending(false)
            refresh()
            ok
        }

    fun generateContentKey(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#%^&*-_=+"
        val rng = java.security.SecureRandom()
        return buildString(32) {
            repeat(32) { append(alphabet[rng.nextInt(alphabet.length)]) }
        }
    }

    suspend fun setLockOnly(value: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (value == store.read().lockedOnly) return@withContext true
        val ok = store.lockedOnly(value)
        cancelPending(false)
        refresh()
        ok
    }

    private fun isRecentCall(key: String): Boolean = synchronized(stateLock) {
        val now = clock
        recentCalls.entries.removeAll { now - it.value !in 0L..30_000L }
        key in recentCalls
    }

    private fun markRecentCall(key: String) = synchronized(stateLock) {
        val now = clock
        recentCalls.entries.removeAll { now - it.value !in 0L..30_000L }
        recentCalls[key] = now
        while (recentCalls.size > 32) recentCalls.remove(recentCalls.keys.first())
    }

    suspend fun setOnboardingDone(done: Boolean): Boolean = withContext(Dispatchers.IO) {
        val ok = store.setOnboardingDone(done)
        if (ok) _view.update { it.copy(config = store.read()) }
        ok
    }

    suspend fun setLogos(value: Boolean): Boolean = withContext(Dispatchers.IO) {
        val ok = store.logos(value)
        refresh()
        ok
    }

    suspend fun setRule(source: String, mode: Mode?, expected: Long = view.value.config.revision): Boolean = withContext(Dispatchers.IO) {
        if (mode != null && RelayRules.blocked(source, systemBlocklist())) return@withContext false
        if (store.read().rules[source] == mode) return@withContext true
        val ok = store.setRule(source, mode, expected)
        cancelPending(false)
        refresh()
        ok
    }

    suspend fun setLocalAppearance(source: String, appearance: LocalAppearance?, expected: LocalAppearance? = view.value.config.localAppearance[source]): Boolean = withContext(Dispatchers.IO) {
        val ok = store.setLocalAppearance(source, appearance, expected)
        if (ok) _view.update { it.copy(config = store.read()) }
        ok
    }

    suspend fun setAppTarget(source: String, deviceId: String?, expected: Long = view.value.config.revision): Boolean = withContext(Dispatchers.IO) {
        if (deviceId != null && (deviceId in view.value.credentialIssues ||
            SourcePolicy.classify(SourceKey.basePackage(source), smsProviders()) != SourceLimit.NONE)) return@withContext false
        if (store.read().appTargets[source] == deviceId) return@withContext true
        val ok = store.setAppTarget(source, deviceId, expected)
        if (ok) cancelPending(false)
        refresh()
        ok
    }

    suspend fun setSmsTarget(deviceId: String?, expected: Long = view.value.config.revision): Boolean = withContext(Dispatchers.IO) {
        if (deviceId != null && deviceId in view.value.credentialIssues) return@withContext false
        if (store.read().smsTargetId == deviceId) return@withContext true
        val ok = store.setSmsTarget(deviceId, expected)
        if (ok) cancelPending(false)
        refresh()
        ok
    }

    suspend fun sendTest(id: String): String = withContext(Dispatchers.IO) {
        val d = store.read().book.find(id)?.takeIf { it.available } ?: return@withContext "请先启用这台设备"
        val wire = store.probeEnvelope(id, d.keyVersion, DisplayMessage("Quiet Relay", "测试通知已到达"))
            ?: return@withContext "密钥不可用，请重新设置"
        val start = clock
        val token = UUID.randomUUID().toString()
        try {
            val result = transport.send(wire) { cancel ->
                synchronized(stateLock) {
                    val current = store.read().book.find(id)
                    if (current?.keyVersion != d.keyVersion || !current.available) false
                    else { outstanding[token] = Outstanding(true, cancel); true }
                }
            }
            val accepted = result.kind == SubmitKind.ACCEPTED
            val msg = when (result.kind) {
                SubmitKind.ACCEPTED -> "测试已提交，请在设备上查看"
                SubmitKind.UNCERTAIN -> "测试结果未知，请检查网络"
                else -> "测试被拒绝，请检查设备 Key"
            }
            record("", if (accepted) "测试已提交" else "测试未确认", msg, start, success = accepted, outcomes = mapOf(id to result.kind))
            msg
        } finally { synchronized(stateLock) { outstanding.remove(token) } }
    }

    private fun userIdOf(user: UserHandle): Int = runCatching {
        user.javaClass.getMethod("getIdentifier").invoke(user) as Int
    }.getOrElse { user.hashCode() }

    private fun discoverClones(): Map<String, String> = runCatching {
        val launcher = context.getSystemService(LauncherApps::class.java)
        val users = context.getSystemService(android.os.UserManager::class.java)
        val mine = userIdOf(Process.myUserHandle())
        buildMap {
            for (profile in launcher.profiles) {
                if (ProfilePolicy.classify(userIdOf(profile), mine) != ProfileKind.CLONE) continue
                runCatching {
                    val serial = users.getSerialNumberForUser(profile)
                    if (serial >= 0) launcher.getActivityList(null, profile).forEach {
                        val pkg = it.applicationInfo.packageName
                        if (!SourcePolicy.isSelf(pkg)) put(SourceKey.instance(pkg, serial), it.label.toString())
                    }
                }
            }
        }
    }.getOrDefault(emptyMap())

    @Suppress("DEPRECATION")
    suspend fun iconPickerOptions(options: List<AppOption>): List<AppOption> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val providers = smsProviders()
        val installed = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
            .filter { it.icon != 0 && !SourcePolicy.isSelf(it.packageName) }
            .map { AppOption(it.loadLabel(pm).toString(), it.packageName, SourcePolicy.classify(it.packageName, providers)) }
        val candidates = (options + installed).filter { it.pkg.isNotBlank() }
        // The placeholder has no Android icon. Keep the catalog SMS mark available for Bark.
        val fallback = if (candidates.none { it.limit == SourceLimit.SMS })
            listOf(AppOption("短信", "com.android.mms", SourceLimit.SMS)) else emptyList()
        (candidates + fallback)
            .distinctBy { it.pkg }.sortedBy { it.name.lowercase() }
    }

    @Suppress("DEPRECATION")
    suspend fun options(): List<AppOption> = withContext(Dispatchers.IO) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pm = context.packageManager
        val nativeSms = defaultSms()
        smsCandidates = runCatching {
            pm.queryBroadcastReceivers(Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION), 0)
                .mapNotNull { it.activityInfo?.packageName }.toSet()
        }.getOrDefault(emptySet())
        val sms = smsCandidates + setOfNotNull(nativeSms, store.read().sms.provider)
        val discovered = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
            .mapNotNull { entry ->
                val pkg = entry.activityInfo?.packageName ?: return@mapNotNull null
                if (SourcePolicy.isSelf(pkg)) null else AppOption(entry.loadLabel(pm).toString(), pkg, SourcePolicy.classify(pkg, sms), pkg == nativeSms)
            }
        val clones = discoverClones()
        fun independentOption(sourceKey: String): AppOption {
            val basePkg = SourceKey.basePackage(sourceKey)
            val isClone = SourceKey.isClone(sourceKey)
            val name = runCatching { pm.getApplicationInfo(basePkg, 0).loadLabel(pm).toString() }
                .getOrDefault(if (basePkg == nativeSms) "系统默认短信应用" else basePkg)
            return AppOption(clones[sourceKey] ?: name, sourceKey, SourcePolicy.classify(basePkg, sms), !isClone && basePkg == nativeSms, isClone)
        }
        clones.keys.forEach { store.addCloneSource(it) }
        if (store.migrateKnownClones(clones.keys)) {
            cancelPending(false)
            refresh()
        }
        val cfg = store.read()
        val recentSources = runCatching { history.sources() }.getOrDefault(emptyList())
        val autoClones = clones.keys
        val persistedClones = cfg.knownCloneSources.filter { it.contains("@clone:") }
        val extraKeys = sms + cfg.rules.keys + cfg.blockedApps + cfg.appAliases.keys +
            cfg.appTargets.keys + cfg.localAppearance.keys + cfg.appIcons.keys + cfg.appIconOverrides.keys + recentSources + autoClones + persistedClones
        val known = (discovered + extraKeys.filterNot { it.endsWith(SourceKey.CLONE_SUFFIX) || SourcePolicy.isSelf(SourceKey.basePackage(it)) }.map(::independentOption))
            .distinctBy { it.pkg }
        val hasPrimaryMms = known.any { !it.isClone && it.pkg == "com.android.mms" }
        val deduped = if (hasPrimaryMms) known.filterNot { !it.isClone && it.pkg == SourcePolicy.MMS_SERVICE } else known
        val visible = if (deduped.none { it.limit == SourceLimit.SMS }) deduped + AppOption("短信", "", SourceLimit.SMS) else deduped
        visible.sortedWith(compareByDescending<AppOption> { it.defaultSms }.thenBy { it.name.lowercase() }.thenBy { it.isClone })
    }

    private fun SubmitKind.asRelayStatus() = when (this) {
        SubmitKind.ACCEPTED -> RelayStatus.SENT
        SubmitKind.REJECTED, SubmitKind.RETRYABLE_REJECT -> RelayStatus.REJECTED
        SubmitKind.UNCERTAIN -> RelayStatus.UNCERTAIN
    }
}
