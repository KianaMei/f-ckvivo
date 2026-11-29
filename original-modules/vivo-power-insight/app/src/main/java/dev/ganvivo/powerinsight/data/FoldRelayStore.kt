package dev.ganvivo.powerinsight.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class SdcFoldCycle(
    val folded: Int,
    val foldedSec: Long,
    val unfold: Int,
    val unfoldSec: Long,
    val hover: Int,
    val hoverSec: Long,
    val mainExc: Int,
    val subExc: Int
)

data class FoldRelaySnapshot(
    val totalFolded: Int,
    val totalUnfold: Int,
    val totalHover: Int,
    val totalFoldedSec: Long,
    val totalUnfoldSec: Long,
    val startedDate: String,
    val resetCatchCount: Int,
    val lastSyncLabel: String,
    val dailyRecords: List<FoldDailyRecord>,
    val cachedFingerprintCount: Long?
)

/**
 * 折叠屏开合次数与内外屏时长本地接力台账（私有 SharedPreferences 持久留存）。
 *
 * 背景：vivo 的 FoldRecord.putFoldCountAndTimeVcode() 会在周期性上报后主动把
 * /data/system/vivo_sensor_sdc.db 的 sdc_fold_info(key='0') 整行清零。
 * 本类在每次只读采样（前端刷新或后台 3 小时轻量 Job）时对比上次原始读数：
 * - 若读数正常递增，累加差值；
 * - 若任意单调项回落（cur < lastRaw），判定系统刚刚执行了周期清零，立刻拦截并把当前周期全部增量接力并入本地永久总计与按日备份台账。
 */
object FoldRelayStore {
    private const val PREF_NAME = "fold_relay_v1"
    private const val KEY_INIT = "initialized"
    private const val KEY_STARTED_DATE = "started_date"
    private const val KEY_LAST_SYNC_LABEL = "last_sync_label"
    private const val KEY_RESET_CATCH = "reset_catch_count"

    private const val KEY_LAST_FOLDED = "last_raw_folded"
    private const val KEY_LAST_UNFOLD = "last_raw_unfold"
    private const val KEY_LAST_HOVER = "last_raw_hover"
    private const val KEY_LAST_FOLDED_SEC = "last_raw_folded_sec"
    private const val KEY_LAST_UNFOLD_SEC = "last_raw_unfold_sec"

    private const val KEY_TOTAL_FOLDED = "total_folded"
    private const val KEY_TOTAL_UNFOLD = "total_unfold"
    private const val KEY_TOTAL_HOVER = "total_hover"
    private const val KEY_TOTAL_FOLDED_SEC = "total_folded_sec"
    private const val KEY_TOTAL_UNFOLD_SEC = "total_unfold_sec"

    private const val KEY_DAILY_JSON = "daily_records_json"
    private const val KEY_FP_COUNT = "last_fp_count"

    private const val MAX_DAILY_DAYS = 365
    private val LOCK = Any()

    /**
     * 解析 sdc_fold_info 的 value 字符串："folded-foldedSec-unfold-unfoldSec-hover-hoverSec-mainExc-subExc"
     */
    fun parseSdcValue(raw: String?): SdcFoldCycle? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = text.split("-")
        if (parts.size < 6) return null
        val folded = parts[0].trim().toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val foldedSec = parts[1].trim().toLongOrNull()?.takeIf { it >= 0L } ?: return null
        val unfold = parts[2].trim().toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val unfoldSec = parts[3].trim().toLongOrNull()?.takeIf { it >= 0L } ?: return null
        val hover = parts[4].trim().toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val hoverSec = parts[5].trim().toLongOrNull()?.takeIf { it >= 0L } ?: return null
        val mainExc = parts.getOrNull(6)?.trim()?.toIntOrNull()?.takeIf { it >= 0 } ?: 0
        val subExc = parts.getOrNull(7)?.trim()?.toIntOrNull()?.takeIf { it >= 0 } ?: 0
        return SdcFoldCycle(
            folded = folded,
            foldedSec = foldedSec,
            unfold = unfold,
            unfoldSec = unfoldSec,
            hover = hover,
            hoverSec = hoverSec,
            mainExc = mainExc,
            subExc = subExc
        )
    }

    fun ingest(
        context: Context,
        cycle: SdcFoldCycle?,
        fingerprintCount: Long?
    ): FoldRelaySnapshot? = synchronized(LOCK) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val todayIso = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val syncLabel = LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))

        val storedFp = if (prefs.contains(KEY_FP_COUNT)) prefs.getLong(KEY_FP_COUNT, -1L).takeIf { it >= 0L } else null
        val effectiveFp = when {
            fingerprintCount != null && fingerprintCount >= 0L -> fingerprintCount
            else -> storedFp
        }
        if (fingerprintCount != null && fingerprintCount >= 0L) {
            prefs.edit().putLong(KEY_FP_COUNT, fingerprintCount).apply()
        }

        val initialized = prefs.getBoolean(KEY_INIT, false)
        if (cycle == null) {
            if (!initialized) return null
            return readSnapshotLocked(prefs, effectiveFp)
        }

        val dailyMap = loadDailyMapLocked(prefs)

        if (!initialized) {
            dailyMap[todayIso] = FoldDailyRecord(
                dateStr = todayIso,
                foldedCount = cycle.folded,
                unfoldCount = cycle.unfold,
                hoverCount = cycle.hover,
                foldedSec = cycle.foldedSec,
                unfoldSec = cycle.unfoldSec
            )
            prefs.edit()
                .putBoolean(KEY_INIT, true)
                .putString(KEY_STARTED_DATE, todayIso)
                .putString(KEY_LAST_SYNC_LABEL, syncLabel)
                .putInt(KEY_RESET_CATCH, 0)
                .putInt(KEY_LAST_FOLDED, cycle.folded)
                .putInt(KEY_LAST_UNFOLD, cycle.unfold)
                .putInt(KEY_LAST_HOVER, cycle.hover)
                .putLong(KEY_LAST_FOLDED_SEC, cycle.foldedSec)
                .putLong(KEY_LAST_UNFOLD_SEC, cycle.unfoldSec)
                .putInt(KEY_TOTAL_FOLDED, cycle.folded)
                .putInt(KEY_TOTAL_UNFOLD, cycle.unfold)
                .putInt(KEY_TOTAL_HOVER, cycle.hover)
                .putLong(KEY_TOTAL_FOLDED_SEC, cycle.foldedSec)
                .putLong(KEY_TOTAL_UNFOLD_SEC, cycle.unfoldSec)
                .putString(KEY_DAILY_JSON, serializeDailyMap(dailyMap))
                .apply()
            return readSnapshotLocked(prefs, effectiveFp)
        }

        val lastFolded = prefs.getInt(KEY_LAST_FOLDED, 0)
        val lastUnfold = prefs.getInt(KEY_LAST_UNFOLD, 0)
        val lastHover = prefs.getInt(KEY_LAST_HOVER, 0)
        val lastFoldedSec = prefs.getLong(KEY_LAST_FOLDED_SEC, 0L)
        val lastUnfoldSec = prefs.getLong(KEY_LAST_UNFOLD_SEC, 0L)

        // FoldRecord.resetFoldStatus() 会将 8 个字段同时置 0；任意一项回落即表明发生了整行重置
        val resetDetected = cycle.folded < lastFolded ||
            cycle.unfold < lastUnfold ||
            cycle.hover < lastHover ||
            cycle.foldedSec < lastFoldedSec ||
            cycle.unfoldSec < lastUnfoldSec

        val dFolded = if (resetDetected) cycle.folded else (cycle.folded - lastFolded)
        val dUnfold = if (resetDetected) cycle.unfold else (cycle.unfold - lastUnfold)
        val dHover = if (resetDetected) cycle.hover else (cycle.hover - lastHover)
        val dFoldedSec = if (resetDetected) cycle.foldedSec else (cycle.foldedSec - lastFoldedSec)
        val dUnfoldSec = if (resetDetected) cycle.unfoldSec else (cycle.unfoldSec - lastUnfoldSec)

        val newTotalFolded = prefs.getInt(KEY_TOTAL_FOLDED, 0) + dFolded
        val newTotalUnfold = prefs.getInt(KEY_TOTAL_UNFOLD, 0) + dUnfold
        val newTotalHover = prefs.getInt(KEY_TOTAL_HOVER, 0) + dHover
        val newTotalFoldedSec = prefs.getLong(KEY_TOTAL_FOLDED_SEC, 0L) + dFoldedSec
        val newTotalUnfoldSec = prefs.getLong(KEY_TOTAL_UNFOLD_SEC, 0L) + dUnfoldSec
        val newResetCatch = prefs.getInt(KEY_RESET_CATCH, 0) + if (resetDetected) 1 else 0

        val curDay = dailyMap[todayIso]
        dailyMap[todayIso] = FoldDailyRecord(
            dateStr = todayIso,
            foldedCount = (curDay?.foldedCount ?: 0) + dFolded,
            unfoldCount = (curDay?.unfoldCount ?: 0) + dUnfold,
            hoverCount = (curDay?.hoverCount ?: 0) + dHover,
            foldedSec = (curDay?.foldedSec ?: 0L) + dFoldedSec,
            unfoldSec = (curDay?.unfoldSec ?: 0L) + dUnfoldSec
        )

        prefs.edit()
            .putString(KEY_LAST_SYNC_LABEL, syncLabel)
            .putInt(KEY_RESET_CATCH, newResetCatch)
            .putInt(KEY_LAST_FOLDED, cycle.folded)
            .putInt(KEY_LAST_UNFOLD, cycle.unfold)
            .putInt(KEY_LAST_HOVER, cycle.hover)
            .putLong(KEY_LAST_FOLDED_SEC, cycle.foldedSec)
            .putLong(KEY_LAST_UNFOLD_SEC, cycle.unfoldSec)
            .putInt(KEY_TOTAL_FOLDED, newTotalFolded)
            .putInt(KEY_TOTAL_UNFOLD, newTotalUnfold)
            .putInt(KEY_TOTAL_HOVER, newTotalHover)
            .putLong(KEY_TOTAL_FOLDED_SEC, newTotalFoldedSec)
            .putLong(KEY_TOTAL_UNFOLD_SEC, newTotalUnfoldSec)
            .putString(KEY_DAILY_JSON, serializeDailyMap(dailyMap))
            .apply()

        return readSnapshotLocked(prefs, effectiveFp)
    }

    private fun readSnapshotLocked(
        prefs: android.content.SharedPreferences,
        fpCount: Long?
    ): FoldRelaySnapshot {
        val dailyList = loadDailyMapLocked(prefs)
            .values
            .sortedByDescending { it.dateStr }
            .take(30)
        return FoldRelaySnapshot(
            totalFolded = prefs.getInt(KEY_TOTAL_FOLDED, 0),
            totalUnfold = prefs.getInt(KEY_TOTAL_UNFOLD, 0),
            totalHover = prefs.getInt(KEY_TOTAL_HOVER, 0),
            totalFoldedSec = prefs.getLong(KEY_TOTAL_FOLDED_SEC, 0L),
            totalUnfoldSec = prefs.getLong(KEY_TOTAL_UNFOLD_SEC, 0L),
            startedDate = prefs.getString(KEY_STARTED_DATE, "") ?: "",
            resetCatchCount = prefs.getInt(KEY_RESET_CATCH, 0),
            lastSyncLabel = prefs.getString(KEY_LAST_SYNC_LABEL, "") ?: "",
            dailyRecords = dailyList,
            cachedFingerprintCount = fpCount
        )
    }

    private fun loadDailyMapLocked(prefs: android.content.SharedPreferences): LinkedHashMap<String, FoldDailyRecord> {
        val out = LinkedHashMap<String, FoldDailyRecord>()
        val raw = prefs.getString(KEY_DAILY_JSON, null) ?: return out
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rec = FoldDailyRecord.fromJson(obj)
                if (rec.dateStr.isNotBlank()) {
                    out[rec.dateStr] = rec
                }
            }
        }
        return out
    }

    private fun serializeDailyMap(map: Map<String, FoldDailyRecord>): String {
        val trimmed = map.values.sortedByDescending { it.dateStr }.take(MAX_DAILY_DAYS)
        val arr = JSONArray()
        for (rec in trimmed) {
            arr.put(rec.toJson())
        }
        return arr.toString()
    }
}
