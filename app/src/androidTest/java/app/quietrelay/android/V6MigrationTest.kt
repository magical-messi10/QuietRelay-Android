package app.quietrelay.android

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Run only after installing the signed 1.3.0 test APK and its synthetic fixture. */
class V6MigrationTest {
    @Test fun upgradedFixtureKeepsOldEventsAndDoesNotGuessDevices() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".localtest.mochi149v3") && android.os.Build.MODEL.contains("sdk", true))
        val store = RelayStore(ctx)
        val cfg = store.read()
        assertFalse(cfg.enabled)
        assertFalse(cfg.storageBlocked)
        assertEquals(listOf("日常手表", "备用手机", "运动手表"), cfg.book.devices.map { it.name })
        assertEquals(cfg.book.devices.take(2).map { it.id }.toSet(), cfg.selectedIds)
        assertTrue(store.credentialIssues().isEmpty())
        val now = System.currentTimeMillis()
        HistoryStore(ctx).use { db ->
            assertEquals(2, db.readableDatabase.version)
            val state = db.snapshot(now, 0)
            assertTrue(state.count >= 113)
            assertEquals(101, state.hourlyStats.values.sum())
            val original = db.page(null, null, 0, now).entries.first { it.sealedContent != null && it.success }
            assertEquals("明天上午去公园", store.openHistoryContent(original)?.body)
            cfg.book.devices.forEach { device ->
                val filtered = db.page(null, null, 0, now, deviceId = device.id)
                assertTrue(filtered.entries.isEmpty())
                assertTrue(filtered.missingTargets)
                assertTrue(db.deviceHours(device.id, now).isEmpty())
            }
        }
    }
}
