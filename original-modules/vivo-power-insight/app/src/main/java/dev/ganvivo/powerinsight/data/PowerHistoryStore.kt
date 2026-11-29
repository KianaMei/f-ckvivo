package dev.ganvivo.powerinsight.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地持久化存储（应用私有内部库 power_insight.db）：
 * 1. snapshots：保存每一次手动存档的完整耗电/流量/充电/温度快照（支持同天多次、备注、回看、双快照对比、导出）
 * 2. daily_archive：按自然日持久化归档全维统计（放电 / 充电 / 真实流量 / 温度极值与均值），
 *    支撑四大板块独立的「日 / 周 / 月 / 年」统计分析。
 */
class PowerHistoryStore(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE snapshots (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                captured_at_ms INTEGER NOT NULL,
                date_str TEXT NOT NULL,
                captured_time_label TEXT NOT NULL,
                note TEXT NOT NULL DEFAULT '',
                total_drain_pct INTEGER NOT NULL,
                total_charge_pct INTEGER NOT NULL,
                drain_rate_pct_per_hour REAL NOT NULL,
                screen_on_duration_ms INTEGER NOT NULL,
                current_soc INTEGER,
                health_pct REAL,
                cycle_count INTEGER,
                max_charge_temp_c REAL,
                max_discharge_temp_c REAL,
                total_traffic_bytes INTEGER NOT NULL,
                payload_json TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_snapshots_time ON snapshots(captured_at_ms DESC)")

        db.execSQL(
            """
            CREATE TABLE daily_archive (
                date_str TEXT PRIMARY KEY,
                total_drain_pct INTEGER NOT NULL DEFAULT 0,
                total_charge_pct INTEGER NOT NULL DEFAULT 0,
                drain_duration_ms INTEGER NOT NULL DEFAULT 0,
                drain_rate_pct_per_hour REAL NOT NULL DEFAULT 0,
                screen_on_duration_ms INTEGER NOT NULL DEFAULT 0,
                screen_on_drain_pct INTEGER NOT NULL DEFAULT 0,
                screen_off_duration_ms INTEGER NOT NULL DEFAULT 0,
                screen_off_drain_pct INTEGER NOT NULL DEFAULT 0,
                source TEXT NOT NULL DEFAULT '',
                updated_at_ms INTEGER NOT NULL DEFAULT 0,
                charge_session_count INTEGER NOT NULL DEFAULT 0,
                charge_duration_ms INTEGER NOT NULL DEFAULT 0,
                traffic_total_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_wifi_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_mobile_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_fg_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_bg_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_wifi_fg_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_wifi_bg_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_mobile_fg_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_mobile_bg_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_vpn_wifi_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_vpn_mobile_bytes INTEGER NOT NULL DEFAULT 0,
                traffic_proxy_recovered_bytes INTEGER NOT NULL DEFAULT 0,
                charge_temp_min REAL,
                charge_temp_max REAL,
                charge_temp_avg REAL,
                discharge_temp_min REAL,
                discharge_temp_max REAL,
                discharge_temp_avg REAL,
                temp_sample_count INTEGER NOT NULL DEFAULT 0,
                hot_sample_count INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        createChargeCurveTable(db)
    }

    private fun createChargeCurveTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS charge_curve_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                label TEXT NOT NULL,
                started_at_ms INTEGER NOT NULL,
                ended_at_ms INTEGER NOT NULL,
                protocol_summary TEXT NOT NULL DEFAULT '',
                start_soc INTEGER,
                end_soc INTEGER,
                peak_bat_power_w REAL,
                peak_input_power_w REAL,
                avg_bat_power_w REAL,
                max_temp_c REAL,
                point_count INTEGER NOT NULL DEFAULT 0,
                points_json TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_charge_curve_time ON charge_curve_sessions(started_at_ms DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            val alters = listOf(
                "ALTER TABLE daily_archive ADD COLUMN charge_session_count INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN charge_duration_ms INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_total_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_wifi_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_mobile_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_fg_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_bg_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN charge_temp_min REAL",
                "ALTER TABLE daily_archive ADD COLUMN charge_temp_max REAL",
                "ALTER TABLE daily_archive ADD COLUMN charge_temp_avg REAL",
                "ALTER TABLE daily_archive ADD COLUMN discharge_temp_min REAL",
                "ALTER TABLE daily_archive ADD COLUMN discharge_temp_max REAL",
                "ALTER TABLE daily_archive ADD COLUMN discharge_temp_avg REAL",
                "ALTER TABLE daily_archive ADD COLUMN temp_sample_count INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN hot_sample_count INTEGER NOT NULL DEFAULT 0"
            )
            for (sql in alters) {
                runCatching { db.execSQL(sql) }
            }
        }
        if (oldVersion < 3) {
            createChargeCurveTable(db)
        }
        if (oldVersion < 4) {
            val altersV4 = listOf(
                "ALTER TABLE daily_archive ADD COLUMN traffic_wifi_fg_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_wifi_bg_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_mobile_fg_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_mobile_bg_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_vpn_wifi_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_vpn_mobile_bytes INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE daily_archive ADD COLUMN traffic_proxy_recovered_bytes INTEGER NOT NULL DEFAULT 0"
            )
            for (sql in altersV4) {
                runCatching { db.execSQL(sql) }
            }
        }
    }

    fun saveSnapshot(snapshot: PowerSnapshot): Long {
        val db = writableDatabase
        val realTrafficTotal = snapshot.trafficSummary.apps
            .filter { !it.isProxyApp }
            .sumOf { it.totalBytes }
            .takeIf { it > 0L } ?: snapshot.trafficSummary.totalBytes
        val cv = ContentValues().apply {
            put("captured_at_ms", snapshot.capturedAtMs)
            put("date_str", snapshot.dateStr)
            put("captured_time_label", snapshot.capturedTimeLabel)
            put("note", snapshot.note)
            put("total_drain_pct", snapshot.overview.totalDrainPct)
            put("total_charge_pct", snapshot.chargingDetail.todayTotalChargePct)
            put("drain_rate_pct_per_hour", snapshot.overview.drainRatePctPerHour)
            put("screen_on_duration_ms", snapshot.overview.screenOnDurationMs)
            snapshot.chargingDetail.currentSoc?.let { put("current_soc", it) } ?: putNull("current_soc")
            snapshot.batteryHealth.healthPct?.let { put("health_pct", it) } ?: putNull("health_pct")
            snapshot.batteryHealth.cycleCount?.let { put("cycle_count", it) } ?: putNull("cycle_count")
            snapshot.temperatureSummary.chargeBatteryRange.maxC?.let { put("max_charge_temp_c", it) }
                ?: putNull("max_charge_temp_c")
            snapshot.temperatureSummary.dischargeBatteryRange.maxC?.let { put("max_discharge_temp_c", it) }
                ?: putNull("max_discharge_temp_c")
            put("total_traffic_bytes", realTrafficTotal)
            put("payload_json", snapshot.toJson().toString())
        }
        val rowId = db.insert("snapshots", null, cv)
        upsertDailyTrendInternal(db, snapshot.toDailyTrendRecord("snapshot"))
        return rowId
    }

    fun upsertDailyTrends(records: List<DailyTrendRecord>) {
        if (records.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in records) {
                upsertDailyTrendInternal(db, r)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun upsertDailyTrend(record: DailyTrendRecord) {
        upsertDailyTrendInternal(writableDatabase, record)
    }

    /**
     * 合并式归档：若同日已有部分维度（例如已存过温度或流量），新写入只有电量趋势的历史源（如 pie_bin / bs_daily）
     * 不会把已沉淀的流量/温度/充电段数清零覆盖。
     */
    private fun upsertDailyTrendInternal(db: SQLiteDatabase, r: DailyTrendRecord) {
        val old = querySingleDaily(db, r.dateStr)
        val merged = if (old == null) {
            r
        } else {
            val useNewPower = r.drainDurationMs > 0L || r.totalDrainPct > 0 || r.totalChargePct > 0
            val useNewChargeMeta = r.chargeSessionCount > 0 || r.chargeDurationMs > 0L
            val useNewTraffic = r.trafficTotalBytes > 0L
            val useNewTrafficGranular = useNewTraffic && (
                r.trafficWifiFgBytes + r.trafficWifiBgBytes + r.trafficMobileFgBytes + r.trafficMobileBgBytes > 0L ||
                    r.trafficVpnWifiBytes + r.trafficVpnMobileBytes + r.trafficProxyRecoveredBytes > 0L
                )
            val useNewTemp = r.tempSampleCount > 0 || r.chargeTempMaxC != null || r.dischargeTempMaxC != null
            DailyTrendRecord(
                dateStr = r.dateStr,
                totalDrainPct = if (useNewPower) r.totalDrainPct else old.totalDrainPct,
                totalChargePct = if (useNewPower) r.totalChargePct else old.totalChargePct,
                drainDurationMs = if (useNewPower) r.drainDurationMs else old.drainDurationMs,
                drainRatePctPerHour = if (useNewPower) r.drainRatePctPerHour else old.drainRatePctPerHour,
                screenOnDurationMs = if (useNewPower) r.screenOnDurationMs else old.screenOnDurationMs,
                screenOnDrainPct = if (useNewPower) r.screenOnDrainPct else old.screenOnDrainPct,
                screenOffDurationMs = if (useNewPower) r.screenOffDurationMs else old.screenOffDurationMs,
                screenOffDrainPct = if (useNewPower) r.screenOffDrainPct else old.screenOffDrainPct,
                source = if (r.source.isNotBlank()) r.source else old.source,
                chargeSessionCount = if (useNewChargeMeta) r.chargeSessionCount else old.chargeSessionCount,
                chargeDurationMs = if (useNewChargeMeta) r.chargeDurationMs else old.chargeDurationMs,
                trafficTotalBytes = if (useNewTraffic) r.trafficTotalBytes else old.trafficTotalBytes,
                trafficWifiBytes = if (useNewTraffic) r.trafficWifiBytes else old.trafficWifiBytes,
                trafficMobileBytes = if (useNewTraffic) r.trafficMobileBytes else old.trafficMobileBytes,
                trafficFgBytes = if (useNewTraffic) r.trafficFgBytes else old.trafficFgBytes,
                trafficBgBytes = if (useNewTraffic) r.trafficBgBytes else old.trafficBgBytes,
                trafficWifiFgBytes = if (useNewTrafficGranular) r.trafficWifiFgBytes else old.trafficWifiFgBytes,
                trafficWifiBgBytes = if (useNewTrafficGranular) r.trafficWifiBgBytes else old.trafficWifiBgBytes,
                trafficMobileFgBytes = if (useNewTrafficGranular) r.trafficMobileFgBytes else old.trafficMobileFgBytes,
                trafficMobileBgBytes = if (useNewTrafficGranular) r.trafficMobileBgBytes else old.trafficMobileBgBytes,
                trafficVpnWifiBytes = if (useNewTrafficGranular) r.trafficVpnWifiBytes else old.trafficVpnWifiBytes,
                trafficVpnMobileBytes = if (useNewTrafficGranular) r.trafficVpnMobileBytes else old.trafficVpnMobileBytes,
                trafficProxyRecoveredBytes = if (useNewTrafficGranular) r.trafficProxyRecoveredBytes else old.trafficProxyRecoveredBytes,
                chargeTempMinC = if (useNewTemp && r.chargeTempMinC != null) r.chargeTempMinC else old.chargeTempMinC,
                chargeTempMaxC = if (useNewTemp && r.chargeTempMaxC != null) r.chargeTempMaxC else old.chargeTempMaxC,
                chargeTempAvgC = if (useNewTemp && r.chargeTempAvgC != null) r.chargeTempAvgC else old.chargeTempAvgC,
                dischargeTempMinC = if (useNewTemp && r.dischargeTempMinC != null) r.dischargeTempMinC else old.dischargeTempMinC,
                dischargeTempMaxC = if (useNewTemp && r.dischargeTempMaxC != null) r.dischargeTempMaxC else old.dischargeTempMaxC,
                dischargeTempAvgC = if (useNewTemp && r.dischargeTempAvgC != null) r.dischargeTempAvgC else old.dischargeTempAvgC,
                tempSampleCount = if (useNewTemp && r.tempSampleCount > 0) r.tempSampleCount else old.tempSampleCount,
                hotSampleCount = if (useNewTemp && r.tempSampleCount > 0) r.hotSampleCount else old.hotSampleCount
            )
        }

        val cv = ContentValues().apply {
            put("date_str", merged.dateStr)
            put("total_drain_pct", merged.totalDrainPct)
            put("total_charge_pct", merged.totalChargePct)
            put("drain_duration_ms", merged.drainDurationMs)
            put("drain_rate_pct_per_hour", merged.drainRatePctPerHour)
            put("screen_on_duration_ms", merged.screenOnDurationMs)
            put("screen_on_drain_pct", merged.screenOnDrainPct)
            put("screen_off_duration_ms", merged.screenOffDurationMs)
            put("screen_off_drain_pct", merged.screenOffDrainPct)
            put("source", merged.source)
            put("updated_at_ms", System.currentTimeMillis())
            put("charge_session_count", merged.chargeSessionCount)
            put("charge_duration_ms", merged.chargeDurationMs)
            put("traffic_total_bytes", merged.trafficTotalBytes)
            put("traffic_wifi_bytes", merged.trafficWifiBytes)
            put("traffic_mobile_bytes", merged.trafficMobileBytes)
            put("traffic_fg_bytes", merged.trafficFgBytes)
            put("traffic_bg_bytes", merged.trafficBgBytes)
            put("traffic_wifi_fg_bytes", merged.trafficWifiFgBytes)
            put("traffic_wifi_bg_bytes", merged.trafficWifiBgBytes)
            put("traffic_mobile_fg_bytes", merged.trafficMobileFgBytes)
            put("traffic_mobile_bg_bytes", merged.trafficMobileBgBytes)
            put("traffic_vpn_wifi_bytes", merged.trafficVpnWifiBytes)
            put("traffic_vpn_mobile_bytes", merged.trafficVpnMobileBytes)
            put("traffic_proxy_recovered_bytes", merged.trafficProxyRecoveredBytes)
            merged.chargeTempMinC?.let { put("charge_temp_min", it) } ?: putNull("charge_temp_min")
            merged.chargeTempMaxC?.let { put("charge_temp_max", it) } ?: putNull("charge_temp_max")
            merged.chargeTempAvgC?.let { put("charge_temp_avg", it) } ?: putNull("charge_temp_avg")
            merged.dischargeTempMinC?.let { put("discharge_temp_min", it) } ?: putNull("discharge_temp_min")
            merged.dischargeTempMaxC?.let { put("discharge_temp_max", it) } ?: putNull("discharge_temp_max")
            merged.dischargeTempAvgC?.let { put("discharge_temp_avg", it) } ?: putNull("discharge_temp_avg")
            put("temp_sample_count", merged.tempSampleCount)
            put("hot_sample_count", merged.hotSampleCount)
        }
        db.insertWithOnConflict("daily_archive", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun querySingleDaily(db: SQLiteDatabase, dateStr: String): DailyTrendRecord? {
        db.rawQuery("$SELECT_DAILY_COLS FROM daily_archive WHERE date_str = ?", arrayOf(dateStr)).use { c ->
            if (!c.moveToFirst()) return null
            return readDailyRow(c)
        }
    }

    fun listSnapshotMetas(limit: Int = 200): List<SnapshotMeta> {
        val out = mutableListOf<SnapshotMeta>()
        val db = readableDatabase
        db.rawQuery(
            """
            SELECT id, captured_at_ms, date_str, captured_time_label, note,
                   total_drain_pct, total_charge_pct, drain_rate_pct_per_hour,
                   screen_on_duration_ms, current_soc, health_pct, cycle_count,
                   max_charge_temp_c, max_discharge_temp_c, total_traffic_bytes
            FROM snapshots
            ORDER BY captured_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    SnapshotMeta(
                        id = c.getLong(0),
                        capturedAtMs = c.getLong(1),
                        dateStr = c.getString(2),
                        capturedTimeLabel = c.getString(3),
                        note = c.getString(4) ?: "",
                        totalDrainPct = c.getInt(5),
                        totalChargePct = c.getInt(6),
                        drainRatePctPerHour = c.getDouble(7),
                        screenOnDurationMs = c.getLong(8),
                        currentSoc = if (c.isNull(9)) null else c.getInt(9),
                        healthPct = if (c.isNull(10)) null else c.getDouble(10),
                        cycleCount = if (c.isNull(11)) null else c.getInt(11),
                        maxChargeTempC = if (c.isNull(12)) null else c.getDouble(12),
                        maxDischargeTempC = if (c.isNull(13)) null else c.getDouble(13),
                        totalTrafficBytes = c.getLong(14)
                    )
                )
            }
        }
        return out
    }

    fun loadSnapshot(id: Long): PowerSnapshot? {
        readableDatabase.rawQuery(
            "SELECT id, note, payload_json FROM snapshots WHERE id = ?",
            arrayOf(id.toString())
        ).use { c ->
            if (!c.moveToFirst()) return null
            val rowId = c.getLong(0)
            val note = c.getString(1) ?: ""
            val json = c.getString(2)
            return PowerSnapshot.fromJson(JSONObject(json)).copy(id = rowId, note = note)
        }
    }

    fun updateSnapshotNote(id: Long, note: String) {
        val cv = ContentValues().apply { put("note", note) }
        writableDatabase.update("snapshots", cv, "id = ?", arrayOf(id.toString()))
    }

    fun deleteSnapshot(id: Long) {
        writableDatabase.delete("snapshots", "id = ?", arrayOf(id.toString()))
    }

    fun listDailyTrends(limit: Int = 400): List<DailyTrendRecord> {
        val out = mutableListOf<DailyTrendRecord>()
        readableDatabase.rawQuery(
            "$SELECT_DAILY_COLS FROM daily_archive ORDER BY date_str DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readDailyRow(c))
            }
        }
        return out
    }

    private fun readDailyRow(c: android.database.Cursor): DailyTrendRecord = DailyTrendRecord(
        dateStr = c.getString(0),
        totalDrainPct = c.getInt(1),
        totalChargePct = c.getInt(2),
        drainDurationMs = c.getLong(3),
        drainRatePctPerHour = c.getDouble(4),
        screenOnDurationMs = c.getLong(5),
        screenOnDrainPct = c.getInt(6),
        screenOffDurationMs = c.getLong(7),
        screenOffDrainPct = c.getInt(8),
        source = c.getString(9) ?: "",
        chargeSessionCount = c.getInt(10),
        chargeDurationMs = c.getLong(11),
        trafficTotalBytes = c.getLong(12),
        trafficWifiBytes = c.getLong(13),
        trafficMobileBytes = c.getLong(14),
        trafficFgBytes = c.getLong(15),
        trafficBgBytes = c.getLong(16),
        chargeTempMinC = if (c.isNull(17)) null else c.getDouble(17),
        chargeTempMaxC = if (c.isNull(18)) null else c.getDouble(18),
        chargeTempAvgC = if (c.isNull(19)) null else c.getDouble(19),
        dischargeTempMinC = if (c.isNull(20)) null else c.getDouble(20),
        dischargeTempMaxC = if (c.isNull(21)) null else c.getDouble(21),
        dischargeTempAvgC = if (c.isNull(22)) null else c.getDouble(22),
        tempSampleCount = c.getInt(23),
        hotSampleCount = c.getInt(24),
        trafficWifiFgBytes = c.getLong(25),
        trafficWifiBgBytes = c.getLong(26),
        trafficMobileFgBytes = c.getLong(27),
        trafficMobileBgBytes = c.getLong(28),
        trafficVpnWifiBytes = c.getLong(29),
        trafficVpnMobileBytes = c.getLong(30),
        trafficProxyRecoveredBytes = c.getLong(31)
    )

    fun saveChargeCurve(record: ChargeCurveRecord): Long {
        val arr = JSONArray()
        record.points.forEach { arr.put(it.toJson()) }
        val cv = ContentValues().apply {
            put("label", record.label)
            put("started_at_ms", record.startedAtMs)
            put("ended_at_ms", record.endedAtMs)
            put("protocol_summary", record.protocolSummary)
            record.startSoc?.let { put("start_soc", it) } ?: putNull("start_soc")
            record.endSoc?.let { put("end_soc", it) } ?: putNull("end_soc")
            record.peakBatteryPowerW?.let { put("peak_bat_power_w", it) } ?: putNull("peak_bat_power_w")
            record.peakInputPowerW?.let { put("peak_input_power_w", it) } ?: putNull("peak_input_power_w")
            record.avgBatteryPowerW?.let { put("avg_bat_power_w", it) } ?: putNull("avg_bat_power_w")
            record.maxTempC?.let { put("max_temp_c", it) } ?: putNull("max_temp_c")
            put("point_count", record.points.size)
            put("points_json", arr.toString())
        }
        return writableDatabase.insert("charge_curve_sessions", null, cv)
    }

    fun listChargeCurveMetas(limit: Int = 60): List<ChargeCurveMeta> {
        val out = mutableListOf<ChargeCurveMeta>()
        readableDatabase.rawQuery(
            """
            SELECT id, label, started_at_ms, ended_at_ms, protocol_summary,
                   start_soc, end_soc, peak_bat_power_w, peak_input_power_w,
                   avg_bat_power_w, max_temp_c, point_count
            FROM charge_curve_sessions
            ORDER BY started_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ChargeCurveMeta(
                        id = c.getLong(0),
                        label = c.getString(1) ?: "",
                        startedAtMs = c.getLong(2),
                        endedAtMs = c.getLong(3),
                        protocolSummary = c.getString(4) ?: "",
                        startSoc = if (c.isNull(5)) null else c.getInt(5),
                        endSoc = if (c.isNull(6)) null else c.getInt(6),
                        peakBatteryPowerW = if (c.isNull(7)) null else c.getDouble(7),
                        peakInputPowerW = if (c.isNull(8)) null else c.getDouble(8),
                        avgBatteryPowerW = if (c.isNull(9)) null else c.getDouble(9),
                        maxTempC = if (c.isNull(10)) null else c.getDouble(10),
                        pointCount = c.getInt(11)
                    )
                )
            }
        }
        return out
    }

    fun loadChargeCurve(id: Long): ChargeCurveRecord? {
        readableDatabase.rawQuery(
            """
            SELECT id, label, started_at_ms, ended_at_ms, protocol_summary,
                   start_soc, end_soc, peak_bat_power_w, peak_input_power_w,
                   avg_bat_power_w, max_temp_c, points_json
            FROM charge_curve_sessions
            WHERE id = ?
            """.trimIndent(),
            arrayOf(id.toString())
        ).use { c ->
            if (!c.moveToFirst()) return null
            val arr = runCatching { JSONArray(c.getString(11)) }.getOrNull()
            val pts = ArrayList<ChargeCurvePoint>(arr?.length() ?: 0)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { pts.add(ChargeCurvePoint.fromJson(it)) }
                }
            }
            return ChargeCurveRecord(
                id = c.getLong(0),
                label = c.getString(1) ?: "",
                startedAtMs = c.getLong(2),
                endedAtMs = c.getLong(3),
                protocolSummary = c.getString(4) ?: "",
                startSoc = if (c.isNull(5)) null else c.getInt(5),
                endSoc = if (c.isNull(6)) null else c.getInt(6),
                peakBatteryPowerW = if (c.isNull(7)) null else c.getDouble(7),
                peakInputPowerW = if (c.isNull(8)) null else c.getDouble(8),
                avgBatteryPowerW = if (c.isNull(9)) null else c.getDouble(9),
                maxTempC = if (c.isNull(10)) null else c.getDouble(10),
                points = pts
            )
        }
    }

    fun renameChargeCurve(id: Long, newLabel: String) {
        val cv = ContentValues().apply { put("label", newLabel) }
        writableDatabase.update("charge_curve_sessions", cv, "id = ?", arrayOf(id.toString()))
    }

    fun deleteChargeCurve(id: Long) {
        writableDatabase.delete("charge_curve_sessions", "id = ?", arrayOf(id.toString()))
    }

    companion object {
        private const val DB_NAME = "power_insight.db"
        private const val DB_VERSION = 4

        private const val SELECT_DAILY_COLS = """
            SELECT date_str, total_drain_pct, total_charge_pct, drain_duration_ms,
                   drain_rate_pct_per_hour, screen_on_duration_ms, screen_on_drain_pct,
                   screen_off_duration_ms, screen_off_drain_pct, source,
                   charge_session_count, charge_duration_ms,
                   traffic_total_bytes, traffic_wifi_bytes, traffic_mobile_bytes,
                   traffic_fg_bytes, traffic_bg_bytes,
                   charge_temp_min, charge_temp_max, charge_temp_avg,
                   discharge_temp_min, discharge_temp_max, discharge_temp_avg,
                   temp_sample_count, hot_sample_count,
                   traffic_wifi_fg_bytes, traffic_wifi_bg_bytes,
                   traffic_mobile_fg_bytes, traffic_mobile_bg_bytes,
                   traffic_vpn_wifi_bytes, traffic_vpn_mobile_bytes,
                   traffic_proxy_recovered_bytes
        """
    }
}
