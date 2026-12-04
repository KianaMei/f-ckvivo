package dev.ganvivo.powerinsight.data

import org.json.JSONArray
import org.json.JSONObject

data class PowerSnapshot(
    val id: Long = 0L,
    val capturedAtMs: Long,
    val dateStr: String,               // yyyy-MM-dd
    val capturedTimeLabel: String,     // yyyy-MM-dd HH:mm:ss
    val deviceModel: String,
    val romVersion: String,
    val dataRangeStart: String?,
    val dataRangeEnd: String?,
    val note: String = "",
    val overview: DailyOverview,
    val appUsages: List<AppPowerUsage>,
    val hourlyItems: List<HourlyPowerItem>,
    val trafficSummary: TrafficSummary,
    val batteryHealth: BatteryHealthInfo,
    val chargingDetail: ChargingDetail,
    val temperatureSummary: TemperatureSummary,
    val standbySummary: StandbySummary,
    val hardwareBlackbox: HardwareBlackboxInfo? = null,
    val pieChargeCurve: List<ChargeCurvePoint> = emptyList(),
    val periodTrafficSummaries: Map<String, TrafficSummary> = emptyMap()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("capturedAtMs", capturedAtMs)
        put("dateStr", dateStr)
        put("capturedTimeLabel", capturedTimeLabel)
        put("deviceModel", deviceModel)
        put("romVersion", romVersion)
        putOpt("dataRangeStart", dataRangeStart)
        putOpt("dataRangeEnd", dataRangeEnd)
        put("note", note)
        put("overview", overview.toJson())
        put("appUsages", JSONArray().apply { appUsages.forEach { put(it.toJson()) } })
        put("hourlyItems", JSONArray().apply { hourlyItems.forEach { put(it.toJson()) } })
        put("trafficSummary", trafficSummary.toJson())
        put("batteryHealth", batteryHealth.toJson())
        put("chargingDetail", chargingDetail.toJson())
        put("temperatureSummary", temperatureSummary.toJson())
        put("standbySummary", standbySummary.toJson())
        hardwareBlackbox?.let { put("hardwareBlackbox", it.toJson()) }
        if (pieChargeCurve.isNotEmpty()) {
            put("pieChargeCurve", JSONArray().apply { pieChargeCurve.forEach { put(it.toJson()) } })
        }
        if (periodTrafficSummaries.isNotEmpty()) {
            val mapObj = JSONObject()
            for ((k, v) in periodTrafficSummaries) {
                mapObj.put(k, v.toJson())
            }
            put("periodTrafficSummaries", mapObj)
        }
    }

    companion object {
        fun fromJson(o: JSONObject): PowerSnapshot {
            val periodTraffic = LinkedHashMap<String, TrafficSummary>()
            o.optJSONObject("periodTrafficSummaries")?.let { m ->
                val it = m.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    m.optJSONObject(k)?.let { v -> periodTraffic[k] = TrafficSummary.fromJson(v) }
                }
            }
            return PowerSnapshot(
                id = o.optLong("id", 0L),
                capturedAtMs = o.optLong("capturedAtMs", 0L),
                dateStr = o.optString("dateStr", ""),
                capturedTimeLabel = o.optString("capturedTimeLabel", ""),
                deviceModel = o.optString("deviceModel", ""),
                romVersion = o.optString("romVersion", ""),
                dataRangeStart = o.optString("dataRangeStart").takeIf { it.isNotBlank() && it != "null" },
                dataRangeEnd = o.optString("dataRangeEnd").takeIf { it.isNotBlank() && it != "null" },
                note = o.optString("note", ""),
                overview = DailyOverview.fromJson(o.optJSONObject("overview") ?: JSONObject()),
                appUsages = o.optJSONArray("appUsages").toList { AppPowerUsage.fromJson(it) },
                hourlyItems = o.optJSONArray("hourlyItems").toList { HourlyPowerItem.fromJson(it) },
                trafficSummary = TrafficSummary.fromJson(o.optJSONObject("trafficSummary") ?: JSONObject()),
                batteryHealth = BatteryHealthInfo.fromJson(o.optJSONObject("batteryHealth") ?: JSONObject()),
                chargingDetail = ChargingDetail.fromJson(o.optJSONObject("chargingDetail") ?: JSONObject()),
                temperatureSummary = TemperatureSummary.fromJson(o.optJSONObject("temperatureSummary") ?: JSONObject()),
                standbySummary = StandbySummary.fromJson(o.optJSONObject("standbySummary") ?: JSONObject()),
                hardwareBlackbox = o.optJSONObject("hardwareBlackbox")?.let { HardwareBlackboxInfo.fromJson(it) },
                pieChargeCurve = o.optJSONArray("pieChargeCurve").toList { ChargeCurvePoint.fromJson(it) },
                periodTrafficSummaries = periodTraffic
            )
        }
    }
}

data class DailyOverview(
    val totalDrainPct: Int,
    val totalChargePct: Int,
    val drainDurationMs: Long,
    val drainRatePctPerHour: Double,
    val screenOnDurationMs: Long,
    val screenOnDrainPct: Int,
    val screenOnDrainRatePctPerHour: Double,
    val screenOffDurationMs: Long,
    val screenOffDrainPct: Int,
    val screenOffDrainRatePctPerHour: Double,
    val avgBrightnessNit: Double?,
    val totalGasGaugeMah: Double
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("totalDrainPct", totalDrainPct)
        put("totalChargePct", totalChargePct)
        put("drainDurationMs", drainDurationMs)
        put("drainRatePctPerHour", drainRatePctPerHour)
        put("screenOnDurationMs", screenOnDurationMs)
        put("screenOnDrainPct", screenOnDrainPct)
        put("screenOnDrainRatePctPerHour", screenOnDrainRatePctPerHour)
        put("screenOffDurationMs", screenOffDurationMs)
        put("screenOffDrainPct", screenOffDrainPct)
        put("screenOffDrainRatePctPerHour", screenOffDrainRatePctPerHour)
        putOpt("avgBrightnessNit", avgBrightnessNit)
        put("totalGasGaugeMah", totalGasGaugeMah)
    }

    companion object {
        fun fromJson(o: JSONObject): DailyOverview = DailyOverview(
            totalDrainPct = o.optInt("totalDrainPct"),
            totalChargePct = o.optInt("totalChargePct"),
            drainDurationMs = o.optLong("drainDurationMs"),
            drainRatePctPerHour = o.optDouble("drainRatePctPerHour", 0.0),
            screenOnDurationMs = o.optLong("screenOnDurationMs"),
            screenOnDrainPct = o.optInt("screenOnDrainPct"),
            screenOnDrainRatePctPerHour = o.optDouble("screenOnDrainRatePctPerHour", 0.0),
            screenOffDurationMs = o.optLong("screenOffDurationMs"),
            screenOffDrainPct = o.optInt("screenOffDrainPct"),
            screenOffDrainRatePctPerHour = o.optDouble("screenOffDrainRatePctPerHour", 0.0),
            avgBrightnessNit = o.optNullableDouble("avgBrightnessNit"),
            totalGasGaugeMah = o.optDouble("totalGasGaugeMah", 0.0)
        )
    }
}

data class AppPowerUsage(
    val packageName: String,
    val appName: String,
    val foregroundDurationMs: Long,
    val drainPct: Int,
    val drainRatePctPerHour: Double,
    val avgCurrentMa: Double,
    val avgBrightnessNit: Double?,
    val gasGaugeMah: Double,
    val recordCount: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("appName", appName)
        put("foregroundDurationMs", foregroundDurationMs)
        put("drainPct", drainPct)
        put("drainRatePctPerHour", drainRatePctPerHour)
        put("avgCurrentMa", avgCurrentMa)
        putOpt("avgBrightnessNit", avgBrightnessNit)
        put("gasGaugeMah", gasGaugeMah)
        put("recordCount", recordCount)
    }

    companion object {
        fun fromJson(o: JSONObject): AppPowerUsage = AppPowerUsage(
            packageName = o.optString("packageName"),
            appName = o.optString("appName"),
            foregroundDurationMs = o.optLong("foregroundDurationMs"),
            drainPct = o.optInt("drainPct"),
            drainRatePctPerHour = o.optDouble("drainRatePctPerHour", 0.0),
            avgCurrentMa = o.optDouble("avgCurrentMa", 0.0),
            avgBrightnessNit = o.optNullableDouble("avgBrightnessNit"),
            gasGaugeMah = o.optDouble("gasGaugeMah", 0.0),
            recordCount = o.optInt("recordCount")
        )
    }
}

data class HourlyPowerItem(
    val hour: Int,                  // 0..23
    val label: String,              // 08:00–09:00
    val chargePct: Int,
    val dischargePct: Int,
    val screenOnMs: Long,
    val screenOffMs: Long,
    val chargeDurationMs: Long,
    val statusText: String,
    val hasRecords: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("hour", hour)
        put("label", label)
        put("chargePct", chargePct)
        put("dischargePct", dischargePct)
        put("screenOnMs", screenOnMs)
        put("screenOffMs", screenOffMs)
        put("chargeDurationMs", chargeDurationMs)
        put("statusText", statusText)
        put("hasRecords", hasRecords)
    }

    companion object {
        fun fromJson(o: JSONObject): HourlyPowerItem = HourlyPowerItem(
            hour = o.optInt("hour"),
            label = o.optString("label"),
            chargePct = o.optInt("chargePct"),
            dischargePct = o.optInt("dischargePct"),
            screenOnMs = o.optLong("screenOnMs"),
            screenOffMs = o.optLong("screenOffMs"),
            chargeDurationMs = o.optLong("chargeDurationMs"),
            statusText = o.optString("statusText"),
            hasRecords = o.optBoolean("hasRecords", true)
        )
    }
}

data class DailyTrendRecord(
    val dateStr: String,           // yyyy-MM-dd
    val totalDrainPct: Int = 0,
    val totalChargePct: Int = 0,
    val drainDurationMs: Long = 0L,
    val drainRatePctPerHour: Double = 0.0,
    val screenOnDurationMs: Long = 0L,
    val screenOnDrainPct: Int = 0,
    val screenOffDurationMs: Long = 0L,
    val screenOffDrainPct: Int = 0,
    val source: String = "",       // "pie_db" | "pie_bin" | "bs_history" | "bs_daily" | "netstats"
    // 充电扩展（日/周/月/年统计）
    val chargeSessionCount: Int = 0,
    val chargeDurationMs: Long = 0L,
    // 真实流量扩展（剥离代理后，日/周/月/年统计；分通道前后台 + 代理隧道归因）
    val trafficTotalBytes: Long = 0L,
    val trafficWifiBytes: Long = 0L,
    val trafficMobileBytes: Long = 0L,
    val trafficFgBytes: Long = 0L,
    val trafficBgBytes: Long = 0L,
    val trafficWifiFgBytes: Long = 0L,
    val trafficWifiBgBytes: Long = 0L,
    val trafficMobileFgBytes: Long = 0L,
    val trafficMobileBgBytes: Long = 0L,
    val trafficVpnWifiBytes: Long = 0L,
    val trafficVpnMobileBytes: Long = 0L,
    val trafficProxyRecoveredBytes: Long = 0L,
    // 温度扩展（日/周/月/年统计）
    val chargeTempMinC: Double? = null,
    val chargeTempMaxC: Double? = null,
    val chargeTempAvgC: Double? = null,
    val dischargeTempMinC: Double? = null,
    val dischargeTempMaxC: Double? = null,
    val dischargeTempAvgC: Double? = null,
    val tempSampleCount: Int = 0,
    val hotSampleCount: Int = 0    // ≥38℃ 采样次数
)

fun PowerSnapshot.toDailyTrendRecord(source: String = "live"): DailyTrendRecord {
    val realApps = trafficSummary.apps.filter { !it.isProxyApp }
    val trBase = if (realApps.isNotEmpty()) realApps else trafficSummary.apps
    val trWifiFg = trBase.sumOf { it.wifiFgBytes }
    val trWifiBg = trBase.sumOf { it.wifiBgBytes }
    val trMobFg = trBase.sumOf { it.mobileFgBytes }
    val trMobBg = trBase.sumOf { it.mobileBgBytes }
    val trWifi = trWifiFg + trWifiBg
    val trMob = trMobFg + trMobBg
    val trFg = trWifiFg + trMobFg
    val trBg = trWifiBg + trMobBg
    val trVpnWifi = trBase.sumOf { it.vpnWifiBytes }
    val trVpnMob = trBase.sumOf { it.vpnMobileBytes }
    val hotCnt = temperatureSummary.samples.count { (it.batteryTempC ?: 0.0) >= 38.0 }
    return DailyTrendRecord(
        dateStr = dateStr,
        totalDrainPct = overview.totalDrainPct,
        totalChargePct = chargingDetail.todayTotalChargePct,
        drainDurationMs = overview.drainDurationMs,
        drainRatePctPerHour = overview.drainRatePctPerHour,
        screenOnDurationMs = overview.screenOnDurationMs,
        screenOnDrainPct = overview.screenOnDrainPct,
        screenOffDurationMs = overview.screenOffDurationMs,
        screenOffDrainPct = overview.screenOffDrainPct,
        source = source,
        chargeSessionCount = chargingDetail.sessions.size,
        chargeDurationMs = chargingDetail.sessions.sumOf { it.durationMs },
        trafficTotalBytes = trWifi + trMob,
        trafficWifiBytes = trWifi,
        trafficMobileBytes = trMob,
        trafficFgBytes = trFg,
        trafficBgBytes = trBg,
        trafficWifiFgBytes = trWifiFg,
        trafficWifiBgBytes = trWifiBg,
        trafficMobileFgBytes = trMobFg,
        trafficMobileBgBytes = trMobBg,
        trafficVpnWifiBytes = trVpnWifi,
        trafficVpnMobileBytes = trVpnMob,
        trafficProxyRecoveredBytes = trafficSummary.proxyRecoveredBytes,
        chargeTempMinC = temperatureSummary.chargeBatteryRange.minC,
        chargeTempMaxC = temperatureSummary.chargeBatteryRange.maxC,
        chargeTempAvgC = temperatureSummary.chargeBatteryRange.avgC,
        dischargeTempMinC = temperatureSummary.dischargeBatteryRange.minC,
        dischargeTempMaxC = temperatureSummary.dischargeBatteryRange.maxC,
        dischargeTempAvgC = temperatureSummary.dischargeBatteryRange.avgC,
        tempSampleCount = temperatureSummary.samples.size,
        hotSampleCount = hotCnt
    )
}

data class TrafficSummary(
    val totalBytes: Long,
    val wifiTotalBytes: Long,
    val mobileTotalBytes: Long,
    val foregroundTotalBytes: Long,
    val backgroundTotalBytes: Long,
    val apps: List<AppTrafficItem>,
    val proxyRecoveredBytes: Long = 0L,
    val proxyResidualBytes: Long = 0L,
    val trafficSource: String = "",
    val proxyRecoveredWifiBytes: Long = 0L,
    val proxyRecoveredMobileBytes: Long = 0L,
    val coveredDays: Int = 1,
    val localHttpProxyNote: String = ""
) {
    val backgroundRatioPct: Double
        get() = if (totalBytes > 0L) backgroundTotalBytes * 100.0 / totalBytes else 0.0
    val vpnAttributedWifiBytes: Long
        get() = apps.filter { !it.isProxyApp }.sumOf { it.vpnWifiBytes }
    val vpnAttributedMobileBytes: Long
        get() = apps.filter { !it.isProxyApp }.sumOf { it.vpnMobileBytes }
    val vpnAttributedTotalBytes: Long
        get() = apps.filter { !it.isProxyApp }.sumOf { it.vpnTunnelBytes }

    fun toJson(): JSONObject = JSONObject().apply {
        put("totalBytes", totalBytes)
        put("wifiTotalBytes", wifiTotalBytes)
        put("mobileTotalBytes", mobileTotalBytes)
        put("foregroundTotalBytes", foregroundTotalBytes)
        put("backgroundTotalBytes", backgroundTotalBytes)
        put("apps", JSONArray().apply { apps.forEach { put(it.toJson()) } })
        put("proxyRecoveredBytes", proxyRecoveredBytes)
        put("proxyResidualBytes", proxyResidualBytes)
        put("trafficSource", trafficSource)
        put("proxyRecoveredWifiBytes", proxyRecoveredWifiBytes)
        put("proxyRecoveredMobileBytes", proxyRecoveredMobileBytes)
        put("coveredDays", coveredDays)
        if (localHttpProxyNote.isNotBlank()) put("localHttpProxyNote", localHttpProxyNote)
    }

    companion object {
        fun fromJson(o: JSONObject): TrafficSummary = TrafficSummary(
            totalBytes = o.optLong("totalBytes"),
            wifiTotalBytes = o.optLong("wifiTotalBytes"),
            mobileTotalBytes = o.optLong("mobileTotalBytes"),
            foregroundTotalBytes = o.optLong("foregroundTotalBytes"),
            backgroundTotalBytes = o.optLong("backgroundTotalBytes"),
            apps = o.optJSONArray("apps").toList { AppTrafficItem.fromJson(it) },
            proxyRecoveredBytes = o.optLong("proxyRecoveredBytes", 0L),
            proxyResidualBytes = o.optLong("proxyResidualBytes", 0L),
            trafficSource = o.optString("trafficSource", ""),
            proxyRecoveredWifiBytes = o.optLong("proxyRecoveredWifiBytes", 0L),
            proxyRecoveredMobileBytes = o.optLong("proxyRecoveredMobileBytes", 0L),
            coveredDays = o.optInt("coveredDays", 1).coerceAtLeast(1),
            localHttpProxyNote = o.optString("localHttpProxyNote", "")
        )
    }
}

data class AppTrafficItem(
    val packageName: String,
    val appName: String,
    val wifiFgBytes: Long,
    val wifiBgBytes: Long,
    val mobileFgBytes: Long,
    val mobileBgBytes: Long,
    val isProxyApp: Boolean = false,
    val vpnTunnelBytes: Long = 0L,
    val vpnWifiBytes: Long = 0L,
    val vpnMobileBytes: Long = 0L
) {
    val wifiTotalBytes: Long get() = wifiFgBytes + wifiBgBytes
    val mobileTotalBytes: Long get() = mobileFgBytes + mobileBgBytes
    val fgBytes: Long get() = wifiFgBytes + mobileFgBytes
    val bgBytes: Long get() = wifiBgBytes + mobileBgBytes
    val totalBytes: Long get() = fgBytes + bgBytes
    val bgRatioPct: Double get() = if (totalBytes > 0L) bgBytes * 100.0 / totalBytes else 0.0
    val wifiBgRatioPct: Double get() = if (wifiTotalBytes > 0L) wifiBgBytes * 100.0 / wifiTotalBytes else 0.0
    val mobileBgRatioPct: Double get() = if (mobileTotalBytes > 0L) mobileBgBytes * 100.0 / mobileTotalBytes else 0.0

    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("appName", appName)
        put("wifiFgBytes", wifiFgBytes)
        put("wifiBgBytes", wifiBgBytes)
        put("mobileFgBytes", mobileFgBytes)
        put("mobileBgBytes", mobileBgBytes)
        put("isProxyApp", isProxyApp)
        put("vpnTunnelBytes", vpnTunnelBytes)
        put("vpnWifiBytes", vpnWifiBytes)
        put("vpnMobileBytes", vpnMobileBytes)
    }

    companion object {
        fun fromJson(o: JSONObject): AppTrafficItem = AppTrafficItem(
            packageName = o.optString("packageName"),
            appName = o.optString("appName"),
            wifiFgBytes = o.optLong("wifiFgBytes"),
            wifiBgBytes = o.optLong("wifiBgBytes"),
            mobileFgBytes = o.optLong("mobileFgBytes"),
            mobileBgBytes = o.optLong("mobileBgBytes"),
            isProxyApp = o.optBoolean("isProxyApp", false),
            vpnTunnelBytes = o.optLong("vpnTunnelBytes", 0L),
            vpnWifiBytes = o.optLong("vpnWifiBytes", 0L),
            vpnMobileBytes = o.optLong("vpnMobileBytes", 0L)
        )
    }
}

data class BatteryHealthInfo(
    val healthPct: Double?,
    val usableHealthPct: Double?,
    val trueHealthPct: Double?,
    val cycleCount: Int?,
    val fullCapacityMah: Int?,
    val designCapacityMah: Int?,
    val recordTime: String?,
    val sourceLabel: String,
    val qmaxMah: Int? = null,
    val cellVendor: String? = null,
    val manufactureDate: String? = null,
    val firstUsageDate: String? = null,
    val lifeMaxTempC: Double? = null,
    val lifeMinTempC: Double? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        putOpt("healthPct", healthPct)
        putOpt("usableHealthPct", usableHealthPct)
        putOpt("trueHealthPct", trueHealthPct)
        putOpt("cycleCount", cycleCount)
        putOpt("fullCapacityMah", fullCapacityMah)
        putOpt("designCapacityMah", designCapacityMah)
        putOpt("recordTime", recordTime)
        put("sourceLabel", sourceLabel)
        putOpt("qmaxMah", qmaxMah)
        putOpt("cellVendor", cellVendor)
        putOpt("manufactureDate", manufactureDate)
        putOpt("firstUsageDate", firstUsageDate)
        putOpt("lifeMaxTempC", lifeMaxTempC)
        putOpt("lifeMinTempC", lifeMinTempC)
    }

    companion object {
        fun fromJson(o: JSONObject): BatteryHealthInfo = BatteryHealthInfo(
            healthPct = o.optNullableDouble("healthPct"),
            usableHealthPct = o.optNullableDouble("usableHealthPct"),
            trueHealthPct = o.optNullableDouble("trueHealthPct"),
            cycleCount = o.optNullableInt("cycleCount"),
            fullCapacityMah = o.optNullableInt("fullCapacityMah"),
            designCapacityMah = o.optNullableInt("designCapacityMah"),
            recordTime = o.optString("recordTime").takeIf { it.isNotBlank() && it != "null" },
            sourceLabel = o.optString("sourceLabel", ""),
            qmaxMah = o.optNullableInt("qmaxMah"),
            cellVendor = o.optString("cellVendor").takeIf { it.isNotBlank() && it != "null" },
            manufactureDate = o.optString("manufactureDate").takeIf { it.isNotBlank() && it != "null" },
            firstUsageDate = o.optString("firstUsageDate").takeIf { it.isNotBlank() && it != "null" },
            lifeMaxTempC = o.optNullableDouble("lifeMaxTempC"),
            lifeMinTempC = o.optNullableDouble("lifeMinTempC")
        )
    }
}

data class ChargingSession(
    val startTime: String,
    val endTime: String,
    val durationMs: Long,
    val startSoc: Int,
    val endSoc: Int,
    val chargedPct: Int,
    val peakVoltageMv: Int?,
    val peakVbusMv: Int?,
    val peakIbusMa: Int?,
    val peakPowerW: Double?,
    val adapterTypeLabel: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("startTime", startTime)
        put("endTime", endTime)
        put("durationMs", durationMs)
        put("startSoc", startSoc)
        put("endSoc", endSoc)
        put("chargedPct", chargedPct)
        putOpt("peakVoltageMv", peakVoltageMv)
        putOpt("peakVbusMv", peakVbusMv)
        putOpt("peakIbusMa", peakIbusMa)
        putOpt("peakPowerW", peakPowerW)
        put("adapterTypeLabel", adapterTypeLabel)
    }

    companion object {
        fun fromJson(o: JSONObject): ChargingSession = ChargingSession(
            startTime = o.optString("startTime"),
            endTime = o.optString("endTime"),
            durationMs = o.optLong("durationMs"),
            startSoc = o.optInt("startSoc"),
            endSoc = o.optInt("endSoc"),
            chargedPct = o.optInt("chargedPct"),
            peakVoltageMv = o.optNullableInt("peakVoltageMv"),
            peakVbusMv = o.optNullableInt("peakVbusMv"),
            peakIbusMa = o.optNullableInt("peakIbusMa"),
            peakPowerW = o.optNullableDouble("peakPowerW"),
            adapterTypeLabel = o.optString("adapterTypeLabel", "")
        )
    }
}

/**
 * 充电头单个协议能力条目（手机侧视角）。
 * powerMaxW: 手机侧记录的该协议功率上限（W，null=未知）。
 * exReason: 该协议协商退出码（null=未尝试，0=正常在用/未退出）。
 */
data class AdapterProtocolCapability(
    val key: String,               // VFCP / UFCS / PPS / PD / QC / WLS / WLS_FCHG / BC12
    val displayName: String,       // 中文协议名
    val powerMaxW: Int? = null,
    val exReason: Int? = null,
    val active: Boolean = false,
    val note: String? = null      // 附加说明（如 APDO 电压电流）
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key)
        put("displayName", displayName)
        putOpt("powerMaxW", powerMaxW)
        putOpt("exReason", exReason)
        put("active", active)
        putOpt("note", note)
    }

    companion object {
        fun fromJson(o: JSONObject): AdapterProtocolCapability = AdapterProtocolCapability(
            key = o.optString("key"),
            displayName = o.optString("displayName"),
            powerMaxW = o.optNullableInt("powerMaxW"),
            exReason = o.optNullableInt("exReason"),
            active = o.optBoolean("active", false),
            note = o.optString("note").takeIf { it.isNotBlank() && it != "null" }
        )
    }
}

/**
 * 协议握手全景：①当前握手协议 + 实时合同；②充电头各协议能力清单。
 * 数据源：fuelsummary(item/data) + vfcs dmesg(adapter_pdo / MAIN_SM / chg_adapter_power) + typec 节点。
 */
data class ProtocolHandshakeInfo(
    val activeProtocolKey: String?,       // PPS / VFCP / UFCS / PD / QC / CHG / WLS / WLS_FCHG
    val activeProtocolName: String?,      // 完整中文名
    val mainSmState: String?,             // dmesg MAIN_SM（权威主状态机）
    val smStatusCode: Int?,               // fuelsummary VFCS_SM_STATUS
    val chargePumpCount: Int?,            // 电荷泵 IC 颗数
    val chargePumpActive: Boolean?,       // 电荷泵直充是否激活（FCHG_EN 位）
    val requestedVbusMv: Int?,            // 手机向头申请的电压
    val requestedIbusMa: Int?,            // 手机向头申请的电流
    val contractVbusMv: Int?,             // 头实际回签电压（ADPT_VBUS）
    val contractIbusMa: Int?,             // 头实际回签电流（ADPT_IBUS）
    val ppsApdoMaxMv: Int?,               // PPS APDO 最大电压（dmesg adapter_pdo）
    val ppsApdoMaxMa: Int?,               // PPS APDO 最大电流
    val ppsBudgetW: Double?,              // 手机视角当前 PPS 合同功率预算
    val pdRatedPowerW: Double?,           // PD 固定档额定功率（ADPT_POWER）
    val pdRevision: String?,              // typec PD 版本（如 3.1）
    val cableMohm: Int?,                  // 线缆阻抗
    val cableId: Int?,
    val cableType: Int?,
    val bc12Type: Int?,
    val capabilities: List<AdapterProtocolCapability> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        putOpt("activeProtocolKey", activeProtocolKey)
        putOpt("activeProtocolName", activeProtocolName)
        putOpt("mainSmState", mainSmState)
        putOpt("smStatusCode", smStatusCode)
        putOpt("chargePumpCount", chargePumpCount)
        putOpt("chargePumpActive", chargePumpActive)
        putOpt("requestedVbusMv", requestedVbusMv)
        putOpt("requestedIbusMa", requestedIbusMa)
        putOpt("contractVbusMv", contractVbusMv)
        putOpt("contractIbusMa", contractIbusMa)
        putOpt("ppsApdoMaxMv", ppsApdoMaxMv)
        putOpt("ppsApdoMaxMa", ppsApdoMaxMa)
        putOpt("ppsBudgetW", ppsBudgetW)
        putOpt("pdRatedPowerW", pdRatedPowerW)
        putOpt("pdRevision", pdRevision)
        putOpt("cableMohm", cableMohm)
        putOpt("cableId", cableId)
        putOpt("cableType", cableType)
        putOpt("bc12Type", bc12Type)
        put("capabilities", JSONArray().apply { capabilities.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject): ProtocolHandshakeInfo = ProtocolHandshakeInfo(
            activeProtocolKey = o.optString("activeProtocolKey").takeIf { it.isNotBlank() && it != "null" },
            activeProtocolName = o.optString("activeProtocolName").takeIf { it.isNotBlank() && it != "null" },
            mainSmState = o.optString("mainSmState").takeIf { it.isNotBlank() && it != "null" },
            smStatusCode = o.optNullableInt("smStatusCode"),
            chargePumpCount = o.optNullableInt("chargePumpCount"),
            chargePumpActive = if (o.has("chargePumpActive") && !o.isNull("chargePumpActive")) o.optBoolean("chargePumpActive") else null,
            requestedVbusMv = o.optNullableInt("requestedVbusMv"),
            requestedIbusMa = o.optNullableInt("requestedIbusMa"),
            contractVbusMv = o.optNullableInt("contractVbusMv"),
            contractIbusMa = o.optNullableInt("contractIbusMa"),
            ppsApdoMaxMv = o.optNullableInt("ppsApdoMaxMv"),
            ppsApdoMaxMa = o.optNullableInt("ppsApdoMaxMa"),
            ppsBudgetW = o.optNullableDouble("ppsBudgetW"),
            pdRatedPowerW = o.optNullableDouble("pdRatedPowerW"),
            pdRevision = o.optString("pdRevision").takeIf { it.isNotBlank() && it != "null" },
            cableMohm = o.optNullableInt("cableMohm"),
            cableId = o.optNullableInt("cableId"),
            cableType = o.optNullableInt("cableType"),
            bc12Type = o.optNullableInt("bc12Type"),
            capabilities = o.optJSONArray("capabilities")?.toList { AdapterProtocolCapability.fromJson(it) } ?: emptyList()
        )
    }
}

data class ChargingDetail(
    val todayTotalChargePct: Int,
    val currentSoc: Int?,
    val currentStatus: String?,        // Charging / Discharging / Full / Not charging
    val currentVoltageV: Double?,
    val currentMa: Double?,
    val currentBatteryTempC: Double?,
    val currentBoardTempC: Double?,
    val protocolName: String?,         // 具体中文协议名（如 vivo FlashCharge 私有闪充 / USB BC1.2 SDP 标准数据口）
    val protocolRawCode: String?,
    val fastChargeActive: Boolean?,
    val adapterPowerW: Double?,
    val adapterPowerMaxW: Double?,
    val deviceMaxPowerW: Double?,
    val cvTrickleActive: Boolean?,
    val usbType: String?,
    val vbusV: Double? = null,
    val ibusMa: Double? = null,
    val inputPowerW: Double? = null,
    val supportedProtocolsSummary: String? = null,
    val chargeVoterNote: String? = null,
    val socDecimalPct: Double? = null,
    val handshake: ProtocolHandshakeInfo? = null,
    val sessions: List<ChargingSession>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("todayTotalChargePct", todayTotalChargePct)
        putOpt("currentSoc", currentSoc)
        putOpt("currentStatus", currentStatus)
        putOpt("currentVoltageV", currentVoltageV)
        putOpt("currentMa", currentMa)
        putOpt("currentBatteryTempC", currentBatteryTempC)
        putOpt("currentBoardTempC", currentBoardTempC)
        putOpt("protocolName", protocolName)
        putOpt("protocolRawCode", protocolRawCode)
        putOpt("fastChargeActive", fastChargeActive)
        putOpt("adapterPowerW", adapterPowerW)
        putOpt("adapterPowerMaxW", adapterPowerMaxW)
        putOpt("deviceMaxPowerW", deviceMaxPowerW)
        putOpt("cvTrickleActive", cvTrickleActive)
        putOpt("usbType", usbType)
        putOpt("vbusV", vbusV)
        putOpt("ibusMa", ibusMa)
        putOpt("inputPowerW", inputPowerW)
        putOpt("supportedProtocolsSummary", supportedProtocolsSummary)
        putOpt("chargeVoterNote", chargeVoterNote)
        putOpt("socDecimalPct", socDecimalPct)
        putOpt("handshake", handshake?.toJson())
        put("sessions", JSONArray().apply { sessions.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject): ChargingDetail = ChargingDetail(
            todayTotalChargePct = o.optInt("todayTotalChargePct"),
            currentSoc = o.optNullableInt("currentSoc"),
            currentStatus = o.optString("currentStatus").takeIf { it.isNotBlank() && it != "null" },
            currentVoltageV = o.optNullableDouble("currentVoltageV"),
            currentMa = o.optNullableDouble("currentMa"),
            currentBatteryTempC = o.optNullableDouble("currentBatteryTempC"),
            currentBoardTempC = o.optNullableDouble("currentBoardTempC"),
            protocolName = o.optString("protocolName").takeIf { it.isNotBlank() && it != "null" },
            protocolRawCode = o.optString("protocolRawCode").takeIf { it.isNotBlank() && it != "null" },
            fastChargeActive = if (o.has("fastChargeActive") && !o.isNull("fastChargeActive")) o.optBoolean("fastChargeActive") else null,
            adapterPowerW = o.optNullableDouble("adapterPowerW"),
            adapterPowerMaxW = o.optNullableDouble("adapterPowerMaxW"),
            deviceMaxPowerW = o.optNullableDouble("deviceMaxPowerW"),
            cvTrickleActive = if (o.has("cvTrickleActive") && !o.isNull("cvTrickleActive")) o.optBoolean("cvTrickleActive") else null,
            usbType = o.optString("usbType").takeIf { it.isNotBlank() && it != "null" },
            vbusV = o.optNullableDouble("vbusV"),
            ibusMa = o.optNullableDouble("ibusMa"),
            inputPowerW = o.optNullableDouble("inputPowerW"),
            supportedProtocolsSummary = o.optString("supportedProtocolsSummary").takeIf { it.isNotBlank() && it != "null" },
            chargeVoterNote = o.optString("chargeVoterNote").takeIf { it.isNotBlank() && it != "null" },
            socDecimalPct = o.optNullableDouble("socDecimalPct"),
            handshake = if (o.has("handshake") && !o.isNull("handshake")) ProtocolHandshakeInfo.fromJson(o.optJSONObject("handshake")) else null,
            sessions = o.optJSONArray("sessions").toList { ChargingSession.fromJson(it) }
        )
    }
}

data class TempRangeStats(
    val minC: Double?,
    val maxC: Double?,
    val avgC: Double?,
    val count: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        putOpt("minC", minC)
        putOpt("maxC", maxC)
        putOpt("avgC", avgC)
        put("count", count)
    }

    companion object {
        fun fromJson(o: JSONObject): TempRangeStats = TempRangeStats(
            minC = o.optNullableDouble("minC"),
            maxC = o.optNullableDouble("maxC"),
            avgC = o.optNullableDouble("avgC"),
            count = o.optInt("count")
        )
    }
}

data class TemperatureSample(
    val timestampMs: Long,
    val timeLabel: String,             // HH:mm:ss
    val fullTimeLabel: String,         // yyyy-MM-dd HH:mm:ss
    val batteryTempC: Double?,
    val shellTempC: Double?,
    val boardTempC: Double?,
    val apTempC: Double?,
    val isCharging: Boolean,
    val soc: Int?,
    val foregroundPackage: String?,
    val foregroundAppName: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("timestampMs", timestampMs)
        put("timeLabel", timeLabel)
        put("fullTimeLabel", fullTimeLabel)
        putOpt("batteryTempC", batteryTempC)
        putOpt("shellTempC", shellTempC)
        putOpt("boardTempC", boardTempC)
        putOpt("apTempC", apTempC)
        put("isCharging", isCharging)
        putOpt("soc", soc)
        putOpt("foregroundPackage", foregroundPackage)
        put("foregroundAppName", foregroundAppName)
    }

    companion object {
        fun fromJson(o: JSONObject): TemperatureSample = TemperatureSample(
            timestampMs = o.optLong("timestampMs"),
            timeLabel = o.optString("timeLabel"),
            fullTimeLabel = o.optString("fullTimeLabel"),
            batteryTempC = o.optNullableDouble("batteryTempC"),
            shellTempC = o.optNullableDouble("shellTempC"),
            boardTempC = o.optNullableDouble("boardTempC"),
            apTempC = o.optNullableDouble("apTempC"),
            isCharging = o.optBoolean("isCharging"),
            soc = o.optNullableInt("soc"),
            foregroundPackage = o.optString("foregroundPackage").takeIf { it.isNotBlank() && it != "null" },
            foregroundAppName = o.optString("foregroundAppName", "锁屏/桌面")
        )
    }
}

data class TemperatureSummary(
    val chargeBatteryRange: TempRangeStats,
    val dischargeBatteryRange: TempRangeStats,
    val chargeShellRange: TempRangeStats,
    val dischargeShellRange: TempRangeStats,
    val chargeBoardRange: TempRangeStats,
    val dischargeBoardRange: TempRangeStats,
    val samples: List<TemperatureSample>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("chargeBatteryRange", chargeBatteryRange.toJson())
        put("dischargeBatteryRange", dischargeBatteryRange.toJson())
        put("chargeShellRange", chargeShellRange.toJson())
        put("dischargeShellRange", dischargeShellRange.toJson())
        put("chargeBoardRange", chargeBoardRange.toJson())
        put("dischargeBoardRange", dischargeBoardRange.toJson())
        put("samples", JSONArray().apply { samples.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject): TemperatureSummary = TemperatureSummary(
            chargeBatteryRange = TempRangeStats.fromJson(o.optJSONObject("chargeBatteryRange") ?: JSONObject()),
            dischargeBatteryRange = TempRangeStats.fromJson(o.optJSONObject("dischargeBatteryRange") ?: JSONObject()),
            chargeShellRange = TempRangeStats.fromJson(o.optJSONObject("chargeShellRange") ?: JSONObject()),
            dischargeShellRange = TempRangeStats.fromJson(o.optJSONObject("dischargeShellRange") ?: JSONObject()),
            chargeBoardRange = TempRangeStats.fromJson(o.optJSONObject("chargeBoardRange") ?: JSONObject()),
            dischargeBoardRange = TempRangeStats.fromJson(o.optJSONObject("dischargeBoardRange") ?: JSONObject()),
            samples = o.optJSONArray("samples").toList { TemperatureSample.fromJson(it) }
        )
    }
}

data class NetWakeupApp(
    val packageName: String,
    val appName: String,
    val count: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("appName", appName)
        put("count", count)
    }

    companion object {
        fun fromJson(o: JSONObject): NetWakeupApp = NetWakeupApp(
            packageName = o.optString("packageName"),
            appName = o.optString("appName"),
            count = o.optInt("count")
        )
    }
}

data class StandbySummary(
    val longStandbyCount: Int,
    val longStandbyDurationMs: Long,
    val shortStandbyCount: Int,
    val shortStandbyDurationMs: Long,
    val totalWakeupCount: Int,
    val topNetWakeups: List<NetWakeupApp>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("longStandbyCount", longStandbyCount)
        put("longStandbyDurationMs", longStandbyDurationMs)
        put("shortStandbyCount", shortStandbyCount)
        put("shortStandbyDurationMs", shortStandbyDurationMs)
        put("totalWakeupCount", totalWakeupCount)
        put("topNetWakeups", JSONArray().apply { topNetWakeups.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject): StandbySummary = StandbySummary(
            longStandbyCount = o.optInt("longStandbyCount"),
            longStandbyDurationMs = o.optLong("longStandbyDurationMs"),
            shortStandbyCount = o.optInt("shortStandbyCount"),
            shortStandbyDurationMs = o.optLong("shortStandbyDurationMs"),
            totalWakeupCount = o.optInt("totalWakeupCount"),
            topNetWakeups = o.optJSONArray("topNetWakeups").toList { NetWakeupApp.fromJson(it) }
        )
    }
}

data class SnapshotMeta(
    val id: Long,
    val capturedAtMs: Long,
    val dateStr: String,
    val capturedTimeLabel: String,
    val note: String,
    val totalDrainPct: Int,
    val totalChargePct: Int,
    val drainRatePctPerHour: Double,
    val screenOnDurationMs: Long,
    val currentSoc: Int?,
    val healthPct: Double?,
    val cycleCount: Int?,
    val maxChargeTempC: Double?,
    val maxDischargeTempC: Double?,
    val totalTrafficBytes: Long
)

data class DualCellInfo(
    val detected: Boolean = false,
    val slaveConnected: Boolean? = null,
    val masterVoltageV: Double? = null,
    val slaveVoltageV: Double? = null,
    val voltageDiffMv: Int? = null,
    val masterCurrentMa: Double? = null,
    val slaveCurrentMa: Double? = null,
    val masterRawSocPct: Double? = null,
    val slaveRawSocPct: Double? = null,
    val masterTempC: Double? = null,
    val slaveTempC: Double? = null,
    val masterCycleCount: Int? = null,
    val slaveCycleCount: Int? = null,
    val masterFullMah: Int? = null,
    val slaveFullMah: Int? = null,
    val masterDesignMah: Int? = null,
    val slaveDesignMah: Int? = null,
    val masterRemainMah: Int? = null,
    val slaveRemainMah: Int? = null,
    val masterModelName: String? = null,
    val slaveModelName: String? = null,
    val parallelBoardTempC: Double? = null,
    val cell0ResistanceMohm: Double? = null,
    val cell1ResistanceMohm: Double? = null,
    val btbResistanceMohm: Double? = null,
    val balanceChargingActive: Boolean? = null,
    val fcImbalanceFlag: Int? = null,
    val fgBalanceCount: Int? = null,
    val termVcell1Mv: Int? = null,
    val termVcell2Mv: Int? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("detected", detected)
        putOpt("slaveConnected", slaveConnected)
        putOpt("masterVoltageV", masterVoltageV)
        putOpt("slaveVoltageV", slaveVoltageV)
        putOpt("voltageDiffMv", voltageDiffMv)
        putOpt("masterCurrentMa", masterCurrentMa)
        putOpt("slaveCurrentMa", slaveCurrentMa)
        putOpt("masterRawSocPct", masterRawSocPct)
        putOpt("slaveRawSocPct", slaveRawSocPct)
        putOpt("masterTempC", masterTempC)
        putOpt("slaveTempC", slaveTempC)
        putOpt("masterCycleCount", masterCycleCount)
        putOpt("slaveCycleCount", slaveCycleCount)
        putOpt("masterFullMah", masterFullMah)
        putOpt("slaveFullMah", slaveFullMah)
        putOpt("masterDesignMah", masterDesignMah)
        putOpt("slaveDesignMah", slaveDesignMah)
        putOpt("masterRemainMah", masterRemainMah)
        putOpt("slaveRemainMah", slaveRemainMah)
        putOpt("masterModelName", masterModelName)
        putOpt("slaveModelName", slaveModelName)
        putOpt("parallelBoardTempC", parallelBoardTempC)
        putOpt("cell0ResistanceMohm", cell0ResistanceMohm)
        putOpt("cell1ResistanceMohm", cell1ResistanceMohm)
        putOpt("btbResistanceMohm", btbResistanceMohm)
        putOpt("balanceChargingActive", balanceChargingActive)
        putOpt("fcImbalanceFlag", fcImbalanceFlag)
        putOpt("fgBalanceCount", fgBalanceCount)
        putOpt("termVcell1Mv", termVcell1Mv)
        putOpt("termVcell2Mv", termVcell2Mv)
    }

    companion object {
        fun fromJson(o: JSONObject): DualCellInfo = DualCellInfo(
            detected = o.optBoolean("detected", false),
            slaveConnected = o.optNullableBoolean("slaveConnected"),
            masterVoltageV = o.optNullableDouble("masterVoltageV"),
            slaveVoltageV = o.optNullableDouble("slaveVoltageV"),
            voltageDiffMv = o.optNullableInt("voltageDiffMv"),
            masterCurrentMa = o.optNullableDouble("masterCurrentMa"),
            slaveCurrentMa = o.optNullableDouble("slaveCurrentMa"),
            masterRawSocPct = o.optNullableDouble("masterRawSocPct"),
            slaveRawSocPct = o.optNullableDouble("slaveRawSocPct"),
            masterTempC = o.optNullableDouble("masterTempC"),
            slaveTempC = o.optNullableDouble("slaveTempC"),
            masterCycleCount = o.optNullableInt("masterCycleCount"),
            slaveCycleCount = o.optNullableInt("slaveCycleCount"),
            masterFullMah = o.optNullableInt("masterFullMah"),
            slaveFullMah = o.optNullableInt("slaveFullMah"),
            masterDesignMah = o.optNullableInt("masterDesignMah"),
            slaveDesignMah = o.optNullableInt("slaveDesignMah"),
            masterRemainMah = o.optNullableInt("masterRemainMah"),
            slaveRemainMah = o.optNullableInt("slaveRemainMah"),
            masterModelName = o.optString("masterModelName").takeIf { it.isNotBlank() && it != "null" },
            slaveModelName = o.optString("slaveModelName").takeIf { it.isNotBlank() && it != "null" },
            parallelBoardTempC = o.optNullableDouble("parallelBoardTempC"),
            cell0ResistanceMohm = o.optNullableDouble("cell0ResistanceMohm"),
            cell1ResistanceMohm = o.optNullableDouble("cell1ResistanceMohm"),
            btbResistanceMohm = o.optNullableDouble("btbResistanceMohm"),
            balanceChargingActive = o.optNullableBoolean("balanceChargingActive"),
            fcImbalanceFlag = o.optNullableInt("fcImbalanceFlag"),
            fgBalanceCount = o.optNullableInt("fgBalanceCount"),
            termVcell1Mv = o.optNullableInt("termVcell1Mv"),
            termVcell2Mv = o.optNullableInt("termVcell2Mv")
        )
    }
}

data class FoldDailyRecord(
    val dateStr: String,
    val foldedCount: Int,
    val unfoldCount: Int,
    val hoverCount: Int,
    val foldedSec: Long,
    val unfoldSec: Long
) {
    val totalFlipCount: Int get() = foldedCount + unfoldCount

    fun toJson(): JSONObject = JSONObject().apply {
        put("d", dateStr)
        put("fc", foldedCount)
        put("uc", unfoldCount)
        put("hc", hoverCount)
        put("fs", foldedSec)
        put("us", unfoldSec)
    }

    companion object {
        fun fromJson(o: JSONObject): FoldDailyRecord = FoldDailyRecord(
            dateStr = o.optString("d", ""),
            foldedCount = o.optInt("fc", 0),
            unfoldCount = o.optInt("uc", 0),
            hoverCount = o.optInt("hc", 0),
            foldedSec = o.optLong("fs", 0L),
            unfoldSec = o.optLong("us", 0L)
        )
    }
}

data class FoldHardwareInfo(
    val foldCount: Int? = null,
    val expectedHingeLifespan: Int? = null,
    val foldCountSource: String? = null,
    val currentDeviceState: String? = null,
    val magneticHallMode: String? = null,
    val holsterState: String? = null,
    val rawProbeLines: List<String> = emptyList(),
    // v2.3.0: 系统当前统计周期（vivo_sensor_sdc.db -> sdc_fold_info）
    val cycleFoldedCount: Int? = null,
    val cycleUnfoldCount: Int? = null,
    val cycleHoverCount: Int? = null,
    val cycleFoldedSec: Long? = null,
    val cycleUnfoldSec: Long? = null,
    val cycleHoverSec: Long? = null,
    val cycleMainExc: Int? = null,
    val cycleSubExc: Int? = null,
    // v2.3.0: 本机本地防清零接力台账
    val relayTotalFolded: Int? = null,
    val relayTotalUnfold: Int? = null,
    val relayTotalHover: Int? = null,
    val relayTotalFoldedSec: Long? = null,
    val relayTotalUnfoldSec: Long? = null,
    val relayStartedDate: String? = null,
    val relayResetCatchCount: Int = 0,
    val relayLastSyncLabel: String? = null,
    val relayDailyRecords: List<FoldDailyRecord> = emptyList(),
    // v2.3.0: 出厂累计指纹解锁次数 + 霍尔硬件开合态
    val fingerprintUnlockCount: Long? = null,
    val hallSwitchClosed: Boolean? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        putOpt("foldCount", foldCount)
        putOpt("expectedHingeLifespan", expectedHingeLifespan)
        putOpt("foldCountSource", foldCountSource)
        putOpt("currentDeviceState", currentDeviceState)
        putOpt("magneticHallMode", magneticHallMode)
        putOpt("holsterState", holsterState)
        if (rawProbeLines.isNotEmpty()) {
            put("rawProbeLines", JSONArray().apply { rawProbeLines.forEach { put(it) } })
        }
        putOpt("cycleFoldedCount", cycleFoldedCount)
        putOpt("cycleUnfoldCount", cycleUnfoldCount)
        putOpt("cycleHoverCount", cycleHoverCount)
        putOpt("cycleFoldedSec", cycleFoldedSec)
        putOpt("cycleUnfoldSec", cycleUnfoldSec)
        putOpt("cycleHoverSec", cycleHoverSec)
        putOpt("cycleMainExc", cycleMainExc)
        putOpt("cycleSubExc", cycleSubExc)
        putOpt("relayTotalFolded", relayTotalFolded)
        putOpt("relayTotalUnfold", relayTotalUnfold)
        putOpt("relayTotalHover", relayTotalHover)
        putOpt("relayTotalFoldedSec", relayTotalFoldedSec)
        putOpt("relayTotalUnfoldSec", relayTotalUnfoldSec)
        putOpt("relayStartedDate", relayStartedDate)
        put("relayResetCatchCount", relayResetCatchCount)
        putOpt("relayLastSyncLabel", relayLastSyncLabel)
        if (relayDailyRecords.isNotEmpty()) {
            put("relayDailyRecords", JSONArray().apply { relayDailyRecords.forEach { put(it.toJson()) } })
        }
        putOpt("fingerprintUnlockCount", fingerprintUnlockCount)
        putOpt("hallSwitchClosed", hallSwitchClosed)
    }

    companion object {
        fun fromJson(o: JSONObject): FoldHardwareInfo {
            val arr = o.optJSONArray("rawProbeLines")
            val lines = if (arr != null) {
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            } else emptyList()
            val dailyArr = o.optJSONArray("relayDailyRecords")
            val daily = dailyArr.toList { FoldDailyRecord.fromJson(it) }
            return FoldHardwareInfo(
                foldCount = o.optNullableInt("foldCount"),
                expectedHingeLifespan = o.optNullableInt("expectedHingeLifespan"),
                foldCountSource = o.optString("foldCountSource").takeIf { it.isNotBlank() && it != "null" },
                currentDeviceState = o.optString("currentDeviceState").takeIf { it.isNotBlank() && it != "null" },
                magneticHallMode = o.optString("magneticHallMode").takeIf { it.isNotBlank() && it != "null" },
                holsterState = o.optString("holsterState").takeIf { it.isNotBlank() && it != "null" },
                rawProbeLines = lines,
                cycleFoldedCount = o.optNullableInt("cycleFoldedCount"),
                cycleUnfoldCount = o.optNullableInt("cycleUnfoldCount"),
                cycleHoverCount = o.optNullableInt("cycleHoverCount"),
                cycleFoldedSec = o.optNullableLong("cycleFoldedSec"),
                cycleUnfoldSec = o.optNullableLong("cycleUnfoldSec"),
                cycleHoverSec = o.optNullableLong("cycleHoverSec"),
                cycleMainExc = o.optNullableInt("cycleMainExc"),
                cycleSubExc = o.optNullableInt("cycleSubExc"),
                relayTotalFolded = o.optNullableInt("relayTotalFolded"),
                relayTotalUnfold = o.optNullableInt("relayTotalUnfold"),
                relayTotalHover = o.optNullableInt("relayTotalHover"),
                relayTotalFoldedSec = o.optNullableLong("relayTotalFoldedSec"),
                relayTotalUnfoldSec = o.optNullableLong("relayTotalUnfoldSec"),
                relayStartedDate = o.optString("relayStartedDate").takeIf { it.isNotBlank() && it != "null" },
                relayResetCatchCount = o.optInt("relayResetCatchCount", 0),
                relayLastSyncLabel = o.optString("relayLastSyncLabel").takeIf { it.isNotBlank() && it != "null" },
                relayDailyRecords = daily,
                fingerprintUnlockCount = o.optNullableLong("fingerprintUnlockCount"),
                hallSwitchClosed = o.optNullableBoolean("hallSwitchClosed")
            )
        }
    }
}

data class HardwareBlackboxInfo(
    val dualCell: DualCellInfo = DualCellInfo(),
    val foldInfo: FoldHardwareInfo = FoldHardwareInfo(),
    val cableResistanceMohm: Int? = null,
    val cableMatched: Boolean? = null,
    val siliconBatterySupported: Boolean? = null,
    val siliconBatteryInfo: String? = null,
    val batteryEncryptorInfo: String? = null,
    val lifeLossSohPct: Double? = null,
    val fgResetCount: Int? = null,
    val lowBatteryCount: Int? = null,
    val bottomBatteryCount: Int? = null,
    val remainingCapacityMah: Int? = null,
    val fullChargeCapacityMah: Int? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("dualCell", dualCell.toJson())
        put("foldInfo", foldInfo.toJson())
        putOpt("cableResistanceMohm", cableResistanceMohm)
        putOpt("cableMatched", cableMatched)
        putOpt("siliconBatterySupported", siliconBatterySupported)
        putOpt("siliconBatteryInfo", siliconBatteryInfo)
        putOpt("batteryEncryptorInfo", batteryEncryptorInfo)
        putOpt("lifeLossSohPct", lifeLossSohPct)
        putOpt("fgResetCount", fgResetCount)
        putOpt("lowBatteryCount", lowBatteryCount)
        putOpt("bottomBatteryCount", bottomBatteryCount)
        putOpt("remainingCapacityMah", remainingCapacityMah)
        putOpt("fullChargeCapacityMah", fullChargeCapacityMah)
    }

    companion object {
        fun fromJson(o: JSONObject): HardwareBlackboxInfo = HardwareBlackboxInfo(
            dualCell = o.optJSONObject("dualCell")?.let { DualCellInfo.fromJson(it) } ?: DualCellInfo(),
            foldInfo = o.optJSONObject("foldInfo")?.let { FoldHardwareInfo.fromJson(it) } ?: FoldHardwareInfo(),
            cableResistanceMohm = o.optNullableInt("cableResistanceMohm"),
            cableMatched = o.optNullableBoolean("cableMatched"),
            siliconBatterySupported = o.optNullableBoolean("siliconBatterySupported"),
            siliconBatteryInfo = o.optString("siliconBatteryInfo").takeIf { it.isNotBlank() && it != "null" },
            batteryEncryptorInfo = o.optString("batteryEncryptorInfo").takeIf { it.isNotBlank() && it != "null" },
            lifeLossSohPct = o.optNullableDouble("lifeLossSohPct"),
            fgResetCount = o.optNullableInt("fgResetCount"),
            lowBatteryCount = o.optNullableInt("lowBatteryCount"),
            bottomBatteryCount = o.optNullableInt("bottomBatteryCount"),
            remainingCapacityMah = o.optNullableInt("remainingCapacityMah"),
            fullChargeCapacityMah = o.optNullableInt("fullChargeCapacityMah")
        )
    }
}

data class ChargeCurvePoint(
    val timestampMs: Long,
    val elapsedSec: Int,
    val timeLabel: String,
    val batteryPowerW: Double?,
    val inputPowerW: Double?,
    val vbusV: Double?,
    val ibusMa: Double?,
    val vbatV: Double?,
    val ibatMa: Double?,
    val batteryTempC: Double?,
    val boardTempC: Double?,
    val socPct: Int?,
    val protocolTag: String? = null,
    val masterVoltV: Double? = null,
    val slaveVoltV: Double? = null,
    val masterCurrMa: Double? = null,
    val slaveCurrMa: Double? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("t", timestampMs)
        put("e", elapsedSec)
        put("lbl", timeLabel)
        putOpt("bpw", batteryPowerW)
        putOpt("ipw", inputPowerW)
        putOpt("vbus", vbusV)
        putOpt("ibus", ibusMa)
        putOpt("vbat", vbatV)
        putOpt("ibat", ibatMa)
        putOpt("bt", batteryTempC)
        putOpt("bdt", boardTempC)
        putOpt("soc", socPct)
        putOpt("proto", protocolTag)
        putOpt("mv", masterVoltV)
        putOpt("sv", slaveVoltV)
        putOpt("mc", masterCurrMa)
        putOpt("sc", slaveCurrMa)
    }

    companion object {
        fun fromJson(o: JSONObject): ChargeCurvePoint = ChargeCurvePoint(
            timestampMs = o.optLong("t", 0L),
            elapsedSec = o.optInt("e", 0),
            timeLabel = o.optString("lbl", ""),
            batteryPowerW = o.optNullableDouble("bpw"),
            inputPowerW = o.optNullableDouble("ipw"),
            vbusV = o.optNullableDouble("vbus"),
            ibusMa = o.optNullableDouble("ibus"),
            vbatV = o.optNullableDouble("vbat"),
            ibatMa = o.optNullableDouble("ibat"),
            batteryTempC = o.optNullableDouble("bt"),
            boardTempC = o.optNullableDouble("bdt"),
            socPct = o.optNullableInt("soc"),
            protocolTag = o.optString("proto").takeIf { it.isNotBlank() && it != "null" },
            masterVoltV = o.optNullableDouble("mv"),
            slaveVoltV = o.optNullableDouble("sv"),
            masterCurrMa = o.optNullableDouble("mc"),
            slaveCurrMa = o.optNullableDouble("sc")
        )
    }
}

data class ChargeCurveRecord(
    val id: Long = 0L,
    val label: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val protocolSummary: String,
    val startSoc: Int?,
    val endSoc: Int?,
    val peakBatteryPowerW: Double?,
    val peakInputPowerW: Double?,
    val avgBatteryPowerW: Double?,
    val maxTempC: Double?,
    val points: List<ChargeCurvePoint>
) {
    val durationSec: Int
        get() = ((endedAtMs - startedAtMs) / 1000L).toInt().coerceAtLeast(points.lastOrNull()?.elapsedSec ?: 0)
}

data class ChargeCurveMeta(
    val id: Long,
    val label: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val protocolSummary: String,
    val startSoc: Int?,
    val endSoc: Int?,
    val peakBatteryPowerW: Double?,
    val peakInputPowerW: Double?,
    val avgBatteryPowerW: Double?,
    val maxTempC: Double?,
    val pointCount: Int
)

private fun JSONObject.optNullableDouble(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    val v = optDouble(key, Double.NaN)
    return if (v.isNaN()) null else v
}

private fun JSONObject.optNullableInt(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return optInt(key)
}

private fun JSONObject.optNullableLong(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    return optLong(key)
}

private fun JSONObject.optNullableBoolean(key: String): Boolean? {
    if (!has(key) || isNull(key)) return null
    return optBoolean(key)
}

private inline fun <T> JSONArray?.toList(transform: (JSONObject) -> T): List<T> {
    if (this == null) return emptyList()
    val out = ArrayList<T>(length())
    for (i in 0 until length()) {
        optJSONObject(i)?.let { out.add(transform(it)) }
    }
    return out
}
