package app.quietrelay.android

import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MochiFixtureTest {
    @Test fun populateIsolatedEmulator() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".localtest.mochi149v3") && android.os.Build.MODEL.contains("sdk", true))
        val store = RelayStore(ctx)
        check(store.read().book.devices.isEmpty())
        for (key in listOf("A","B")) assertEquals(SaveDeviceResult.SAVED,
            store.saveDevice(null, if (key == "A") RelayTarget.WATCH else RelayTarget.PHONE,
                if (key == "A") "日常手表" else "备用手机", "synthetic_device_$key", key.repeat(32)))
        val ids = store.read().book.devices.map { it.id }
        assertFalse(store.read().ready)
        assertTrue(store.selectRecipients(ids.toSet(), store.read().revision, false))
        assertEquals(SaveDeviceResult.SAVED, store.saveDevice(null, RelayTarget.WATCH, "运动手表", "synthetic_device_C", "C".repeat(32)))
        assertEquals(SaveDeviceResult.DUPLICATE, store.saveDevice(null, RelayTarget.PHONE, "重复", "synthetic_device_C", "D".repeat(32)))
        val reopened = RelayStore(ctx).read()
        assertEquals(3, reopened.book.devices.size)
        assertEquals(2, reopened.book.devices.count { it.route == RelayTarget.WATCH })
        assertEquals(ids.toSet(), reopened.selectedIds)
        val now = System.currentTimeMillis()
        val source = "com.android.settings"
        HistoryStore(ctx).use { db ->
            repeat(112) { i ->
                val at = now - (i * i * 3600L + (i % 7) * 86400000L)
                db.append(ActivityEntry(source, at, if (i % 11 == 1) "重复通知" else "已提交",
                    "合成样本", 127, i % 11 != 1, store.sealHistoryContent(source, at, HistoryContent("行程提醒","明天上午去公园"))),
                    if (i % 11 == 1) emptyMap() else mapOf(ids[0] to SubmitKind.ACCEPTED, ids[1] to SubmitKind.ACCEPTED))
            }
            val mark = db.watermark()
            val first = db.page(null, null, 0, now, through = mark)
            db.append(ActivityEntry(source, now + 1, "部分成功", "日常手表 · 已提交\n备用手机 · 未提交", success = true),
                mapOf(ids[0] to SubmitKind.ACCEPTED, ids[1] to SubmitKind.REJECTED))
            val second = db.page(null, null, 1, now, through = mark)
            assertEquals(100, (first.entries + second.entries).distinctBy { it.id }.size)
        }
        var count = 0
        val manager = RelayManager(ctx, object : RelayTransport {
            override fun send(encoded: String, ringing: Boolean, register: (() -> Unit) -> Boolean): SubmitResult {
                check(register({}))
                count++
                return SubmitResult(SubmitKind.ACCEPTED)
            }
        })
        assertTrue(manager.sendTest(ids.first()).contains("已提交"))
        assertEquals(1, count)
        assertFalse(manager.view.value.config.enabled)
    }
}
