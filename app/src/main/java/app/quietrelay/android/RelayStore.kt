package app.quietrelay.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.quietrelay.android.core.*
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

enum class StatsPeriod(val label: String) {
    TODAY("今天"),
    WEEK("近 7 天"),
    MONTH("近 30 天")
}

data class LocalAppearance(val name: String = "", val icon: String = "")

data class RelayConfig(
    val revision: Long = 0, val book: DeviceBook = DeviceBook(), val enabled: Boolean = false,
    val lockedOnly: Boolean = true, val rules: Map<String, Mode> = emptyMap(),
    val logosEnabled: Boolean = true, val sms: SmsPreferences = SmsPreferences(),
    val filters: FilterOptions = FilterOptions(),
    val filterMode: FilterMode = FilterMode.ALLOWLIST,
    val blockedApps: Set<String> = emptySet(),
    val appTargets: Map<String, String> = emptyMap(),
    val smsTargetId: String? = null,
    val appAliases: Map<String, String> = emptyMap(),
    val defaultMode: Mode = Mode.FULL,
    val appIcons: Map<String, AppIconChoice> = emptyMap(),
    val cloneApps: Boolean = true,
    val appIconOverrides: Map<String, String> = emptyMap(),
    val knownCloneSources: Set<String> = emptySet(),
    val localAppearance: Map<String, LocalAppearance> = emptyMap(),
    val extraReceivers: Set<String> = emptySet(),
    val retentionDays: Int = 0,
    val onboardingDone: Boolean = false,
    val selection: Selection? = null, val cloneGrants: Set<String> = emptySet(),
    val storageBlocked: Boolean = false, val mappedClones: Set<String> = emptySet()
) {
    // A missing local entry follows the receiver. An empty entry uses Android's original appearance.
    fun localName(pkg: String): String? = (localAppearance[pkg]?.name ?: appAliases[pkg])?.ifBlank { null }
    fun localIcon(pkg: String): String = (localAppearance[pkg]?.icon ?: appIconOverrides[pkg]).orEmpty()
        .ifBlank { SourceKey.basePackage(pkg) }

    val hasForwardingRules: Boolean get() = filterMode != FilterMode.ALLOWLIST || rules.isNotEmpty() || sms.hasRemote
    val selectedIds get() = selection?.ids ?: migrateSelection(book, extraReceivers, emptySet()).ids
    val verified get() = ready && selectedIds.all { book.find(it)?.verified == true }
    val ready get() = !storageBlocked && selectedIds.any { book.find(it)?.available == true }
    fun recipients(source: String, sms: Boolean, invalid: Set<String>) =
        resolveRecipients(book, selectedIds, if (sms) smsTargetId else appTargets[source], enabled && !storageBlocked, invalid)
    fun allowsInstance(key: String): Boolean {
        val legacy = SourceKey.key(SourceKey.basePackage(key), true)
        if (SourceKey.isClone(key) && legacy in appTargets && key !in appTargets) return false
        val guarded = legacy in mappedClones && key !in mappedClones || legacy in rules || legacy in blockedApps || legacy in appTargets || legacy in appAliases ||
            legacy in appIcons || legacy in appIconOverrides
        return cloneAllowed(key, cloneApps && !guarded, cloneGrants)
    }
    fun bindingsTo(id: String): Int = appTargets.values.count { it == id } + if (smsTargetId == id) 1 else 0
    fun deliveryIds(source: String, sms: Boolean): List<String> {
        return resolveRecipients(book, selectedIds, if (sms) smsTargetId else appTargets[source], true).keys.toList()
    }
}

enum class SaveDeviceResult { SAVED, INVALID, DUPLICATE, UNAVAILABLE }
data class DeviceCredentials(val routeKey: String, val contentKey: String)

internal class RelayStore(context: Context) {
    private val prefs = context.getSharedPreferences("relay_v1", Context.MODE_PRIVATE)
    private val vault = LocalVault()
    private val pkgShape = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
    private val nameStyle = Regex("[\\p{Cc}\\p{Cf}]")
    private val bookKey = "device_book_v3"
    private val legacyBookKey = "device_book_v2"
    private val appIconKey = "app_icon_choices_v1"
    private val appIconOverrideKey = "app_icon_overrides_v1"
    private val knownCloneKey = "known_clone_sources_v1"
    private var blobs: Map<String, String> = emptyMap()
    private var current: RelayConfig = synchronized(RelayStore::class.java) { load() }

    @Synchronized fun read(): RelayConfig = current

    private fun load(): RelayConfig {
        val revision = prefs.getLong("revision", 0)
        val migrated = prefs.contains("selection_v3")
        var invalidRoutes = migrated && !prefs.contains(bookKey)
        val rules = runCatching {
            val j = JSONObject(prefs.getString("rules", "{}") ?: "{}")
            j.keys().asSequence().mapNotNull { key ->
                if (!SourceKey.validKey(key)) null else key to Mode.valueOf(j.getString(key))
            }.toMap()
        }.getOrElse { invalidRoutes = true; emptyMap() }
        val lockedOnly = prefs.getBoolean("locked_only", true)
        val book = (prefs.getString(bookKey, null) ?: prefs.getString(legacyBookKey, null))?.let { json ->
            runCatching {
                val root = JSONObject(json)
                val rows = root.getJSONArray("devices")
                val decoded = (0 until rows.length().coerceAtMost(DeviceBook.Limit)).map { index ->
                    val row = rows.getJSONObject(index)
                    val device = Destination(row.getString("id"), RelayTarget.valueOf(row.getString("route")),
                        row.getString("name"), row.getLong("keyVersion"), row.getBoolean("available"),
                        row.getBoolean("locked"), row.getBoolean("unlocked"))
                    device to row.getString("vault")
                }
                val unique = decoded.distinctBy { it.first.id }
                require(unique.size == rows.length() && unique.none { it.first.id.isBlank() })
                blobs = unique.associate { it.first.id to it.second }
                DeviceBook(unique.map { it.first },
                    root.optString("primary").takeIf { id -> unique.any { it.first.id == id } })
            }.getOrElse { invalidRoutes = true; DeviceBook() }
        } ?: migrateLegacy()
        // Read after migrateLegacy() so genuine legacy upgrades keep logos_enabled=false and ALLOWLIST.
        val logos = prefs.getBoolean("logos_enabled", true)
        val sms = readSms()
        val filters = readFilters()
        if (filters == null) invalidRoutes = true
        val filterMode = prefs.getString("filter_mode", null)?.let {
            runCatching { FilterMode.valueOf(it) }.getOrElse { invalidRoutes = true; FilterMode.ALLOWLIST }
        } ?: FilterMode.BLOCKLIST
        // An existing catch-all rule keeps its old privacy behavior; newly enabled sources default to full.
        val defaultMode = prefs.getString("default_mode_v1", null)?.let { runCatching { Mode.valueOf(it) }.getOrNull() }
            ?: if (filterMode != FilterMode.ALLOWLIST && prefs.contains("filter_mode")) Mode.REMINDER else Mode.FULL
        val blockedApps = runCatching {
            val arr = JSONArray(prefs.getString("blocked_apps", "[]") ?: "[]")
            (0 until arr.length()).mapNotNull { idx ->
                arr.optString(idx).takeIf(SourceKey::validKey)
            }.toSet()
        }.getOrElse { invalidRoutes = true; emptySet() }
        val appTargets = runCatching {
            val j = JSONObject(prefs.getString("app_targets_v1", "{}") ?: "{}")
            j.keys().asSequence().mapNotNull { key ->
                val devId = j.optString(key)
                if (SourceKey.validKey(key)) key to devId else null
            }.toMap()
        }.getOrElse { invalidRoutes = true; emptyMap() }
        val smsTargetId = prefs.getString("sms_target_v1", null)?.takeIf { it.isNotEmpty() }
        val aliases = prefs.getString("app_aliases_v1", null)?.let { sealed ->
            runCatching {
                val j = JSONObject(vault.open(sealed))
                j.keys().asSequence().take(120).mapNotNull { key ->
                    if (!SourceKey.validKey(key) || SourcePolicy.classify(SourceKey.basePackage(key), emptySet()) != SourceLimit.NONE) null
                    else AppAliases.normalize(j.optString(key)).takeUnless { it.isNullOrEmpty() }?.let { key to it }
                }.toMap()
            }.getOrDefault(emptyMap())
        }.orEmpty()
        val hasRules = filterMode != FilterMode.ALLOWLIST || rules.isNotEmpty() || sms.hasRemote
        val cloneApps = prefs.getBoolean("clone_apps_v1", true)
        val appIconOverrides = AppIconPolicy.readOverrides(prefs.getString(appIconOverrideKey, null))
        val knownCloneSources = runCatching {
            val arr = JSONArray(prefs.getString(knownCloneKey, "[]") ?: "[]")
            (0 until arr.length().coerceAtMost(120)).mapNotNull { idx ->
                arr.optString(idx).takeIf(SourceKey::validKey)
            }.toSet()
        }.getOrDefault(emptySet())
        val selection = if (migrated) Selection(prefs.getStringSet("selection_v3", emptySet()).orEmpty().toSet(),
            prefs.getBoolean("review_v3", false))
        else migrateSelection(book, prefs.getStringSet("extra_receivers", emptySet()).orEmpty(), invalidKeys(book))
        val active = selection.ids.any { book.find(it)?.available == true } && hasRules && !invalidRoutes &&
            filters != null && prefs.getBoolean("enabled", false)
        val stored = migrated || !invalidRoutes && prefs.edit().putString(bookKey, encodeBook(book.copy(primaryId = null), blobs)).putStringSet("selection_v3", selection.ids)
            .putBoolean("review_v3", selection.review).putBoolean("enabled", active)
            .putLong("revision", revision + 1).commit()
        return RelayConfig(if (migrated || !stored) revision else revision + 1, book.copy(primaryId = null), stored && active, lockedOnly, rules, logos, sms,
            filters ?: FilterOptions(), filterMode, blockedApps, appTargets, smsTargetId, aliases, defaultMode,
            AppIconPolicy.read(prefs.getString(appIconKey, null)), cloneApps,
            appIconOverrides, knownCloneSources, readAppearance(),
            emptySet(), prefs.getInt("retention_days", 0).takeIf { it in retentionOptions } ?: 0,
            if (prefs.contains("onboarding_done_v1")) prefs.getBoolean("onboarding_done_v1", false)
            else book.devices.isNotEmpty(), selection, prefs.getStringSet("clone_grants", emptySet()).orEmpty().toSet(), !stored || invalidRoutes, prefs.getStringSet("mapped_clones_v3", emptySet()).orEmpty().toSet())
    }

    @Synchronized fun selectRecipients(ids: Set<String>, expected: Long, pause: Boolean): Boolean {
        val invalid = credentialIssues()
        if (current.storageBlocked || expected != current.revision ||
            ids.isEmpty() && current.enabled && !pause ||
            ids.any { current.book.find(it)?.available != true || it in invalid }) return false
        val next = current.copy(selection = Selection(ids.toSet()), enabled = current.enabled && ids.isNotEmpty())
        return update(next, prefs.edit().putStringSet("selection_v3", ids.toSet())
            .putBoolean("review_v3", false).putBoolean("enabled", next.enabled))
    }

    @Synchronized fun setRetention(days: Int): Boolean {
        if (days !in retentionOptions || !prefs.edit().putInt("retention_days", days).commit()) return false
        current = current.copy(retentionDays = days)
        return true
    }

    private fun readAppearance(): Map<String, LocalAppearance> = runCatching {
        val data = JSONObject(vault.open(prefs.getString("local_appearance_v1", null) ?: return emptyMap()))
        data.keys().asSequence().filter(AppIconPolicy::canConfigure).associateWith { pkg ->
            val row = data.getJSONObject(pkg)
            LocalAppearance(AppAliases.normalize(row.optString("name")).orEmpty(),
                row.optString("icon").takeIf { it == "android" || pkgShape.matches(it) }.orEmpty())
        }
    }.getOrDefault(emptyMap())

    @Synchronized fun setLocalAppearance(source: String, appearance: LocalAppearance?,
        expected: LocalAppearance? = current.localAppearance[source]): Boolean {
        if (current.localAppearance[source] != expected) return false
        if (!AppIconPolicy.canConfigure(source)) return false
        if (appearance != null && (AppAliases.normalize(appearance.name) != appearance.name ||
            appearance.icon.isNotEmpty() && appearance.icon != "android" && !pkgShape.matches(appearance.icon))) return false
        val next = if (appearance == null) current.localAppearance - source else current.localAppearance + (source to appearance)
        val json = JSONObject()
        next.forEach { (key, value) -> json.put(key, JSONObject().put("name", value.name).put("icon", value.icon)) }
        val sealed = runCatching { vault.seal(json.toString()) }.getOrNull() ?: return false
        if (!prefs.edit().putString("local_appearance_v1", sealed).commit()) return false
        // Local display changes never invalidate a pending delivery.
        current = current.copy(localAppearance = next)
        return true
    }

    private fun migrateLegacy(): DeviceBook {
        val routeName = prefs.getString("target", null) ?: return DeviceBook()
        val route = runCatching { RelayTarget.valueOf(routeName) }.getOrNull() ?: return DeviceBook()
        val earlierVault = prefs.getString("vault", null) ?: return DeviceBook()
        val device = Destination("legacy-device", route, defaultName(route), lockedChecked =
            prefs.getBoolean("verified_locked", false), unlockedChecked = prefs.getBoolean("verified_unlocked", false))
        val book = DeviceBook(listOf(device), device.id)
        val oldBlobs = mapOf(device.id to earlierVault)
        val editor = prefs.edit().putString(legacyBookKey, encodeBook(book, oldBlobs))
        // Legacy single-device installs omitted logos_enabled and filter_mode; preserve conservative
        // defaults so migration never silently enables logos or widens ALLOWLIST to BLOCKLIST.
        if (!prefs.contains("logos_enabled")) editor.putBoolean("logos_enabled", false)
        if (!prefs.contains("filter_mode")) editor.putString("filter_mode", FilterMode.ALLOWLIST.name)
        if (!prefs.contains("sms_default_applied_v1")) editor.putBoolean("sms_default_applied_v1", true)
        if (!prefs.contains("onboarding_done_v1")) editor.putBoolean("onboarding_done_v1", true)
        val ok = editor.commit()
        if (ok) {
            blobs = oldBlobs
            return book
        }
        // Do not delete or decrypt the legacy record if migration storage fails.
        return DeviceBook()
    }

    private fun defaultName(route: RelayTarget): String = if (route == RelayTarget.PHONE) "手机" else "手表"

    private fun encodeBook(book: DeviceBook, secrets: Map<String, String>): String {
        val entries = JSONArray()
        book.devices.forEach { d ->
            entries.put(JSONObject().put("id", d.id).put("route", d.route.name)
                .put("name", d.name).put("keyVersion", d.keyVersion).put("available", d.available)
                .put("locked", d.lockedChecked).put("unlocked", d.unlockedChecked)
                .put("vault", secrets.getValue(d.id)))
        }
        return JSONObject().put("devices", entries).put("primary", book.primaryId ?: "").toString()
    }

    private fun persistBook(book: DeviceBook, nextBlobs: Map<String, String> = blobs,
        invalidateDelivery: Boolean = false, enabled: Boolean = current.enabled): Boolean {
        if (current.storageBlocked) return false
        val ids = current.selectedIds.filterTo(mutableSetOf()) {
            book.find(it)?.available == true && book.find(it)?.keyVersion == current.book.find(it)?.keyVersion
        }
        val next = current.copy(book = book, selection = Selection(ids, current.selection?.review == true),
            revision = current.revision + if (invalidateDelivery || ids != current.selectedIds) 1 else 0,
            enabled = enabled && ids.isNotEmpty() && current.hasForwardingRules)
        val ok = prefs.edit().putStringSet("selection_v3", ids).putString(bookKey, encodeBook(book, nextBlobs))
            .putBoolean("enabled", next.enabled).putLong("revision", next.revision).commit()
        if (ok) { current = next; blobs = nextBlobs }
        else { current = current.copy(enabled = false, storageBlocked = true) }
        return ok
    }

    @Synchronized fun saveDevice(id: String?, route: RelayTarget, rawName: String,
        newDeviceKey: String?, newContentKey: String?, expected: Long = current.revision): SaveDeviceResult {
        if (expected != current.revision || current.storageBlocked) return SaveDeviceResult.UNAVAILABLE
        val prior = id?.let(current.book::find)
        if (id != null && prior == null || id == null && current.book.devices.size >= DeviceBook.Limit) return SaveDeviceResult.UNAVAILABLE
        val name = rawName.replace(nameStyle, "").trim().take(36).ifBlank { defaultName(route) }
        if (prior != null && newDeviceKey == null && newContentKey == null && prior.route == route) {
            val book = current.book.save(prior.copy(name = name)) ?: return SaveDeviceResult.UNAVAILABLE
            return if (persistBook(book)) SaveDeviceResult.SAVED else SaveDeviceResult.UNAVAILABLE
        }
        val previous = prior?.let { openCredentials(it.id) }
        val routeKey = if (newDeviceKey != null) BarkCodec.parseRouteKey(newDeviceKey) ?: return SaveDeviceResult.INVALID else previous?.optString("d").orEmpty()
        val contentKey = newContentKey ?: previous?.optString("c").orEmpty()
        if (!BarkCodec.validRouteKey(routeKey) || !BarkCodec.validContentKey(contentKey)) return SaveDeviceResult.INVALID
        if (current.book.devices.any { it.id != id && openCredentials(it.id)?.optString("d") == routeKey })
            return SaveDeviceResult.DUPLICATE
        val keysChanged = prior == null || previous?.optString("d") != routeKey || previous.optString("c") != contentKey
        val credentialsChanged = keysChanged || prior.route != route
        val device = when {
            prior == null -> Destination(UUID.randomUUID().toString(), route, name)
            credentialsChanged -> prior.rotated(route, name)
            else -> prior.copy(name = name)
        }
        val nextBlobs = if (credentialsChanged) {
            val sealed = runCatching { vault.seal(JSONObject().put("d", routeKey).put("c", contentKey).toString()) }
                .getOrNull() ?: return SaveDeviceResult.UNAVAILABLE
            blobs + (device.id to sealed)
        } else blobs
        val newBook = current.book.save(device)?.copy(primaryId = null) ?: return SaveDeviceResult.UNAVAILABLE
        val changed = prior != null && credentialsChanged
        val safeBook = if (changed) newBook.copy(devices = newBook.devices.map {
            if (it.id == id) it.copy(available = false) else it
        }) else newBook
        return if (persistBook(safeBook, nextBlobs, true))
            SaveDeviceResult.SAVED else SaveDeviceResult.UNAVAILABLE
    }

    @Synchronized fun available(id: String, value: Boolean, expected: Long = current.revision): Boolean {
        if (expected != current.revision) return false
        val device = current.book.find(id) ?: return false
        if (value && id in credentialIssues()) return false
        return persistBook(current.book.save(device.copy(available = value)) ?: return false, invalidateDelivery = true)
    }

    @Synchronized fun forget(id: String, expected: Long = current.revision): Boolean {
        if (expected != current.revision) return false
        if (current.book.find(id) == null || current.bindingsTo(id) != 0) return false
        return persistBook(current.book.remove(id), blobs - id, true)
    }

    @Synchronized fun markVerified(id: String, version: Long, state: PhoneState): Boolean {
        val d = current.book.find(id)?.takeIf { it.keyVersion == version } ?: return false
        val changed = if (state == PhoneState.LOCKED) d.copy(lockedChecked = true) else d.copy(unlockedChecked = true)
        val book = current.book.save(changed) ?: return false
        return persistBook(book)
    }

    @Synchronized fun enable(expectedRevision: Long, enabled: Boolean): Boolean {
        if (current.revision != expectedRevision || enabled && (!current.ready || !current.hasForwardingRules)) return false
        return update(current.copy(enabled = enabled), prefs.edit().putBoolean("enabled", enabled))
    }

    @Synchronized fun lockedOnly(value: Boolean): Boolean =
        update(current.copy(lockedOnly = value), prefs.edit().putBoolean("locked_only", value))

    @Synchronized fun logos(value: Boolean): Boolean {
        if (!prefs.edit().putBoolean("logos_enabled", value).commit()) return false
        current = current.copy(logosEnabled = value)
        return true
    }

    @Synchronized fun setOnboardingDone(done: Boolean): Boolean {
        if (!prefs.edit().putBoolean("onboarding_done_v1", done).commit()) return false
        // Onboarding state never invalidates pending deliveries or pauses forwarding.
        current = current.copy(onboardingDone = done)
        return true
    }

    @Synchronized fun hasSmsConfig(): Boolean =
        prefs.contains("sms_scope_v1") || prefs.getBoolean("sms_default_applied_v1", false)

    @Synchronized fun markSmsDefaultApplied(): Boolean =
        prefs.edit().putBoolean("sms_default_applied_v1", true).commit()

    @Synchronized fun credentialIssues(): Set<String> = invalidKeys(current.book)
    private fun invalidKeys(book: DeviceBook) = book.devices.filter { d ->
        val keys = openCredentials(d.id)
        keys == null || !BarkCodec.validRouteKey(keys.optString("d")) ||
            !BarkCodec.validContentKey(keys.optString("c"))
    }.mapTo(mutableSetOf()) { it.id }

    @Synchronized fun setFilters(value: FilterOptions, expected: Long = current.revision): Boolean {
        if (expected != current.revision) return false
        if (!value.valid()) return false
        if (value == current.filters) return true
        val sealed = runCatching {
            vault.seal(JSONObject().put("ads", value.ads).put("duplicates", value.duplicates)
                .put("ongoing", value.ongoing).put("keywords", JSONArray(value.keywords.toList()))
                .put("blockedSenders", JSONArray(value.blockedSenders.toList())).toString())
        }.getOrNull() ?: return false
        return update(current.copy(filters = value), prefs.edit().putString("filters_v1", sealed))
    }

    private fun readFilters(): FilterOptions? {
        val record = prefs.getString("filters_v1", null) ?: return FilterOptions()
        return runCatching {
            val json = JSONObject(vault.open(record))
            fun entries(key: String): Set<String> {
                val list = json.getJSONArray(key)
                return (0 until list.length()).mapTo(mutableSetOf()) { list.getString(it) }
            }
            FilterOptions(json.getBoolean("ads"), json.getBoolean("duplicates"), json.getBoolean("ongoing"),
                entries("keywords"), entries("blockedSenders")).takeIf { it.valid() }
        }.getOrNull()
    }

    @Synchronized fun setRule(source: String, mode: Mode?, expected: Long = current.revision): Boolean {
        if (expected != current.revision) return false
        if (!SourceKey.validKey(source)) return false
        val rules = current.rules.toMutableMap()
        if (mode == null) rules.remove(source) else rules[source] = mode
        val serialized = JSONObject().also { obj -> rules.forEach { (k, v) -> obj.put(k, v.name) } }
        val change = prefs.edit().putString("rules", serialized.toString())
        val hasForwardingRules = current.filterMode != FilterMode.ALLOWLIST || rules.isNotEmpty() || current.sms.hasRemote
        if (!hasForwardingRules) change.putBoolean("enabled", false)
        return update(current.copy(rules = rules, enabled = current.enabled && hasForwardingRules), change)
    }

    @Synchronized fun setFilterMode(mode: FilterMode): Boolean {
        if (current.filterMode == mode) return true
        val hasForwardingRules = mode != FilterMode.ALLOWLIST || current.rules.isNotEmpty() || current.sms.hasRemote
        val enabled = current.enabled && hasForwardingRules
        return update(current.copy(filterMode = mode, enabled = enabled),
            prefs.edit().putString("filter_mode", mode.name).putString("default_mode_v1", current.defaultMode.name).putBoolean("enabled", enabled))
    }

    @Synchronized fun setDefaultMode(mode: Mode): Boolean {
        if (current.defaultMode == mode) return true
        return update(
            current.copy(defaultMode = mode),
            prefs.edit().putString("default_mode_v1", mode.name)
        )
    }

    @Synchronized fun setAutoEnableNewApps(enabled: Boolean, currentAllowedNormal: Set<String>, allNormal: Set<String>, expected: Long = current.revision): Boolean {
        if (current.revision != expected || !allNormal.containsAll(currentAllowedNormal)) return false
        val targetMode = if (enabled) FilterMode.BLOCKLIST else FilterMode.ALLOWLIST
        if (current.filterMode == targetMode) return true
        return if (enabled) {
            val nextBlocked = (current.blockedApps - allNormal) + allNormal.filter { SourceKey.validKey(it) && it !in currentAllowedNormal }
            val arr = JSONArray().also { a -> nextBlocked.forEach(a::put) }
            update(
                current.copy(filterMode = FilterMode.BLOCKLIST, blockedApps = nextBlocked),
                prefs.edit()
                    .putString("filter_mode", FilterMode.BLOCKLIST.name)
                    .putString("default_mode_v1", current.defaultMode.name)
                    .putString("blocked_apps", arr.toString())
            )
        } else {
            val nextRules = currentAllowedNormal.filter { SourceKey.validKey(it) }
                .associateWith { current.rules[it] ?: RelayRules.defaultModeFor(it, current.defaultMode) }
            val serialized = JSONObject().also { obj -> nextRules.forEach { (k, v) -> obj.put(k, v.name) } }
            val hasRules = nextRules.isNotEmpty() || current.sms.hasRemote
            val nextEnabled = current.enabled && hasRules
            update(
                current.copy(filterMode = FilterMode.ALLOWLIST, rules = nextRules, enabled = nextEnabled),
                prefs.edit()
                    .putString("filter_mode", FilterMode.ALLOWLIST.name)
                    .putString("default_mode_v1", current.defaultMode.name)
                    .putString("rules", serialized.toString())
                    .putBoolean("enabled", nextEnabled)
            )
        }
    }

    @Synchronized fun changeSources(ids: Set<String>, allowed: Boolean, expected: Long): Boolean {
        if (expected != current.revision || ids.isEmpty() || ids.any {
            !SourceKey.validKey(it) || RelayRules.blocked(it) || it.endsWith(SourceKey.CLONE_SUFFIX)
        }) return false
        if (allowed && ids.any { SourceKey.isClone(it) && SourceKey.key(SourceKey.basePackage(it), true) in current.appTargets && it !in current.appTargets }) return false
        val grants = if (allowed) current.cloneGrants + ids.filter(SourceKey::isClone) else current.cloneGrants - ids
        val rules = current.rules.toMutableMap()
        val mode = if (current.filterMode == FilterMode.ALL) FilterMode.BLOCKLIST else current.filterMode
        if (mode == FilterMode.ALLOWLIST) ids.forEach {
            if (allowed) rules.putIfAbsent(it, RelayRules.defaultModeFor(it, current.defaultMode)) else rules.remove(it)
        }
        val blocked = if (allowed) current.blockedApps - ids else current.blockedApps + ids
        val enabled = current.enabled && (mode != FilterMode.ALLOWLIST || rules.isNotEmpty() || current.sms.hasRemote)
        return update(current.copy(rules = rules, blockedApps = blocked, filterMode = mode, cloneGrants = grants, enabled = enabled),
            prefs.edit().putString("rules", JSONObject(rules.mapValues { it.value.name }).toString())
                .putString("blocked_apps", JSONArray(blocked).toString()).putStringSet("clone_grants", grants)
                .putString("default_mode_v1", current.defaultMode.name).putString("filter_mode", mode.name).putBoolean("enabled", enabled))
    }

    @Synchronized fun saveRemote(source: String, raw: String, choice: AppIconChoice, icon: String?, expected: Long): Boolean {
        if (current.revision != expected || !AppIconPolicy.canConfigure(source)) return false
        val alias = AppAliases.normalize(raw) ?: return false
        if (alias.isNotEmpty() && RelayRules.blocked(source)) return false
        val aliases = if (alias.isEmpty()) current.appAliases - source else current.appAliases + (source to alias)
        val resolvedChoice = if (icon != null) AppIconChoice.APP_ICON else choice
        val icons = if (resolvedChoice == AppIconChoice.FOLLOW_GLOBAL) current.appIcons - source else current.appIcons + (source to resolvedChoice)
        if (icon != null && icon != current.appIconOverrides[source] && !AppIconPolicy.hasLogo(icon)) return false
        val overrides = if (icon == null) current.appIconOverrides - source else current.appIconOverrides + (source to icon)
        if (aliases.size > 120 || icons.size > AppIconPolicy.LIMIT || overrides.size > AppIconPolicy.LIMIT) return false
        val sealed = runCatching { vault.seal(JSONObject(aliases).toString()) }.getOrNull() ?: return false
        return update(current.copy(appAliases = aliases, appIcons = icons, appIconOverrides = overrides),
            prefs.edit().putString("app_aliases_v1", sealed).putString(appIconKey, AppIconPolicy.write(icons))
                .putString(appIconOverrideKey, JSONObject(overrides).toString()))
    }

    // A legacy key can be consumed once. Later profiles must not inherit the first profile's consent.
    @Synchronized fun migrateKnownClones(discovered: Set<String>): Boolean {
        val c = current
        if (c.storageBlocked || discovered.isEmpty()) return false
        val existing = c.rules.keys + c.blockedApps + c.appTargets.keys + c.localAppearance.keys +
            c.appAliases.keys + c.appIcons.keys + c.appIconOverrides.keys
        val instances = (discovered + c.knownCloneSources + existing).filter { it.contains("@clone:") }
        val mapping = instances.groupBy(SourceKey::basePackage).mapNotNull { (pkg, ids) ->
            val old = SourceKey.key(pkg, true)
            val key = ids.singleOrNull() ?: return@mapNotNull null
            if (key !in discovered || key in existing || old !in existing || old in c.mappedClones || key in c.cloneGrants) null
            else old to key
        }.toMap()
        if (mapping.isEmpty()) return false
        fun <V> Map<String, V>.move() = mapKeys { mapping[it.key] ?: it.key }
        val rules = c.rules.move()
        val blocked = c.blockedApps.mapTo(mutableSetOf()) { mapping[it] ?: it }
        val targets = c.appTargets.move()
        val aliases = c.appAliases.move()
        val icons = c.appIcons.move()
        val overrides = c.appIconOverrides.move()
        val local = c.localAppearance.move()
        val mapped = c.mappedClones + mapping.keys + mapping.values
        val edit = prefs.edit().putStringSet("mapped_clones_v3", mapped)
            .putString("rules", JSONObject(rules.mapValues { it.value.name }).toString())
            .putString("blocked_apps", JSONArray(blocked).toString())
            .putString("app_targets_v1", JSONObject(targets).toString())
            .putString(appIconKey, AppIconPolicy.write(icons))
            .putString(appIconOverrideKey, JSONObject(overrides).toString())
        try {
            if (aliases != c.appAliases) edit.putString("app_aliases_v1", vault.seal(JSONObject(aliases).toString()))
            if (local != c.localAppearance) {
                val json = JSONObject()
                local.forEach { (k,v) -> json.put(k, JSONObject().put("name",v.name).put("icon",v.icon)) }
                edit.putString("local_appearance_v1", vault.seal(json.toString()))
            }
        } catch (_: Exception) { return false }
        return update(c.copy(rules = rules, blockedApps = blocked, appTargets = targets, appAliases = aliases,
            appIcons = icons, appIconOverrides = overrides, localAppearance = local, mappedClones = mapped), edit)
    }

    @Synchronized fun addCloneSource(basePkg: String): Boolean {
        val pkg = basePkg
        if (!SourceKey.validKey(pkg) || SourcePolicy.classify(SourceKey.basePackage(pkg), emptySet()) != SourceLimit.NONE) return false
        if (pkg in current.knownCloneSources) return true
        if (current.knownCloneSources.size >= 120) return false
        val next = current.knownCloneSources + pkg
        val arr = JSONArray().also { a -> next.forEach(a::put) }
        val ok = prefs.edit().putString(knownCloneKey, arr.toString()).commit()
        if (ok) current = current.copy(knownCloneSources = next)
        return ok
    }

    @Synchronized fun setAppTarget(source: String, deviceId: String?, expected: Long = current.revision): Boolean {
        if (expected != current.revision) return false
        if (!SourceKey.validKey(source) || SourcePolicy.classify(SourceKey.basePackage(source), emptySet()) != SourceLimit.NONE) return false
        if (deviceId != null && !canBind(deviceId)) return false
        val next = current.appTargets.toMutableMap()
        if (deviceId == null) next.remove(source) else {
            if (source !in next && next.size >= 120) return false
            next[source] = deviceId
        }
        if (next == current.appTargets) return true
        val serialized = JSONObject().also { obj -> next.forEach { (k, v) -> obj.put(k, v) } }
        val mapped = if (source.endsWith(SourceKey.CLONE_SUFFIX)) current.mappedClones + source else current.mappedClones
        return update(current.copy(appTargets = next, mappedClones = mapped), prefs.edit()
            .putStringSet("mapped_clones_v3", mapped).putString("app_targets_v1", serialized.toString()))
    }

    private fun canBind(id: String) = current.book.find(id)?.available == true && openCredentials(id) != null

    @Synchronized fun setSmsTarget(deviceId: String?, expected: Long = current.revision): Boolean {
        if (expected != current.revision) return false
        if (deviceId != null && !canBind(deviceId)) return false
        if (current.smsTargetId == deviceId) return true
        val edit = if (deviceId == null) prefs.edit().remove("sms_target_v1")
            else prefs.edit().putString("sms_target_v1", deviceId)
        return update(current.copy(smsTargetId = deviceId), edit)
    }

    @Synchronized fun setSms(value: SmsPreferences, expected: Long = current.revision): Boolean {
        if (expected != current.revision) return false
        val provider = value.provider ?: return false
        val checked = SmsGuard.configuration(provider, value.senders.joinToString("\n"),
            value.ordinaryText, value.localCode, value.encryptedCode, value.limited) ?: return false
        val sealed = runCatching {
            val names = JSONArray()
            checked.senders.forEach(names::put)
            vault.seal(JSONObject().put("provider", provider).put("senders", names)
                .put("ordinary", checked.ordinaryText).put("local", checked.localCode)
                .put("limited", checked.limited).put("encrypted", checked.encryptedCode).toString())
        }.getOrNull() ?: return false
        val enabled = current.enabled && (current.filterMode != FilterMode.ALLOWLIST || current.rules.isNotEmpty() || checked.hasRemote)
        return update(current.copy(sms = checked, enabled = enabled),
            prefs.edit().putString("sms_scope_v1", sealed)
                .putBoolean("sms_default_applied_v1", true)
                .putBoolean("enabled", enabled))
    }

    private fun readSms(): SmsPreferences = prefs.getString("sms_scope_v1", null)?.let { record ->
        runCatching {
            val decoded = JSONObject(vault.open(record))
            val array = decoded.getJSONArray("senders")
            if (array.length() > 10) SmsPreferences()
            else SmsGuard.configuration(decoded.getString("provider"),
                (0 until array.length()).joinToString("\n") { array.getString(it) },
                decoded.getBoolean("ordinary"), decoded.getBoolean("local"), decoded.getBoolean("encrypted"), decoded.optBoolean("limited", array.length() > 0))
                ?: SmsPreferences()
        }.getOrDefault(SmsPreferences())
    } ?: SmsPreferences()


    private fun update(next: RelayConfig, e: android.content.SharedPreferences.Editor): Boolean {
        if (current.storageBlocked) return false
        val advanced = next.copy(revision = current.revision + 1)
        val ok = e.putLong("revision", advanced.revision).commit()
        current = if (ok) advanced else current.copy(enabled = false, storageBlocked = true)
        return ok
    }

    @Synchronized fun envelope(revision: Long, content: DisplayMessage): String? =
        envelope(revision, current.selectedIds.singleOrNull(), content)

    @Synchronized fun envelope(revision: Long, targetId: String?, content: DisplayMessage): String? {
        if (current.revision != revision || !current.enabled) return null
        return targetId?.let(current.book::find)?.takeIf { it.available }?.let { encodeFor(it, content) }
    }

    @Synchronized fun probeEnvelope(id: String, keyVersion: Long, content: DisplayMessage): String? =
        current.book.find(id)?.takeIf { it.keyVersion == keyVersion }?.let { encodeFor(it, content) }

    @Synchronized fun previewCredentials(id: String): DeviceCredentials? {
        val keys = openCredentials(id) ?: return null
        val routeKey = keys.optString("d").takeIf(BarkCodec::validRouteKey) ?: return null
        val contentKey = keys.optString("c").takeIf(BarkCodec::validContentKey) ?: return null
        return DeviceCredentials(maskSecret(routeKey), maskSecret(contentKey))
    }

    @Synchronized fun readCredentials(id: String): DeviceCredentials? {
        val keys = openCredentials(id) ?: return null
        val routeKey = keys.optString("d").takeIf(BarkCodec::validRouteKey) ?: return null
        val contentKey = keys.optString("c").takeIf(BarkCodec::validContentKey) ?: return null
        return DeviceCredentials(routeKey, contentKey)
    }

    private fun maskSecret(value: String): String =
        if (value.length <= 8) "•".repeat(value.length) else value.take(4) + "••••" + value.takeLast(4)

    @Synchronized fun dedupKey(): ByteArray {
        prefs.getString("dedup_hmac_key_v1", null)?.let { sealed ->
            runCatching { Base64.getDecoder().decode(vault.open(sealed)) }
                .getOrNull()?.takeIf { it.size == 32 }?.let { return it }
        }
        val fresh = ByteArray(32).also(SecureRandom()::nextBytes)
        runCatching { vault.seal(Base64.getEncoder().encodeToString(fresh)) }
            .getOrNull()?.let { prefs.edit().putString("dedup_hmac_key_v1", it).commit() }
        return fresh
    }

    @Synchronized fun loadDedupEntries(now: Long): List<Pair<String, Long>> = runCatching {
        val arr = JSONArray(prefs.getString("dedup_entries_v1", "[]") ?: "[]")
        (0 until arr.length().coerceAtMost(512)).mapNotNull { idx ->
            val row = arr.optJSONArray(idx) ?: return@mapNotNull null
            val token = row.optString(0).takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val ts = row.optLong(1, 0L)
            if (ts > 0L && now - ts in 0L until 86_400_000L) token to ts else null
        }
    }.getOrDefault(emptyList())

    @Synchronized fun saveDedupEntries(entries: List<Pair<String, Long>>) {
        val arr = JSONArray()
        entries.takeLast(512).forEach { (token, ts) ->
            arr.put(JSONArray().put(token).put(ts))
        }
        prefs.edit().putString("dedup_entries_v1", arr.toString()).apply()
    }

    @Synchronized fun loadStatsPeriod(): StatsPeriod =
        prefs.getString("stats_period_v1", null)?.let { raw ->
            runCatching { StatsPeriod.valueOf(raw) }.getOrNull()
        } ?: StatsPeriod.TODAY

    @Synchronized fun saveStatsPeriod(period: StatsPeriod) {
        prefs.edit().putString("stats_period_v1", period.name).apply()
    }

    internal fun sealHistoryContent(source: String, at: Long, content: HistoryContent): String? = runCatching {
        vault.seal(JSONObject().put("source", source).put("at", at)
            .put("title", content.title).put("body", content.body).toString())
    }.getOrNull()

    internal fun openHistoryContent(item: ActivityEntry): HistoryContent? = runCatching {
        if (!item.success || item.source.isBlank()) return@runCatching null
        val ciphertext = item.sealedContent?.takeIf { it.length in 40..4096 } ?: return@runCatching null
        val clear = JSONObject(vault.open(ciphertext))
        if (clear.optString("source") != item.source || clear.optLong("at") != item.at) return@runCatching null
        val title = clear.optString("title").take(80)
        val body = clear.optString("body").take(380)
        if (body.isBlank()) null else HistoryContent(title, body)
    }.getOrNull()

    private fun openCredentials(id: String): JSONObject? = blobs[id]?.let { stored ->
        runCatching { JSONObject(vault.open(stored)) }.getOrNull()
    }

    private fun encodeFor(target: Destination, content: DisplayMessage): String? {
        val counter = prefs.getInt("nonce_counter", 0)
        val prefix = prefs.getString("nonce_prefix", null) ?: Nonces.prefix()
        if (counter !in 0 until Nonces.limit) return null
        return runCatching {
            val iv = Nonces.encode(prefix, counter)
            val keys = openCredentials(target.id) ?: return null
            // One monotonically increasing nonce space across all profiles, including migrated ones.
            if (!prefs.edit().putString("nonce_prefix", prefix).putInt("nonce_counter", counter + 1).commit()) return null
            BarkCodec.encode(keys.getString("d"), keys.getString("c"), iv, content)
        }.getOrNull()
    }
}

private class LocalVault {
    private val alias = "quietrelay.device.config.v1"
    // Cache the AndroidKeyStore SecretKey handle to avoid repeated KeyStore.load(null) IPC on startup.
    @Volatile private var cachedKey: SecretKey? = null

    @Synchronized private fun cipherKey(allowCreate: Boolean, refresh: Boolean = false): SecretKey {
        if (!refresh) cachedKey?.let { return it }
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val current = ks.getKey(alias, null) as? SecretKey
        if (current != null) {
            cachedKey = current
            return current
        }
        check(allowCreate)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey().also { cachedKey = it }
    }

    fun seal(value: String): String = try {
        sealWith(value, refresh = false)
    } catch (_: GeneralSecurityException) {
        cachedKey = null
        sealWith(value, refresh = true)
    }

    private fun sealWith(value: String, refresh: Boolean): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, cipherKey(true, refresh))
        val clear = value.toByteArray(Charsets.UTF_8)
        return try {
            Base64.getEncoder().encodeToString(c.iv + c.doFinal(clear))
        } finally { clear.fill(0) }
    }

    fun open(value: String): String {
        val bytes = Base64.getDecoder().decode(value)
        require(bytes.size >= 28)
        return try {
            openWith(bytes, refresh = false)
        } catch (badTag: AEADBadTagException) {
            throw badTag
        } catch (_: GeneralSecurityException) {
            cachedKey = null
            openWith(bytes, refresh = true)
        }
    }

    private fun openWith(bytes: ByteArray, refresh: Boolean): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, cipherKey(false, refresh), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val clear = c.doFinal(bytes, 12, bytes.size - 12)
        return try { String(clear, Charsets.UTF_8) } finally { clear.fill(0) }
    }
}
