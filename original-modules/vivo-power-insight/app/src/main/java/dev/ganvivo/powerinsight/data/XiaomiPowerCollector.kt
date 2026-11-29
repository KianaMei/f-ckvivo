package dev.ganvivo.powerinsight.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// 通过 Root 只读流式采集 Xiaomi / HyperOS / MIUI（及通用 AOSP 机型）全维功耗、充电、流量与温度数据：
// 1. /sys/class/power_supply/{battery,usb,wireless} + /sys/class/xm_power + /sys/class/qcom-battery
// 2. dumpsys batterystats --history（流式逐行解析，零内存暴涨，提取 ①应用库仑计耗电、②逐小时充放、⑥充电时段、⑦温度采样、近 6 天日统计）
// 3. dumpsys batterystats --daily（补充 10+ 天每日耗电趋势）
// 4. dumpsys netstats detail（提取今日按 UID 拆分的前/后台 WiFi 与移动流量，剔除 VPN 避免重复计费）
// 全程纯管道只读，不在设备磁盘写入任何临时文件。
class XiaomiPowerCollector(private val context: Context) : PowerCollector {

    private val pm: PackageManager = context.packageManager
    private val appNameCache = HashMap<String, String>()

    private class DailyAcc(val dateStr: String) {
        var drainPct: Int = 0
        var chargePct: Int = 0
        var drainMs: Long = 0L
        var screenOnMs: Long = 0L
        var screenOnDrainPct: Int = 0
        var screenOffMs: Long = 0L
        var screenOffDrainPct: Int = 0
        var hasData: Boolean = false
    }

    private class HourAcc(val hour: Int) {
        var chargePct: Int = 0
        var dischargePct: Int = 0
        var screenOnMs: Long = 0L
        var screenOffMs: Long = 0L
        var chargeDurationMs: Long = 0L
        var hasRecords: Boolean = false
    }

    private class AppAcc(val pkg: String) {
        var fgMs: Long = 0L
        var drainPct: Int = 0
        var mah: Double = 0.0
        var count: Int = 0
    }

    private class ActiveSession(
        val startTs: Long,
        val startLabel: String,
        var endTs: Long,
        var endLabel: String,
        val startSoc: Int,
        var endSoc: Int,
        var peakVoltageMv: Int,
        var plugType: String
    )

    override suspend fun collectToday(note: String): Result<CollectionBundle> {
        val zone = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val nowDt = LocalDateTime.now(zone)
        val todayDate = nowDt.toLocalDate()
        val todayIso = todayDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val capturedLabel = nowDt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        val todayStartEpochSec = todayDate.atStartOfDay(zone).toEpochSecond()
        val todayEndEpochSec = todayStartEpochSec + 86_400L

        val meta = HashMap<String, String>()
        val sysfs = HashMap<String, String>()
        val warnings = mutableListOf<String>()

        // BS_HISTORY 流式状态机变量
        var histEntered = false
        var histFinished = false
        var curYear = nowDt.year
        var lastMonth = -1
        var lastTs: Long? = null
        var lastLevel: Int? = null
        var lastChargeMah: Int? = null
        var isCharging = false
        var isScreenOn = false
        var plugType = "none"
        var topPkg: String? = null
        var curVoltMv: Int? = null
        var dataRangeStart: String? = null
        var dataRangeEnd: String? = null

        val dailyFromHistory = LinkedHashMap<String, DailyAcc>()
        val hourAccs = Array(24) { HourAcc(it) }
        val appAccMap = HashMap<String, AppAcc>()
        val tempSamples = ArrayList<TemperatureSample>(160)
        val rawSessions = ArrayList<ActiveSession>()
        var activeSession: ActiveSession? = null

        // 按时间比例把两个 charge= 采样点之间的库仑计 mAh 精确分摊给前台应用
        val sinceLastChargeSlices = HashMap<String, Long>()
        var sinceLastChargeTotalMs = 0L
        var totalGasGaugeMahToday = 0.0

        // 今日待机与唤醒统计
        var screenOffStartTs: Long? = null
        var longStandbyCount = 0
        var longStandbyMs = 0L
        var shortStandbyCount = 0
        var shortStandbyMs = 0L
        var totalWakeupsToday = 0

        fun closeStandbySpan(endTs: Long) {
            val st = screenOffStartTs ?: return
            screenOffStartTs = null
            val dur = endTs - st
            if (dur in 60_000L..86_400_000L) {
                if (dur >= 1_800_000L) {
                    longStandbyCount++
                    longStandbyMs += dur
                } else {
                    shortStandbyCount++
                    shortStandbyMs += dur
                }
            }
        }

        fun recordInterval(
            t0: Long,
            t1: Long,
            charging: Boolean,
            screenOn: Boolean,
            pkg: String?,
            dPct: Int
        ) {
            val dur = t1 - t0
            if (dur <= 0L || dur > 6L * 3_600_000L) return

            // 按小时切片归属到各日与今日各小时
            var cur = t0
            while (cur < t1) {
                val cdt = Instant.ofEpochMilli(cur).atZone(zone).toLocalDateTime()
                val cdStr = cdt.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
                val nextHourStartMs = cdt.withMinute(0).withSecond(0).withNano(0)
                    .plusHours(1).atZone(zone).toInstant().toEpochMilli()
                val nxt = min(t1, nextHourStartMs)
                val sliceMs = nxt - cur
                if (sliceMs > 0L) {
                    val da = dailyFromHistory.getOrPut(cdStr) { DailyAcc(cdStr) }
                    da.hasData = true
                    if (!charging) {
                        da.drainMs += sliceMs
                        if (screenOn) da.screenOnMs += sliceMs else da.screenOffMs += sliceMs
                    }
                    if (cdStr == todayIso) {
                        val ha = hourAccs[cdt.hour]
                        ha.hasRecords = true
                        if (screenOn) ha.screenOnMs += sliceMs else ha.screenOffMs += sliceMs
                        if (charging) ha.chargeDurationMs += sliceMs
                        if (!charging && screenOn && !pkg.isNullOrBlank()) {
                            appAccMap.getOrPut(pkg) { AppAcc(pkg) }.fgMs += sliceMs
                        }
                    }
                }
                cur = nxt
            }

            // 仅在放电区间累加库仑计分摊时长
            if (!charging) {
                sinceLastChargeTotalMs += dur
                if (screenOn && !pkg.isNullOrBlank()) {
                    sinceLastChargeSlices[pkg] = (sinceLastChargeSlices[pkg] ?: 0L) + dur
                }
            }

            if (dPct > 0) {
                val dt1 = Instant.ofEpochMilli(t1).atZone(zone).toLocalDateTime()
                val dStr1 = dt1.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
                val da1 = dailyFromHistory.getOrPut(dStr1) { DailyAcc(dStr1) }
                da1.hasData = true
                if (charging) {
                    da1.chargePct += dPct
                    if (dStr1 == todayIso) {
                        hourAccs[dt1.hour].chargePct += dPct
                        hourAccs[dt1.hour].hasRecords = true
                    }
                } else {
                    da1.drainPct += dPct
                    if (screenOn) da1.screenOnDrainPct += dPct else da1.screenOffDrainPct += dPct
                    if (dStr1 == todayIso) {
                        hourAccs[dt1.hour].dischargePct += dPct
                        hourAccs[dt1.hour].hasRecords = true
                        if (screenOn && !pkg.isNullOrBlank()) {
                            val acc = appAccMap.getOrPut(pkg) { AppAcc(pkg) }
                            acc.drainPct += dPct
                            acc.count++
                        }
                    }
                }
            }
        }

        // BS_DAILY 状态变量
        val dailyFromDailyDump = LinkedHashMap<String, DailyAcc>()
        var curDailyAcc: DailyAcc? = null
        var dailyStepMode = 0 // 0=none, 1=discharge, 2=charge

        // 通用 VPN 穿透 + 真实应用流量解析器
        val netstatsParser = NetstatsTrafficParser(context, todayStartEpochSec, todayEndEpochSec)

        var currentSection = ""

        val script = buildReadOnlyScript(todayStartEpochSec)
        val streamRes = RootShell.runScriptStreaming(script, timeoutSec = 40L) { line ->
            if (line.startsWith("===SECTION:") && line.endsWith("===")) {
                currentSection = line.removePrefix("===SECTION:").removeSuffix("===").trim()
                return@runScriptStreaming
            }
            when (currentSection) {
                "META" -> {
                    val idx = line.indexOf('=')
                    if (idx > 0) {
                        meta[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
                    }
                }
                "SYSFS" -> {
                    val idx = line.indexOf('=')
                    if (idx > 0) {
                        sysfs[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
                    }
                }
                "BS_HISTORY" -> {
                    if (histFinished) return@runScriptStreaming
                    if (!histEntered) {
                        if (line.startsWith("Battery History")) histEntered = true
                        return@runScriptStreaming
                    }
                    if (line.isBlank()) {
                        histFinished = true
                        return@runScriptStreaming
                    }

                    // TIME / RESET / SHUTDOWN / START 标记行
                    if (line.contains("TIME:")) {
                        RX_TIME_YEAR.find(line)?.let { m ->
                            curYear = m.groupValues[1].toIntOrNull() ?: curYear
                        }
                        if (line.contains("SHUTDOWN") || line.contains("START")) {
                            lastTs?.let { closeStandbySpan(it) }
                            lastTs = null
                            lastChargeMah = null
                            sinceLastChargeSlices.clear()
                            sinceLastChargeTotalMs = 0L
                        }
                        return@runScriptStreaming
                    }

                    val m = RX_HIST_LINE.matchEntire(line) ?: return@runScriptStreaming
                    val md = m.groupValues[1]
                    val hms = m.groupValues[2]
                    val lvl = m.groupValues[3].toIntOrNull() ?: return@runScriptStreaming
                    val rest = m.groupValues[4]

                    val month = (md[0] - '0') * 10 + (md[1] - '0')
                    val day = (md[3] - '0') * 10 + (md[4] - '0')
                    if (lastMonth == 12 && month == 1) curYear++
                    lastMonth = month

                    val hour = (hms[0] - '0') * 10 + (hms[1] - '0')
                    val minute = (hms[3] - '0') * 10 + (hms[4] - '0')
                    val second = (hms[6] - '0') * 10 + (hms[7] - '0')
                    val millis = ((hms[9] - '0') * 100 + (hms[10] - '0') * 10 + (hms[11] - '0'))
                    val ts = try {
                        LocalDateTime.of(curYear, month, day, hour, minute, second, millis * 1_000_000)
                            .atZone(zone).toInstant().toEpochMilli()
                    } catch (_: Exception) {
                        return@runScriptStreaming
                    }
                    val dStr = String.format(Locale.US, "%04d-%02d-%02d", curYear, month, day)
                    val hmsShort = hms.substring(0, 8)
                    val fullLbl = "$dStr $hmsShort"

                    if (dStr == todayIso) {
                        if (dataRangeStart == null) dataRangeStart = fullLbl
                        dataRangeEnd = fullLbl
                    }

                    // 1. 先按旧状态结算 [lastTs, ts] 区间
                    val prevTs = lastTs
                    val newChargeMah = if (rest.contains("charge=")) {
                        RX_CHARGE.find(rest)?.groupValues?.get(1)?.toIntOrNull()
                    } else null

                    if (prevTs != null && ts >= prevTs) {
                        val dPct = when {
                            lastLevel == null -> 0
                            isCharging && lvl > lastLevel!! -> lvl - lastLevel!!
                            !isCharging && lvl < lastLevel!! -> lastLevel!! - lvl
                            else -> 0
                        }
                        recordInterval(prevTs, ts, isCharging, isScreenOn, topPkg, dPct)

                        // 库仑计 mAh 按时间权重精确分摊
                        if (newChargeMah != null) {
                            val prevMah = lastChargeMah
                            if (prevMah != null && !isCharging && newChargeMah < prevMah) {
                                val diff = (prevMah - newChargeMah).toDouble()
                                if (diff in 0.5..600.0 && dStr == todayIso) {
                                    totalGasGaugeMahToday += diff
                                    if (sinceLastChargeTotalMs > 0L) {
                                        for ((p, sliceMs) in sinceLastChargeSlices) {
                                            val share = diff * (sliceMs.toDouble() / sinceLastChargeTotalMs.toDouble())
                                            appAccMap.getOrPut(p) { AppAcc(p) }.mah += share
                                        }
                                    }
                                }
                            }
                            sinceLastChargeSlices.clear()
                            sinceLastChargeTotalMs = 0L
                            lastChargeMah = newChargeMah
                        }
                    } else if (newChargeMah != null) {
                        lastChargeMah = newChargeMah
                        sinceLastChargeSlices.clear()
                        sinceLastChargeTotalMs = 0L
                    }

                    // 2. 更新当前状态机
                    val isFullStateLine = rest.contains("health=")
                    if (isFullStateLine) {
                        isScreenOn = rest.contains("+screen")
                    }
                    if (rest.contains("status=")) {
                        val stVal = RX_STATUS.find(rest)?.groupValues?.get(1)
                        if (stVal != null) {
                            isCharging = stVal == "charging" || stVal == "full"
                        }
                    }
                    if (rest.contains("plug=")) {
                        val pVal = RX_PLUG.find(rest)?.groupValues?.get(1)
                        if (pVal != null) {
                            plugType = pVal
                            isCharging = pVal != "none"
                        }
                    }
                    if (rest.contains("+plugged")) isCharging = true
                    if (rest.contains("-plugged")) {
                        isCharging = false
                        plugType = "none"
                    }
                    if (rest.contains("+screen")) isScreenOn = true
                    if (rest.contains("-screen")) isScreenOn = false

                    if (isCharging) {
                        sinceLastChargeSlices.clear()
                        sinceLastChargeTotalMs = 0L
                    }

                    if (rest.contains("top=")) {
                        for (tm in RX_TOP.findAll(rest)) {
                            val sign = tm.groupValues[1]
                            val pkg = tm.groupValues[3]
                            if (sign == "-") {
                                if (topPkg == pkg) topPkg = null
                            } else {
                                topPkg = pkg
                            }
                        }
                    }
                    if (rest.contains("volt=")) {
                        RX_VOLT.find(rest)?.groupValues?.get(1)?.toIntOrNull()?.let { curVoltMv = it }
                    }

                    // 3. 今日专属事件记录（待机 / 唤醒 / 充电时段 / 温度采样）
                    if (dStr == todayIso) {
                        if (!isScreenOn && !isCharging) {
                            if (screenOffStartTs == null) screenOffStartTs = ts
                        } else {
                            closeStandbySpan(ts)
                        }
                        if (rest.contains("wake_reason=")) {
                            totalWakeupsToday++
                        }

                        if (isCharging) {
                            val curS = activeSession
                            if (curS == null) {
                                activeSession = ActiveSession(
                                    startTs = ts,
                                    startLabel = hmsShort,
                                    endTs = ts,
                                    endLabel = hmsShort,
                                    startSoc = lvl,
                                    endSoc = lvl,
                                    peakVoltageMv = curVoltMv ?: 0,
                                    plugType = plugType
                                )
                            } else if (ts - curS.endTs > 300_000L) {
                                rawSessions.add(curS)
                                activeSession = ActiveSession(
                                    startTs = ts,
                                    startLabel = hmsShort,
                                    endTs = ts,
                                    endLabel = hmsShort,
                                    startSoc = lvl,
                                    endSoc = lvl,
                                    peakVoltageMv = curVoltMv ?: 0,
                                    plugType = plugType
                                )
                            } else {
                                curS.endTs = ts
                                curS.endLabel = hmsShort
                                curS.endSoc = lvl
                                curVoltMv?.let { v -> if (v > curS.peakVoltageMv) curS.peakVoltageMv = v }
                                if (plugType != "none") curS.plugType = plugType
                            }
                        } else if (activeSession != null) {
                            rawSessions.add(activeSession!!)
                            activeSession = null
                        }

                        if (rest.contains("temp=")) {
                            val rawT = RX_TEMP.find(rest)?.groupValues?.get(1)?.toIntOrNull()
                            if (rawT != null && rawT in -300..1000) {
                                val fgPkg = if (isScreenOn) topPkg else null
                                val fgName = when {
                                    fgPkg != null -> resolveAppName(fgPkg)
                                    !isScreenOn -> "息屏待机"
                                    else -> "桌面 / 锁屏"
                                }
                                tempSamples.add(
                                    TemperatureSample(
                                        timestampMs = ts,
                                        timeLabel = hmsShort,
                                        fullTimeLabel = fullLbl,
                                        batteryTempC = rawT / 10.0,
                                        shellTempC = null,
                                        boardTempC = null,
                                        apTempC = null,
                                        isCharging = isCharging,
                                        soc = lvl,
                                        foregroundPackage = fgPkg,
                                        foregroundAppName = fgName
                                    )
                                )
                            }
                        }
                    }

                    lastTs = ts
                    lastLevel = lvl
                }
                "BS_DAILY" -> {
                    val dm = RX_DAILY_HDR.find(line)
                    if (dm != null) {
                        val dStr = dm.groupValues[1]
                        curDailyAcc = dailyFromDailyDump.getOrPut(dStr) { DailyAcc(dStr) }
                        dailyStepMode = 0
                        return@runScriptStreaming
                    }
                    val acc = curDailyAcc ?: return@runScriptStreaming
                    val trimmed = line.trim()
                    when {
                        trimmed.startsWith("Discharge step durations:") -> {
                            dailyStepMode = 1
                            return@runScriptStreaming
                        }
                        trimmed.startsWith("Charge step durations:") -> {
                            dailyStepMode = 2
                            return@runScriptStreaming
                        }
                        trimmed.startsWith("#") -> {
                            val sm = RX_STEP.find(trimmed) ?: return@runScriptStreaming
                            val stepMs = parseAndroidDurationMs(sm.groupValues[1])
                            val flags = sm.groupValues[2]
                            acc.hasData = true
                            if (dailyStepMode == 1) {
                                acc.drainPct++
                                acc.drainMs += stepMs
                                if (flags.contains("screen-on")) {
                                    acc.screenOnMs += stepMs
                                    acc.screenOnDrainPct++
                                } else {
                                    acc.screenOffMs += stepMs
                                    acc.screenOffDrainPct++
                                }
                            } else if (dailyStepMode == 2) {
                                acc.chargePct++
                            }
                        }
                    }
                }
                "VPN_OWNER" -> netstatsParser.feedVpnOwnerLine(line)
                "NETSTATS" -> netstatsParser.feedNetstatsLine(line)
            }
        }

        if (!streamRes.isSuccess && streamRes.lineCount == 0) {
            val detail = streamRes.stderr.ifBlank { "未获得 Root 权限或 su 调用失败（exit=${streamRes.exitCode}）" }
            return Result.failure(IllegalStateException(detail))
        }

        lastTs?.let { closeStandbySpan(it) }
        activeSession?.let { rawSessions.add(it) }

        // ===== 设备元信息 =====
        val marketName = meta["model"].orEmpty().ifBlank { meta["model_code"].orEmpty() }.ifBlank { Build.MODEL }
        val osName = meta["os_name"].orEmpty()
        val romInc = meta["rom"].orEmpty()
        val androidVer = meta["android_ver"].orEmpty().ifBlank { Build.VERSION.RELEASE }
        val romVersion = buildString {
            if (osName.isNotBlank()) append(osName).append(' ')
            if (romInc.isNotBlank()) append(romInc) else append("Android ").append(androidVer)
        }.trim()

        // ===== 实时 Sysfs 电池健康与充电协议解析 =====
        val hasXmPower = sysfs.keys.any { it.startsWith("xm_") || it.startsWith("qcom_") }
        val capNow = sysfs["batt_capacity"]?.toIntOrNull()
        val socDecRaw = sysfs["qcom_soc_decimal"]?.toIntOrNull()
        val socDecimalPct = if (capNow != null && socDecRaw != null && socDecRaw in 0..99) {
            capNow + socDecRaw / 100.0
        } else null
        val statusRaw = sysfs["batt_status"]
        val voltNowUv = sysfs["batt_voltage_now"]?.toDoubleOrNull()
        val currentVoltV = voltNowUv?.let { if (it > 100_000.0) it / 1_000_000.0 else it / 1000.0 }
            ?: sysfs["xm_fg_vbatt"]?.toDoubleOrNull()?.let { it / 1000.0 }
        val currentNowUa = sysfs["batt_current_now"]?.toDoubleOrNull()
        val currentMa = currentNowUa?.let {
            val v = if (abs(it) > 20_000.0) it / 1000.0 else it
            abs(v)
        }
        val battTempC = sysfs["batt_temp"]?.toDoubleOrNull()?.let { it / 10.0 }
        val boardTempC = sysfs["xm_board_temp"]?.toDoubleOrNull()?.takeIf { it > 0 }?.let { it / 10.0 }
            ?: sysfs["therm_board"]?.toDoubleOrNull()?.takeIf { it > 0 }?.let { if (it > 1000) it / 1000.0 else it / 10.0 }
        val shellTempC = sysfs["therm_shell"]?.toDoubleOrNull()?.takeIf { it > 0 }?.let { if (it > 1000) it / 1000.0 else it / 10.0 }

        val fullCapMah = sysfs["batt_charge_full"]?.toIntOrNull()?.let { if (it > 100_000) it / 1000 else it }
        val designCapMah = sysfs["batt_charge_full_design"]?.toIntOrNull()?.let { if (it > 100_000) it / 1000 else it }
            ?: sysfs["xm_fg_design_capacity"]?.toIntOrNull()?.let { if (it > 100_000) it / 1000 else it }
        val qmaxMah = sysfs["xm_fg_qmax"]?.toIntOrNull()?.takeIf { it in 1000..20_000 }
        val cycleCount = sysfs["batt_cycle_count"]?.toIntOrNull()?.takeIf { it >= 0 }
            ?: sysfs["xm_fg_cyclecount"]?.toIntOrNull()?.takeIf { it >= 0 }
        val rawSoh = sysfs["qcom_soh"]?.toDoubleOrNull()?.takeIf { it in 1.0..105.0 }
            ?: sysfs["xm_fg_soh"]?.toDoubleOrNull()?.takeIf { it in 1.0..105.0 }
            ?: if (fullCapMah != null && designCapMah != null && designCapMah > 0) {
                (fullCapMah * 100.0 / designCapMah).coerceIn(1.0, 105.0)
            } else null
        val sohNew = sysfs["xm_fg_soh_new"]?.toDoubleOrNull()?.takeIf { it in 1.0..105.0 }
        val qmaxHealthPct = if (qmaxMah != null && designCapMah != null && designCapMah > 0) {
            (qmaxMah * 100.0 / designCapMah).coerceIn(1.0, 105.0)
        } else null
        val cellVendor = formatCellVendor(sysfs["xm_fg_cell_vendor"])
        val mfgDate = formatCompactDate(sysfs["xm_fg_mfg_date"])
        val firstUseDate = formatCompactDate(sysfs["xm_fg_first_use_date"])
        val lifeMaxTempC = sysfs["xm_fg_max_life_temp"]?.toDoubleOrNull()?.takeIf { it in 0.0..95.0 }
        val lifeMinTempC = sysfs["xm_fg_min_life_temp"]?.toDoubleOrNull()?.takeIf { it in -30.0..60.0 }

        val batteryHealth = BatteryHealthInfo(
            healthPct = rawSoh,
            usableHealthPct = sohNew,
            trueHealthPct = qmaxHealthPct,
            cycleCount = cycleCount,
            fullCapacityMah = fullCapMah,
            designCapacityMah = designCapMah,
            recordTime = capturedLabel,
            sourceLabel = if (hasXmPower) "内核实时节点 (xm_power / qcom-battery)" else "内核实时节点 (power_supply)",
            qmaxMah = qmaxMah,
            cellVendor = cellVendor,
            manufactureDate = mfgDate,
            firstUsageDate = firstUseDate,
            lifeMaxTempC = lifeMaxTempC,
            lifeMinTempC = lifeMinTempC
        )

        // 总线输入 VBUS / IBUS / W
        val cpVbusMv = sysfs["xm_cp_vbus"]?.toDoubleOrNull()?.takeIf { it > 1000.0 }
        val cpVusbMv = sysfs["xm_cp_vusb"]?.toDoubleOrNull()?.takeIf { it > 1000.0 }
        val usbVbusV = sysfs["usb_voltage_now"]?.toDoubleOrNull()?.takeIf { it > 100_000.0 }?.let { it / 1_000_000.0 }
        val wlsOnline = sysfs["wls_online"] == "1"
        val wlsVoutV = if (wlsOnline) sysfs["wls_voltage_now"]?.toDoubleOrNull()?.takeIf { it > 100_000.0 }?.let { it / 1_000_000.0 } else null
        val vbusV = wlsVoutV ?: cpVbusMv?.let { it / 1000.0 } ?: usbVbusV ?: cpVusbMv?.let { it / 1000.0 }

        val cpIbusMa = sysfs["xm_cp_ibus"]?.toDoubleOrNull()?.takeIf { it > 50.0 }
        val usbIbusMa = sysfs["usb_current_now"]?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let {
            if (it > 20_000.0) it / 1000.0 else it
        }
        val wlsIoutMa = if (wlsOnline) sysfs["wls_current_now"]?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let {
            if (it > 20_000.0) it / 1000.0 else it
        } else null
        val ibusMa = wlsIoutMa ?: cpIbusMa ?: usbIbusMa
        val inputPowerW = if (vbusV != null && ibusMa != null && vbusV > 0.5 && ibusMa > 10.0) {
            vbusV * ibusMa / 1000.0
        } else null

        val realTypeRaw = sysfs["qcom_real_type"].orEmpty()
            .ifBlank { sysfs["qcom_usb_real_type"].orEmpty() }
            .ifBlank { sysfs["xm_real_type"].orEmpty() }
            .ifBlank { sysfs["usb_type"].orEmpty() }
        val qcType = sysfs["xm_qc_type"]?.toIntOrNull()
            ?: sysfs["qcom_qc_type"]?.toIntOrNull()
            ?: sysfs["xm_chg_qc_type"]?.toIntOrNull()
        val powerMaxW = (sysfs["xm_power_max"]?.toDoubleOrNull()?.takeIf { it > 0.0 }
            ?: sysfs["qcom_power_max"]?.toDoubleOrNull()?.takeIf { it > 0.0 }
            ?: sysfs["xm_chg_power_max"]?.toDoubleOrNull()?.takeIf { it > 0.0 })
        val pdVerified = sysfs["qcom_pd_verifed"] == "1"
        val apdoMaxW = sysfs["xm_apdo_max"]?.toDoubleOrNull()?.takeIf { it > 0.0 }
        val wirelessType = sysfs["qcom_wireless_type"]
        val battChargeType = sysfs["batt_charge_type"]

        val isDischargingNow = statusRaw?.equals("Discharging", ignoreCase = true) == true
        val fastChargeActive = when {
            isDischargingNow -> false
            qcType != null && qcType >= 1 -> true
            pdVerified -> true
            battChargeType.equals("Fast", ignoreCase = true) -> true
            realTypeRaw.contains("PD", true) || realTypeRaw.contains("PPS", true) ||
                realTypeRaw.contains("HVDCP", true) || realTypeRaw.contains("UFCS", true) -> true
            else -> false
        }

        val protocolName = buildXiaomiProtocolName(
            realTypeRaw = realTypeRaw,
            usbTypeFallback = sysfs["usb_type"],
            qcType = qcType,
            pdVerified = pdVerified,
            wlsOnline = wlsOnline,
            wirelessType = wirelessType,
            statusRaw = statusRaw,
            powerMaxW = powerMaxW ?: apdoMaxW,
            inputPowerW = inputPowerW,
            vbusV = vbusV
        )
        val voterNote = buildXiaomiChargeNote(
            smartNight = sysfs["xm_smart_night"],
            smartChg = sysfs["xm_smart_chg"],
            battSafeLvl = sysfs["xm_batt_safe_lvl"],
            wiredThermalLimit = sysfs["xm_wired_ctrl_limit"],
            wirelessThermalLimit = sysfs["xm_wireless_ctrl_limit"],
            chargeControlLimit = sysfs["batt_charge_control_limit"]
        )
        val usbMaxV = sysfs["usb_voltage_max"]?.toDoubleOrNull()?.takeIf { it > 100_000.0 }?.let { it / 1_000_000.0 }
        val usbMaxA = sysfs["usb_current_max"]?.toDoubleOrNull()?.takeIf { it > 100_000.0 }?.let { it / 1_000_000.0 }
        val usbSpecCapW = if (usbMaxV != null && usbMaxA != null) usbMaxV * usbMaxA else null

        // 若今天最后一个温度点距当前已超 60 秒，把此刻内核实时温度也追加到采样表末尾
        if (battTempC != null) {
            val lastSampleTs = tempSamples.lastOrNull()?.timestampMs ?: 0L
            if (nowMs - lastSampleTs > 60_000L) {
                tempSamples.add(
                    TemperatureSample(
                        timestampMs = nowMs,
                        timeLabel = capturedLabel.takeLast(8),
                        fullTimeLabel = capturedLabel,
                        batteryTempC = battTempC,
                        shellTempC = shellTempC,
                        boardTempC = boardTempC,
                        apTempC = null,
                        isCharging = !isDischargingNow,
                        soc = capNow,
                        foregroundPackage = context.packageName,
                        foregroundAppName = "设备洞察（当前实时）"
                    )
                )
            }
        }

        // ===== ① 今日概览与应用耗电明细 =====
        val todayAcc = dailyFromHistory[todayIso] ?: DailyAcc(todayIso)
        val drainHrs = todayAcc.drainMs / 3_600_000.0
        val onHrs = todayAcc.screenOnMs / 3_600_000.0
        val offHrs = todayAcc.screenOffMs / 3_600_000.0

        val appUsages = appAccMap.values
            .filter { it.fgMs >= 5_000L || it.drainPct > 0 }
            .map { acc ->
                val hrs = acc.fgMs / 3_600_000.0
                val avgMa = if (hrs > 0.0) acc.mah / hrs else 0.0
                val rate = if (hrs > 0.0) acc.drainPct / hrs else 0.0
                AppPowerUsage(
                    packageName = acc.pkg,
                    appName = resolveAppName(acc.pkg),
                    foregroundDurationMs = acc.fgMs,
                    drainPct = acc.drainPct,
                    drainRatePctPerHour = rate,
                    avgCurrentMa = avgMa,
                    avgBrightnessNit = null, // HyperOS 系统日志不按应用记录连续 nit，严格遵循不编造原则
                    gasGaugeMah = acc.mah,
                    recordCount = acc.count
                )
            }
            .sortedWith(
                compareByDescending<AppPowerUsage> { it.drainPct }
                    .thenByDescending { it.gasGaugeMah }
                    .thenByDescending { it.foregroundDurationMs }
            )

        val currentHour = nowDt.hour
        val endStr = dataRangeEnd
        val hourlyItems = hourAccs
            .filter { it.hour <= currentHour || it.hasRecords }
            .map { ha ->
                val endLabel = if (ha.hour == currentHour && endStr != null && endStr.length >= 16) {
                    endStr.substring(11, 16)
                } else {
                    String.format(Locale.US, "%02d:00", (ha.hour + 1) % 24)
                }
                HourlyPowerItem(
                    hour = ha.hour,
                    label = String.format(Locale.US, "%02d:00–%s", ha.hour, endLabel),
                    chargePct = ha.chargePct,
                    dischargePct = ha.dischargePct,
                    screenOnMs = ha.screenOnMs,
                    screenOffMs = ha.screenOffMs,
                    chargeDurationMs = ha.chargeDurationMs,
                    statusText = inferHourStatus(ha),
                    hasRecords = ha.hasRecords
                )
            }

        // ===== ⑥ 充电时段明细 =====
        val chargingSessions = rawSessions.mapIndexed { idx, s ->
            val isLatestLive = idx == rawSessions.lastIndex && !isDischargingNow
            ChargingSession(
                startTime = s.startLabel,
                endTime = s.endLabel,
                durationMs = max(0L, s.endTs - s.startTs),
                startSoc = s.startSoc,
                endSoc = s.endSoc,
                chargedPct = max(0, s.endSoc - s.startSoc),
                peakVoltageMv = s.peakVoltageMv.takeIf { it > 0 },
                peakVbusMv = if (isLatestLive) vbusV?.let { (it * 1000).toInt() } else null,
                peakIbusMa = if (isLatestLive) ibusMa?.toInt() else null,
                peakPowerW = if (isLatestLive) inputPowerW else null,
                adapterTypeLabel = if (isLatestLive && !protocolName.isNullOrBlank()) {
                    protocolName.substringBefore(" · ")
                } else {
                    mapPlugType(s.plugType)
                }
            )
        }

        val chargingDetail = ChargingDetail(
            todayTotalChargePct = todayAcc.chargePct,
            currentSoc = capNow,
            currentStatus = translateBatteryStatus(statusRaw),
            currentVoltageV = currentVoltV,
            currentMa = currentMa,
            currentBatteryTempC = battTempC,
            currentBoardTempC = boardTempC,
            protocolName = protocolName,
            protocolRawCode = buildString {
                if (realTypeRaw.isNotBlank()) append(realTypeRaw)
                if (qcType != null) append(" / qc=$qcType")
                if (pdVerified) append(" / mi_pd_auth=1")
            }.ifBlank { null },
            fastChargeActive = fastChargeActive,
            adapterPowerW = powerMaxW ?: apdoMaxW,
            adapterPowerMaxW = usbSpecCapW,
            deviceMaxPowerW = null,
            cvTrickleActive = statusRaw?.equals("Full", true) == true ||
                (sysfs["xm_charging_stage"]?.toIntOrNull()?.let { it >= 3 } == true),
            usbType = mapXiaomiUsbType(realTypeRaw, sysfs["usb_type"], wlsOnline, wirelessType),
            vbusV = vbusV,
            ibusMa = ibusMa,
            inputPowerW = inputPowerW,
            supportedProtocolsSummary = if (hasXmPower) "小米澎湃闪充 (Mi PPS) · USB PD/PPS · QC · UFCS" else null,
            chargeVoterNote = voterNote,
            socDecimalPct = socDecimalPct,
            sessions = chargingSessions
        )

        // ===== ④ 流量汇总（今日按 UID 前/后台，自动穿透 tun0 还原真实应用并剥离代理） =====
        val trafficSummary = netstatsParser.buildSummary("Android netstats (tun0 穿透)")

        // ===== ⑦ 温度统计区间 =====
        fun calcStats(values: List<Double>): TempRangeStats {
            if (values.isEmpty()) return TempRangeStats(null, null, null, 0)
            return TempRangeStats(
                minC = values.minOrNull(),
                maxC = values.maxOrNull(),
                avgC = values.average(),
                count = values.size
            )
        }
        val chgTemps = tempSamples.filter { it.isCharging }
        val disTemps = tempSamples.filter { !it.isCharging }
        val temperatureSummary = TemperatureSummary(
            chargeBatteryRange = calcStats(chgTemps.mapNotNull { it.batteryTempC }),
            dischargeBatteryRange = calcStats(disTemps.mapNotNull { it.batteryTempC }),
            chargeShellRange = calcStats(chgTemps.mapNotNull { it.shellTempC }),
            dischargeShellRange = calcStats(disTemps.mapNotNull { it.shellTempC }),
            chargeBoardRange = calcStats(chgTemps.mapNotNull { it.boardTempC }),
            dischargeBoardRange = calcStats(disTemps.mapNotNull { it.boardTempC }),
            samples = tempSamples
        )

        // ===== ③ 近 7 天 / 30 天历史每日趋势（合并 bs_daily + bs_history） =====
        val mergedDaily = LinkedHashMap<String, DailyTrendRecord>()
        for ((dStr, acc) in dailyFromDailyDump) {
            if (dStr == todayIso || !acc.hasData || acc.drainMs <= 0L) continue
            val dHrs = acc.drainMs / 3_600_000.0
            mergedDaily[dStr] = DailyTrendRecord(
                dateStr = dStr,
                totalDrainPct = acc.drainPct,
                totalChargePct = acc.chargePct,
                drainDurationMs = acc.drainMs,
                drainRatePctPerHour = if (dHrs > 0.0) acc.drainPct / dHrs else 0.0,
                screenOnDurationMs = acc.screenOnMs,
                screenOnDrainPct = acc.screenOnDrainPct,
                screenOffDurationMs = acc.screenOffMs,
                screenOffDrainPct = acc.screenOffDrainPct,
                source = "bs_daily"
            )
        }
        for ((dStr, acc) in dailyFromHistory) {
            if (dStr == todayIso || !acc.hasData || acc.drainMs <= 0L) continue
            val existing = mergedDaily[dStr]
            // 仅当 history 覆盖 >= 10 小时，或 daily 缺失该日时，以精确日历天 history 覆盖
            if (existing == null || acc.drainMs >= 10L * 3_600_000L) {
                val dHrs = acc.drainMs / 3_600_000.0
                mergedDaily[dStr] = DailyTrendRecord(
                    dateStr = dStr,
                    totalDrainPct = acc.drainPct,
                    totalChargePct = acc.chargePct,
                    drainDurationMs = acc.drainMs,
                    drainRatePctPerHour = if (dHrs > 0.0) acc.drainPct / dHrs else 0.0,
                    screenOnDurationMs = acc.screenOnMs,
                    screenOnDrainPct = acc.screenOnDrainPct,
                    screenOffDurationMs = acc.screenOffMs,
                    screenOffDrainPct = acc.screenOffDrainPct,
                    source = "bs_history"
                )
            }
        }

        val overview = DailyOverview(
            totalDrainPct = todayAcc.drainPct,
            totalChargePct = todayAcc.chargePct,
            drainDurationMs = todayAcc.drainMs,
            drainRatePctPerHour = if (drainHrs > 0.0) todayAcc.drainPct / drainHrs else 0.0,
            screenOnDurationMs = todayAcc.screenOnMs,
            screenOnDrainPct = todayAcc.screenOnDrainPct,
            screenOnDrainRatePctPerHour = if (onHrs > 0.0) todayAcc.screenOnDrainPct / onHrs else 0.0,
            screenOffDurationMs = todayAcc.screenOffMs,
            screenOffDrainPct = todayAcc.screenOffDrainPct,
            screenOffDrainRatePctPerHour = if (offHrs > 0.0) todayAcc.screenOffDrainPct / offHrs else 0.0,
            avgBrightnessNit = null,
            totalGasGaugeMah = totalGasGaugeMahToday
        )

        val standbySummary = StandbySummary(
            longStandbyCount = longStandbyCount,
            longStandbyDurationMs = longStandbyMs,
            shortStandbyCount = shortStandbyCount,
            shortStandbyDurationMs = shortStandbyMs,
            totalWakeupCount = totalWakeupsToday,
            topNetWakeups = emptyList()
        )

        val snapshot = PowerSnapshot(
            id = 0L,
            capturedAtMs = nowMs,
            dateStr = todayIso,
            capturedTimeLabel = capturedLabel,
            deviceModel = marketName,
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
            periodTrafficSummaries = netstatsParser.buildPeriodSummaries("Android netstats (tun0 穿透)")
        )

        if (!histEntered) warnings += "未读取到 batterystats 历史事件流"
        val combinedHist = mergedDaily.values.toList() + netstatsParser.buildHistoricalDailyTraffic()
        return Result.success(
            CollectionBundle(
                snapshot = snapshot,
                historicalDailyTrends = combinedHist.sortedBy { it.dateStr },
                warnings = warnings
            )
        )
    }

    private fun buildReadOnlyScript(todayStartEpochSec: Long): String = """
        echo "===SECTION:META==="
        echo "model=$(getprop ro.product.marketname)"
        echo "model_code=$(getprop ro.product.model)"
        echo "brand=$(getprop ro.product.brand)"
        echo "os_name=$(getprop ro.mi.os.version.name)"
        echo "rom=$(getprop ro.build.version.incremental)"
        echo "android_ver=$(getprop ro.build.version.release)"

        echo "===SECTION:SYSFS==="
        rnode() {
          if [ -r "${'$'}2" ]; then
            v=$(cat "${'$'}2" 2>/dev/null | tr '\n' ' ' | sed 's/  */ /g;s/^ //;s/ ${'$'}//')
            [ -n "${'$'}v" ] && echo "${'$'}1=${'$'}v"
          fi
        }
        rnode batt_capacity /sys/class/power_supply/battery/capacity
        rnode batt_status /sys/class/power_supply/battery/status
        rnode batt_voltage_now /sys/class/power_supply/battery/voltage_now
        rnode batt_current_now /sys/class/power_supply/battery/current_now
        rnode batt_temp /sys/class/power_supply/battery/temp
        rnode batt_cycle_count /sys/class/power_supply/battery/cycle_count
        rnode batt_charge_full /sys/class/power_supply/battery/charge_full
        rnode batt_charge_full_design /sys/class/power_supply/battery/charge_full_design
        rnode batt_charge_type /sys/class/power_supply/battery/charge_type
        rnode batt_charge_control_limit /sys/class/power_supply/battery/charge_control_limit

        rnode usb_type /sys/class/power_supply/usb/type
        rnode usb_online /sys/class/power_supply/usb/online
        rnode usb_voltage_now /sys/class/power_supply/usb/voltage_now
        rnode usb_current_now /sys/class/power_supply/usb/current_now
        rnode usb_voltage_max /sys/class/power_supply/usb/voltage_max
        rnode usb_current_max /sys/class/power_supply/usb/current_max

        rnode wls_online /sys/class/power_supply/wireless/online
        rnode wls_voltage_now /sys/class/power_supply/wireless/voltage_now
        rnode wls_current_now /sys/class/power_supply/wireless/current_now
        rnode wls_temp /sys/class/power_supply/wireless/temp

        rnode qcom_real_type /sys/class/qcom-battery/real_type
        rnode qcom_usb_real_type /sys/class/qcom-battery/usb_real_type
        rnode qcom_qc_type /sys/class/qcom-battery/quick_charge_type
        rnode qcom_power_max /sys/class/qcom-battery/power_max
        rnode qcom_pd_verifed /sys/class/qcom-battery/pd_verifed
        rnode qcom_soc_decimal /sys/class/qcom-battery/soc_decimal
        rnode qcom_soh /sys/class/qcom-battery/soh
        rnode qcom_wireless_type /sys/class/qcom-battery/wireless_type

        rnode xm_fg_soh /sys/class/xm_power/fg_master/soh
        rnode xm_fg_soh_new /sys/class/xm_power/fg_master/soh_new
        rnode xm_fg_cyclecount /sys/class/xm_power/fg_master/cyclecount
        rnode xm_fg_design_capacity /sys/class/xm_power/fg_master/design_capacity
        rnode xm_fg_qmax /sys/class/xm_power/fg_master/qmax
        rnode xm_fg_mfg_date /sys/class/xm_power/fg_master/manufacturing_date
        rnode xm_fg_first_use_date /sys/class/xm_power/fg_master/first_usage_date
        rnode xm_fg_cell_vendor /sys/class/xm_power/fg_master/cell_vendor
        rnode xm_fg_max_life_temp /sys/class/xm_power/fg_master/max_life_temp
        rnode xm_fg_min_life_temp /sys/class/xm_power/fg_master/min_life_temp
        rnode xm_fg_vbatt /sys/class/xm_power/fg_master/vbatt

        rnode xm_cp_vbus /sys/class/xm_power/cp_master/vbus
        rnode xm_cp_ibus /sys/class/xm_power/cp_master/ibus
        rnode xm_cp_vusb /sys/class/xm_power/cp_master/vusb
        rnode xm_apdo_max /sys/class/xm_power/typec/apdo_max

        rnode xm_real_type /sys/class/xm_power/charger/charger_common/real_type
        rnode xm_qc_type /sys/class/xm_power/charger/charger_common/quick_charge_type
        rnode xm_power_max /sys/class/xm_power/charger/charger_common/power_max
        rnode xm_chg_qc_type /sys/class/xm_power/charger/quick_charge/quick_charge_type
        rnode xm_chg_power_max /sys/class/xm_power/charger/quick_charge/power_max
        rnode xm_charging_stage /sys/class/xm_power/charger/quick_charge/charging_stage
        rnode xm_board_temp /sys/class/xm_power/charger/smart_charge/board_temp
        rnode xm_smart_chg /sys/class/xm_power/charger/smart_charge/smart_chg
        rnode xm_smart_night /sys/class/xm_power/charger/smart_charge/smart_night
        rnode xm_batt_safe_lvl /sys/class/xm_power/charger/smart_charge/batt_safe_lvl
        rnode xm_wired_ctrl_limit /sys/class/xm_power/charger/charger_thermal/wired_ctrl_limit
        rnode xm_wireless_ctrl_limit /sys/class/xm_power/charger/charger_thermal/wireless_ctrl_limit

        for z in /sys/class/thermal/thermal_zone*; do
          t=$(cat "${'$'}z/type" 2>/dev/null)
          case "${'$'}t" in
            quiet_therm|xo-therm|board*) rnode therm_board "${'$'}z/temp" ;;
            *skin*|*shell*) rnode therm_shell "${'$'}z/temp" ;;
          esac
        done

        echo "===SECTION:BS_HISTORY==="
        dumpsys batterystats --history 2>/dev/null

        echo "===SECTION:BS_DAILY==="
        dumpsys batterystats --daily 2>/dev/null

        echo "===SECTION:VPN_OWNER==="
        ${NetstatsTrafficParser.buildShellVpnOwnerSnippet()}

        echo "===SECTION:NETSTATS==="
        ${NetstatsTrafficParser.buildShellNetstatsSnippet(todayStartEpochSec)}
    """.trimIndent()

    private fun buildXiaomiProtocolName(
        realTypeRaw: String,
        usbTypeFallback: String?,
        qcType: Int?,
        pdVerified: Boolean,
        wlsOnline: Boolean,
        wirelessType: String?,
        statusRaw: String?,
        powerMaxW: Double?,
        inputPowerW: Double?,
        vbusV: Double?
    ): String {
        val isDischarging = statusRaw?.equals("Discharging", true) == true
        val isFull = statusRaw?.equals("Full", true) == true
        if (isDischarging) return "未接入电源（放电中）"

        val powerTag = when {
            powerMaxW != null && powerMaxW > 0.0 -> " · 握手 ${powerMaxW.toInt()}W"
            inputPowerW != null && inputPowerW >= 0.5 -> String.format(Locale.US, " · 输入 %.1fW", inputPowerW)
            else -> ""
        }
        val stateSuffix = if (isFull) "（已充满/保持电量）" else ""

        if (wlsOnline) {
            val wBase = when (wirelessType?.trim()?.uppercase(Locale.US)) {
                "BPP" -> "Qi BPP 标准无线充电"
                "EPP" -> "Qi EPP 无线快充"
                "AUTH", "XIAOMI", "MIPP", "MPP" -> "小米私有无线闪充 (Xiaomi HyperCharge WLS)"
                else -> if ((qcType ?: 0) >= 2) "小米私有无线闪充" else "无线充电 (${wirelessType ?: "Qi"})"
            }
            return "$wBase$powerTag$stateSuffix"
        }

        val norm = realTypeRaw.trim().uppercase(Locale.US)
        val vStr = vbusV?.let { String.format(Locale.US, "%.1fV", it) } ?: "5V"
        val base = when {
            norm == "UFCS" -> "UFCS 融合快充协议"
            norm.contains("PPS") || (pdVerified && norm.contains("PD")) -> {
                if (pdVerified) {
                    val tier = when (qcType) {
                        4 -> "澎湃秒充 Pro"
                        3 -> "澎湃秒充"
                        2 -> "Turbo 闪充"
                        else -> "澎湃私有闪充"
                    }
                    "小米$tier (Xiaomi HyperCharge / Mi PPS)"
                } else {
                    "USB PD 3.0 PPS 可编程快充"
                }
            }
            norm == "PD" || norm == "USB_PD" -> {
                val tier = if ((qcType ?: 0) >= 2) "快充" else "供电"
                "USB Power Delivery $tier (USB PD / $vStr)"
            }
            norm == "USB_HVDCP_3P5" || norm == "HVDCP_3P5" -> "Qualcomm Quick Charge 3+ 快充 (QC3+)"
            norm == "USB_HVDCP_3" || norm == "HVDCP_3" -> "Qualcomm Quick Charge 3.0 快充 (QC3.0)"
            norm.contains("HVDCP") || norm.contains("QC") -> "Qualcomm Quick Charge 2.0 高压快充 (QC2.0)"
            norm == "USB_DCP" || norm == "DCP" -> "USB BC1.2 DCP 常规有线充电器 ($vStr)"
            norm == "USB_CDP" || norm == "CDP" -> "USB BC1.2 CDP 增强充电口 ($vStr)"
            norm == "USB" || norm == "USB_SDP" || norm == "SDP" -> "USB BC1.2 SDP 标准数据口充电 ($vStr 电脑/USB口)"
            norm == "USB_FLOAT" || norm == "FLOAT" -> "常规浮空口有线充电 (Float $vStr)"
            norm.isNotBlank() && norm != "UNKNOWN" && norm != "NONE" -> "有线充电 ($realTypeRaw / $vStr)"
            !usbTypeFallback.isNullOrBlank() && !usbTypeFallback.equals("Unknown", true) -> "有线充电 ($usbTypeFallback / $vStr)"
            else -> "电源已接入（常规供电 / $vStr）"
        }
        return "$base$powerTag$stateSuffix"
    }

    private fun mapXiaomiUsbType(
        realTypeRaw: String,
        usbTypeFallback: String?,
        wlsOnline: Boolean,
        wirelessType: String?
    ): String? {
        if (wlsOnline) return "无线充电底座 (${wirelessType ?: "Qi"})"
        val norm = realTypeRaw.trim().uppercase(Locale.US)
        return when {
            norm == "PD" || norm == "USB_PD" -> "USB Type-C PD"
            norm.contains("PPS") -> "USB Type-C PD PPS"
            norm == "UFCS" -> "UFCS 融合快充适配器"
            norm.contains("HVDCP") -> "高通 QC 快充适配器"
            norm == "USB" || norm == "USB_SDP" -> "USB SDP（电脑/标准数据口）"
            norm == "USB_CDP" -> "USB CDP（数据+充电下行口）"
            norm == "USB_DCP" -> "DCP（标准有线充电器）"
            norm == "USB_FLOAT" -> "Float（非标准浮空充电口）"
            norm.isNotBlank() && norm != "UNKNOWN" -> realTypeRaw
            !usbTypeFallback.isNullOrBlank() && !usbTypeFallback.equals("Unknown", true) -> usbTypeFallback
            else -> null
        }
    }

    private fun buildXiaomiChargeNote(
        smartNight: String?,
        smartChg: String?,
        battSafeLvl: String?,
        wiredThermalLimit: String?,
        wirelessThermalLimit: String?,
        chargeControlLimit: String?
    ): String? {
        val tags = mutableListOf<String>()
        if (smartNight != null && smartNight != "0") tags += "夜间智能充电保护激活"
        val safeVal = battSafeLvl?.toIntOrNull() ?: 0
        if (safeVal > 0) tags += "电池充电上限保护 (级别 $safeVal)"
        val thermW = wiredThermalLimit?.toIntOrNull() ?: 0
        val thermWl = wirelessThermalLimit?.toIntOrNull() ?: 0
        val ctrl = chargeControlLimit?.toIntOrNull() ?: 0
        if (thermW > 0 || thermWl > 0 || ctrl > 0) tags += "温控限流调节中"
        if (tags.isEmpty() && smartChg != null && smartChg != "0") {
            tags += "小米智能充电策略运行中 (flag=$smartChg)"
        }
        return tags.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun formatCellVendor(raw: String?): String? {
        val v = raw?.trim().orEmpty()
        if (v.isBlank() || v == "0" || v.equals("unknown", true)) return null
        return when (v.lowercase(Locale.US)) {
            "atl" -> "ATL (新能源科技)"
            "cosmx", "coslight" -> "CosMX (珠海冠宇)"
            "byd" -> "BYD (比亚迪)"
            "sunwoda", "swd" -> "欣旺达 (Sunwoda)"
            "lwn" -> "锂威 (LWN)"
            "desay", "dsy" -> "德赛 (Desay)"
            "nv", "nvt" -> "新能源 / NVT"
            else -> v.uppercase(Locale.US)
        }
    }

    private fun formatCompactDate(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.length == 8 && s.all { it.isDigit() }) {
            return "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}"
        }
        return s.takeIf { it.isNotBlank() && it != "0" }
    }

    private fun translateBatteryStatus(raw: String?): String? = when (raw?.trim()?.lowercase(Locale.US)) {
        "charging" -> "充电中"
        "discharging" -> "放电中"
        "full" -> "已充满（接通电源）"
        "not charging" -> "未充电"
        null, "" -> null
        else -> raw
    }

    private fun mapPlugType(plug: String): String = when (plug.lowercase(Locale.US)) {
        "ac" -> "交流电源 / 快充适配器"
        "usb" -> "USB 数据口充电"
        "wireless" -> "无线充电"
        else -> "有线供电"
    }

    private fun inferHourStatus(ha: HourAcc): String {
        if (!ha.hasRecords) return "该时段暂无记录"
        val screenOnMin = ha.screenOnMs / 60_000.0
        val chargeMin = ha.chargeDurationMs / 60_000.0
        return when {
            ha.chargePct > 0 && screenOnMin >= 10.0 -> "边充边用"
            ha.chargePct > 0 || chargeMin >= 5.0 -> "充电中"
            screenOnMin < 1.0 && ha.screenOffMs > 0L -> "灭屏待机"
            ha.dischargePct >= 8 -> "高耗电亮屏"
            screenOnMin >= 25.0 -> "亮屏使用"
            screenOnMin > 0.0 && ha.screenOffMs > 0L -> "亮灭混合"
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

    private fun parseAndroidDurationMs(token: String): Long {
        var totalMs = 0L
        var i = 0
        val n = token.length
        while (i < n) {
            val start = i
            while (i < n && token[i].isDigit()) i++
            if (i == start) {
                i++
                continue
            }
            val num = token.substring(start, i).toLongOrNull() ?: 0L
            if (i < n) {
                when {
                    token[i] == 'm' && i + 1 < n && token[i + 1] == 's' -> {
                        totalMs += num
                        i += 2
                    }
                    token[i] == 's' -> {
                        totalMs += num * 1_000L
                        i++
                    }
                    token[i] == 'm' -> {
                        totalMs += num * 60_000L
                        i++
                    }
                    token[i] == 'h' -> {
                        totalMs += num * 3_600_000L
                        i++
                    }
                    token[i] == 'd' -> {
                        totalMs += num * 86_400_000L
                        i++
                    }
                    else -> i++
                }
            }
        }
        return totalMs
    }

    companion object {
        private val RX_HIST_LINE = Regex("""^\s+(\d{2}-\d{2})\s+(\d{2}:\d{2}:\d{2}\.\d{3})\s+(\d{3})(.*)$""")
        private val RX_TIME_YEAR = Regex("""TIME:\s+(\d{4})-(\d{2})-(\d{2})-""")
        private val RX_TOP = Regex("([+-]?)top=([^:\\s]+):\"([^\"]+)\"")
        private val RX_TEMP = Regex("""\btemp=(\d+)""")
        private val RX_VOLT = Regex("""\bvolt=(\d+)""")
        private val RX_CHARGE = Regex("""\bcharge=(\d+)""")
        private val RX_STATUS = Regex("""\bstatus=(\w+)""")
        private val RX_PLUG = Regex("""\bplug=(\w+)""")
        private val RX_DAILY_HDR = Regex("""Daily from (\d{4}-\d{2}-\d{2})-\d{2}-\d{2}-\d{2} to (\d{4}-\d{2}-\d{2})-""")
        private val RX_STEP = Regex("""#\d+:\s+\+([^\s]+)\s+to\s+\d+\s+\(([^)]+)\)""")
    }
}
