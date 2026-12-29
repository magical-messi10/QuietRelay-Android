package app.quietrelay.android

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import app.quietrelay.android.core.SubmitKind
import org.json.JSONArray
import org.json.JSONObject

internal val retentionOptions = listOf(0, 7, 30, 90, 180, 365)
internal const val HISTORY_PAGE_SIZE = 50
private val filteredReasons = listOf("重复通知", "常驻通知", "已屏蔽发件人", "命中自定义关键词", "已过滤广告")
private val failureResults = listOf(
    "未发出", "未提交", "结果未知", "发送受限", "加密失败", "监听断开",
    "短信来源已变化", "接收设备不可用，请核对指定设备与密钥", "部分成功", "处理失败", "队列已满", "目标设备密钥不可读", "未设置接收设备"
)
private fun placeholders(values: List<String>) = values.joinToString(",") { "?" }

data class HistoryState(
    val count: Int = 0,
    val latestAt: Long = 0,
    val revision: Long = 0,
    val hourlyStats: Map<Long, Int> = emptyMap(),
    val failed: Boolean = false
) {
    internal fun appended(item: ActivityEntry): HistoryState {
        val hour = item.at / HOUR
        val stats = if (!item.forwarded) hourlyStats else {
            val next = hourlyStats.filterKeys { it >= hour - 31 * 24 }.toMutableMap()
            next[hour] = (next[hour] ?: 0) + 1
            next
        }
        return HistoryState(count + 1, maxOf(latestAt, item.at), revision + 1, stats)
    }
}

internal data class HomeHistory(
    val entries: List<ActivityEntry> = emptyList(), val lastSent: Long? = null, val failures: Int = 0,
    val partial: Int = 0, val legacy: Int = 0, val missingTargets: Boolean = false
)

internal enum class HistoryKind(val label: String) {
    ALL("全部"), SENT("已提交"), ISSUES("异常"), FILTERED("过滤")
}

internal data class HistoryPage(
    val groups: Map<String, Int> = emptyMap(), val entries: List<ActivityEntry> = emptyList(),
    val forwarded: Int = 0, val bins: List<Int> = emptyList(), val index: Int = 0,
    val legacy: Int = 0, val partial: Int = 0, val missingTargets: Boolean = false
) {
    fun count(source: String?) = if (source == null) groups.values.sum() else groups[source] ?: 0
}

internal data class FilteredHistory(
    val count: Int = 0, val duplicates: Int = 0, val ongoing: Int = 0,
    val entries: List<ActivityEntry> = emptyList(), val index: Int = 0
)

internal fun lastPage(count: Int) = (count - 1).coerceAtLeast(0) / HISTORY_PAGE_SIZE

/** Only the bounded views above leave the database. Message bodies stay sealed until opened. */
internal class HistoryStore(context: Context, name: String = "relay-history.db") :
    SQLiteOpenHelper(context, name, null, 2) {
    private val prefs = context.getSharedPreferences("relay_v1", Context.MODE_PRIVATE)
    private val forwarded = "success=1 AND source<>''"

    init { setWriteAheadLoggingEnabled(true) }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    // Stable local ID only. Never persist keys, credentials or extra copies of the message.
    private fun createTargets(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE delivery_target (
            entry_id INTEGER NOT NULL REFERENCES history(id) ON DELETE CASCADE,
            device_id TEXT NOT NULL, outcome TEXT NOT NULL,
            PRIMARY KEY(entry_id, device_id)
        )""")
        db.execSQL("CREATE INDEX by_device ON delivery_target(device_id, entry_id)")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE history (
            id INTEGER PRIMARY KEY AUTOINCREMENT, source TEXT NOT NULL, at_ms INTEGER NOT NULL,
            result TEXT NOT NULL, details TEXT NOT NULL, millis INTEGER, avatar TEXT,
            success INTEGER NOT NULL, sealed_content TEXT
        )""")
        db.execSQL("CREATE INDEX by_time ON history(at_ms DESC, id DESC)")
        db.execSQL("CREATE INDEX by_source ON history(source, at_ms DESC, id DESC)")
        db.execSQL("CREATE TABLE legacy_counts (hour INTEGER PRIMARY KEY, extra INTEGER NOT NULL)")

        createTargets(db)

        // SQLiteOpenHelper commits creation and import together. The old list was newest first.
        val rows = runCatching { JSONArray(prefs.getString("activity_history_v1", null) ?: "[]") }.getOrElse { JSONArray() }
        val imported = mutableMapOf<Long, Int>()
        for (i in rows.length() - 1 downTo 0) {
            val row = rows.optJSONObject(i) ?: continue
            val item = ActivityEntry(
                row.optString("source"), row.optLong("at"), row.optString("result"), row.optString("details"),
                if (row.has("millis")) row.optLong("millis") else null,
                row.optBoolean("success"),
                row.optString("sealed_content").takeIf { row.optBoolean("success") && it.length in 40..4096 }
            )
            insert(db, item)
            val hour = item.at / HOUR
            if (item.forwarded) imported[hour] = (imported[hour] ?: 0) + 1
        }
        // Previous versions retained more counts than actual rows. Keep just the difference.
        val totals = runCatching { JSONObject(prefs.getString("hourly_stats_v1", null) ?: "{}") }.getOrElse { JSONObject() }
        totals.keys().forEach { key ->
            val hour = key.toLongOrNull() ?: return@forEach
            val extra = totals.optInt(key) - (imported[hour] ?: 0)
            if (extra > 0) db.execSQL("INSERT INTO legacy_counts VALUES (?,?)", arrayOf<Any>(hour, extra))
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        // A crash between commit and cleanup never imports the same record twice.
        if (!db.isReadOnly && (prefs.contains("activity_history_v1") || prefs.contains("hourly_stats_v1"))) {
            prefs.edit().remove("activity_history_v1").remove("hourly_stats_v1").commit()
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion == 1 && newVersion == 2)
        // V1 details are free text and device names can change or collide.
        createTargets(db)
    }

    fun append(item: ActivityEntry, outcomes: Map<String, SubmitKind?> = emptyMap()): Long {
        val db = writableDatabase
        if (outcomes.isEmpty()) return insert(db, item)
        return db.transaction(exclusive = false) {
            val id = insert(db, item)
            outcomes.forEach { (device, status) ->
                require(device.isNotBlank())
                db.insertOrThrow("delivery_target", null, ContentValues().apply {
                    put("entry_id", id)
                    put("device_id", device)
                    put("outcome", status?.name ?: "NOT_SENT")
                })
            }
            id
        }
    }

    private fun insert(db: SQLiteDatabase, item: ActivityEntry): Long =
        db.insertOrThrow("history", null, ContentValues().apply {
            put("source", item.source)
            put("at_ms", item.at)
            put("result", item.result)
            put("details", item.details)
            put("millis", item.millis)
            put("success", item.success)
            put("sealed_content", item.sealedContent)
        })

    private fun scalar(sql: String, args: List<String> = emptyList()) =
        DatabaseUtils.longForQuery(readableDatabase, sql, args.toTypedArray())

    fun snapshot(now: Long, revision: Long): HistoryState {
        val cutoff = now / HOUR - 31 * 24
        val hours = mutableMapOf<Long, Int>()
        readableDatabase.rawQuery(
            """SELECT at_ms/$HOUR, COUNT(*) FROM history WHERE $forwarded AND at_ms>=? GROUP BY 1
               UNION ALL SELECT hour,extra FROM legacy_counts WHERE hour>=?""",
            arrayOf((cutoff * HOUR).toString(), cutoff.toString())
        ).use { rows ->
            while (rows.moveToNext()) {
                val key = rows.getLong(0)
                hours[key] = (hours[key] ?: 0) + rows.getInt(1)
            }
        }
        return HistoryState(scalar("SELECT COUNT(*) FROM history").toInt(),
            scalar("SELECT COALESCE(MAX(at_ms),0) FROM history"), revision, hours)
    }

    fun prune(days: Int, now: Long): Int {
        if (days == 0) return 0
        require(days in retentionOptions)
        val cutoff = now - days * 24L * HOUR
        val db = writableDatabase
        db.beginTransaction()
        try {
            val removed = db.delete("history", "at_ms<?", arrayOf(cutoff.toString()))
            val legacy = db.delete("legacy_counts", "hour<?", arrayOf((cutoff / HOUR).toString()))
            db.setTransactionSuccessful()
            return removed + legacy
        } finally { db.endTransaction() }
    }

    fun clear(source: String?) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (source == null) {
                db.delete("history", null, null)
                db.delete("legacy_counts", null, null)
            } else db.delete("history", "source=?", arrayOf(source))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun sources(): List<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT source FROM history WHERE source<>''", null
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    // Project one outcome per notification for device queries. Opening the row still
    // resolves its original ID and shows the whole fan-out, including failed targets.
    private fun relation(deviceId: String?): String = if (deviceId == null) "history" else """
        (SELECT h.id,h.at_ms,h.source,h.details,h.millis,h.sealed_content,
            CASE WHEN h.source='' THEN h.result ELSE CASE t.outcome
                WHEN 'ACCEPTED' THEN '已提交' WHEN 'UNCERTAIN' THEN '结果未知'
                WHEN 'RETRYABLE_REJECT' THEN '发送受限' WHEN 'REJECTED' THEN '未提交'
                ELSE '未发出' END END AS result,
            (t.outcome='ACCEPTED') AS success
         FROM history h JOIN delivery_target t ON t.entry_id=h.id WHERE t.device_id=?)
    """.trimIndent()

    fun deviceHours(deviceId: String, now: Long): Map<Long, Int> = readableDatabase.rawQuery(
        """SELECT at_ms/$HOUR,COUNT(*) FROM ${relation(deviceId)}
           WHERE $forwarded AND at_ms>=? GROUP BY 1""",
        arrayOf(deviceId, ((now / HOUR - 31 * 24) * HOUR).toString())
    ).use { rows -> buildMap { while (rows.moveToNext()) put(rows.getLong(0), rows.getInt(1)) } }

    private fun legacyCount(start: Long, end: Long): Int = scalar(
        "SELECT COALESCE(SUM(extra),0) FROM legacy_counts WHERE hour>=? AND hour<?",
        listOf((start / HOUR).toString(), (end / HOUR).toString())
    ).toInt()

    private fun hasUnassigned(start: Long, end: Long): Boolean = scalar(
        """SELECT EXISTS(SELECT 1 FROM history WHERE at_ms>=? AND at_ms<? AND $forwarded
             AND NOT EXISTS(SELECT 1 FROM delivery_target WHERE entry_id=history.id))""",
        listOf(start.toString(), end.toString())
    ) != 0L

    private fun entries(where: String, args: List<String>, page: Int = 0, limit: Int = HISTORY_PAGE_SIZE,
                        table: String = "history") =
        readableDatabase.rawQuery(
            """SELECT source,at_ms,result,details,millis,success,sealed_content,id
               FROM $table WHERE $where ORDER BY at_ms DESC,id DESC LIMIT $limit OFFSET ${page.toLong() * limit}""",
            args.toTypedArray()
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.entry()) } }

    private fun Cursor.entry() = ActivityEntry(getString(0), getLong(1), getString(2), getString(3),
        if (isNull(4)) null else getLong(4), getInt(5) == 1, getString(6), getLong(7))

    fun byId(id: Long) = entries("id=?", listOf(id.toString()), limit = 1).singleOrNull()

    fun contains(item: ActivityEntry) = scalar("SELECT COUNT(*) FROM history WHERE id=? AND source=? AND at_ms=?",
        listOf(item.id.toString(), item.source, item.at.toString())) == 1L

    fun home(start: Long, end: Long, now: Long, deviceId: String? = null): HomeHistory {
        val table = relation(deviceId)
        val target = listOfNotNull(deviceId)
        val args = target + listOf(start.toString(), end.toString())
        val period = "at_ms>=? AND at_ms<?"
        val legacy = legacyCount(start, end)
        return HomeHistory(
            entries(period, args, limit = 3, table = table),
            scalar("SELECT COALESCE(MAX(at_ms),0) FROM $table WHERE $period AND $forwarded", args).takeIf { it > 0 },
            scalar("SELECT COUNT(*) FROM $table WHERE at_ms>? AND at_ms<=? AND result IN (${placeholders(failureResults)})",
                target + listOf((now - 24 * HOUR).toString(), now.toString()) + failureResults).toInt(),
            if (deviceId != null) 0 else scalar("SELECT COUNT(*) FROM history WHERE $period AND result='部分成功' AND $forwarded", args).toInt(),
            if (deviceId == null) legacy else 0,
            deviceId != null && (legacy > 0 || hasUnassigned(start, end))
        )
    }

    fun watermark() = scalar("SELECT COALESCE(MAX(id),0) FROM history")

    fun page(
        range: HistoryRange?, source: String?, page: Int, now: Long,
        kind: HistoryKind = HistoryKind.ALL, query: String = "", through: Long = watermark(),
        deviceId: String? = null
    ): HistoryPage {
        val table = relation(deviceId)
        var where = if (range == null) "1" else "at_ms>=? AND at_ms<?"
        val args = listOfNotNull(deviceId).toMutableList()
        if (range != null) args.addAll(listOf(range.start.toString(), range.end.toString()))
        where += " AND id<=?"
        args.add(through.toString())
        val results = when (kind) {
            HistoryKind.ISSUES -> failureResults
            HistoryKind.FILTERED -> filteredReasons
            else -> emptyList()
        }
        if (results.isNotEmpty()) {
            where += " AND result IN (" + placeholders(results) + ")"
            args.addAll(results)
        }
        if (kind == HistoryKind.SENT) where += " AND $forwarded"
        val text = query.trim().take(80)
        if (text.isNotEmpty()) {
            where += " AND (instr(lower(source),lower(?))>0 OR instr(result,?)>0 OR instr(lower(details),lower(?))>0)"
            repeat(3) { args.add(text) }
        }
        val groups = linkedMapOf<String, Int>()
        readableDatabase.rawQuery(
            "SELECT source, COUNT(*) FROM $table WHERE $where GROUP BY source ORDER BY 2 DESC, source",
            args.toTypedArray()
        ).use { rows ->
            while (rows.moveToNext()) groups[rows.getString(0)] = rows.getInt(1)
        }
        val active = source
        if (active != null) {
            where += " AND source=?"
            args.add(active)
        }
        val index = page.coerceIn(0, lastPage(if (active != null) groups[active] ?: 0 else groups.values.sum()))
        val bins = MutableList(24) { 0 }
        // Skip the 24-hour histogram scan when the MiniGraph summary row is hidden (ISSUES / FILTERED / SENT).
        val sent = when {
            kind != HistoryKind.ALL -> 0
            range == null -> {
                readableDatabase.rawQuery(
                    """SELECT 23 - ((? - at_ms)/$HOUR), COUNT(*) FROM $table
                       WHERE $where AND $forwarded AND at_ms>? AND at_ms<=? GROUP BY 1""",
                    (listOf(now.toString()) + args + listOf((now - 24 * HOUR).toString(), now.toString())).toTypedArray()
                ).use { rows ->
                    while (rows.moveToNext()) {
                        val bucket = rows.getInt(0)
                        if (bucket in 0..23) bins[bucket] = rows.getInt(1)
                    }
                }
                bins.sum()
            }
            else -> scalar("SELECT COUNT(*) FROM $table WHERE $where AND $forwarded", args).toInt()
        }
        val start = range?.start ?: (now - 24 * HOUR + 1)
        val end = range?.end ?: (now + 1)
        val partial = if (deviceId == null && kind != HistoryKind.FILTERED) scalar(
            "SELECT COUNT(*) FROM history WHERE $where AND result='部分成功' AND $forwarded AND at_ms>=? AND at_ms<?",
            args + listOf(start.toString(), end.toString())
        ).toInt() else 0
        val legacy = if (range != null && source == null && text.isBlank() &&
            kind in listOf(HistoryKind.ALL, HistoryKind.SENT)) legacyCount(start, end) else 0
        val missing = deviceId != null && (legacy > 0 || hasUnassigned(range?.start ?: 0L, range?.end ?: Long.MAX_VALUE))
        return HistoryPage(groups, entries(where, args, index, table = table), sent, bins, index,
            if (deviceId == null) legacy else 0, partial, missing)
    }

    fun filtered(start: Long, end: Long, page: Int?): FilteredHistory {
        val where = "at_ms>=? AND at_ms<? AND result IN (${placeholders(filteredReasons)})"
        val args = listOf(start.toString(), end.toString()) + filteredReasons
        val counts = mutableMapOf<String, Int>()
        readableDatabase.rawQuery("SELECT result,COUNT(*) FROM history WHERE $where GROUP BY result",
            args.toTypedArray()).use { rows ->
            while (rows.moveToNext()) counts[rows.getString(0)] = rows.getInt(1)
        }
        val count = counts.values.sum()
        val index = (page ?: 0).coerceIn(0, lastPage(count))
        return FilteredHistory(count, counts["重复通知"] ?: 0, counts["常驻通知"] ?: 0,
            if (page == null) emptyList() else entries(where, args, index), index)
    }
}
