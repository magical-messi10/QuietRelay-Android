package app.quietrelay.android

import android.content.Context
import app.quietrelay.android.core.SubmitKind
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HistoryStoreTest {
    @Test fun versionOneUpgradeAndMixedDevicesKeepOneParentAndIndependentOutcomes() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "offline_v1_" + UUID.randomUUID()
        val now = 500_000L * HOUR + 10_000
        val start = now - 10_000
        val period = HistoryRange(start, start + HOUR, "测试")
        try {
            ctx.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
                old.execSQL("""CREATE TABLE history (id INTEGER PRIMARY KEY AUTOINCREMENT,
                    source TEXT NOT NULL, at_ms INTEGER NOT NULL, result TEXT NOT NULL, details TEXT NOT NULL,
                    millis INTEGER, avatar TEXT, success INTEGER NOT NULL, sealed_content TEXT)""")
                old.execSQL("CREATE TABLE legacy_counts(hour INTEGER PRIMARY KEY, extra INTEGER NOT NULL)")
                old.execSQL("INSERT INTO legacy_counts VALUES(500000,3)")
                old.execSQL("INSERT INTO history(source,at_ms,result,details,success) VALUES('old',?,'已提交','phone',1)", arrayOf(now - 10))
                old.version = 1
            }
            HistoryStore(ctx, name).use { db ->
                val both = mapOf("phone" to SubmitKind.ACCEPTED, "watch" to SubmitKind.ACCEPTED)
                val partial = both + ("watch" to SubmitKind.REJECTED)
                val first = db.append(ActivityEntry("msg", now - 5, "已提交", "合成", success = true), both)
                val second = db.append(ActivityEntry("msg", now - 4, "部分成功", "合成", success = true), partial)
                db.append(ActivityEntry("", now - 3, "测试已提交", "测试", success = true), mapOf("phone" to SubmitKind.ACCEPTED))
                db.append(ActivityEntry("msg", now - 2, "未提交", ""), mapOf("phone" to null, "watch" to SubmitKind.UNCERTAIN))
                val aggregate = db.home(start, start + HOUR, now)
                assertEquals(1, aggregate.partial)
                assertEquals(3, aggregate.legacy)
                assertEquals(2, aggregate.failures)
                assertEquals(6, db.snapshot(now, 2).hourlyStats.values.sum())
                assertEquals(2, db.deviceHours("phone", now).values.sum())
                assertEquals(1, db.deviceHours("watch", now).values.sum())
                assertTrue(db.deviceHours("phone2", now).isEmpty())
                assertTrue(db.home(start, start + HOUR, now, "watch").missingTargets)
                assertEquals(now - 4, db.home(start, start + HOUR, now, "phone").lastSent)
                assertEquals(now - 5, db.home(start, start + HOUR, now, "watch").lastSent)
                assertEquals(3, db.page(period, null, 0, now, HistoryKind.SENT).entries.size)
                assertEquals(3, db.page(period, null, 0, now).legacy)
                assertEquals(2, db.page(null, null, 0, now, deviceId = "phone").bins.sum())
                assertEquals(1, db.page(period, null, 0, now, deviceId = "watch").forwarded)
                assertEquals(2, db.page(period, "msg", 0, now, HistoryKind.SENT, deviceId = "phone").entries.size)
                assertEquals(first, db.page(null, null, 0, now, HistoryKind.SENT, deviceId = "watch").entries.single().id)
                assertEquals(second, db.page(null, null, 0, now, HistoryKind.ISSUES, "未提交", deviceId = "watch").entries.single().id)
                assertEquals("部分成功", db.byId(second)?.result)
                assertEquals(1, db.page(null, null, 0, now, through = first, deviceId = "phone").entries.size)
                assertEquals(1, db.page(null, null, 0, now, HistoryKind.ISSUES, deviceId = "phone").entries.size)
                assertTrue(db.page(null, null, 0, now, deviceId = "phone' OR 1").entries.isEmpty())
                val count = db.snapshot(now, 3).count
                assertTrue(runCatching { db.append(ActivityEntry("bad", now, "", ""), mapOf("" to null)) }.isFailure)
                assertEquals(count, db.snapshot(now, 4).count)
                db.clear("msg")
                assertEquals(1, db.page(null, null, 0, now, deviceId = "phone").entries.size)
                assertTrue(db.deviceHours("watch", now).isEmpty())
                db.prune(7, now + 8 * 24 * HOUR)
                db.readableDatabase.rawQuery("SELECT COUNT(*) FROM delivery_target", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
            }
        } finally { ctx.deleteDatabase(name) }
    }

    @Test fun upgradePagingAndClearingPreserveContentAndSettings() {
        val name = "offline_history_" + UUID.randomUUID()
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(key: String?, mode: Int): SharedPreferences =
                super.getSharedPreferences(name, mode)
        }
        val prefs = base.getSharedPreferences(name, Context.MODE_PRIVATE)
        val now = 500_000L * HOUR + 10_000
        val store = RelayStore(context)
        val body = store.sealHistoryContent("test.a", now, HistoryContent("示例", "合成正文"))!!
        val rows = JSONArray()
        repeat(60) { i ->
            rows.put(JSONObject().put("at", now).put("source", "test.a").put("success", true)
                .put("result", "旧记录$i").put("sealed_content", body))
        }
        prefs.edit().putString("activity_history_v1", rows.toString())
            .putString("hourly_stats_v1", """{"500000":82}""").putString("keep", "settings").commit()
        try {
            HistoryStore(context, name).use { db ->
                val migrated = db.snapshot(now, 1)
                assertEquals(60, migrated.count)
                assertEquals(82, migrated.hourlyStats.values.sum())
                assertFalse(prefs.contains("activity_history_v1"))
                repeat(143) { i ->
                    db.append(ActivityEntry("test.b", now + i + 1L, "新记录$i", "", success = true))
                }
                db.append(ActivityEntry("test.b", now + 144, "重复通知", ""))
                db.append(ActivityEntry("test.b", now - 80 * 24 * HOUR, "很早的记录", ""))
            }
            HistoryStore(context, name).use { db ->
                val current = db.snapshot(now + 200, 2)
                assertEquals(205, current.count)
                assertEquals(225, current.hourlyStats.values.sum())
                val pages = (0..lastPage(current.count)).map { db.page(null, null, it, now + 200) }
                assertEquals(205, pages.flatMap { it.entries }.map { it.id }.distinct().size)
                assertEquals("很早的记录", pages.last().entries.last().result)
                assertEquals(203, pages.first().bins.sum())
                val old = db.page(null, "test.a", 0, now + 200).entries.first()
                assertEquals("旧记录0", old.result)
                assertEquals("合成正文", store.openHistoryContent(old)?.body)
                assertEquals(3, db.home(now, now + 144, now + 200).entries.size)
                assertEquals(1, db.filtered(now, now + 200, 0).duplicates)
                assertEquals(60, db.page(HistoryRange(now, now + 1, ""), null, 0, now + 200).forwarded)
                db.clear("test.b")
                assertTrue(db.contains(old))
                assertEquals(60, db.snapshot(now, 3).count)
                assertEquals(82, db.snapshot(now, 3).hourlyStats.values.sum())
                db.clear(null)
                assertFalse(db.contains(old))
            }
            HistoryStore(context, name).use { db ->
                assertEquals(0, db.snapshot(now, 4).count)
                assertTrue(db.snapshot(now, 4).hourlyStats.isEmpty())
                assertEquals("settings", prefs.getString("keep", null))
                db.append(ActivityEntry("app.first", now, "部分成功", "设备A", success = true))
                db.append(ActivityEntry("app.second", now, "重复通知", ""))
                db.append(ActivityEntry("app.third", now, "已提交", "设备B", success = true))
                assertEquals(1, db.home(now - 1, now + 1, now).failures)
                assertEquals("app.first", db.page(null, null, 0, now, HistoryKind.ISSUES, "设备A").entries.single().source)
                assertEquals(2, db.page(null, null, 0, now, HistoryKind.SENT).entries.size)
                assertEquals(1, db.page(null, null, 0, now, HistoryKind.FILTERED).entries.size)
                assertTrue(db.page(null, null, 0, now, query = "%").entries.isEmpty())
            }
        } finally {
            base.deleteDatabase(name)
            base.deleteSharedPreferences(name)
        }
    }
}
