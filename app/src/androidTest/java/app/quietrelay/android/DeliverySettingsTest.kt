package app.quietrelay.android

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.core.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class DeliverySettingsTest {
    @Test fun retentionAndRecipientsSurviveRestart() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test_delivery_" + UUID.randomUUID()
        val ctx = object : ContextWrapper(base) {
            override fun getSharedPreferences(key: String?, mode: Int): SharedPreferences =
                super.getSharedPreferences(name, mode)
        }
        try {
            val store = RelayStore(ctx)
            assertEquals(0, store.read().retentionDays)
            assertTrue(store.setRetention(30))
            assertFalse(store.setRetention(-1))
            val now = 500000L * HOUR
            HistoryStore(ctx, name).use { history ->
                for (days in listOf(0, 30, 31, 100)) {
                    history.append(ActivityEntry("example.test", now - days * 24L * HOUR, "已提交", "", success = true))
                }
                assertEquals(0, history.prune(0, now))
                assertEquals(2, history.prune(store.read().retentionDays, now))
                assertEquals(2, history.snapshot(now, 1).count)
                assertEquals(2, history.snapshot(now, 1).hourlyStats.values.sum())
            }
            for (key in listOf("A","B")) {
                assertEquals(SaveDeviceResult.SAVED, store.saveDevice(null, RelayTarget.PHONE, key,
                    "test_device_$key", key.repeat(32)))
            }
            val ids = store.read().book.devices.map { it.id }
            assertTrue(store.read().selectedIds.isEmpty())
            val stale = store.read().revision
            assertTrue(store.selectRecipients(ids.toSet(), stale, false))
            assertFalse(store.selectRecipients(setOf(ids.first()), stale, false))
            val reopened = RelayStore(ctx)
            assertEquals(30, reopened.read().retentionDays)
            assertEquals(ids, reopened.read().deliveryIds("example.test", false))
            assertTrue(reopened.setAppTarget("example.test@clone", ids.last()))
            assertFalse(reopened.setAppTarget("com.android.mms", ids.last()))
            assertTrue(reopened.setSmsTarget(ids.last()))
            assertEquals(2, reopened.read().bindingsTo(ids.last()))
            val revision = reopened.read().revision
            assertTrue(reopened.available(ids.last(), false))
            assertTrue(reopened.read().revision > revision)
            assertFalse(reopened.setSmsTarget(ids.last()))
            assertFalse(reopened.setAppTarget("example.other", ids.last()))
            assertEquals(ids.last(), reopened.read().appTargets["example.test@clone"])
            assertEquals(ids.last(), reopened.read().smsTargetId)
            assertEquals(setOf(ids.first()), RelayStore(ctx).read().selectedIds)
        } finally {
            base.deleteDatabase(name)
            base.deleteSharedPreferences(name)
        }
    }
}
