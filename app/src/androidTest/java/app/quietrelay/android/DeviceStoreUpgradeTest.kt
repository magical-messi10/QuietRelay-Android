package app.quietrelay.android

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.core.*
import app.quietrelay.android.core.PhoneState
import app.quietrelay.android.core.RelayTarget
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceStoreUpgradeTest {
    private fun isolated(): Context {
        val name = "offline_fixture_" + UUID.randomUUID()
        return object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getSharedPreferences(nameIgnored: String?, mode: Int): SharedPreferences =
                super.getSharedPreferences(name, mode)
        }
    }
    private val mockKey = "0123456789ABCDEFGHIJKLMNOPQRSTUV"

    @Test fun v2ToV3PreservesRecipientsAndNeverPromotesExtra() {
        for (bad in listOf(false, true)) {
            val ctx = isolated()
            val seed = RelayStore(ctx)
            for (key in listOf("A","B")) {
                assertEquals(SaveDeviceResult.SAVED, seed.saveDevice(null, RelayTarget.PHONE, key, "device_fixture_$key", mockKey))
            }
            val (a,b) = seed.read().book.devices
            val prefs = ctx.getSharedPreferences("relay_v1",0)
            val book = JSONObject(prefs.getString("device_book_v3","{}")!!).put("primary",a.id)
            if (bad) book.getJSONArray("devices").getJSONObject(0).put("vault","invalid")
            check(prefs.edit().remove("device_book_v3").remove("selection_v3")
                .putString("device_book_v2",book.toString()).putStringSet("extra_receivers",setOf(b.id))
                .putBoolean("enabled",true).putBoolean("clone_apps_v1",false)
                .putString("app_targets_v1",JSONObject().put("test.chat",b.id).put("test.chat@clone",a.id).toString()).commit())
            val store = RelayStore(ctx)
            val cfg = store.read()
            assertEquals(cfg, RelayStore(ctx).read())
            assertEquals(book.toString(), prefs.getString("device_book_v2",null))
            assertEquals(if (bad) emptySet() else setOf(a.id,b.id), cfg.recipients("test.other",false,emptySet()).keys)
            assertEquals(if (bad) emptySet() else setOf(b.id), cfg.recipients("test.chat",false,emptySet()).keys)
            assertEquals(!bad,cfg.enabled)
            val one = SourceKey.instance("test.chat",11)
            val two = SourceKey.instance("test.chat",22)
            assertFalse(store.migrateKnownClones(setOf(one,two)))
            assertFalse(store.changeSources(setOf(one),true,cfg.revision))
            assertTrue(store.migrateKnownClones(setOf(one)))
            assertFalse(store.migrateKnownClones(setOf(two)))
            assertEquals(a.id,store.read().appTargets[one])
            assertFalse(store.read().allowsInstance(one))
            assertTrue(store.changeSources(setOf(one),true,store.read().revision))
            assertTrue(store.read().allowsInstance(one))
            assertFalse(store.read().allowsInstance(two))
            assertFalse(RelayStore(ctx).read().allowsInstance(two))
            if (!bad) {
                assertFalse(store.selectRecipients(emptySet(),store.read().revision,false))
                assertTrue(store.selectRecipients(emptySet(),store.read().revision,true))
                assertFalse(RelayStore(ctx).read().enabled)
            }
        }
    }

    @Test fun failedMigrationBlocksAndCanRetryWithLegacyBook() {
        val base = isolated()
        val p = base.getSharedPreferences("relay_v1",0)
        val seed = RelayStore(base)
        assertEquals(SaveDeviceResult.SAVED, seed.saveDevice(null, RelayTarget.WATCH, "A", "synthetic_device_A", mockKey))
        val id = seed.read().book.devices.single().id
        val old = JSONObject(p.getString("device_book_v3","{}")!!).put("primary", id).toString()
        check(p.edit().remove("selection_v3").remove("device_book_v3").putString("device_book_v2",old)
            .putBoolean("enabled",true).commit())
        val failure = object : SharedPreferences by p {
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by p.edit() {
                override fun putString(key: String?, value: String?) = this
                override fun putStringSet(key: String?, values: MutableSet<String>?) = this
                override fun putBoolean(key: String?, value: Boolean) = this
                override fun putLong(key: String?, value: Long) = this
                override fun commit() = false
            }
        }
        val ctx = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String?, mode: Int) = failure
        }
        val blocked = RelayStore(ctx)
        assertTrue(blocked.read().storageBlocked)
        assertFalse(blocked.read().enabled)
        assertFalse(p.contains("selection_v3"))
        assertEquals(old,p.getString("device_book_v2",null))
        val restored = RelayStore(base)
        assertEquals(setOf(id), restored.read().recipients("test.chat",false,emptySet()).keys)
        val rev = restored.read().revision
        assertTrue(restored.selectRecipients(emptySet(), rev, true))
        assertFalse(restored.available(id,false,rev))
        assertFalse(restored.forget(id,rev))
        assertEquals(SaveDeviceResult.UNAVAILABLE, restored.saveDevice(id,RelayTarget.WATCH,"A",null,"M".repeat(32),rev))
    }

    @Test fun legacy_target_verification_rules_and_nonce_migrate_without_decrypting_or_resetting() {
        val context = isolated()
        val p = context.getSharedPreferences("relay_v1", Context.MODE_PRIVATE)
        p.edit().putString("target", "PHONE").putString("vault", "sealed-legacy-fixture")
            .putBoolean("verified_locked", true).putBoolean("verified_unlocked", true)
            .putBoolean("enabled", true).putBoolean("locked_only", false)
            .putInt("nonce_counter", 413).putString("nonce_prefix", "A1234567")
            .putLong("revision", 19).putString("rules", """{"com.example.chat":"REMINDER"}""").commit()
        val first = RelayStore(context).read()
        assertEquals(RelayTarget.PHONE, first.book.devices.single().route)
        assertTrue(first.book.devices.single().verified)
        assertTrue(first.selection!!.review)
        assertFalse(first.enabled)
        assertFalse(first.lockedOnly)
        assertFalse(first.logosEnabled)
        assertEquals(20L,first.revision)
        assertEquals(Mode.REMINDER, first.rules["com.example.chat"])
        assertEquals(413, p.getInt("nonce_counter", -1))
        val row = JSONObject(p.getString("device_book_v2", "{}")!!).getJSONArray("devices").getJSONObject(0)
        assertEquals("sealed-legacy-fixture", row.getString("vault"))
        assertTrue(p.contains("vault"))
        assertEquals(first, RelayStore(context).read())
    }

    @Test fun real_vault_configuration_switch_and_rotation_remain_independent() {
        val c = isolated()
        val store = RelayStore(c)
        assertEquals(SaveDeviceResult.SAVED, store.saveDevice(null, RelayTarget.PHONE, "iPhone", "dummy_phone_route_01", mockKey))
        val phone = store.read().book.devices.single()
        assertFalse(store.read().ready)
        assertTrue(store.selectRecipients(setOf(phone.id), store.read().revision, false))
        assertTrue(store.markVerified(phone.id, phone.keyVersion, PhoneState.LOCKED))
        assertTrue(store.markVerified(phone.id, phone.keyVersion, PhoneState.UNLOCKED))
        assertTrue(store.setRule("com.example.chat", Mode.REMINDER))
        assertTrue(store.enable(store.read().revision, true))
        assertEquals(SaveDeviceResult.SAVED, store.saveDevice(null, RelayTarget.WATCH, "手表", "dummy_watch_route_01", mockKey))
        val watch = store.read().book.devices.last()
        assertEquals(setOf(phone.id), store.read().selectedIds)
        assertTrue(store.read().enabled)
        assertEquals(SaveDeviceResult.DUPLICATE, store.saveDevice(null, RelayTarget.WATCH, "重复", "dummy_phone_route_01", mockKey))
        assertTrue(store.markVerified(watch.id, watch.keyVersion, PhoneState.LOCKED))
        assertTrue(store.markVerified(watch.id, watch.keyVersion, PhoneState.UNLOCKED))
        assertTrue(store.selectRecipients(setOf(watch.id), store.read().revision, false))
        assertTrue(store.read().enabled)
        assertEquals(SaveDeviceResult.SAVED,store.saveDevice(phone.id, RelayTarget.PHONE, "收件手机", null, null))
        assertTrue(store.read().book.find(phone.id)!!.verified)
        assertEquals(SaveDeviceResult.SAVED,store.saveDevice(phone.id, RelayTarget.PHONE, "收件手机", null, "ABCDEFGHIJKLMNOPQRSTUV0123456789"))
        assertFalse(store.read().book.find(phone.id)!!.verified)
        assertTrue(store.read().book.find(watch.id)!!.verified)
        assertTrue(store.available(watch.id,false))
        assertFalse(store.read().enabled)
        assertTrue(store.read().selectedIds.isEmpty())
        assertFalse(store.selectRecipients(setOf(watch.id), store.read().revision, false))
        assertTrue(store.available(watch.id,true))
        assertTrue(store.read().book.find(watch.id)!!.verified)
        assertFalse(store.read().enabled)
        assertFalse(c.getSharedPreferences("relay_v1", Context.MODE_PRIVATE).getString("device_book_v3","")!!.contains("dummy_watch_route_01"))
    }

    @Test fun noProbeNeededAndFiltersPersistWithoutPlaintext() {
        val context = isolated()
        val store = RelayStore(context)
        assertEquals(SaveDeviceResult.SAVED, store.saveDevice(null, RelayTarget.WATCH, "Test",
            "https://api.day.app/syntheticDevice12/test", mockKey))
        assertFalse(store.read().verified)
        assertTrue(store.selectRecipients(setOf(store.read().book.devices.single().id), store.read().revision, false))
        val sms = SmsGuard.configuration("fixture.sms", "", true, false, false)!!
        assertTrue(store.setSms(sms))
        assertTrue(store.enable(store.read().revision, true))
        val rev = store.read().revision
        assertTrue(store.logos(true))
        assertEquals(rev,store.read().revision)
        assertNotNull(store.envelope(rev, DisplayMessage("Test", "Fixture")))
        val filters = FilterOptions(true, keywords = setOf("fixtureTest"), blockedSenders = setOf("example contact"))
        assertTrue(store.setFilters(filters))
        val raw = context.getSharedPreferences("relay_v1",0).getString("filters_v1","")!!
        assertFalse(raw.contains("fixtureTest"))
        assertFalse(raw.contains("example contact"))
        val fresh = RelayStore(context)
        assertEquals(filters, fresh.read().filters)
        assertTrue(fresh.read().enabled)
        assertFalse(fresh.read().sms.limited)
        assertTrue(fresh.credentialIssues().isEmpty())
        val device = fresh.read().book.devices.single()
        assertEquals(SaveDeviceResult.SAVED,fresh.saveDevice(device.id,device.route,"Test",null,"X".repeat(32)))
        assertFalse(fresh.read().enabled)
        assertFalse(fresh.enable(fresh.read().revision,true))
        assertTrue(fresh.available(device.id,true))
        assertTrue(fresh.selectRecipients(setOf(device.id), fresh.read().revision, false))
        assertTrue(fresh.enable(fresh.read().revision,true))
        val revealed = fresh.readCredentials(device.id)!!
        assertEquals("syntheticDevice12", revealed.routeKey)
        assertEquals("X".repeat(32), revealed.contentKey)
        assertEquals("synt••••ce12", fresh.previewCredentials(device.id)!!.routeKey)
        assertEquals(SaveDeviceResult.SAVED, fresh.saveDevice(device.id, RelayTarget.PHONE, "Test", null, null))
        assertEquals(RelayTarget.PHONE, fresh.read().book.devices.single().route)
        assertEquals("X".repeat(32), fresh.readCredentials(device.id)!!.contentKey)

        assertEquals(SaveDeviceResult.SAVED, fresh.saveDevice(null, RelayTarget.WATCH, "Watch2", "dummy_watch_route_02", "Y".repeat(32)))
        assertTrue(fresh.available(device.id,true))
        assertTrue(fresh.selectRecipients(setOf(device.id), fresh.read().revision, false))
        assertTrue(fresh.enable(fresh.read().revision,true))
        val watch2 = fresh.read().book.devices.last()
        assertTrue(fresh.setAppTarget("com.example.chat", watch2.id))
        assertTrue(fresh.setSmsTarget(watch2.id))
        val reloaded = RelayStore(context).read()
        assertEquals(watch2.id, reloaded.deliveryIds("com.example.chat", false).single())
        assertEquals(device.id, reloaded.deliveryIds("com.example.other", false).single())
        assertEquals(watch2.id, reloaded.deliveryIds("com.android.mms.service", true).single())
        assertNotNull(RelayStore(context).envelope(reloaded.revision, watch2.id, DisplayMessage("Hi", "Watch")))
        assertTrue(fresh.available(watch2.id, false))
        assertNull(fresh.envelope(fresh.read().revision, watch2.id, DisplayMessage("Hi", "Blocked")))
        assertFalse(fresh.forget(watch2.id))
        assertTrue(fresh.setAppTarget("com.example.chat", null))
        assertTrue(fresh.setSmsTarget(null))
        assertTrue(fresh.forget(watch2.id))
        assertNull(fresh.read().appTargets["com.example.chat"])
        assertNull(fresh.read().smsTargetId)
    }
}
