package dev.ganvivo.powerinsight.data

import android.content.Context
import android.content.pm.PackageManager
import android.util.Base64
import org.json.JSONArray
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class CollectionBundle(
    val snapshot: PowerSnapshot,
    val historicalDailyTrends: List<DailyTrendRecord>,
    val warnings: List<String>
)

// 通过 Root 只读采集 OriginOS 7 底层功耗/充电/温度全量数据：
// 1. /data/system/pie/YYYYMMDD-PIE-*.db（via /system/bin/sqlite3 -readonly -json）
// 2. /data/user/0/com.vivo.pie/cache_databases/YYYY-MM-DD/overviewBatteryLife.bin（内存解码）
// 3. /sys/class/power_supply/battery、/sys/class/fuelsummary、/sys/class/cms_class
class PiePowerCollector(private val context: Context) : PowerCollector {

    // vfcs 充电引擎 dmesg 证据正则：主状态机 / 适配器 PPS APDO 能力 / 手机侧合同功率
    private val MAIN_SM_RE = Regex("""MAIN_SM:([A-Z_]+)""")
    private val ADAPTER_PDO_RE = Regex("""adapter_pdo\((\d+),(\d+),(\d+)\)""")
    private val CHG_ADPT_POWER_RE = Regex("""chg_adapter_power=(\d+)""")

    private data class FgSpan(val pkg: String, val startMs: Long, val endMs: Long)

    private data class StateRow(
        val timeMs: Long,
        val formattedTime: String,
        val level: Int,
        val levelUi: Int,
        val voltageMv: Int,
        val tempC: Int,
        val charge: Int,
        val screen: Int,
        val currentMa: Int,
        val adapterType: Int,
        val chargeFullMah: Int
    )

    private val pm: PackageManager = context.packageManager
    private val appNameCache = HashMap<String, String>()

    override suspend fun collectToday(note: String): Result<CollectionBundle> {
        val nowMs = System.currentTimeMillis()
        val nowDt = LocalDateTime.now()
        val todayYmd = nowDt.format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        val todayIso = nowDt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        val capturedLabel = nowDt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        val zone = ZoneId.systemDefault()
        val todayStartEpochSec = nowDt.toLocalDate().atStartOfDay(zone).toEpochSecond()
        val todayEndEpochSec = todayStartEpochSec + 86_400L

        val script = buildReadOnlyBatchScript(todayYmd, todayStartEpochSec)
        val exec = RootShell.runScript(script, timeoutSec = 30L)
        if (!exec.isSuccess && exec.stdout.isBlank()) {
            val detail = exec.stderr.ifBlank { "未获得 Root 权限或 su 调用失败（exit=${exec.exitCode}）" }
            return Result.failure(IllegalStateException(detail))
        }

        val sections = parseSections(exec.stdout)
        val warnings = mutableListOf<String>()

        val meta = parseKvLines(sections["META"].orEmpty())
        val deviceModel = meta["marketname"].orEmpty()
            .ifBlank { meta["hostname"].orEmpty().replace('-', ' ') }
            .ifBlank { meta["model"].orEmpty() }
            .ifBlank { android.os.Build.MODEL }
        val romVersion = meta["rom"].orEmpty().ifBlank { android.os.Build.DISPLAY }
        val dbPath = meta["db_path"].orEmpty()
        if (dbPath.isBlank()) {
            warnings += "未在 /data/system/pie/ 找到今日 PIE 数据库，仅显示实时 sysfs 数据"
        }

        val sysfs = parseKvLines(sections["SYSFS"].orEmpty())
        val fuelItems = parseFuelSummaryPairs(
            sections["FUEL_ITEM"].orEmpty(),
            sections["FUEL_DATA"].orEmpty(),
            sections["FUEL_ITEM_EX"].orEmpty(),
            sections["FUEL_DATA_EX"].orEmpty()
        )

        val gasGaugeRows = parseJsonArray(sections["PIE_GAS_GAUGE"])
        val battStateRows = parseJsonArray(sections["PIE_BATTERY_STATE"])
        val thermalTempRows = parseJsonArray(sections["PIE_THERMAL_TEMP"])
        val thermalChargeRows = parseJsonArray(sections["PIE_THERMAL_CHARGE"])
        val foregroundRows = parseJsonArray(sections["PIE_FOREGROUND"])
        val brightnessRows = parseJsonArray(sections["PIE_BRIGHTNESS"])
        val wifiTrafficRows = parseJsonArray(sections["PIE_WIFI_TRAFFIC"])
        val modemTrafficRows = parseJsonArray(sections["PIE_MODEM_TRAFFIC"])
        val dailyHealthRows = parseJsonArray(sections["PIE_DAILY_HEALTH"])
        val standbyRows = parseJsonArray(sections["PIE_STANDBY"])
        val netWakeupRows = parseJsonArray(sections["PIE_NET_WAKEUP"])
        val wakeupTotalRows = parseJsonArray(sections["PIE_WAKEUP_TOTAL"])

        // 0. 解析时间覆盖范围
        var dataRangeStart: String? = null
        var dataRangeEnd: String? = null
        if (battStateRows.length() > 0) {
            dataRangeStart = battStateRows.optJSONObject(0)?.optString("formatted_start_time")
                ?.takeIf { it.isNotBlank() }
            dataRangeEnd = battStateRows.optJSONObject(battStateRows.length() - 1)
                ?.optString("formatted_start_time")?.takeIf { it.isNotBlank() }
        } else if (gasGaugeRows.length() > 0) {
            dataRangeStart = gasGaugeRows.optJSONObject(0)?.optString("formatted_start_time")
                ?.takeIf { it.isNotBlank() }
            dataRangeEnd = gasGaugeRows.optJSONObject(gasGaugeRows.length() - 1)
                ?.optString("formatted_end_time")?.takeIf { it.isNotBlank() }
        }

        // 1. 汇总亮度分钟桶（用于计算全天平均亮度 & 各应用平均亮度）
        val brightnessMinuteBuckets = HashMap<Long, Pair<Long, Long>>() // minuteIdx -> (weightedNitSec, totalSec)
        var totalBrightWeighted = 0.0
        var totalBrightDurationMs = 0L
        for (i in 0 until brightnessRows.length()) {
            val row = brightnessRows.optJSONObject(i) ?: continue
            val bri = row.optInt("brightness", -1)
            val dur = row.optLong("duration", 0L)
            val st = row.optLong("start_time", 0L)
            val et = row.optLong("end_time", 0L)
            if (bri in 1..3000 && dur in 1L..86_400_000L) {
                totalBrightWeighted += bri.toDouble() * dur
                totalBrightDurationMs += dur
            }
            if (bri in 1..3000 && et > st && et - st <= 86_400_000L) {
                var m = st / 60_000L
                val endM = et / 60_000L
                while (m <= endM) {
                    val mStart = m * 60_000L
                    val overlapSec = (min(et, mStart + 60_000L) - max(st, mStart)) / 1000L
                    if (overlapSec > 0L) {
                        val prev = brightnessMinuteBuckets[m]
                        brightnessMinuteBuckets[m] = if (prev != null) {
                            (prev.first + bri.toLong() * overlapSec) to (prev.second + overlapSec)
                        } else {
                            (bri.toLong() * overlapSec) to overlapSec
                        }
                    }
                    m++
                }
            }
        }
        val avgBrightnessNit = if (totalBrightDurationMs > 0L) {
            totalBrightWeighted / totalBrightDurationMs
        } else null

        // 2. 构建前台应用时间段（同时用于计算应用平均亮度 & 关联温度采样的前台应用）
        val fgSpans = ArrayList<FgSpan>(foregroundRows.length())
        val fgSpansByPkg = HashMap<String, MutableList<FgSpan>>()
        for (i in 0 until foregroundRows.length()) {
            val row = foregroundRows.optJSONObject(i) ?: continue
            val pkg = row.optString("app", "")
            val st = row.optLong("start_time", 0L)
            val et = row.optLong("end_time", 0L)
            if (pkg.isNotBlank() && pkg != "screen_off" && et > st) {
                val span = FgSpan(pkg, st, et)
                fgSpans.add(span)
                fgSpansByPkg.getOrPut(pkg) { mutableListOf() }.add(span)
            }
        }
        fgSpans.sortBy { it.startMs }

        // 3. 解析 ① 应用耗电明细 + ② 按小时分布 + 总体续航概览
        var totalDrainPct = 0
        var totalChargePct = 0
        var drainDurationMs = 0L
        var screenOnDurationMs = 0L
        var screenOnDrainPct = 0
        var screenOffDurationMs = 0L
        var screenOffDrainPct = 0
        var totalGasGaugeMah = 0.0

        class AppAcc(val pkg: String) {
            var fgMs = 0L
            var gasGaugeMah = 0.0
            var drainPct = 0
            var count = 0
        }
        val appAccMap = LinkedHashMap<String, AppAcc>()

        class HourAcc(val hour: Int) {
            var chargePct = 0
            var dischargePct = 0
            var screenOnMs = 0L
            var screenOffMs = 0L
            var chargeDurationMs = 0L
            var hasRecords = false
        }
        val hourAccs = Array(24) { HourAcc(it) }

        for (i in 0 until gasGaugeRows.length()) {
            val row = gasGaugeRows.optJSONObject(i) ?: continue
            val dur = row.optLong("duration", 0L)
            if (dur <= 0L || dur > 86_400_000L) continue
            val charge = row.optInt("charge", 0)
            val screen = row.optInt("screen", 0)
            val levelUi = row.optInt("level_ui", 0)
            val gasGauge = row.optDouble("gas_gauge", 0.0)
            val app = row.optString("app", "")
            val startStr = row.optString("formatted_start_time", "")

            val hourIdx = parseHourFromFormatted(startStr)
            if (hourIdx in 0..23) {
                val ha = hourAccs[hourIdx]
                ha.hasRecords = true
                if (screen == 1) ha.screenOnMs += dur else ha.screenOffMs += dur
                if (charge == 1) {
                    ha.chargeDurationMs += dur
                    if (levelUi < 0) ha.chargePct += abs(levelUi)
                } else {
                    if (levelUi > 0) ha.dischargePct += levelUi
                }
            }

            if (charge == 0) {
                drainDurationMs += dur
                if (levelUi > 0) totalDrainPct += levelUi
                if (gasGauge > 0.0) totalGasGaugeMah += gasGauge
                if (screen == 1) {
                    screenOnDurationMs += dur
                    if (levelUi > 0) screenOnDrainPct += levelUi
                    if (app.isNotBlank() && app != "screen_off") {
                        val acc = appAccMap.getOrPut(app) { AppAcc(app) }
                        acc.fgMs += dur
                        if (gasGauge > 0.0) acc.gasGaugeMah += gasGauge
                        if (levelUi > 0) acc.drainPct += levelUi
                        acc.count++
                    }
                } else {
                    screenOffDurationMs += dur
                    if (levelUi > 0) screenOffDrainPct += levelUi
                }
            } else {
                if (levelUi < 0) totalChargePct += abs(levelUi)
            }
        }

        // 若某小时 raw_battery_state 有充电但 gas_gauge 记为 0，做一次 state 兜底校验
        val states = ArrayList<StateRow>(battStateRows.length())
        for (i in 0 until battStateRows.length()) {
            val r = battStateRows.optJSONObject(i) ?: continue
            states.add(
                StateRow(
                    timeMs = r.optLong("start_time", 0L),
                    formattedTime = r.optString("formatted_start_time", ""),
                    level = r.optInt("level", 0),
                    levelUi = r.optInt("level_ui", 0),
                    voltageMv = r.optInt("voltage", 0),
                    tempC = r.optInt("temperature", -999),
                    charge = r.optInt("charge", 0),
                    screen = r.optInt("screen", 0),
                    currentMa = r.optInt("current", 0),
                    adapterType = r.optInt("adapter_type", 0),
                    chargeFullMah = r.optInt("charge_full", 0)
                )
            )
        }
        // 检查每小时是否有 battery_state 充电但 gas_gauge 无记录的情况
        for (i in 1 until states.size) {
            val prev = states[i - 1]
            val cur = states[i]
            val h = parseHourFromFormatted(cur.formattedTime)
            if (h in 0..23 && !hourAccs[h].hasRecords) {
                hourAccs[h].hasRecords = true
                if (cur.charge == 1 && cur.levelUi > prev.levelUi) {
                    hourAccs[h].chargePct += (cur.levelUi - prev.levelUi)
                } else if (cur.charge == 0 && prev.levelUi > cur.levelUi) {
                    hourAccs[h].dischargePct += (prev.levelUi - cur.levelUi)
                }
            }
        }

        // 计算所有应用的平均亮度（与 ScreenOnAppPowerSkillImpl 同算法）
        val appUsages = appAccMap.values
            .filter { it.fgMs > 0L }
            .map { acc ->
                val hours = acc.fgMs / 3_600_000.0
                val avgMa = if (hours > 0.0) acc.gasGaugeMah / hours else 0.0
                val rate = if (hours > 0.0) acc.drainPct / hours else 0.0
                val appBright = computeAppAvgBrightness(fgSpansByPkg[acc.pkg], brightnessMinuteBuckets)
                AppPowerUsage(
                    packageName = acc.pkg,
                    appName = resolveAppName(acc.pkg),
                    foregroundDurationMs = acc.fgMs,
                    drainPct = acc.drainPct,
                    drainRatePctPerHour = rate,
                    avgCurrentMa = avgMa,
                    avgBrightnessNit = appBright,
                    gasGaugeMah = acc.gasGaugeMah,
                    recordCount = acc.count
                )
            }
            .sortedWith(compareByDescending<AppPowerUsage> { it.drainPct }.thenByDescending { it.foregroundDurationMs })

        val currentHour = nowDt.hour
        val hourlyItems = hourAccs
            .filter { it.hour <= currentHour || it.hasRecords }
            .map { ha ->
                val endLabel = if (ha.hour == currentHour && dataRangeEnd != null && dataRangeEnd.length >= 16) {
                    dataRangeEnd.substring(11, 16)
                } else {
                    String.format("%02d:00", (ha.hour + 1) % 24)
                }
                val label = String.format("%02d:00–%s", ha.hour, endLabel)
                val status = inferHourStatus(ha.chargePct, ha.chargeDurationMs, ha.dischargePct, ha.screenOnMs, ha.screenOffMs, ha.hasRecords)
                HourlyPowerItem(
                    hour = ha.hour,
                    label = label,
                    chargePct = ha.chargePct,
                    dischargePct = ha.dischargePct,
                    screenOnMs = ha.screenOnMs,
                    screenOffMs = ha.screenOffMs,
                    chargeDurationMs = ha.chargeDurationMs,
                    statusText = status,
                    hasRecords = ha.hasRecords
                )
            }

        val drainHours = drainDurationMs / 3_600_000.0
        val screenOnHours = screenOnDurationMs / 3_600_000.0
        val screenOffHours = screenOffDurationMs / 3_600_000.0
        val overview = DailyOverview(
            totalDrainPct = totalDrainPct,
            totalChargePct = totalChargePct,
            drainDurationMs = drainDurationMs,
            drainRatePctPerHour = if (drainHours > 0.0) totalDrainPct / drainHours else 0.0,
            screenOnDurationMs = screenOnDurationMs,
            screenOnDrainPct = screenOnDrainPct,
            screenOnDrainRatePctPerHour = if (screenOnHours > 0.0) screenOnDrainPct / screenOnHours else 0.0,
            screenOffDurationMs = screenOffDurationMs,
            screenOffDrainPct = screenOffDrainPct,
            screenOffDrainRatePctPerHour = if (screenOffHours > 0.0) screenOffDrainPct / screenOffHours else 0.0,
            avgBrightnessNit = avgBrightnessNit,
            totalGasGaugeMah = totalGasGaugeMah
        )

        // 4. 解析 ④ 网络流量消耗（优先走 netstats detail full tun0 隧道穿透还原真实应用，剔除 FlClash 等代理转发占榜；兜底回退 PIE 流量表）
        val netstatsParser = NetstatsTrafficParser(context, todayStartEpochSec, todayEndEpochSec)
        sections["VPN_OWNER"].orEmpty().lineSequence().forEach { netstatsParser.feedVpnOwnerLine(it) }
        sections["NETSTATS"].orEmpty().lineSequence().forEach { netstatsParser.feedNetstatsLine(it) }
        val netstatsTraffic = netstatsParser.buildSummary("Android netstats (tun0 穿透)")

        val trafficSummary = if (netstatsTraffic.totalBytes > 0L) {
            netstatsTraffic
        } else {
            class TrafficAcc(val pkg: String) {
                var wifiFg = 0L
                var wifiBg = 0L
                var modFg = 0L
                var modBg = 0L
            }
            val trafficMap = LinkedHashMap<String, TrafficAcc>()
            for (i in 0 until wifiTrafficRows.length()) {
                val r = wifiTrafficRows.optJSONObject(i) ?: continue
                val pkg = r.optString("name", "")
                if (pkg.isBlank()) continue
                val acc = trafficMap.getOrPut(pkg) { TrafficAcc(pkg) }
                acc.wifiFg += max(0L, r.optLong("fg_bytes", 0L))
                acc.wifiBg += max(0L, r.optLong("bg_bytes", 0L))
            }
            for (i in 0 until modemTrafficRows.length()) {
                val r = modemTrafficRows.optJSONObject(i) ?: continue
                val pkg = r.optString("name", "")
                if (pkg.isBlank()) continue
                val acc = trafficMap.getOrPut(pkg) { TrafficAcc(pkg) }
                acc.modFg += max(0L, r.optLong("fg_bytes", 0L))
                acc.modBg += max(0L, r.optLong("bg_bytes", 0L))
            }
            val trafficApps = trafficMap.values
                .map {
                    val label = resolveAppName(it.pkg)
                    AppTrafficItem(
                        packageName = it.pkg,
                        appName = label,
                        wifiFgBytes = it.wifiFg,
                        wifiBgBytes = it.wifiBg,
                        mobileFgBytes = it.modFg,
                        mobileBgBytes = it.modBg,
                        isProxyApp = netstatsParser.isProxyApp(null, it.pkg, label)
                    )
                }
                .filter { it.totalBytes > 0L }
                .sortedByDescending { it.totalBytes }

            val wifiTotal = trafficApps.sumOf { it.wifiFgBytes + it.wifiBgBytes }
            val modTotal = trafficApps.sumOf { it.mobileFgBytes + it.mobileBgBytes }
            val fgTotal = trafficApps.sumOf { it.fgBytes }
            val bgTotal = trafficApps.sumOf { it.bgBytes }
            val proxyResidual = trafficApps.filter { it.isProxyApp }.sumOf { it.totalBytes }
            TrafficSummary(
                totalBytes = wifiTotal + modTotal,
                wifiTotalBytes = wifiTotal,
                mobileTotalBytes = modTotal,
                foregroundTotalBytes = fgTotal,
                backgroundTotalBytes = bgTotal,
                apps = trafficApps,
                proxyRecoveredBytes = 0L,
                proxyResidualBytes = proxyResidual,
                trafficSource = "PIE 流量表（已标记代理项）"
            )
        }

        // 5. 解析 ⑤ 电池健康度 & 循环次数（PIE daily_battery_info + 实时 sysfs + fuelsummary 对齐项三保险）
        val pieHealthObj = dailyHealthRows.optJSONObject(0)
        val sysSoh = sysfs["fuel_soh"]?.toDoubleOrNull()?.takeIf { it in 1.0..100.0 }
        val sysSohHealth = sysfs["fuel_soh_health"]?.toDoubleOrNull()?.takeIf { it in 1.0..100.0 }
        val fuelUsableSoh = (fuelItems["ID_INT__USABLE_SOH"] ?: sysfs["cms_usable_soh"])?.toIntOrNull()
            ?.takeIf { it in 10..1000 }?.let { it / 10.0 }
        val fuelTrueSoh = fuelItems["ID_INT__2P_TRUE_SOH"]?.toIntOrNull()
            ?.takeIf { it in 10..1000 }?.let { it / 10.0 }
        val sysCycle = (sysfs["fuel_cycle"] ?: sysfs["bat_cycle"] ?: fuelItems["ID_INT__CYCLE"])
            ?.toIntOrNull()?.takeIf { it >= 0 }
        val sysFullMah = sysfs["fuel_cap_mah"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: states.lastOrNull()?.chargeFullMah?.takeIf { it > 0 }

        val pieSoh = pieHealthObj?.optDouble("battery_health_level", -1.0)?.takeIf { it in 1.0..100.0 }
        val pieUsableSoh = pieHealthObj?.optDouble("usable_battery_health_level", -1.0)?.takeIf { it in 1.0..100.0 }
        val pieTrueSoh = pieHealthObj?.optDouble("true_battery_health_level", -1.0)?.takeIf { it in 1.0..100.0 }
        val pieCycle = pieHealthObj?.optInt("battery_cycle_count", -1)?.takeIf { it >= 0 }
        val pieCapMah = pieHealthObj?.optInt("capacity_mah", -1)?.takeIf { it > 0 }
        val pieFullMah = pieHealthObj?.optInt("battery_full_capacity", -1)?.takeIf { it > 0 }
        val pieHealthTime = pieHealthObj?.optString("formatted_start_time")?.takeIf { it.isNotBlank() }

        val encInfo = sysfs["bat_encryptor_info"]?.takeIf { it.isNotBlank() && it != "0" }
        val encMap = parseEncryptorKv(encInfo)
        val mfgDate = sysfs["bat_mfg_date"]?.takeIf { it.isNotBlank() && it != "0" && it != "-1" && it != "unknown" }
            ?: formatYyyymmdd(encMap["BMD"])
        val firstUseDate = sysfs["bat_first_use"]?.takeIf { it.isNotBlank() && it != "0" && it != "-1" && it != "unknown" }
            ?: formatYyyymmdd(encMap["BFUD"])
        val qmaxMah = sysfs["fg_common_qmax"]?.toIntOrNull()?.takeIf { it in 1000..20000 }
        val bqDesignMah = sysfs["bq_design_mah"]?.toIntOrNull()?.let { if (it > 100_000) it / 1000 else it }?.takeIf { it in 1000..20000 }
        val bqFullMah = sysfs["bq_full_uah"]?.toIntOrNull()?.let { if (it > 100_000) it / 1000 else it }?.takeIf { it in 1000..20000 }
        val socDecimalPct = sysfs["bat_soc_decimal"]?.toDoubleOrNull()?.let { raw ->
            when {
                raw in 0.1..100.0 -> raw
                raw in 100.0..10000.0 -> raw / 100.0
                else -> null
            }
        }

        val batteryHealth = BatteryHealthInfo(
            healthPct = sysSoh ?: pieSoh ?: sysSohHealth,
            usableHealthPct = fuelUsableSoh ?: pieUsableSoh ?: sysSohHealth,
            trueHealthPct = fuelTrueSoh ?: pieTrueSoh ?: sysSoh,
            cycleCount = sysCycle ?: pieCycle ?: encMap["BC"]?.toIntOrNull(),
            fullCapacityMah = sysFullMah ?: bqFullMah ?: pieFullMah,
            designCapacityMah = pieCapMah ?: bqDesignMah,
            recordTime = pieHealthTime ?: capturedLabel,
            sourceLabel = when {
                sysSoh != null && pieHealthObj != null -> "内核 fuelsummary + PIE 每日健康表"
                sysSoh != null -> "内核 /sys/class/fuelsummary 实时节点"
                pieHealthObj != null -> "PIE daily_battery_info"
                else -> "未读取到"
            },
            qmaxMah = qmaxMah,
            manufactureDate = mfgDate,
            firstUsageDate = firstUseDate
        )

        // 6. 解析 ⑥ 详细充电数据（含充电时段 + 具体协议名 + VBUS/IBUS + 快充 + 实时电压/电流）
        val sessions = buildChargingSessions(states, thermalChargeRows)
        val rawVoltage = sysfs["bat_voltage_now"]?.toLongOrNull()
        val liveVoltageV = when {
            rawVoltage != null && rawVoltage > 100_000L -> rawVoltage / 1_000_000.0
            rawVoltage != null && rawVoltage > 0L -> rawVoltage / 1_000.0
            else -> states.lastOrNull()?.voltageMv?.takeIf { it > 0 }?.let { it / 1_000.0 }
        }
        val rawCurrent = sysfs["bat_current_now"]?.toLongOrNull()
        val liveCurrentMa = when {
            rawCurrent != null && abs(rawCurrent) > 50_000L -> rawCurrent / 1_000.0
            rawCurrent != null -> rawCurrent.toDouble()
            else -> states.lastOrNull()?.currentMa?.toDouble()
        }
        val liveSoc = sysfs["bat_capacity"]?.toIntOrNull() ?: states.lastOrNull()?.levelUi
        val liveStatus = translateBatteryStatus(sysfs["bat_status"])
        val liveBatTempC = sysfs["bat_temp"]?.toIntOrNull()?.let { it / 10.0 }
            ?: states.lastOrNull()?.tempC?.takeIf { it in -40..100 }?.toDouble()
        val liveBoardTempC = (sysfs["bat_board_temp"] ?: sysfs["cms_board_temp"])?.toIntOrNull()
            ?.let { if (abs(it) > 120) it / 10.0 else it.toDouble() }
            ?: sysfs["fuel_board_temp"]?.toDoubleOrNull()

        val vbusV = sysfs["cms_chg_voltage"]?.toDoubleOrNull()?.takeIf { it > 500.0 }?.let { it / 1000.0 }
        val ibusMa = sysfs["cms_ibus"]?.toDoubleOrNull()?.takeIf { it >= 0.0 }
        val inputPowerW = if (vbusV != null && ibusMa != null && ibusMa > 0.0) {
            (vbusV * ibusMa) / 1000.0
        } else null

        val vfcpMaxW = fuelItems["ID_INT__VFCP_POWER_MAX"]?.toIntOrNull()
            ?.takeIf { it > 0 }?.let { mapVfcpToActualPower(it) }
        val ppsMaxW = fuelItems["ID_INT__PPS_POWER_MAX"]?.toIntOrNull()?.takeIf { it > 0 }
        val ufcsMaxW = fuelItems["ID_INT__UFCS_POWER_MAX"]?.toIntOrNull()?.takeIf { it > 0 }
        val supportedProtocolsSummary = listOfNotNull(
            vfcpMaxW?.let { "vivo VFCP 闪充 ${it}W" },
            ppsMaxW?.let { "USB PD PPS ${it}W" },
            ufcsMaxW?.let { "UFCS 融合快充 ${it}W" }
        ).joinToString(" · ").ifBlank { null }

        val rawProtoCode = fuelItems["ID_BYTE__VFCS_PROTOCOL"]
        val effectiveProtoCode = resolveEffectiveProtocolCode(rawProtoCode, fuelItems)
        val bc12Type = fuelItems["ID_BYTE__BC1P2_TYPE"]
        val pd9v = fuelItems["ID_BIT__PD_9V"] == "1"
        val termBit = fuelItems["ID_BIT__TERM"] == "1"
        val fchgBit = fuelItems["ID_BIT__FCHG"]?.toIntOrNull()
        val fchgEn = fuelItems["ID_BYTE__FCHG_EN"]?.toIntOrNull()
        val adptPowerFuel = fuelItems["ID_BYTE__ADPT_POWER"]?.toDoubleOrNull()?.takeIf { it > 0.0 }
        val adapterPower = sysfs["cms_adapter_power"]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: adptPowerFuel
        val adapterPowerMax = sysfs["cms_adapter_power_max"]?.toDoubleOrNull()?.takeIf { it > 0.0 }
        val deviceMaxPower = vfcpMaxW?.toDouble()
        val cvIbusStart = fuelItems["ID_INT__CV_IBUS_START"]?.toIntOrNull()
        val isPluggedOrCharging = sysfs["bat_status"]?.equals("Charging", true) == true ||
            sysfs["bat_status"]?.equals("Full", true) == true
        val protoName = buildDetailedProtocolName(
            effectiveCode = effectiveProtoCode,
            rawCode = rawProtoCode,
            bc12Type = bc12Type,
            pd9v = pd9v,
            statusRaw = sysfs["bat_status"],
            termBit = termBit,
            adapterPowerW = adapterPower,
            inputPowerW = inputPowerW,
            vbusV = vbusV,
            vfcpMaxW = vfcpMaxW,
            ufcsMaxW = ufcsMaxW,
            ppsMaxW = ppsMaxW
        )
        val protocolHandshake = buildProtocolHandshake(
            fuelItems = fuelItems,
            dmesgLines = sections["DMESG_CHG"].orEmpty().lineSequence().toList(),
            sysfs = sysfs,
            effectiveProtoCode = effectiveProtoCode,
            protocolName = protoName
        )
        val fastChargeActive: Boolean? = if (isPluggedOrCharging) {
            (fchgBit == 1) || (fchgEn == 1) || (effectiveProtoCode in setOf("1", "2", "3", "4", "5", "8")) || ((adapterPower ?: 0.0) >= 18.0)
        } else if (rawProtoCode != null) {
            false
        } else null

        val voterNote = buildChargeVoterNote(
            dischgVoter = fuelItems["ID_BUFF__DISCHG_VOTER"],
            fchgFccVoter = fuelItems["ID_BUFF__FCHG_FCC_VOTER"],
            disfchgVoter = fuelItems["ID_BUFF__DISFCHG_VOTER"]
        )

        val chargingDetail = ChargingDetail(
            todayTotalChargePct = max(totalChargePct, sessions.sumOf { it.chargedPct }),
            currentSoc = liveSoc,
            currentStatus = liveStatus,
            currentVoltageV = liveVoltageV,
            currentMa = liveCurrentMa,
            currentBatteryTempC = liveBatTempC,
            currentBoardTempC = liveBoardTempC,
            protocolName = protoName,
            protocolRawCode = effectiveProtoCode ?: rawProtoCode,
            fastChargeActive = fastChargeActive,
            adapterPowerW = adapterPower,
            adapterPowerMaxW = adapterPowerMax,
            deviceMaxPowerW = deviceMaxPower,
            cvTrickleActive = cvIbusStart?.let { it > 0 },
            usbType = mapUsbChgType(bc12Type, sysfs["bat_chg_type"] ?: sysfs["cms_chg_type"] ?: sysfs["fuel_chg_type"]),
            vbusV = vbusV,
            ibusMa = ibusMa,
            inputPowerW = inputPowerW,
            supportedProtocolsSummary = supportedProtocolsSummary,
            chargeVoterNote = voterNote,
            socDecimalPct = socDecimalPct,
            handshake = protocolHandshake,
            sessions = sessions
        )

        // 7. 解析 ⑦ 温度采样全表（对齐充放电状态 + 前台应用 + 区分充电/放电区间）
        val temperatureSummary = buildTemperatureSummary(thermalTempRows, states, fgSpans)

        // 8. 解析待机与唤醒摘要
        val standbySummary = buildStandbySummary(standbyRows, netWakeupRows, wakeupTotalRows)

        // 9. 解析 ⑧ X Fold6 硬件黑匣子（双电芯主/副均衡 + 折叠屏铰链计数 + 硅碳电芯与线缆阻抗）
        val cmsTable = parseCsvKvPairs(sections["CMS_TABLE_TITLE"].orEmpty(), sections["CMS_TABLE_ITEM"].orEmpty())
        val hardwareBlackbox = buildHardwareBlackbox(
            sysfs = sysfs,
            fuelItems = fuelItems,
            cmsTable = cmsTable,
            foldProbeRaw = sections["FOLD_PROBE"].orEmpty()
        )

        // 10. 构建今日 PIE 系统充电三轴曲线（供曲线录制仪开箱直接回放今日充电）
        val pieChargeCurve = buildPieChargeCurve(thermalChargeRows, states, temperatureSummary.samples)

        // 11. 解析历史 overviewBatteryLife.bin + netstats 历史日流量与周/月/年周期逐应用代理穿透汇总
        val binTrends = parseHistoricalBins(sections["PIE_HIST_BINS"].orEmpty()) +
            netstatsParser.buildHistoricalDailyTraffic()
        val periodTrafficSummaries = netstatsParser.buildPeriodSummaries("Android netstats (tun0 穿透)")

        val snapshot = PowerSnapshot(
            capturedAtMs = nowMs,
            dateStr = todayIso,
            capturedTimeLabel = capturedLabel,
            deviceModel = deviceModel,
            romVersion = romVersion,
            dataRangeStart = dataRangeStart,
            dataRangeEnd = dataRangeEnd,
            note = note,
            overview = overview,
            appUsages = appUsages,
            hourlyItems = hourlyItems,
            trafficSummary = trafficSummary,
            batteryHealth = batteryHealth,
            chargingDetail = chargingDetail,
            temperatureSummary = temperatureSummary,
            standbySummary = standbySummary,
            hardwareBlackbox = hardwareBlackbox,
            pieChargeCurve = pieChargeCurve,
            periodTrafficSummaries = periodTrafficSummaries
        )

        return Result.success(
            CollectionBundle(
                snapshot = snapshot,
                historicalDailyTrends = binTrends,
                warnings = warnings
            )
        )
    }

    private fun buildReadOnlyBatchScript(todayYmd: String, todayStartEpochSec: Long): String = """
        echo "<<<SECTION:META>>>"
        echo "marketname=${'$'}(getprop ro.product.marketname)"
        echo "hostname=${'$'}(getprop net.hostname)"
        echo "model=${'$'}(getprop ro.product.model)"
        echo "rom=${'$'}(getprop ro.vivo.os.build.display.id)"
        DB=${'$'}(ls -1 /data/system/pie/${todayYmd}-PIE-*.db 2>/dev/null | head -n 1)
        if [ -z "${'$'}DB" ]; then
          DB=${'$'}(ls -1t /data/system/pie/*-PIE-*.db 2>/dev/null | head -n 1)
        fi
        echo "db_path=${'$'}DB"

        echo "<<<SECTION:SYSFS>>>"
        read_node() {
          if [ -r "${'$'}2" ]; then
            val=${'$'}(head -n 1 "${'$'}2" 2>/dev/null | tr -d '\r\n')
            echo "${'$'}1=${'$'}val"
          fi
        }
        read_node bat_capacity /sys/class/power_supply/battery/capacity
        read_node bat_status /sys/class/power_supply/battery/status
        read_node bat_voltage_now /sys/class/power_supply/battery/voltage_now
        read_node bat_current_now /sys/class/power_supply/battery/current_now
        read_node bat_temp /sys/class/power_supply/battery/temp
        read_node bat_cycle /sys/class/power_supply/battery/cycle_count
        read_node bat_chg_type /sys/class/power_supply/battery/chg_type
        read_node bat_board_temp /sys/class/power_supply/battery/primary_board_temp
        read_node cms_chg_type /sys/class/cms_class/chg_type
        read_node cms_chg_voltage /sys/class/cms_class/chg_voltage
        read_node cms_ibus /sys/class/cms_class/ibus
        read_node cms_usable_soh /sys/class/cms_class/usable_soh
        read_node cms_adapter_power /sys/class/cms_class/adapter_power
        read_node cms_adapter_power_max /sys/class/cms_class/adapter_power_max
        read_node cms_board_temp /sys/class/cms_class/primary_board_temp
        read_node fuel_soh /sys/class/fuelsummary/soh
        read_node fuel_soh_health /sys/class/fuelsummary/soh_from_battery_health
        read_node fuel_cycle /sys/class/fuelsummary/cycle
        read_node fuel_cap_mah /sys/class/fuelsummary/capacity_mah_from_battery_health
        read_node fuel_board_temp /sys/class/fuelsummary/board_temp
        read_node fuel_chg_type /sys/class/fuelsummary/charge_type
        read_node fuel_fg_reset_cnt /sys/class/fuelsummary/fg_reset_count
        read_node bat_mfg_date /sys/class/power_supply/battery/manufacturing_date
        read_node bat_first_use /sys/class/power_supply/battery/first_usage_date
        read_node bat_fcc /sys/class/power_supply/battery/bat_fcc
        read_node bat_rm /sys/class/power_supply/battery/bat_rm
        read_node bat_soc_decimal /sys/class/power_supply/battery/soc_decimal
        read_node bat_low_cnt /sys/class/power_supply/battery/battery_low_count
        read_node bat_bottom_cnt /sys/class/power_supply/battery/battery_bottom_count
        read_node bat_encryptor_info /sys/class/power_supply/bat_encryptor/battery_info
        read_node bat_encryptor_sub_info /sys/class/power_supply/bat_encryptor_sub/battery_info
        read_node fg_common_qmax /sys/class/power_supply/fg_common/qmax
        read_node bq_full_uah /sys/class/power_supply/bq_bms/charge_full
        read_node bq_design_mah /sys/class/power_supply/bq_bms/charge_full_design
        # 双电芯独立电量计自动探测（X Fold6 SH366101 main/sub 或通用 *_main/*_sub）
        FG_MAIN=""
        FG_SUB=""
        for d in /sys/class/power_supply/fg_sh366101_main /sys/class/power_supply/*_main /sys/class/power_supply/bms_main /sys/class/power_supply/battery_main; do
          if [ -d "${'$'}d" ] && [ -r "${'$'}d/voltage_now" ]; then FG_MAIN="${'$'}d"; break; fi
        done
        for d in /sys/class/power_supply/fg_sh366101_sub /sys/class/power_supply/*_sub /sys/class/power_supply/bms_sub /sys/class/power_supply/battery_sub; do
          if [ -d "${'$'}d" ] && [ -r "${'$'}d/voltage_now" ]; then FG_SUB="${'$'}d"; break; fi
        done
        if [ -n "${'$'}FG_MAIN" ]; then
          read_node fgm_volt "${'$'}FG_MAIN/voltage_now"
          read_node fgm_curr "${'$'}FG_MAIN/current_now"
          read_node fgm_cap "${'$'}FG_MAIN/capacity"
          read_node fgm_temp "${'$'}FG_MAIN/temp"
          read_node fgm_cycle "${'$'}FG_MAIN/cycle_count"
          read_node fgm_full "${'$'}FG_MAIN/charge_full"
          read_node fgm_design "${'$'}FG_MAIN/charge_full_design"
          read_node fgm_now "${'$'}FG_MAIN/charge_now"
          read_node fgm_model "${'$'}FG_MAIN/model_name"
          read_node fgm_present "${'$'}FG_MAIN/present"
        fi
        if [ -n "${'$'}FG_SUB" ]; then
          read_node fgs_volt "${'$'}FG_SUB/voltage_now"
          read_node fgs_curr "${'$'}FG_SUB/current_now"
          read_node fgs_cap "${'$'}FG_SUB/capacity"
          read_node fgs_temp "${'$'}FG_SUB/temp"
          read_node fgs_cycle "${'$'}FG_SUB/cycle_count"
          read_node fgs_full "${'$'}FG_SUB/charge_full"
          read_node fgs_design "${'$'}FG_SUB/charge_full_design"
          read_node fgs_now "${'$'}FG_SUB/charge_now"
          read_node fgs_model "${'$'}FG_SUB/model_name"
          read_node fgs_present "${'$'}FG_SUB/present"
        fi
        read_node cms_mbat_volt /sys/class/cms_class/mbat_volt
        read_node cms_sbat_volt /sys/class/cms_class/sbat_volt
        read_node cms_mbat_curr /sys/class/cms_class/mbat_curr
        read_node cms_sbat_curr /sys/class/cms_class/sbat_curr
        read_node cms_cell1_volt /sys/class/cms_class/cell1_voltage
        read_node cms_cell2_volt /sys/class/cms_class/cell2_voltage
        read_node cms_vbat_diff /sys/class/cms_class/chg_est_vbat_diff
        read_node cms_master_raw_soc /sys/class/cms_class/master_batt_raw_soc
        read_node cms_slave_raw_soc /sys/class/cms_class/slave_batt_raw_soc
        read_node cms_slave_conn /sys/class/cms_class/slave_battery_connect
        read_node cms_main_temp /sys/class/cms_class/main_batt_temp
        read_node cms_sub_temp /sys/class/cms_class/sub_batt_temp
        read_node cms_par_board_temp /sys/class/cms_class/parallel_board_temp
        read_node cms_bat0_r25 /sys/class/cms_class/battery0_r_25
        read_node cms_bat1_r25 /sys/class/cms_class/battery1_r_25
        read_node cms_btb_r /sys/class/cms_class/bat_btb_r
        read_node cms_si_support /sys/class/cms_class/si_battery_support
        read_node cms_si_info /sys/class/cms_class/si_battery_info
        read_node cms_soh_life_loss /sys/class/cms_class/soh_life_loss
        read_node cms_hall_mode /sys/class/cms_class/magnetic_hall_mode
        read_node cms_holster /sys/class/cms_class/phone_holster_state
        read_node vfcs_cable_mohm /sys/class/vfcs_class/cable_mohm
        read_node vfcs_cable_matched /sys/class/vfcs_class/cable_matched
        read_node typec_pd_rev /sys/class/typec/port0/usb_power_delivery_revision

        echo "<<<SECTION:CMS_TABLE_TITLE>>>"
        cat /sys/class/cms_class/table_title 2>/dev/null
        echo ""
        echo "<<<SECTION:CMS_TABLE_ITEM>>>"
        cat /sys/class/cms_class/table_item 2>/dev/null
        echo ""

        echo "<<<SECTION:FOLD_PROBE>>>"
        SDC_FOLD=${'$'}(sqlite3 -readonly /data/system/vivo_sensor_sdc.db "SELECT value FROM sdc_fold_info WHERE key='0';" 2>/dev/null | head -n 1 | tr -d '\r\n')
        [ -n "${'$'}SDC_FOLD" ] && echo "SDC_FOLD=${'$'}SDC_FOLD"
        FP_CNT=${'$'}(od -An -tu4 /data/vendor/fingerprint/fp_count.txt 2>/dev/null | tr -d ' \r\n')
        if [ -z "${'$'}FP_CNT" ]; then
          FP_CNT=${'$'}(hexdump -e '1/4 "%u\n"' /data/vendor/fingerprint/fp_count.txt 2>/dev/null | head -n 1 | tr -d ' \r\n')
        fi
        [ -n "${'$'}FP_CNT" ] && echo "FP_COUNT=${'$'}FP_CNT"
        HALL_ST=${'$'}(cat /sys/module/hall_sensor/parameters/hall_status 2>/dev/null | head -n 1 | tr -d ' \r\n')
        [ -n "${'$'}HALL_ST" ] && echo "HALL_STATUS=${'$'}HALL_ST"
        dumpsys android.hardware.health.IHealth/default 2>/dev/null | grep -iE "hinge|fold|numTimesFolded|lifespan" | head -n 20
        dumpsys devicestate 2>/dev/null | grep -iE "Committed state|Base state|DeviceState|FOLD|OPEN|HALF" | head -n 12
        for p in /sys/class/*hall*/* /sys/devices/platform/*hall*/* /sys/devices/platform/*hinge*/* /sys/devices/platform/*fold*/* /sys/class/sensors/*hall*/* /mnt/vendor/persist/*fold* /mnt/vendor/persist/vivo/*fold* /mnt/vendor/persist/*hall* /persist/*fold* /data/vendor/*fold* /data/system/*fold*; do
          if [ -f "${'$'}p" ] && [ -r "${'$'}p" ]; then
            bn=${'$'}(basename "${'$'}p")
            case "${'$'}bn" in
              *count*|*times*|*num*|*fold*|*hinge*|*hall*|*angle*|*state*)
                v=${'$'}(head -n 1 "${'$'}p" 2>/dev/null | tr -d '\r\n' | cut -c1-120)
                [ -n "${'$'}v" ] && echo "NODE:${'$'}p=${'$'}v"
                ;;
            esac
          fi
        done
        getprop 2>/dev/null | grep -iE "fold.*(count|num|times)|hinge.*(count|num|times|life)|hall.*count" | head -n 12
        if [ -n "${'$'}DB" ] && [ -r "${'$'}DB" ]; then
          FTBL=${'$'}(sqlite3 -readonly "${'$'}DB" "SELECT name FROM sqlite_master WHERE type='table' AND (name LIKE '%fold%' OR name LIKE '%hinge%' OR name LIKE '%hall%');" 2>/dev/null | head -n 4)
          for t in ${'$'}FTBL; do
            echo "PIE_TBL:${'$'}t=${'$'}(sqlite3 -readonly "${'$'}DB" "SELECT * FROM \"${'$'}t\" ORDER BY rowid DESC LIMIT 1;" 2>/dev/null | cut -c1-160)"
          done
        fi

        echo "<<<SECTION:FUEL_ITEM>>>"
        cat /sys/class/fuelsummary/item 2>/dev/null
        echo ""
        echo "<<<SECTION:FUEL_DATA>>>"
        cat /sys/class/fuelsummary/data 2>/dev/null
        echo ""
        echo "<<<SECTION:FUEL_ITEM_EX>>>"
        cat /sys/class/fuelsummary/item_ex 2>/dev/null
        echo ""
        echo "<<<SECTION:FUEL_DATA_EX>>>"
        cat /sys/class/fuelsummary/data_ex 2>/dev/null
        echo ""

        echo "<<<SECTION:DMESG_CHG>>>"
        dmesg 2>/dev/null | grep -E 'adapter_pdo\(|MAIN_SM:|chg_adapter_power=' | tail -n 8
        echo ""

        if [ -n "${'$'}DB" ] && [ -r "${'$'}DB" ]; then
          echo "<<<SECTION:PIE_GAS_GAUGE>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT start_time, end_time, formatted_start_time, formatted_end_time, charge, screen, duration, gas_gauge, level, level_ui, app FROM raw_battery_gas_gauge ORDER BY start_time ASC;" 2>/dev/null

          echo "<<<SECTION:PIE_BATTERY_STATE>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT start_time, formatted_start_time, gas_gauge, level, level_ui, voltage, temperature, charge, screen, current, adapter_type, charge_full FROM raw_battery_state ORDER BY start_time ASC;" 2>/dev/null

          echo "<<<SECTION:PIE_THERMAL_TEMP>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT temperature_time, formatted_temperature_time, shell_temperature, front_temperature, back_temperature, ambient_temperature, board_temperature, battery_temperature, ap_temperature, charge_type FROM thermal_temperature_info ORDER BY temperature_time ASC;" 2>/dev/null

          echo "<<<SECTION:PIE_THERMAL_CHARGE>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT start_time, end_time, formatted_period, is_full_charge, adapter_type, cable_id, charge_mode, charge_type, vbus, ibus, vbat, ibat FROM thermal_charge_info ORDER BY id ASC;" 2>/dev/null

          echo "<<<SECTION:PIE_FOREGROUND>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT app, start_time, end_time, formatted_start_time, formatted_end_time FROM raw_foreground ORDER BY start_time ASC;" 2>/dev/null

          echo "<<<SECTION:PIE_BRIGHTNESS>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT start_time, end_time, brightness, duration, charge, type FROM raw_screen_brightness WHERE brightness > 0 AND brightness <= 3000 ORDER BY start_time ASC;" 2>/dev/null

          echo "<<<SECTION:PIE_WIFI_TRAFFIC>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT name, SUM(foreground_tx_bytes + foreground_rx_bytes) AS fg_bytes, SUM(background_tx_bytes + background_rx_bytes) AS bg_bytes FROM detailed_applications_wifi_data GROUP BY name;" 2>/dev/null

          echo "<<<SECTION:PIE_MODEM_TRAFFIC>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT name, SUM(foreground_tx_bytes + foreground_rx_bytes) AS fg_bytes, SUM(background_tx_bytes + background_rx_bytes) AS bg_bytes FROM detailed_applications_modem GROUP BY name;" 2>/dev/null

          echo "<<<SECTION:PIE_DAILY_HEALTH>>>"
          H_OUT=${'$'}(sqlite3 -readonly -json "${'$'}DB" "SELECT battery_cycle_count, battery_health_level, usable_battery_health_level, true_battery_health_level, battery_full_capacity, capacity_mah, formatted_start_time FROM daily_battery_info ORDER BY start_time DESC LIMIT 1;" 2>/dev/null)
          if [ -z "${'$'}H_OUT" ] || [ "${'$'}H_OUT" = "[]" ]; then
            C_DB=${'$'}(ls -1t /data/user/0/com.vivo.pie/cache_databases/*-PIE-*.db 2>/dev/null | head -n 1)
            if [ -n "${'$'}C_DB" ] && [ -r "${'$'}C_DB" ]; then
              sqlite3 -readonly -json "${'$'}C_DB" "SELECT battery_cycle_count, battery_health_level, usable_battery_health_level, true_battery_health_level, battery_full_capacity, capacity_mah, formatted_start_time FROM daily_battery_info ORDER BY start_time DESC LIMIT 1;" 2>/dev/null
            fi
          else
            printf '%s\n' "${'$'}H_OUT"
          fi

          echo "<<<SECTION:PIE_STANDBY>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT formatted_start_time, formatted_end_time, duration, battery_gas_gauge FROM raw_screen_off_section ORDER BY start_time ASC;" 2>/dev/null

          echo "<<<SECTION:PIE_NET_WAKEUP>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT package_name_local AS pkg, COUNT(*) AS cnt FROM raw_net_wakeup GROUP BY package_name_local ORDER BY cnt DESC LIMIT 10;" 2>/dev/null

          echo "<<<SECTION:PIE_WAKEUP_TOTAL>>>"
          sqlite3 -readonly -json "${'$'}DB" "SELECT COUNT(*) AS cnt FROM raw_wake_up_source;" 2>/dev/null
        fi

        echo "<<<SECTION:PIE_HIST_BINS>>>"
        for d in /data/user/0/com.vivo.pie/cache_databases/20[0-9][0-9]-[0-9][0-9]-[0-9][0-9]; do
          f="${'$'}d/overviewBatteryLife.bin"
          if [ -r "${'$'}f" ]; then
            dt=${'$'}(basename "${'$'}d")
            b64=${'$'}(base64 "${'$'}f" 2>/dev/null | tr -d '\r\n')
            if [ -n "${'$'}b64" ]; then
              echo "${'$'}dt:${'$'}b64"
            fi
          fi
        done

        echo "<<<SECTION:VPN_OWNER>>>"
        ${NetstatsTrafficParser.buildShellVpnOwnerSnippet()}

        echo "<<<SECTION:NETSTATS>>>"
        ${NetstatsTrafficParser.buildShellNetstatsSnippet(todayStartEpochSec)}
    """.trimIndent()

    private fun parseSections(raw: String): Map<String, String> {
        val map = LinkedHashMap<String, StringBuilder>()
        var current: StringBuilder? = null
        for (line in raw.lineSequence()) {
            if (line.startsWith("<<<SECTION:") && line.endsWith(">>>")) {
                val name = line.removePrefix("<<<SECTION:").removeSuffix(">>>")
                current = StringBuilder()
                map[name] = current
            } else {
                current?.append(line)?.append('\n')
            }
        }
        return map.mapValues { it.value.toString().trim() }
    }

    private fun parseKvLines(text: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (line in text.lineSequence()) {
            val eq = line.indexOf('=')
            if (eq > 0) {
                val k = line.substring(0, eq).trim()
                val v = line.substring(eq + 1).trim()
                if (v.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    private fun parseFuelSummaryPairs(
        item: String,
        data: String,
        itemEx: String,
        dataEx: String
    ): Map<String, String> {
        // item 与 item_ex 在 4096 字节处可能截断于单个键名中间，必须直接拼接（同 vivo ChargeInfo.java）
        val fullItem = (item.replace("\r", "").replace("\n", "") +
            itemEx.replace("\r", "").replace("\n", "")).trim()
        val fullData = (data.replace("\r", "").replace("\n", "") +
            dataEx.replace("\r", "").replace("\n", "")).trim()
        if (fullItem.isBlank() || fullData.isBlank()) return emptyMap()
        val keys = fullItem.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val vals = fullData.split(",").map { it.trim() }
        val n = min(keys.size, vals.size)
        val out = LinkedHashMap<String, String>(n)
        for (i in 0 until n) {
            out[keys[i]] = vals[i]
        }
        return out
    }

    private fun parseJsonArray(text: String?): JSONArray {
        val t = text?.trim().orEmpty()
        if (t.isBlank() || !t.startsWith("[")) return JSONArray()
        return try {
            JSONArray(t)
        } catch (_: Exception) {
            JSONArray()
        }
    }

    private fun parseHourFromFormatted(s: String): Int {
        if (s.length < 13) return -1
        return s.substring(11, 13).toIntOrNull() ?: -1
    }

    private fun computeAppAvgBrightness(
        spans: List<FgSpan>?,
        buckets: Map<Long, Pair<Long, Long>>
    ): Double? {
        if (spans.isNullOrEmpty() || buckets.isEmpty()) return null
        var weightedSum = 0.0
        var totalSec = 0L
        for (sp in spans) {
            val st = sp.startMs
            val et = sp.endMs
            if (et <= st) continue
            var m = st / 60_000L
            val endM = et / 60_000L
            while (m <= endM) {
                val bucket = buckets[m]
                if (bucket != null && bucket.second > 0L) {
                    val mStart = m * 60_000L
                    val overlapSec = (min(et, mStart + 60_000L) - max(st, mStart)) / 1000L
                    if (overlapSec > 0L) {
                        val avgNitInMin = bucket.first.toDouble() / bucket.second.toDouble()
                        weightedSum += avgNitInMin * overlapSec
                        totalSec += overlapSec
                    }
                }
                m++
            }
        }
        return if (totalSec > 0L) weightedSum / totalSec else null
    }

    private fun inferHourStatus(
        chargePct: Int,
        chargeMs: Long,
        dischargePct: Int,
        screenOnMs: Long,
        screenOffMs: Long,
        hasRecords: Boolean
    ): String {
        if (!hasRecords) return "该时段暂无记录"
        val screenOnMin = screenOnMs / 60_000.0
        val chargeMin = chargeMs / 60_000.0
        return when {
            chargePct > 0 && screenOnMin >= 10.0 -> "边充边用"
            chargePct > 0 || chargeMin >= 5.0 -> "充电中"
            screenOnMin < 1.0 && screenOffMs > 0L -> "灭屏待机"
            dischargePct >= 8 -> "高耗电亮屏"
            screenOnMin >= 25.0 -> "亮屏使用"
            screenOnMin > 0.0 && screenOffMs > 0L -> "亮灭混合"
            else -> "常规运行"
        }
    }

    private fun resolveAppName(pkg: String): String {
        if (pkg.isBlank()) return "系统"
        if (pkg == "screen_off") return "息屏待机"
        appNameCache[pkg]?.let { return it }
        val resolved = try {
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString().takeIf { it.isNotBlank() } ?: pkg
        } catch (_: Exception) {
            pkg
        }
        appNameCache[pkg] = resolved
        return resolved
    }

    private fun parseHistoricalBins(sectionText: String): List<DailyTrendRecord> {
        if (sectionText.isBlank()) return emptyList()
        val list = mutableListOf<DailyTrendRecord>()
        for (line in sectionText.lineSequence()) {
            val sep = line.indexOf(':')
            if (sep <= 0) continue
            val dateStr = line.substring(0, sep).trim()
            val b64 = line.substring(sep + 1).trim()
            try {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                DataInputStream(ByteArrayInputStream(bytes)).use { dis ->
                    val ver = dis.readInt()
                    if (ver != 1) return@use
                    /* startSoc */ dis.readInt()
                    /* endSoc */ dis.readInt()
                    val totalDrainPct = dis.readInt()
                    val totalChargePct = dis.readInt()
                    val drainDurationMs = dis.readLong()
                    val screenOnDurationMs = dis.readLong()
                    val screenOnDrainPct = dis.readInt()
                    val screenOffDurationMs = dis.readLong()
                    val screenOffDrainPct = dis.readInt()
                    val drainHrs = drainDurationMs / 3_600_000.0
                    val rate = if (drainHrs > 0.0) totalDrainPct / drainHrs else 0.0
                    list.add(
                        DailyTrendRecord(
                            dateStr = dateStr,
                            totalDrainPct = totalDrainPct,
                            totalChargePct = totalChargePct,
                            drainDurationMs = drainDurationMs,
                            drainRatePctPerHour = rate,
                            screenOnDurationMs = screenOnDurationMs,
                            screenOnDrainPct = screenOnDrainPct,
                            screenOffDurationMs = screenOffDurationMs,
                            screenOffDrainPct = screenOffDrainPct,
                            source = "pie_bin"
                        )
                    )
                }
            } catch (_: Exception) {
                // ignore malformed bin
            }
        }
        return list.sortedBy { it.dateStr }
    }

    private fun translateBatteryStatus(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        "charging" -> "充电中"
        "discharging" -> "放电中"
        "full" -> "已充满（接通电源）"
        "not charging" -> "未充电"
        null, "" -> null
        else -> raw
    }

    private fun resolveEffectiveProtocolCode(rawCode: String?, fuelItems: Map<String, String>): String? {
        val trimmed = rawCode?.trim()
        if (trimmed == "7" || trimmed == "8") return trimmed
        // 若已充满/温控退出快充，状态机可能回退到 6(CHG)，参照 vivo ChargeInfo 反向识别已握手的快充协议
        val disfchgVoter = fuelItems["ID_BUFF__DISFCHG_VOTER"]?.trim().orEmpty()
        if (disfchgVoter.isNotEmpty() && disfchgVoter != "0") {
            val vfcpR = fuelItems["ID_INT__VFCP_CP_EX_REASON_L"]?.toIntOrNull() ?: 0
            val ufcsR = fuelItems["ID_INT__UFCS_CP_EX_REASON_L"]?.toIntOrNull() ?: 0
            val ppsR = fuelItems["ID_INT__PPS_CP_EX_REASON_L"]?.toIntOrNull() ?: 0
            val pdR = fuelItems["ID_INT__PD_CP_EX_REASON_L"]?.toIntOrNull() ?: 0
            val qcR = fuelItems["ID_INT__QC_CP_EX_REASON_L"]?.toIntOrNull() ?: 0
            fun handshaked(r: Int) = r != 0 && (r and 2) == 0 && (r and 32) == 0
            when {
                handshaked(vfcpR) -> return "1"
                handshaked(ufcsR) -> return "2"
                handshaked(ppsR) -> return "3"
                handshaked(pdR) -> return "4"
                handshaked(qcR) -> return "5"
            }
        }
        return trimmed
    }

    private fun protocolKeyFromCode(code: String?): String? = when (code?.trim()) {
        "1" -> "VFCP"
        "2" -> "UFCS"
        "3" -> "PPS"
        "4" -> "PD"
        "5" -> "QC"
        "6" -> "CHG"
        "7" -> "WLS"
        "8" -> "WLS_FCHG"
        else -> null
    }

    private fun protocolNameFromKey(key: String): String = when (key) {
        "VFCP" -> "vivo FlashCharge 私有超快闪充 (VFCP)"
        "UFCS" -> "UFCS 融合快充协议"
        "PPS" -> "USB PD 3.0 PPS 可编程快充"
        "PD" -> "USB Power Delivery (PD)"
        "QC" -> "Qualcomm Quick Charge (QC)"
        "CHG" -> "常规有线充电 (BC1.2)"
        "WLS" -> "Qi 标准无线充电"
        "WLS_FCHG" -> "vivo 私有无线闪充"
        else -> key
    }

    /** 协商退出码解读（诚实标注，不臆造完整枚举）：bit5(0x20)=头未提供/未达成，bit1(0x2)=协商失败。 */
    private fun protocolExNote(r: Int?): String? {
        if (r == null || r == 0) return null
        val hex = "0x" + r.toString(16)
        return when {
            (r and 32) != 0 -> "未握手（$hex 头未提供/协商未达成）"
            (r and 2) != 0 -> "协商失败（$hex）"
            else -> "退出码 $hex"
        }
    }

    /**
     * 协议握手全景：fuelsummary(实时合同/能力/退出码) + vfcs dmesg(权威 MAIN_SM 与 adapter_pdo APDO 上限) + typec(PD 版本)。
     * 仅在能识别出协议码或 dmesg 证据时返回非空，非 vivo 机型安全返回 null。
     */
    private fun buildProtocolHandshake(
        fuelItems: Map<String, String>,
        dmesgLines: List<String>,
        sysfs: Map<String, String>,
        effectiveProtoCode: String?,
        protocolName: String?
    ): ProtocolHandshakeInfo? {
        fun fuelInt(k: String): Int? = fuelItems[k]?.trim()?.toIntOrNull()

        val mainSm = dmesgLines.mapNotNull { MAIN_SM_RE.find(it)?.groupValues?.getOrNull(1) }.lastOrNull()
        val apdoMatch = dmesgLines.mapNotNull { ADAPTER_PDO_RE.findAll(it).lastOrNull() }.lastOrNull()
        val apdoMaxMv = apdoMatch?.groupValues?.getOrNull(2)?.toIntOrNull()?.takeIf { it in 3000..24000 }
        val apdoMaxMa = apdoMatch?.groupValues?.getOrNull(3)?.toIntOrNull()?.takeIf { it in 0..10000 }
        val budgetCw = dmesgLines.mapNotNull { CHG_ADPT_POWER_RE.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }.lastOrNull()

        val mainSmKey = when (mainSm) {
            "VFCP", "UFCS", "PPS", "PD", "QC", "WLS", "WLS_FCHG" -> mainSm
            else -> null
        }
        val activeKey = protocolKeyFromCode(effectiveProtoCode) ?: mainSmKey
        if (activeKey == null && apdoMaxMv == null && mainSm == null) {
            // 完全无法识别协议（非 vivo / fuelsummary 缺失）时不产生伪数据
            if (fuelItems["ID_BYTE__VFCS_PROTOCOL"] == null) return null
        }

        val fchgEn = fuelInt("ID_BYTE__FCHG_EN")
        val pumpCount = fuelInt("ID_BYTE__FCHG_IC_NUM")?.takeIf { it in 1..4 }
        val pumpActive = fchgEn?.let { (it and 0x03) != 0 }
        val reqVbus = fuelInt("ID_COMB__FC_REQ_VBUS")?.takeIf { it in 3000..20000 }
        val reqIbus = fuelInt("ID_COMB__FC_REQ_IBUS")?.takeIf { it in 0..10000 }
        val ctVbus = fuelInt("ID_INT__ADPT_VBUS")?.takeIf { it in 3000..20000 }
        val ctIbus = fuelInt("ID_INT__ADPT_IBUS")?.takeIf { it in 0..10000 }
        val cableMohm = fuelInt("ID_COMB__FC_CAB_MOHM")?.takeIf { it in 0..2000 }
        val pdRatedW = fuelInt("ID_BYTE__ADPT_POWER")?.takeIf { it > 0 }?.toDouble()
        val pdRev = sysfs["typec_pd_rev"]?.trim()?.takeIf { it.isNotBlank() }
        val pd9v = fuelItems["ID_BIT__PD_9V"]?.trim() == "1"

        val vfcpMaxW = fuelInt("ID_INT__VFCP_POWER_MAX")?.takeIf { it > 0 }?.let { mapVfcpToActualPower(it) }
        val ufcsMaxW = fuelInt("ID_INT__UFCS_POWER_MAX")?.takeIf { it > 0 }
        val ppsMaxW = fuelInt("ID_INT__PPS_POWER_MAX")?.takeIf { it > 0 }

        val caps = mutableListOf<AdapterProtocolCapability>()
        fun addCap(key: String, name: String, powerW: Int?, ex: Int?, note: String? = null) {
            val isActive = key == activeKey || (key == "PPS" && mainSmKey == "PPS")
            caps += AdapterProtocolCapability(
                key = key,
                displayName = name,
                powerMaxW = powerW,
                exReason = ex,
                active = isActive,
                note = note ?: protocolExNote(ex)
            )
        }
        addCap("VFCP", "vivo FlashCharge 私有闪充", vfcpMaxW, fuelInt("ID_INT__VFCP_CP_EX_REASON_L"))
        addCap("UFCS", "UFCS 融合快充", ufcsMaxW, fuelInt("ID_INT__UFCS_CP_EX_REASON_L"))
        addCap(
            "PPS", "USB PD 3.0 PPS 可编程快充", ppsMaxW, fuelInt("ID_INT__PPS_CP_EX_REASON_L"),
            note = if (apdoMaxMv != null && apdoMaxMa != null) "APDO ${apdoMaxMv / 1000}V/${apdoMaxMa / 1000}A" else null
        )
        addCap(
            "PD", "USB PD 固定档", pdRatedW?.toInt(), fuelInt("ID_INT__PD_CP_EX_REASON_L"),
            note = listOfNotNull(pdRev?.let { "PD $it" }, if (pd9v) "已用 9V 档" else null)
                .joinToString(" · ").takeIf { it.isNotBlank() }
        )
        addCap("QC", "高通 Quick Charge", null, fuelInt("ID_INT__QC_CP_EX_REASON_L"))
        val exWls = fuelInt("ID_INT__WLS_CP_EX_REASON_L")
        val exWlsFchg = fuelInt("ID_INT__WLS_FCHG_CP_EX_REASON_L")
        if (exWls != null || exWlsFchg != null || activeKey == "WLS" || activeKey == "WLS_FCHG") {
            addCap("WLS_FCHG", "vivo 无线闪充", null, exWlsFchg)
            addCap("WLS", "Qi 标准无线充电", null, exWls)
        }

        return ProtocolHandshakeInfo(
            activeProtocolKey = activeKey,
            activeProtocolName = activeKey?.let { protocolNameFromKey(it) } ?: protocolName,
            mainSmState = mainSm,
            smStatusCode = fuelInt("ID_BYTE__VFCS_SM_STATUS"),
            chargePumpCount = pumpCount,
            chargePumpActive = pumpActive,
            requestedVbusMv = reqVbus,
            requestedIbusMa = reqIbus,
            contractVbusMv = ctVbus,
            contractIbusMa = ctIbus,
            ppsApdoMaxMv = apdoMaxMv,
            ppsApdoMaxMa = apdoMaxMa,
            ppsBudgetW = budgetCw?.takeIf { it > 0 }?.let { it / 100.0 },
            pdRatedPowerW = pdRatedW,
            pdRevision = pdRev,
            cableMohm = cableMohm,
            cableId = fuelInt("ID_BYTE__CAB_ID"),
            cableType = fuelInt("ID_BYTE__CAB_TYPE"),
            bc12Type = fuelInt("ID_BYTE__BC1P2_TYPE"),
            capabilities = caps
        )
    }

    private fun buildDetailedProtocolName(
        effectiveCode: String?,
        rawCode: String?,
        bc12Type: String?,
        pd9v: Boolean,
        statusRaw: String?,
        termBit: Boolean,
        adapterPowerW: Double?,
        inputPowerW: Double?,
        vbusV: Double?,
        vfcpMaxW: Int?,
        ufcsMaxW: Int?,
        ppsMaxW: Int?
    ): String? {
        val isDischarging = statusRaw?.equals("Discharging", true) == true
        val isFull = statusRaw?.equals("Full", true) == true || termBit
        if (isDischarging && (effectiveCode.isNullOrBlank() || effectiveCode == "0" || effectiveCode == "6")) {
            return "未接入电源（放电中）"
        }

        val powerTag = when {
            inputPowerW != null && inputPowerW >= 0.5 -> String.format(java.util.Locale.US, " · 输入 %.1fW", inputPowerW)
            adapterPowerW != null && adapterPowerW > 0.0 -> " · 握手 ${adapterPowerW.toInt()}W"
            else -> ""
        }
        val stateSuffix = when {
            isFull && effectiveCode != rawCode -> "（已充满/保护退出快充）"
            isFull -> "（已充满/保持电量）"
            else -> ""
        }

        val base = when (effectiveCode) {
            "1" -> "vivo FlashCharge 私有超快闪充 (VFCP${vfcpMaxW?.let { " 最高${it}W" } ?: ""})"
            "2" -> "UFCS 融合快充协议${ufcsMaxW?.let { " (最高${it}W)" } ?: ""}"
            "3" -> "USB PD 3.0 PPS 可编程快充${ppsMaxW?.let { " (最高${it}W)" } ?: ""}"
            "4" -> if (pd9v) "USB Power Delivery 9V 快充 (PD)" else "USB Power Delivery 快充 (PD)"
            "5" -> "Qualcomm Quick Charge 高压快充 (QC)"
            "6" -> {
                val vStr = vbusV?.let { String.format(java.util.Locale.US, "%.1fV", it) } ?: "5V"
                when (bc12Type?.trim()) {
                    "1" -> "USB BC1.2 SDP 标准数据口充电 ($vStr 电脑/USB口)"
                    "2" -> "USB BC1.2 CDP 增强充电口 ($vStr)"
                    "3" -> "USB BC1.2 DCP 常规有线充电器 ($vStr)"
                    "4" -> "常规 5V 浮空口有线充电 (Float $vStr)"
                    else -> "常规有线充电 (BC1.2 / $vStr)"
                }
            }
            "7" -> "Qi 标准普通无线充电 (WLS)"
            "8" -> "vivo 私有无线闪充 (FlashCharge WLS)"
            "0" -> if (isDischarging) "未接入电源（放电中）" else "电源已接入（常规供电 / 协议待握手）"
            null, "" -> return null
            else -> "未知协议码 ($effectiveCode)"
        }
        return "$base$powerTag$stateSuffix"
    }

    private fun buildChargeVoterNote(
        dischgVoter: String?,
        fchgFccVoter: String?,
        disfchgVoter: String?
    ): String? {
        val tags = mutableListOf<String>()
        if (fchgFccVoter?.contains("KEEP_CHG_SOC", true) == true || dischgVoter?.contains("USER_SET_CHG", true) == true) {
            tags += "已触发电池充电上限保护（保持电量）"
        }
        if (fchgFccVoter?.contains("CABLE_POWER", true) == true) {
            tags += "线缆限流（非标配线缆）"
        } else if (fchgFccVoter?.contains("CABLE_R", true) == true) {
            tags += "线缆阻抗偏高限流"
        }
        if (disfchgVoter?.contains("TEMP", true) == true || fchgFccVoter?.contains("THERMAL", true) == true) {
            tags += "温控限制快充电流"
        }
        return tags.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun mapUsbChgType(bc12: String?, raw: String?): String? {
        val bcName = when (bc12?.trim()) {
            "1" -> "USB SDP（电脑/标准数据口）"
            "2" -> "USB CDP（数据+充电下行口）"
            "3" -> "DCP（标准有线充电器）"
            "4" -> "Float（非标准浮空充电口）"
            else -> null
        }
        if (bcName != null) return bcName
        return when (raw?.trim()) {
            "0" -> "无外部电源连接"
            "1" -> "USB SDP（电脑/标准数据口）"
            "2" -> "USB CDP（充电下行口）"
            "3" -> "DCP（标准充电器）"
            "4" -> "快充适配器"
            "5" -> "无线充电底座"
            null, "" -> null
            else -> raw
        }
    }

    private fun mapAdapterType(type: Int): String = when (type) {
        0 -> "未知/标准"
        1 -> "有线 USB / 标充"
        2 -> "DCP 适配器"
        4, 8 -> "快充 / 闪充"
        else -> "类型 $type"
    }

    private fun mapVfcpToActualPower(code: Int): Int = when (code) {
        44 -> 44
        62, 63, 66 -> 66
        76, 77, 80 -> 80
        85, 87 -> 90
        96, 97, 98, 100 -> 100
        115, 120 -> 120
        195 -> 200
        else -> code
    }

    private data class ThermalChargePoint(
        val timeMs: Long,
        val vbusMv: Int,
        val ibusMa: Int,
        val vbatMv: Int,
        val ibatMa: Int
    )

    private fun buildChargingSessions(
        states: List<StateRow>,
        thermalChargeRows: JSONArray
    ): List<ChargingSession> {
        val tcPoints = ArrayList<ThermalChargePoint>(thermalChargeRows.length())
        for (i in 0 until thermalChargeRows.length()) {
            val r = thermalChargeRows.optJSONObject(i) ?: continue
            val t = r.optLong("end_time", r.optLong("start_time", 0L))
            tcPoints.add(
                ThermalChargePoint(
                    timeMs = t,
                    vbusMv = r.optInt("vbus", 0),
                    ibusMa = r.optInt("ibus", 0),
                    vbatMv = r.optInt("vbat", 0),
                    ibatMa = r.optInt("ibat", 0)
                )
            )
        }

        val sessions = mutableListOf<ChargingSession>()
        var segStartIdx = -1
        var prevChgTime = 0L

        fun closeSegment(startIdx: Int, endIdx: Int) {
            if (startIdx < 0 || endIdx < startIdx) return
            val s0 = states[startIdx]
            val s1 = states[endIdx]
            val stMs = s0.timeMs
            val etMs = s1.timeMs
            val durMs = max(0L, etMs - stMs)
            val startSoc = s0.levelUi
            val endSoc = s1.levelUi
            val chargedPct = max(0, endSoc - startSoc)

            var maxVolt = 0
            var bestAdapter = 0
            for (k in startIdx..endIdx) {
                val v = states[k].voltageMv
                if (v > maxVolt) maxVolt = v
                val a = states[k].adapterType
                if (a > bestAdapter) bestAdapter = a
            }

            var peakVbus = 0
            var peakIbus = 0
            var peakPowerW = 0.0
            for (tc in tcPoints) {
                if (tc.timeMs in (stMs - 60_000L)..(etMs + 60_000L)) {
                    if (tc.vbusMv > peakVbus) peakVbus = tc.vbusMv
                    if (tc.ibusMa > peakIbus) peakIbus = tc.ibusMa
                    val w = (tc.vbusMv.toDouble() * tc.ibusMa.toDouble()) / 1_000_000.0
                    if (w > peakPowerW) peakPowerW = w
                }
            }

            sessions.add(
                ChargingSession(
                    startTime = s0.formattedTime.takeLast(8),
                    endTime = s1.formattedTime.takeLast(8),
                    durationMs = durMs,
                    startSoc = startSoc,
                    endSoc = endSoc,
                    chargedPct = chargedPct,
                    peakVoltageMv = maxVolt.takeIf { it > 0 },
                    peakVbusMv = peakVbus.takeIf { it > 0 },
                    peakIbusMa = peakIbus.takeIf { it > 0 },
                    peakPowerW = peakPowerW.takeIf { it > 0.2 },
                    adapterTypeLabel = mapAdapterType(bestAdapter)
                )
            )
        }

        for (i in states.indices) {
            val s = states[i]
            val isChg = s.charge == 1
            val t = s.timeMs
            if (isChg) {
                if (segStartIdx == -1) {
                    segStartIdx = i
                } else if (t - prevChgTime > 240_000L) {
                    closeSegment(segStartIdx, i - 1)
                    segStartIdx = i
                }
                prevChgTime = t
            } else if (segStartIdx != -1) {
                closeSegment(segStartIdx, i - 1)
                segStartIdx = -1
            }
        }
        if (segStartIdx != -1) {
            closeSegment(segStartIdx, states.lastIndex)
        }
        return sessions
    }

    private fun buildStandbySummary(
        standbyRows: JSONArray,
        netWakeupRows: JSONArray,
        wakeupTotalRows: JSONArray
    ): StandbySummary {
        var longCnt = 0
        var longMs = 0L
        var shortCnt = 0
        var shortMs = 0L
        for (i in 0 until standbyRows.length()) {
            val r = standbyRows.optJSONObject(i) ?: continue
            val d = r.optLong("duration", 0L)
            if (d <= 0L || d > 86_400_000L) continue
            if (d >= 1_800_000L) {
                longCnt++
                longMs += d
            } else {
                shortCnt++
                shortMs += d
            }
        }
        val netList = mutableListOf<NetWakeupApp>()
        for (i in 0 until netWakeupRows.length()) {
            val r = netWakeupRows.optJSONObject(i) ?: continue
            val pkg = r.optString("pkg", "").ifBlank { continue }
            val cnt = r.optInt("cnt", 0)
            if (cnt > 0) netList.add(NetWakeupApp(pkg, resolveAppName(pkg), cnt))
        }
        val totalWakeups = wakeupTotalRows.optJSONObject(0)?.optInt("cnt", 0) ?: 0
        return StandbySummary(
            longStandbyCount = longCnt,
            longStandbyDurationMs = longMs,
            shortStandbyCount = shortCnt,
            shortStandbyDurationMs = shortMs,
            totalWakeupCount = totalWakeups,
            topNetWakeups = netList
        )
    }

    private fun buildTemperatureSummary(
        thermalTempRows: JSONArray,
        states: List<StateRow>,
        fgSpans: List<FgSpan>
    ): TemperatureSummary {
        fun findNearestState(ts: Long): StateRow? {
            if (states.isEmpty()) return null
            var lo = 0
            var hi = states.lastIndex
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (states[mid].timeMs < ts) lo = mid + 1 else hi = mid
            }
            val c1 = states[lo]
            val c0 = if (lo > 0) states[lo - 1] else c1
            val best = if (abs(c0.timeMs - ts) <= abs(c1.timeMs - ts)) c0 else c1
            return if (abs(best.timeMs - ts) <= 120_000L) best else null
        }

        fun findForegroundPkg(ts: Long): String? {
            if (fgSpans.isEmpty()) return null
            var lo = 0
            var hi = fgSpans.lastIndex
            var ans = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (fgSpans[mid].startMs <= ts) {
                    ans = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            if (ans >= 0 && ts <= fgSpans[ans].endMs) {
                return fgSpans[ans].pkg
            }
            return null
        }

        fun decodeTenthC(raw: Int): Double? = if (raw in -300..1000 && raw != 0) raw / 10.0 else null

        val samples = ArrayList<TemperatureSample>()
        if (thermalTempRows.length() > 0) {
            for (i in 0 until thermalTempRows.length()) {
                val r = thermalTempRows.optJSONObject(i) ?: continue
                val ts = r.optLong("temperature_time", 0L)
                val fullLbl = r.optString("formatted_temperature_time", "")
                if (ts <= 0L || fullLbl.length < 19) continue
                val batC = decodeTenthC(r.optInt("battery_temperature", 0))
                val shellC = decodeTenthC(r.optInt("shell_temperature", 0))
                val boardC = decodeTenthC(r.optInt("board_temperature", 0))
                val apC = decodeTenthC(r.optInt("ap_temperature", 0))
                if (batC == null && shellC == null && boardC == null) continue

                val st = findNearestState(ts)
                val isChg = (st?.let { it.charge == 1 }) ?: (r.optInt("charge_type", 0) > 0)
                val soc = st?.levelUi
                val fgPkg = findForegroundPkg(ts)
                val fgName = when {
                    fgPkg != null -> resolveAppName(fgPkg)
                    st != null && st.screen == 0 -> "息屏待机"
                    else -> "桌面 / 锁屏"
                }

                samples.add(
                    TemperatureSample(
                        timestampMs = ts,
                        timeLabel = fullLbl.substring(11, 19),
                        fullTimeLabel = fullLbl,
                        batteryTempC = batC ?: st?.tempC?.takeIf { t -> t in -30..100 }?.toDouble(),
                        shellTempC = shellC,
                        boardTempC = boardC,
                        apTempC = apC,
                        isCharging = isChg,
                        soc = soc,
                        foregroundPackage = fgPkg,
                        foregroundAppName = fgName
                    )
                )
            }
        } else {
            for (st in states) {
                val t = st.tempC
                if (t !in -30..100) continue
                val ts = st.timeMs
                val lbl = st.formattedTime
                val fgPkg = findForegroundPkg(ts)
                samples.add(
                    TemperatureSample(
                        timestampMs = ts,
                        timeLabel = if (lbl.length >= 19) lbl.substring(11, 19) else lbl,
                        fullTimeLabel = lbl,
                        batteryTempC = t.toDouble(),
                        shellTempC = null,
                        boardTempC = null,
                        apTempC = null,
                        isCharging = st.charge == 1,
                        soc = st.levelUi,
                        foregroundPackage = fgPkg,
                        foregroundAppName = fgPkg?.let { resolveAppName(it) }
                            ?: if (st.screen == 0) "息屏待机" else "桌面 / 锁屏"
                    )
                )
            }
        }

        fun calcStats(values: List<Double>): TempRangeStats {
            if (values.isEmpty()) return TempRangeStats(null, null, null, 0)
            return TempRangeStats(
                minC = values.minOrNull(),
                maxC = values.maxOrNull(),
                avgC = values.average(),
                count = values.size
            )
        }

        val chgSamples = samples.filter { it.isCharging }
        val disSamples = samples.filter { !it.isCharging }

        return TemperatureSummary(
            chargeBatteryRange = calcStats(chgSamples.mapNotNull { it.batteryTempC }),
            dischargeBatteryRange = calcStats(disSamples.mapNotNull { it.batteryTempC }),
            chargeShellRange = calcStats(chgSamples.mapNotNull { it.shellTempC }),
            dischargeShellRange = calcStats(disSamples.mapNotNull { it.shellTempC }),
            chargeBoardRange = calcStats(chgSamples.mapNotNull { it.boardTempC }),
            dischargeBoardRange = calcStats(disSamples.mapNotNull { it.boardTempC }),
            samples = samples
        )
    }

    private fun parseCsvKvPairs(titleRaw: String, itemRaw: String): Map<String, String> {
        val t = titleRaw.replace("\r", "").replace("\n", "").trim()
        val v = itemRaw.replace("\r", "").replace("\n", "").trim()
        if (t.isBlank() || v.isBlank()) return emptyMap()
        val keys = t.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val vals = v.split(",").map { it.trim() }
        val n = min(keys.size, vals.size)
        val out = LinkedHashMap<String, String>(n)
        for (i in 0 until n) {
            if (vals[i].isNotEmpty()) out[keys[i]] = vals[i]
        }
        return out
    }

    private fun buildHardwareBlackbox(
        sysfs: Map<String, String>,
        fuelItems: Map<String, String>,
        cmsTable: Map<String, String>,
        foldProbeRaw: String
    ): HardwareBlackboxInfo {
        fun parseVoltV(vararg rawValues: String?): Double? {
            for (raw in rawValues) {
                val n = raw?.trim()?.toDoubleOrNull() ?: continue
                if (n <= 0.0) continue
                return when {
                    n > 100_000.0 -> n / 1_000_000.0
                    n > 1_000.0 -> n / 1_000.0
                    n in 2.0..12.0 -> n
                    else -> continue
                }
            }
            return null
        }

        fun parseCurrMa(vararg rawValues: String?): Double? {
            for (raw in rawValues) {
                val n = raw?.trim()?.toDoubleOrNull() ?: continue
                return if (abs(n) > 50_000.0) n / 1_000.0 else n
            }
            return null
        }

        fun parseTempC(vararg rawValues: String?): Double? {
            for (raw in rawValues) {
                val n = raw?.trim()?.toDoubleOrNull() ?: continue
                if (n == 0.0) continue
                val c = when {
                    abs(n) >= 10_000.0 -> n / 1000.0
                    abs(n) >= 120.0 -> n / 10.0
                    else -> n
                }
                if (c in -35.0..105.0) return c
            }
            return null
        }

        fun parseSocPct(vararg rawValues: String?): Double? {
            for (raw in rawValues) {
                val n = raw?.trim()?.toDoubleOrNull() ?: continue
                if (n < 0.0) continue
                return when {
                    n <= 100.0 -> n
                    n <= 1000.0 -> n / 10.0
                    n <= 10_000.0 -> n / 100.0
                    else -> continue
                }
            }
            return null
        }

        fun parseResistanceMohm(vararg rawValues: String?): Double? {
            for (raw in rawValues) {
                val n = raw?.trim()?.toDoubleOrNull() ?: continue
                if (n <= 0.0) continue
                return when {
                    n > 50_000.0 -> n / 1000.0
                    n > 5_000.0 -> n / 10.0
                    else -> n
                }
            }
            return null
        }

        fun parseMah(raw: String?): Int? {
            val n = raw?.trim()?.toLongOrNull() ?: return null
            if (n <= 0L) return null
            val mah = if (n > 100_000L) (n / 1000L).toInt() else n.toInt()
            return mah.takeIf { it in 100..25000 }
        }

        val hasMainSubFg = sysfs["fgm_volt"]?.toLongOrNull()?.let { it > 1000L } == true &&
            sysfs["fgs_volt"]?.toLongOrNull()?.let { it > 1000L } == true

        val masterV = parseVoltV(
            sysfs["fgm_volt"],
            sysfs["cms_mbat_volt"],
            sysfs["cms_cell1_volt"],
            cmsTable["vcell1_voltage"],
            fuelItems["ID_INT__FG_VCELL1"]
        )
        val slaveV = parseVoltV(
            sysfs["fgs_volt"],
            sysfs["cms_sbat_volt"],
            sysfs["cms_cell2_volt"],
            cmsTable["vcell2_voltage"],
            fuelItems["ID_INT__FG_VCELL2"]
        )
        val diffMv = if (masterV != null && slaveV != null) {
            kotlin.math.round(abs(masterV - slaveV) * 1000.0).toInt()
        } else {
            sysfs["cms_vbat_diff"]?.toIntOrNull()?.let { abs(it) }
        }

        val masterCurr = parseCurrMa(sysfs["fgm_curr"])?.let { -it }
            ?: parseCurrMa(sysfs["cms_mbat_curr"])?.takeIf { it != 0.0 || !hasMainSubFg }
        val slaveCurr = parseCurrMa(sysfs["fgs_curr"])?.let { -it }
            ?: parseCurrMa(sysfs["cms_sbat_curr"])?.takeIf { it != 0.0 || !hasMainSubFg }
        val masterRawSoc = parseSocPct(sysfs["fgm_cap"])
            ?: parseSocPct(sysfs["cms_master_raw_soc"])?.takeIf { it > 0.0 }
        val slaveRawSoc = parseSocPct(sysfs["fgs_cap"])
            ?: parseSocPct(sysfs["cms_slave_raw_soc"])?.takeIf { it > 0.0 }
        val masterTemp = parseTempC(sysfs["fgm_temp"], sysfs["cms_main_temp"])
        val slaveTemp = parseTempC(sysfs["fgs_temp"], sysfs["cms_sub_temp"])
        val masterCycle = sysfs["fgm_cycle"]?.toIntOrNull()?.takeIf { it >= 0 }
        val slaveCycle = sysfs["fgs_cycle"]?.toIntOrNull()?.takeIf { it >= 0 }
        val masterFullMah = parseMah(sysfs["fgm_full"])
        val slaveFullMah = parseMah(sysfs["fgs_full"])
        val masterDesignMah = parseMah(sysfs["fgm_design"])
        val slaveDesignMah = parseMah(sysfs["fgs_design"])
        val masterRemainMah = parseMah(sysfs["fgm_now"])
        val slaveRemainMah = parseMah(sysfs["fgs_now"])
        val masterModelName = sysfs["fgm_model"]?.takeIf { it.isNotBlank() }
        val slaveModelName = sysfs["fgs_model"]?.takeIf { it.isNotBlank() }
        val parBoardTemp = parseTempC(sysfs["cms_par_board_temp"])
        val r0 = parseResistanceMohm(sysfs["cms_bat0_r25"])
        val r1 = parseResistanceMohm(sysfs["cms_bat1_r25"])
        val btbR = parseResistanceMohm(sysfs["cms_btb_r"], fuelItems["ID_INT__BAT_BTB_R"])
        val slaveConn = hasMainSubFg || (sysfs["fgs_present"]?.trim() == "1") ||
            (sysfs["cms_slave_conn"]?.trim()?.let { it == "1" || it.equals("true", true) } == true)
        val balActive = fuelItems["ID_BIT__BALANCE_CHG"]?.trim()?.let { it == "1" }
        val fcImb = fuelItems["ID_BYTE__FC_IMBALANCE"]?.toIntOrNull()
        val fgBalCnt = fuelItems["ID_INT__FG_BALANCE_CNT"]?.toIntOrNull()?.takeIf { it >= 0 }
        val termV1 = fuelItems["ID_INT__CHG_TERM_VCELL1_MV"]?.toIntOrNull()?.takeIf { it > 1000 }
        val termV2 = fuelItems["ID_INT__CHG_TERM_VCELL2_MV"]?.toIntOrNull()?.takeIf { it > 1000 }

        val dualDetected = hasMainSubFg || slaveConn ||
            (masterV != null && slaveV != null) ||
            (masterCurr != null && slaveCurr != null) ||
            (masterRawSoc != null && slaveRawSoc != null) ||
            (r0 != null && r1 != null) ||
            (termV1 != null && termV2 != null)

        val dualCell = DualCellInfo(
            detected = dualDetected,
            slaveConnected = slaveConn,
            masterVoltageV = masterV,
            slaveVoltageV = slaveV,
            voltageDiffMv = diffMv,
            masterCurrentMa = masterCurr,
            slaveCurrentMa = slaveCurr,
            masterRawSocPct = masterRawSoc,
            slaveRawSocPct = slaveRawSoc,
            masterTempC = masterTemp,
            slaveTempC = slaveTemp,
            masterCycleCount = masterCycle,
            slaveCycleCount = slaveCycle,
            masterFullMah = masterFullMah,
            slaveFullMah = slaveFullMah,
            masterDesignMah = masterDesignMah,
            slaveDesignMah = slaveDesignMah,
            masterRemainMah = masterRemainMah,
            slaveRemainMah = slaveRemainMah,
            masterModelName = masterModelName,
            slaveModelName = slaveModelName,
            parallelBoardTempC = parBoardTemp,
            cell0ResistanceMohm = r0,
            cell1ResistanceMohm = r1,
            btbResistanceMohm = btbR,
            balanceChargingActive = balActive,
            fcImbalanceFlag = fcImb,
            fgBalanceCount = fgBalCnt,
            termVcell1Mv = termV1,
            termVcell2Mv = termV2
        )

        // 折叠屏铰链、系统周期开合（vivo_sensor_sdc.db）、出厂指纹累计与本机防清零接力台账
        val probeLines = foldProbeRaw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        var foldCount: Int? = null
        var hingeLifespan: Int? = null
        var foldSource: String? = null
        var currentDevState: String? = null
        var sdcFoldRaw: String? = null
        var fpCountRaw: Long? = null
        var hallClosed: Boolean? = null

        val numFoldRe = Regex("""numTimesFolded\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE)
        val lifespanRe = Regex("""expectedHingeLifespan\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE)
        val genericCountRe = Regex("""(?:fold|hinge|flip)[_-]?(?:count|times|num)\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE)

        for (line in probeLines) {
            if (line.startsWith("SDC_FOLD=")) {
                sdcFoldRaw = line.substringAfter("SDC_FOLD=").trim().takeIf { it.isNotEmpty() }
                continue
            }
            if (line.startsWith("FP_COUNT=")) {
                fpCountRaw = line.substringAfter("FP_COUNT=").trim().toLongOrNull()
                continue
            }
            if (line.startsWith("HALL_STATUS=")) {
                val hv = line.substringAfter("HALL_STATUS=").trim()
                hallClosed = when (hv) {
                    "1" -> true
                    "0" -> false
                    else -> null
                }
                continue
            }
            if (foldCount == null) {
                numFoldRe.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { v ->
                    foldCount = v
                    foldSource = "Android Health HAL (HingeInfo)"
                }
            }
            if (hingeLifespan == null) {
                lifespanRe.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { v ->
                    hingeLifespan = v
                }
            }
            if (currentDevState == null && (line.contains("Committed state", true) || line.contains("Base state", true))) {
                currentDevState = when {
                    line.contains("CLOSED", true) || line.contains("FOLDED", true) -> "折叠态（外屏）"
                    line.contains("HALF", true) -> "悬停半折态"
                    line.contains("OPEN", true) || line.contains("UNFOLD", true) -> "展开态（内屏）"
                    else -> line.take(48)
                }
            }
            if (foldCount == null && line.startsWith("NODE:")) {
                val eq = line.indexOf('=')
                if (eq > 5) {
                    val path = line.substring(5, eq)
                    val value = line.substring(eq + 1).trim()
                    val bn = path.substringAfterLast('/').lowercase()
                    if ((bn.contains("fold") || bn.contains("hinge") || bn.contains("flip")) &&
                        (bn.contains("count") || bn.contains("times") || bn.contains("num"))
                    ) {
                        value.toIntOrNull()?.takeIf { it >= 0 }?.let { v ->
                            foldCount = v
                            foldSource = "节点 $path"
                        }
                    }
                    if (foldCount == null) {
                        genericCountRe.find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { v ->
                            foldCount = v
                            foldSource = "节点 $path"
                        }
                    }
                }
            }
            if (foldCount == null) {
                genericCountRe.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { v ->
                    foldCount = v
                    foldSource = if (line.startsWith("[")) "系统属性 getprop" else "系统诊断探针"
                }
            }
        }

        val sdcCycle = FoldRelayStore.parseSdcValue(sdcFoldRaw)
        val relaySnap = FoldRelayStore.ingest(context, sdcCycle, fpCountRaw)
        val effectiveFpCount = fpCountRaw ?: relaySnap?.cachedFingerprintCount
        if (foldSource == null && relaySnap != null) {
            foldSource = "系统周期库 (vivo_sensor_sdc.db) + 本机防清零接力"
        }

        val foldInfo = FoldHardwareInfo(
            foldCount = foldCount,
            expectedHingeLifespan = hingeLifespan,
            foldCountSource = foldSource,
            currentDeviceState = currentDevState,
            magneticHallMode = sysfs["cms_hall_mode"],
            holsterState = sysfs["cms_holster"],
            rawProbeLines = probeLines.take(28),
            cycleFoldedCount = sdcCycle?.folded,
            cycleUnfoldCount = sdcCycle?.unfold,
            cycleHoverCount = sdcCycle?.hover,
            cycleFoldedSec = sdcCycle?.foldedSec,
            cycleUnfoldSec = sdcCycle?.unfoldSec,
            cycleHoverSec = sdcCycle?.hoverSec,
            cycleMainExc = sdcCycle?.mainExc,
            cycleSubExc = sdcCycle?.subExc,
            relayTotalFolded = relaySnap?.totalFolded,
            relayTotalUnfold = relaySnap?.totalUnfold,
            relayTotalHover = relaySnap?.totalHover,
            relayTotalFoldedSec = relaySnap?.totalFoldedSec,
            relayTotalUnfoldSec = relaySnap?.totalUnfoldSec,
            relayStartedDate = relaySnap?.startedDate?.takeIf { it.isNotBlank() },
            relayResetCatchCount = relaySnap?.resetCatchCount ?: 0,
            relayLastSyncLabel = relaySnap?.lastSyncLabel?.takeIf { it.isNotBlank() },
            relayDailyRecords = relaySnap?.dailyRecords ?: emptyList(),
            fingerprintUnlockCount = effectiveFpCount,
            hallSwitchClosed = hallClosed
        )

        val cableMohm = sysfs["vfcs_cable_mohm"]?.toIntOrNull()?.takeIf { it in 1..5000 }
        val cableMatched = sysfs["vfcs_cable_matched"]?.trim()?.let { it == "1" || it.equals("true", true) }
        val siSupport = sysfs["cms_si_support"]?.trim()?.let { it == "1" || it.equals("true", true) }
        val siInfo = sysfs["cms_si_info"]?.takeIf { it.isNotBlank() && it != "0" }
        val encInfo = sysfs["bat_encryptor_info"]?.takeIf { it.isNotBlank() && it != "0" }
        val lifeLossSoh = (fuelItems["ID_INT__LIFE_LOSS_SOH"] ?: sysfs["cms_soh_life_loss"])
            ?.toDoubleOrNull()?.let { raw ->
                when {
                    raw in 1.0..100.0 -> raw
                    raw in 100.0..1000.0 -> raw / 10.0
                    else -> null
                }
            }
        val fgReset = sysfs["fuel_fg_reset_cnt"]?.toIntOrNull()?.takeIf { it >= 0 }
        val lowCnt = sysfs["bat_low_cnt"]?.toIntOrNull()?.takeIf { it >= 0 }
        val bottomCnt = sysfs["bat_bottom_cnt"]?.toIntOrNull()?.takeIf { it >= 0 }
        val batRm = sysfs["bat_rm"]?.toIntOrNull()?.takeIf { it > 0 }
        val batFcc = sysfs["bat_fcc"]?.toIntOrNull()?.takeIf { it > 0 }

        return HardwareBlackboxInfo(
            dualCell = dualCell,
            foldInfo = foldInfo,
            cableResistanceMohm = cableMohm,
            cableMatched = cableMatched,
            siliconBatterySupported = siSupport,
            siliconBatteryInfo = siInfo,
            batteryEncryptorInfo = encInfo,
            lifeLossSohPct = lifeLossSoh,
            fgResetCount = fgReset,
            lowBatteryCount = lowCnt,
            bottomBatteryCount = bottomCnt,
            remainingCapacityMah = batRm,
            fullChargeCapacityMah = batFcc
        )
    }

    private fun buildPieChargeCurve(
        thermalChargeRows: JSONArray,
        states: List<StateRow>,
        tempSamples: List<TemperatureSample>
    ): List<ChargeCurvePoint> {
        if (thermalChargeRows.length() == 0) return emptyList()
        fun findNearestTemp(ts: Long): TemperatureSample? {
            if (tempSamples.isEmpty()) return null
            var lo = 0
            var hi = tempSamples.lastIndex
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (tempSamples[mid].timestampMs < ts) lo = mid + 1 else hi = mid
            }
            val c1 = tempSamples[lo]
            val c0 = if (lo > 0) tempSamples[lo - 1] else c1
            val best = if (abs(c0.timestampMs - ts) <= abs(c1.timestampMs - ts)) c0 else c1
            return if (abs(best.timestampMs - ts) <= 180_000L) best else null
        }

        fun findNearestState(ts: Long): StateRow? {
            if (states.isEmpty()) return null
            var lo = 0
            var hi = states.lastIndex
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (states[mid].timeMs < ts) lo = mid + 1 else hi = mid
            }
            val c1 = states[lo]
            val c0 = if (lo > 0) states[lo - 1] else c1
            val best = if (abs(c0.timeMs - ts) <= abs(c1.timeMs - ts)) c0 else c1
            return if (abs(best.timeMs - ts) <= 180_000L) best else null
        }

        val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())
        val rawPts = ArrayList<ChargeCurvePoint>(thermalChargeRows.length())
        var firstTs = 0L
        for (i in 0 until thermalChargeRows.length()) {
            val r = thermalChargeRows.optJSONObject(i) ?: continue
            val ts = r.optLong("end_time", r.optLong("start_time", 0L))
            if (ts <= 0L) continue
            if (firstTs == 0L) firstTs = ts
            val vbusMv = r.optInt("vbus", 0)
            val ibusMa = r.optInt("ibus", 0)
            val vbatMv = r.optInt("vbat", 0)
            val ibatMa = r.optInt("ibat", 0)
            val vbusV = vbusMv.takeIf { it > 500 }?.let { it / 1000.0 }
            val vbatV = vbatMv.takeIf { it > 1000 }?.let { it / 1000.0 }
            val inputW = if (vbusV != null && ibusMa > 0) (vbusV * ibusMa) / 1000.0 else null
            val batW = if (vbatV != null && ibatMa != 0) (vbatV * abs(ibatMa)) / 1000.0 else null
            val tmp = findNearestTemp(ts)
            val st = findNearestState(ts)
            val batT = tmp?.batteryTempC ?: st?.tempC?.takeIf { it in -30..100 }?.toDouble()
            val boardT = tmp?.boardTempC
            val protoLbl = mapAdapterType(r.optInt("adapter_type", 0))
            rawPts.add(
                ChargeCurvePoint(
                    timestampMs = ts,
                    elapsedSec = ((ts - firstTs) / 1000L).toInt().coerceAtLeast(0),
                    timeLabel = timeFmt.format(java.time.Instant.ofEpochMilli(ts)),
                    batteryPowerW = batW,
                    inputPowerW = inputW,
                    vbusV = vbusV,
                    ibusMa = ibusMa.takeIf { it >= 0 }?.toDouble(),
                    vbatV = vbatV,
                    ibatMa = abs(ibatMa).takeIf { it > 0 }?.toDouble(),
                    batteryTempC = batT,
                    boardTempC = boardT,
                    socPct = st?.levelUi ?: tmp?.soc,
                    protocolTag = protoLbl
                )
            )
        }
        return rawPts
    }

    private fun parseEncryptorKv(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in raw.split(",")) {
            val idx = part.indexOf(':')
            if (idx > 0) {
                val k = part.substring(0, idx).trim()
                val v = part.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) out[k] = v
            }
        }
        return out
    }

    private fun formatYyyymmdd(raw: String?): String? {
        val s = raw?.trim() ?: return null
        if (s.length == 8 && s.all { it.isDigit() }) {
            return "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}"
        }
        return s.takeIf { it.isNotBlank() && it != "0" && it != "-1" }
    }
}
