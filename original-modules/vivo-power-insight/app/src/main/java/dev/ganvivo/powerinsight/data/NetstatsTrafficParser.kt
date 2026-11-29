package dev.ganvivo.powerinsight.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

// 跨机型 VPN / 代理流量穿透与真实应用归因引擎（v2.5.1）：
// 1. 通过三路信号精准识别 VPN / 代理应用（FlClash / Clash / Mihomo / Bettbox / sing-box / v2rayNG / NekoBox 等）：
//    - Android 系统 android.net.VpnService 服务声明查询（零猜测，自动覆盖所有已安装 VPN 客户端）
//    - dumpsys connectivity 中的活跃 VpnInfo / OwnerUid / VPN:<pkg>（同步检测本地系统 HTTP 代理 127.0.0.1:port）
//    - 常见代理内核/包名关键字兜底
// 2. 单遍解析 dumpsys netstats detail full（UID stats + OriginOS Pack stats，最高 366 天）：
//    - 按「单日独立 + RX/TX 分向」穿透算法，精准补齐每个真实应用未迁移的 tun0 上/下行差额并从代理应用物理流量等额扣除
//    - 自动利用 OriginOS Pack stats 将 uid=1000（Android 系统）拆解为真实系统子组件（如 com.vivo.vdfs 跨端互联、system_server、蓝心小V、联发科定位、vivo 智能引擎等），余量严格守恒
//    - 同步输出「今日」+「周 / 月 / 年」全通道（WiFi / 移动 / 全部）真实应用排行与代理归因
class NetstatsTrafficParser(
    context: Context,
    private val todayStartEpochSec: Long,
    private val todayEndEpochSec: Long
) {
    private val pm: PackageManager = context.packageManager
    private val appNameCache = HashMap<String, String>()
    private val uidNameCache = HashMap<Int, Pair<String, String>>()

    private val vpnServicePackages: Set<String>
    private val vpnServiceUids: Set<Int>
    private val activeVpnOwnerUids = HashSet<Int>()
    private var detectedLocalHttpProxy: String = ""

    private class TrafficAcc {
        var physWifiFgRx: Long = 0L
        var physWifiFgTx: Long = 0L
        var physWifiBgRx: Long = 0L
        var physWifiBgTx: Long = 0L
        var physMobFgRx: Long = 0L
        var physMobFgTx: Long = 0L
        var physMobBgRx: Long = 0L
        var physMobBgTx: Long = 0L

        var tunWifiFgRx: Long = 0L
        var tunWifiFgTx: Long = 0L
        var tunWifiBgRx: Long = 0L
        var tunWifiBgTx: Long = 0L
        var tunMobFgRx: Long = 0L
        var tunMobFgTx: Long = 0L
        var tunMobBgRx: Long = 0L
        var tunMobBgTx: Long = 0L
        var tunGenFgRx: Long = 0L
        var tunGenFgTx: Long = 0L
        var tunGenBgRx: Long = 0L
        var tunGenBgTx: Long = 0L

        val physWifiFg: Long get() = physWifiFgRx + physWifiFgTx
        val physWifiBg: Long get() = physWifiBgRx + physWifiBgTx
        val physWifiRx: Long get() = physWifiFgRx + physWifiBgRx
        val physWifiTx: Long get() = physWifiFgTx + physWifiBgTx

        val physMobFg: Long get() = physMobFgRx + physMobFgTx
        val physMobBg: Long get() = physMobBgRx + physMobBgTx
        val physMobRx: Long get() = physMobFgRx + physMobBgRx
        val physMobTx: Long get() = physMobFgTx + physMobBgTx

        val tunWifiFg: Long get() = tunWifiFgRx + tunWifiFgTx
        val tunWifiBg: Long get() = tunWifiBgRx + tunWifiBgTx
        val tunWifiRx: Long get() = tunWifiFgRx + tunWifiBgRx
        val tunWifiTx: Long get() = tunWifiFgTx + tunWifiBgTx

        val tunMobFg: Long get() = tunMobFgRx + tunMobFgTx
        val tunMobBg: Long get() = tunMobBgRx + tunMobBgTx
        val tunMobRx: Long get() = tunMobFgRx + tunMobBgRx
        val tunMobTx: Long get() = tunMobFgTx + tunMobBgTx

        val tunGenFg: Long get() = tunGenFgRx + tunGenFgTx
        val tunGenBg: Long get() = tunGenBgRx + tunGenBgTx
    }

    private var rawSection = SEC_NONE
    private var curChannel = CH_IGNORE
    private var curUid = -1
    private var curPack = ""
    private var curFg = false
    private val uidMap = HashMap<Int, TrafficAcc>()
    private val histDayUidMap = HashMap<String, HashMap<Int, TrafficAcc>>()
    private val todaySysPackMap = HashMap<String, TrafficAcc>()
    private val histDaySysPackMap = HashMap<String, HashMap<String, TrafficAcc>>()
    private val zone = ZoneId.systemDefault()
    private val todayLocalDate = Instant.ofEpochSecond(todayStartEpochSec).atZone(zone).toLocalDate()
    private val todayIso = todayLocalDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
    private val dayOffsetCache = HashMap<Int, String>()

    private var cachedTodaySummary: TrafficSummary? = null
    private var cachedHistSummaries: Map<String, TrafficSummary>? = null

    init {
        val pkgs = HashSet<String>()
        val uids = HashSet<Int>()
        runCatching {
            val intent = Intent("android.net.VpnService")
            val resolved = pm.queryIntentServices(intent, PackageManager.MATCH_ALL)
            for (ri in resolved) {
                val pkg = ri.serviceInfo?.packageName ?: continue
                pkgs.add(pkg)
                ri.serviceInfo?.applicationInfo?.uid?.let { uids.add(it % 100_000) }
            }
        }
        vpnServicePackages = pkgs
        vpnServiceUids = uids
    }

    fun feedVpnOwnerLine(line: String) {
        for (m in RX_OWNER_UID.findAll(line)) {
            m.groupValues[1].toIntOrNull()?.let { uid ->
                if (uid > 1000) {
                    activeVpnOwnerUids.add(uid)
                    activeVpnOwnerUids.add(uid % 100_000)
                }
            }
        }
        for (m in RX_VPN_PKG.findAll(line)) {
            val pkg = m.groupValues[1]
            runCatching { pm.getApplicationInfo(pkg, 0).uid }.getOrNull()?.let { u ->
                activeVpnOwnerUids.add(u % 100_000)
            }
        }
        // 检测 VPN 网络是否同时挂载了本地回环 HTTP 代理（如 HttpProxy: [127.0.0.1] 7890）
        if (detectedLocalHttpProxy.isBlank() &&
            (line.contains("VPN", ignoreCase = true) || line.contains("tun0"))
        ) {
            RX_HTTP_PROXY.find(line)?.let { pmMatch ->
                val host = pmMatch.groupValues[1].trim()
                val port = pmMatch.groupValues[2].trim()
                if (host == "127.0.0.1" || host == "localhost" || host == "::1") {
                    detectedLocalHttpProxy = "$host:$port"
                }
            }
        }
    }

    fun feedNetstatsLine(line: String) {
        // 1. 快速通道：UID 级紧凑格式 N|dayOff|uid|ch|fg|rx|tx（同时兼容旧 6 字段 N|dayOff|uid|ch|fg|bytes）
        if (line.startsWith("N|")) {
            val parts = line.split('|')
            if (parts.size < 6) return
            val dayOff = parts[1].toIntOrNull() ?: return
            val uid = parts[2].toIntOrNull() ?: return
            val ch = parts[3].toIntOrNull() ?: return
            val fg = parts[4] == "1"
            val rx = parts[5].toLongOrNull() ?: return
            val tx = if (parts.size >= 7) parts[6].toLongOrNull() ?: 0L else 0L
            if (uid < 0 || rx + tx <= 0L || ch !in CH_PHYS_WIFI..CH_TUN_GEN) return
            if (dayOff == 0) {
                val acc = uidMap.getOrPut(uid) { TrafficAcc() }
                accumulateChannel(acc, ch, fg, rx, tx)
                cachedTodaySummary = null
            } else if (dayOff in -366..-1) {
                val dayStr = dayOffsetCache.getOrPut(dayOff) {
                    todayLocalDate.plusDays(dayOff.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
                }
                val dayUids = histDayUidMap.getOrPut(dayStr) { HashMap() }
                val acc = dayUids.getOrPut(uid) { TrafficAcc() }
                accumulateChannel(acc, ch, fg, rx, tx)
                cachedHistSummaries = null
            }
            return
        }

        // 2. 快速通道：OriginOS Pack stats 紧凑格式 P|dayOff|pack|ch|fg|rx|tx（专拆 uid=1000 系统子组件）
        if (line.startsWith("P|")) {
            val parts = line.split('|')
            if (parts.size < 7) return
            val dayOff = parts[1].toIntOrNull() ?: return
            val pack = parts[2]
            val ch = parts[3].toIntOrNull() ?: return
            val fg = parts[4] == "1"
            val rx = parts[5].toLongOrNull() ?: return
            val tx = parts[6].toLongOrNull() ?: return
            if (pack.isBlank() || rx + tx <= 0L || ch !in CH_PHYS_WIFI..CH_TUN_GEN) return
            if (dayOff == 0) {
                val acc = todaySysPackMap.getOrPut(pack) { TrafficAcc() }
                accumulateChannel(acc, ch, fg, rx, tx)
                cachedTodaySummary = null
            } else if (dayOff in -366..-1) {
                val dayStr = dayOffsetCache.getOrPut(dayOff) {
                    todayLocalDate.plusDays(dayOff.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
                }
                val dayPacks = histDaySysPackMap.getOrPut(dayStr) { HashMap() }
                val acc = dayPacks.getOrPut(pack) { TrafficAcc() }
                accumulateChannel(acc, ch, fg, rx, tx)
                cachedHistSummaries = null
            }
            return
        }

        // 3. 兜底通道：直接流式解析原生 dumpsys netstats detail / detail full 输出
        val trimmed = line.trim()
        when {
            trimmed.startsWith("UID stats:") -> {
                rawSection = SEC_UID
                curChannel = CH_IGNORE
                return
            }
            trimmed.startsWith("UID tag stats:") -> {
                rawSection = SEC_NONE
                curChannel = CH_IGNORE
                return
            }
            trimmed.startsWith("Pack stats:") -> {
                rawSection = SEC_PACK
                curChannel = CH_IGNORE
                return
            }
            trimmed.startsWith("Pack tag stats:") -> {
                rawSection = SEC_NONE
                curChannel = CH_IGNORE
                return
            }
        }
        if (rawSection == SEC_NONE) return

        if (trimmed.startsWith("ident=")) {
            val identStr = RX_IDENT.find(trimmed)?.groupValues?.get(1)
            val uid = RX_UID.find(trimmed)?.groupValues?.get(1)?.toIntOrNull() ?: -1
            val setStr = RX_SET.find(trimmed)?.groupValues?.get(1).orEmpty()
            val tagStr = RX_TAG.find(trimmed)?.groupValues?.get(1).orEmpty()
            val pack = if (rawSection == SEC_PACK) RX_PACK.find(trimmed)?.groupValues?.get(1).orEmpty() else ""

            if (identStr == null || tagStr != "0x0" || uid < 0 || setStr.equals("ALL", ignoreCase = true) ||
                (rawSection == SEC_PACK && (uid != 1000 || pack.isBlank()))
            ) {
                curChannel = CH_IGNORE
                return
            }
            val typeVal = RX_NET_TYPE.find(identStr)?.groupValues?.get(1)?.toIntOrNull() ?: -99
            val transportTokens = RX_NET_TRANSPORTS.find(identStr)?.groupValues?.get(1)
                ?.split(",")?.map { it.trim() }?.toSet().orEmpty()
            val isVpn = "4" in transportTokens || typeVal == 17

            curChannel = when {
                isVpn && "1" in transportTokens -> CH_TUN_WIFI
                isVpn && "0" in transportTokens -> CH_TUN_MOB
                isVpn -> CH_TUN_GEN
                typeVal == 1 || "1" in transportTokens -> CH_PHYS_WIFI
                typeVal == 0 || "0" in transportTokens -> CH_PHYS_MOB
                else -> CH_IGNORE
            }
            curUid = uid
            curPack = pack
            curFg = setStr.equals("FOREGROUND", ignoreCase = true)
            return
        }

        if (curChannel != CH_IGNORE && trimmed.startsWith("st=")) {
            val sm = RX_NET_ST.find(trimmed) ?: return
            val stSec = sm.groupValues[1].toLongOrNull() ?: return
            val rx = sm.groupValues[2].toLongOrNull() ?: 0L
            val tx = sm.groupValues[3].toLongOrNull() ?: 0L
            if (rx + tx <= 0L) return

            if (stSec in todayStartEpochSec until todayEndEpochSec) {
                if (rawSection == SEC_UID) {
                    val acc = uidMap.getOrPut(curUid) { TrafficAcc() }
                    accumulateChannel(acc, curChannel, curFg, rx, tx)
                } else {
                    val acc = todaySysPackMap.getOrPut(curPack) { TrafficAcc() }
                    accumulateChannel(acc, curChannel, curFg, rx, tx)
                }
                cachedTodaySummary = null
            } else if (stSec < todayStartEpochSec && stSec >= todayStartEpochSec - 366L * 86_400L) {
                val dayStr = Instant.ofEpochSecond(stSec).atZone(zone).toLocalDate()
                    .format(DateTimeFormatter.ISO_LOCAL_DATE)
                if (rawSection == SEC_UID) {
                    val dayUids = histDayUidMap.getOrPut(dayStr) { HashMap() }
                    val acc = dayUids.getOrPut(curUid) { TrafficAcc() }
                    accumulateChannel(acc, curChannel, curFg, rx, tx)
                } else {
                    val dayPacks = histDaySysPackMap.getOrPut(dayStr) { HashMap() }
                    val acc = dayPacks.getOrPut(curPack) { TrafficAcc() }
                    accumulateChannel(acc, curChannel, curFg, rx, tx)
                }
                cachedHistSummaries = null
            }
        }
    }

    private fun accumulateChannel(acc: TrafficAcc, channel: Int, fg: Boolean, rx: Long, tx: Long) {
        when (channel) {
            CH_PHYS_WIFI -> if (fg) { acc.physWifiFgRx += rx; acc.physWifiFgTx += tx } else { acc.physWifiBgRx += rx; acc.physWifiBgTx += tx }
            CH_PHYS_MOB -> if (fg) { acc.physMobFgRx += rx; acc.physMobFgTx += tx } else { acc.physMobBgRx += rx; acc.physMobBgTx += tx }
            CH_TUN_WIFI -> if (fg) { acc.tunWifiFgRx += rx; acc.tunWifiFgTx += tx } else { acc.tunWifiBgRx += rx; acc.tunWifiBgTx += tx }
            CH_TUN_MOB -> if (fg) { acc.tunMobFgRx += rx; acc.tunMobFgTx += tx } else { acc.tunMobBgRx += rx; acc.tunMobBgTx += tx }
            CH_TUN_GEN -> if (fg) { acc.tunGenFgRx += rx; acc.tunGenFgTx += tx } else { acc.tunGenBgRx += rx; acc.tunGenBgTx += tx }
        }
    }

    private fun getHistSummaries(): Map<String, TrafficSummary> {
        cachedHistSummaries?.let { return it }
        if (histDayUidMap.isEmpty()) return emptyMap()
        val built = LinkedHashMap<String, TrafficSummary>(histDayUidMap.size)
        for ((dayStr, map) in histDayUidMap) {
            built[dayStr] = buildSummaryFromMap(
                sourceUidMap = map,
                sysPackMap = histDaySysPackMap[dayStr].orEmpty(),
                sourceLabel = "netstats_hist"
            )
        }
        cachedHistSummaries = built
        return built
    }

    /**
     * 提取系统 netstats 中保留的过去多日（最高 366 天）真实流量，包含 WiFi/移动各自前后台与经代理隧道归因，
     * 开箱直接点亮「流量」的周 / 月 / 年趋势统计。
     */
    fun buildHistoricalDailyTraffic(): List<DailyTrendRecord> {
        val hist = getHistSummaries()
        if (hist.isEmpty()) return emptyList()
        val out = ArrayList<DailyTrendRecord>(hist.size)
        for ((dayStr, summary) in hist) {
            val real = summary.apps.filter { !it.isProxyApp }
            val base = if (real.isNotEmpty()) real else summary.apps
            val wFg = base.sumOf { it.wifiFgBytes }
            val wBg = base.sumOf { it.wifiBgBytes }
            val mFg = base.sumOf { it.mobileFgBytes }
            val mBg = base.sumOf { it.mobileBgBytes }
            val w = wFg + wBg
            val m = mFg + mBg
            val vpnW = base.sumOf { it.vpnWifiBytes }
            val vpnM = base.sumOf { it.vpnMobileBytes }
            if (w + m > 0L) {
                out.add(
                    DailyTrendRecord(
                        dateStr = dayStr,
                        source = "netstats_hist",
                        trafficTotalBytes = w + m,
                        trafficWifiBytes = w,
                        trafficMobileBytes = m,
                        trafficFgBytes = wFg + mFg,
                        trafficBgBytes = wBg + mBg,
                        trafficWifiFgBytes = wFg,
                        trafficWifiBgBytes = wBg,
                        trafficMobileFgBytes = mFg,
                        trafficMobileBgBytes = mBg,
                        trafficVpnWifiBytes = vpnW,
                        trafficVpnMobileBytes = vpnM,
                        trafficProxyRecoveredBytes = summary.proxyRecoveredBytes
                    )
                )
            }
        }
        return out.sortedBy { it.dateStr }
    }

    /**
     * 将已逐日独立穿透代理并拆解系统子包的每日 TrafficSummary 按「周 / 月 / 年」精准聚合，
     * 使周期应用排行与柱状图汇总逐字节对齐。
     */
    fun buildPeriodSummaries(sourceLabel: String = "Android netstats (tun0 穿透)"): Map<String, TrafficSummary> {
        val allDays = LinkedHashMap<String, TrafficSummary>()
        val todaySummary = buildSummary(sourceLabel)
        if (todaySummary.totalBytes > 0L) {
            allDays[todayIso] = todaySummary
        }
        for ((dayStr, s) in getHistSummaries()) {
            if (dayStr != todayIso && s.totalBytes > 0L) {
                allDays[dayStr] = s
            }
        }
        if (allDays.isEmpty()) return emptyMap()

        val weekCutoff = todayLocalDate.minusDays(6).format(DateTimeFormatter.ISO_LOCAL_DATE)
        val monthCutoff = todayLocalDate.minusDays(29).format(DateTimeFormatter.ISO_LOCAL_DATE)
        val yearCutoff = todayLocalDate.minusMonths(11).withDayOfMonth(1).format(DateTimeFormatter.ISO_LOCAL_DATE)

        val out = LinkedHashMap<String, TrafficSummary>(3)
        aggregatePeriod(allDays, weekCutoff, sourceLabel)?.let { out["week"] = it }
        aggregatePeriod(allDays, monthCutoff, sourceLabel)?.let { out["month"] = it }
        aggregatePeriod(allDays, yearCutoff, sourceLabel)?.let { out["year"] = it }
        return out
    }

    private fun aggregatePeriod(
        allDays: Map<String, TrafficSummary>,
        cutoffIso: String,
        sourceLabel: String
    ): TrafficSummary? {
        val matched = allDays.entries.filter { it.key >= cutoffIso && it.key <= todayIso }
        if (matched.isEmpty()) return null

        class MergedApp(
            val pkg: String,
            val appName: String,
            val isProxy: Boolean
        ) {
            var wFg = 0L
            var wBg = 0L
            var mFg = 0L
            var mBg = 0L
            var vpnTot = 0L
            var vpnW = 0L
            var vpnM = 0L
        }

        val byApp = LinkedHashMap<String, MergedApp>()
        var recTot = 0L
        var recW = 0L
        var recM = 0L

        for ((_, daySummary) in matched) {
            recTot += daySummary.proxyRecoveredBytes
            recW += daySummary.proxyRecoveredWifiBytes
            recM += daySummary.proxyRecoveredMobileBytes
            for (app in daySummary.apps) {
                val key = "${app.packageName}|${app.appName}|${app.isProxyApp}"
                val acc = byApp.getOrPut(key) { MergedApp(app.packageName, app.appName, app.isProxyApp) }
                acc.wFg += app.wifiFgBytes
                acc.wBg += app.wifiBgBytes
                acc.mFg += app.mobileFgBytes
                acc.mBg += app.mobileBgBytes
                acc.vpnTot += app.vpnTunnelBytes
                acc.vpnW += app.vpnWifiBytes
                acc.vpnM += app.vpnMobileBytes
            }
        }

        val items = byApp.values
            .map { a ->
                AppTrafficItem(
                    packageName = a.pkg,
                    appName = a.appName,
                    wifiFgBytes = a.wFg,
                    wifiBgBytes = a.wBg,
                    mobileFgBytes = a.mFg,
                    mobileBgBytes = a.mBg,
                    isProxyApp = a.isProxy,
                    vpnTunnelBytes = a.vpnTot,
                    vpnWifiBytes = a.vpnW,
                    vpnMobileBytes = a.vpnM
                )
            }
            .filter { it.totalBytes > 0L }
            .sortedByDescending { it.totalBytes }

        val wifiTot = items.sumOf { it.wifiTotalBytes }
        val mobTot = items.sumOf { it.mobileTotalBytes }
        val fgTot = items.sumOf { it.fgBytes }
        val bgTot = items.sumOf { it.bgBytes }
        val proxyResidual = items.filter { it.isProxyApp }.sumOf { it.totalBytes }

        return TrafficSummary(
            totalBytes = wifiTot + mobTot,
            wifiTotalBytes = wifiTot,
            mobileTotalBytes = mobTot,
            foregroundTotalBytes = fgTot,
            backgroundTotalBytes = bgTot,
            apps = items,
            proxyRecoveredBytes = recTot,
            proxyResidualBytes = proxyResidual,
            trafficSource = sourceLabel,
            proxyRecoveredWifiBytes = recW,
            proxyRecoveredMobileBytes = recM,
            coveredDays = matched.size,
            localHttpProxyNote = detectedLocalHttpProxy
        )
    }

    fun isProxyApp(uid: Int?, packageName: String, appName: String): Boolean {
        if (uid != null) {
            val appId = uid % 100_000
            if (uid in activeVpnOwnerUids || appId in activeVpnOwnerUids || appId in vpnServiceUids) {
                return true
            }
        }
        if (packageName in vpnServicePackages) return true
        return isKnownProxyKeyword(packageName, appName)
    }

    fun buildSummary(sourceLabel: String = "netstats (tun0 穿透)"): TrafficSummary {
        cachedTodaySummary?.let {
            return if (it.trafficSource == sourceLabel) it else it.copy(trafficSource = sourceLabel)
        }
        val built = buildSummaryFromMap(uidMap, todaySysPackMap, sourceLabel)
        cachedTodaySummary = built
        return built
    }

    private fun buildSummaryFromMap(
        sourceUidMap: Map<Int, TrafficAcc>,
        sysPackMap: Map<String, TrafficAcc>,
        sourceLabel: String
    ): TrafficSummary {
        if (sourceUidMap.isEmpty()) {
            return TrafficSummary(0L, 0L, 0L, 0L, 0L, emptyList(), 0L, 0L, sourceLabel, 0L, 0L, 0, detectedLocalHttpProxy)
        }

        class ResolvedRow(
            val uid: Int,
            val pkg: String,
            var appName: String,
            val isProxy: Boolean,
            var wifiFg: Long,
            var wifiBg: Long,
            var mobFg: Long,
            var mobBg: Long,
            var vpnWifiBytes: Long,
            var vpnMobBytes: Long
        )

        val isProxyByUid = HashMap<Int, Boolean>(sourceUidMap.size)
        val infoByUid = HashMap<Int, Pair<String, String>>(sourceUidMap.size)
        var proxyPhysWifiSum = 0L
        var proxyPhysMobSum = 0L
        var allPhysWifiSum = 0L
        var allPhysMobSum = 0L

        for ((uid, acc) in sourceUidMap) {
            val (pkg, name) = resolveUid(uid)
            infoByUid[uid] = pkg to name
            val proxy = isProxyApp(uid, pkg, name)
            isProxyByUid[uid] = proxy
            val pw = acc.physWifiFg + acc.physWifiBg
            val pmVal = acc.physMobFg + acc.physMobBg
            allPhysWifiSum += pw
            allPhysMobSum += pmVal
            if (proxy) {
                proxyPhysWifiSum += pw
                proxyPhysMobSum += pmVal
            }
        }

        // 未标明底层传输类型（transports={4}）的 tun0 流量按当日代理物理 WiFi/移动占比切分
        val wifiShareForGen = when {
            proxyPhysWifiSum + proxyPhysMobSum > 0L ->
                proxyPhysWifiSum.toDouble() / (proxyPhysWifiSum + proxyPhysMobSum).toDouble()
            allPhysWifiSum + allPhysMobSum > 0L ->
                allPhysWifiSum.toDouble() / (allPhysWifiSum + allPhysMobSum).toDouble()
            else -> 1.0
        }.coerceIn(0.0, 1.0)

        var totalRecoveredWifi = 0L
        var totalRecoveredMob = 0L
        val rows = ArrayList<ResolvedRow>(sourceUidMap.size + sysPackMap.size)

        for ((uid, acc) in sourceUidMap) {
            val (pkg, name) = infoByUid[uid] ?: ("uid:$uid" to "UID $uid")
            val proxy = isProxyByUid[uid] == true

            var wFg = acc.physWifiFg
            var wBg = acc.physWifiBg
            var mFg = acc.physMobFg
            var mBg = acc.physMobBg
            val tunW = acc.tunWifiFg + acc.tunWifiBg
            val tunM = acc.tunMobFg + acc.tunMobBg
            val tunG = acc.tunGenFg + acc.tunGenBg
            var genW = 0L
            var genM = 0L

            if (!proxy) {
                // 1. 分方向（RX / TX 各自独立比较）补齐未完成 migrateTun 的 WiFi 隧道差额
                val deltaWRx = max(0L, acc.tunWifiRx - acc.physWifiRx)
                val deltaWTx = max(0L, acc.tunWifiTx - acc.physWifiTx)
                val deltaW = deltaWRx + deltaWTx
                if (deltaW > 0L && tunW > 0L) {
                    val fgRatio = acc.tunWifiFg.toDouble() / tunW.toDouble()
                    val addFg = (deltaW * fgRatio).roundToLong()
                    wFg += addFg
                    wBg += (deltaW - addFg)
                    totalRecoveredWifi += deltaW
                }
                // 2. 分方向（RX / TX 各自独立比较）补齐未完成 migrateTun 的移动网络隧道差额
                val deltaMRx = max(0L, acc.tunMobRx - acc.physMobRx)
                val deltaMTx = max(0L, acc.tunMobTx - acc.physMobTx)
                val deltaM = deltaMRx + deltaMTx
                if (deltaM > 0L && tunM > 0L) {
                    val fgRatio = acc.tunMobFg.toDouble() / tunM.toDouble()
                    val addFg = (deltaM * fgRatio).roundToLong()
                    mFg += addFg
                    mBg += (deltaM - addFg)
                    totalRecoveredMob += deltaM
                }
                // 3. 还原未绑定 underlyingNetworks 的通用 tun0 流量（transports={4} 场景）
                if (tunG > 0L) {
                    genW = (tunG * wifiShareForGen).roundToLong()
                    genM = tunG - genW
                    val fgRatio = acc.tunGenFg.toDouble() / tunG.toDouble()
                    val addWFg = (genW * fgRatio).roundToLong()
                    val addMFg = (genM * fgRatio).roundToLong()
                    wFg += addWFg
                    wBg += (genW - addWFg)
                    mFg += addMFg
                    mBg += (genM - addMFg)
                    totalRecoveredWifi += genW
                    totalRecoveredMob += genM
                }
            }

            val finalWifi = wFg + wBg
            val finalMob = mFg + mBg
            val vpnW = if (proxy) 0L else min(finalWifi, tunW + genW)
            val vpnM = if (proxy) 0L else min(finalMob, tunM + genM)

            rows.add(
                ResolvedRow(
                    uid = uid,
                    pkg = pkg,
                    appName = name,
                    isProxy = proxy,
                    wifiFg = wFg,
                    wifiBg = wBg,
                    mobFg = mFg,
                    mobBg = mBg,
                    vpnWifiBytes = vpnW,
                    vpnMobBytes = vpnM
                )
            )
        }

        // 从代理应用的物理流量中等额扣除已还原给真实应用的未迁移 tun0 字节，避免总流量重复统计
        val proxyRows = rows.filter { it.isProxy }
        if (proxyRows.isNotEmpty() && (totalRecoveredWifi > 0L || totalRecoveredMob > 0L)) {
            val totalPW = proxyRows.sumOf { it.wifiFg + it.wifiBg }
            if (totalPW > 0L && totalRecoveredWifi > 0L) {
                val deductTotal = min(totalPW, totalRecoveredWifi)
                for (pr in proxyRows) {
                    val pw = pr.wifiFg + pr.wifiBg
                    if (pw <= 0L) continue
                    val deduct = (deductTotal * (pw.toDouble() / totalPW.toDouble())).roundToLong().coerceAtMost(pw)
                    val bgDeduct = min(pr.wifiBg, deduct)
                    val fgDeduct = min(pr.wifiFg, deduct - bgDeduct)
                    pr.wifiBg = max(0L, pr.wifiBg - bgDeduct)
                    pr.wifiFg = max(0L, pr.wifiFg - fgDeduct)
                }
            }
            val totalPM = proxyRows.sumOf { it.mobFg + it.mobBg }
            if (totalPM > 0L && totalRecoveredMob > 0L) {
                val deductTotal = min(totalPM, totalRecoveredMob)
                for (pr in proxyRows) {
                    val pmVal = pr.mobFg + pr.mobBg
                    if (pmVal <= 0L) continue
                    val deduct = (deductTotal * (pmVal.toDouble() / totalPM.toDouble())).roundToLong().coerceAtMost(pmVal)
                    val bgDeduct = min(pr.mobBg, deduct)
                    val fgDeduct = min(pr.mobFg, deduct - bgDeduct)
                    pr.mobBg = max(0L, pr.mobBg - bgDeduct)
                    pr.mobFg = max(0L, pr.mobFg - fgDeduct)
                }
            }
        }

        // 利用 OriginOS Pack stats 将 uid=1000（Android 系统）精准拆解为真实系统子组件（总量严格守恒，不重算）
        val sysRow = rows.firstOrNull { it.uid == 1000 && !it.isProxy }
        if (sysRow != null && sysPackMap.isNotEmpty()) {
            val subRows = ArrayList<ResolvedRow>(sysPackMap.size)
            for ((pack, pAcc) in sysPackMap) {
                var pwFg = pAcc.physWifiFg
                var pwBg = pAcc.physWifiBg
                var pmFg = pAcc.physMobFg
                var pmBg = pAcc.physMobBg
                val pTunW = pAcc.tunWifiFg + pAcc.tunWifiBg
                val pTunM = pAcc.tunMobFg + pAcc.tunMobBg
                val pTunG = pAcc.tunGenFg + pAcc.tunGenBg
                var pGenW = 0L
                var pGenM = 0L

                val dW = max(0L, pAcc.tunWifiRx - pAcc.physWifiRx) + max(0L, pAcc.tunWifiTx - pAcc.physWifiTx)
                if (dW > 0L && pTunW > 0L) {
                    val r = pAcc.tunWifiFg.toDouble() / pTunW.toDouble()
                    val addFg = (dW * r).roundToLong()
                    pwFg += addFg
                    pwBg += (dW - addFg)
                }
                val dM = max(0L, pAcc.tunMobRx - pAcc.physMobRx) + max(0L, pAcc.tunMobTx - pAcc.physMobTx)
                if (dM > 0L && pTunM > 0L) {
                    val r = pAcc.tunMobFg.toDouble() / pTunM.toDouble()
                    val addFg = (dM * r).roundToLong()
                    pmFg += addFg
                    pmBg += (dM - addFg)
                }
                if (pTunG > 0L) {
                    pGenW = (pTunG * wifiShareForGen).roundToLong()
                    pGenM = pTunG - pGenW
                    val r = pAcc.tunGenFg.toDouble() / pTunG.toDouble()
                    val addWFg = (pGenW * r).roundToLong()
                    val addMFg = (pGenM * r).roundToLong()
                    pwFg += addWFg
                    pwBg += (pGenW - addWFg)
                    pmFg += addMFg
                    pmBg += (pGenM - addMFg)
                }
                if (pwFg + pwBg + pmFg + pmBg <= 0L) continue
                val fW = pwFg + pwBg
                val fM = pmFg + pmBg
                subRows.add(
                    ResolvedRow(
                        uid = 1000,
                        pkg = pack,
                        appName = resolveSystemSubPackageName(pack),
                        isProxy = false,
                        wifiFg = pwFg,
                        wifiBg = pwBg,
                        mobFg = pmFg,
                        mobBg = pmBg,
                        vpnWifiBytes = min(fW, pTunW + pGenW),
                        vpnMobBytes = min(fM, pTunM + pGenM)
                    )
                )
            }

            if (subRows.isNotEmpty()) {
                // 确保拆分子包总和绝不超过父行 uid=1000（按 WiFi / 移动分别钳位）
                val parentW = sysRow.wifiFg + sysRow.wifiBg
                val subW = subRows.sumOf { it.wifiFg + it.wifiBg }
                if (subW > parentW && subW > 0L) {
                    val scale = parentW.toDouble() / subW.toDouble()
                    for (sr in subRows) {
                        sr.wifiFg = (sr.wifiFg * scale).roundToLong()
                        sr.wifiBg = (sr.wifiBg * scale).roundToLong()
                        sr.vpnWifiBytes = min(sr.vpnWifiBytes, sr.wifiFg + sr.wifiBg)
                    }
                }
                val parentM = sysRow.mobFg + sysRow.mobBg
                val subM = subRows.sumOf { it.mobFg + it.mobBg }
                if (subM > parentM && subM > 0L) {
                    val scale = parentM.toDouble() / subM.toDouble()
                    for (sr in subRows) {
                        sr.mobFg = (sr.mobFg * scale).roundToLong()
                        sr.mobBg = (sr.mobBg * scale).roundToLong()
                        sr.vpnMobBytes = min(sr.vpnMobBytes, sr.mobFg + sr.mobBg)
                    }
                }

                // 从 uid=1000 父行扣除已拆分字节，保留未归包原生/直连部分
                val usedWFg = subRows.sumOf { it.wifiFg }
                val usedWBg = subRows.sumOf { it.wifiBg }
                val usedMFg = subRows.sumOf { it.mobFg }
                val usedMBg = subRows.sumOf { it.mobBg }
                val remWTotal = max(0L, parentW - (usedWFg + usedWBg))
                val remMTotal = max(0L, parentM - (usedMFg + usedMBg))
                val remWFg = min(remWTotal, max(0L, sysRow.wifiFg - usedWFg))
                val remWBg = remWTotal - remWFg
                val remMFg = min(remMTotal, max(0L, sysRow.mobFg - usedMFg))
                val remMBg = remMTotal - remMFg

                sysRow.wifiFg = remWFg
                sysRow.wifiBg = remWBg
                sysRow.mobFg = remMFg
                sysRow.mobBg = remMBg
                sysRow.vpnWifiBytes = min(remWTotal, max(0L, sysRow.vpnWifiBytes - subRows.sumOf { it.vpnWifiBytes }))
                sysRow.vpnMobBytes = min(remMTotal, max(0L, sysRow.vpnMobBytes - subRows.sumOf { it.vpnMobBytes }))
                sysRow.appName = "Android 系统（原生直连/未归包）"

                rows.addAll(subRows)
            }
        }

        val items = rows
            .map { r ->
                AppTrafficItem(
                    packageName = r.pkg,
                    appName = r.appName,
                    wifiFgBytes = r.wifiFg,
                    wifiBgBytes = r.wifiBg,
                    mobileFgBytes = r.mobFg,
                    mobileBgBytes = r.mobBg,
                    isProxyApp = r.isProxy,
                    vpnTunnelBytes = r.vpnWifiBytes + r.vpnMobBytes,
                    vpnWifiBytes = r.vpnWifiBytes,
                    vpnMobileBytes = r.vpnMobBytes
                )
            }
            .filter { it.totalBytes > 0L }
            .sortedByDescending { it.totalBytes }

        val wifiTot = items.sumOf { it.wifiTotalBytes }
        val mobTot = items.sumOf { it.mobileTotalBytes }
        val fgTot = items.sumOf { it.fgBytes }
        val bgTot = items.sumOf { it.bgBytes }
        val proxyResidual = items.filter { it.isProxyApp }.sumOf { it.totalBytes }

        return TrafficSummary(
            totalBytes = wifiTot + mobTot,
            wifiTotalBytes = wifiTot,
            mobileTotalBytes = mobTot,
            foregroundTotalBytes = fgTot,
            backgroundTotalBytes = bgTot,
            apps = items,
            proxyRecoveredBytes = totalRecoveredWifi + totalRecoveredMob,
            proxyResidualBytes = proxyResidual,
            trafficSource = sourceLabel,
            proxyRecoveredWifiBytes = totalRecoveredWifi,
            proxyRecoveredMobileBytes = totalRecoveredMob,
            coveredDays = 1,
            localHttpProxyNote = detectedLocalHttpProxy
        )
    }

    private fun resolveSystemSubPackageName(pack: String): String = when (pack) {
        "com.vivo.vdfs" -> "vivo 跨端互联 (vdfs)"
        "system_server" -> "系统核心 (system_server)"
        "com.vivo.ai.gptagent" -> "蓝心小V (gptagent)"
        "com.vivo.abe" -> "vivo 智能引擎 (abe)"
        "com.mediatek.location.lppe.main" -> "联发科定位服务 (lppe)"
        "com.vivo.assistant" -> "蓝心/Jovi 助手"
        "com.vivo.healthservice" -> "vivo 健康服务"
        "com.vivo.sps" -> "系统后台管家 (sps)"
        "com.vivo.vms" -> "vivo 系统消息服务 (vms)"
        "com.vivo.voicewakeup" -> "语音唤醒服务"
        "com.vivo.aiengine" -> "AI 引擎 (aiengine)"
        "com.vivo.pem" -> "耗电管理 (pem)"
        "com.vivo.pie" -> "系统功耗服务 (pie)"
        "com.vivo.daemonService" -> "系统守护服务"
        "com.vivo.nightpearl" -> "息屏显示 (nightpearl)"
        else -> {
            val resolved = resolveAppName(pack)
            if (resolved == pack) "系统组件 ($pack)" else "$resolved（系统）"
        }
    }

    private fun resolveAppName(pkg: String): String {
        if (pkg.isBlank()) return "系统"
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

    private fun resolveUid(uid: Int): Pair<String, String> {
        uidNameCache[uid]?.let { return it }
        val userId = uid / 100_000
        val appId = uid % 100_000
        val res = when (appId) {
            0 -> "root" to "系统内核 (root)"
            1000 -> "android" to "Android 系统"
            1001 -> "com.android.phone" to "电话 / 通信服务"
            1010 -> "wifi" to "Wi-Fi 服务"
            1027 -> "nfc" to "NFC 服务"
            1073 -> "networkstack" to "系统网络栈"
            else -> {
                val pkgs = runCatching { pm.getPackagesForUid(appId) }.getOrNull()
                val primaryPkg = pkgs?.firstOrNull()
                if (primaryPkg != null) {
                    val baseName = resolveAppName(primaryPkg)
                    val displayName = when {
                        userId == 999 -> "$baseName (双开)"
                        userId > 0 -> "$baseName (分身$userId)"
                        else -> baseName
                    }
                    primaryPkg to displayName
                } else {
                    "uid:$uid" to "UID $uid"
                }
            }
        }
        uidNameCache[uid] = res
        return res
    }

    companion object {
        private const val SEC_NONE = 0
        private const val SEC_UID = 1
        private const val SEC_PACK = 2

        private const val CH_IGNORE = 0
        private const val CH_PHYS_WIFI = 1
        private const val CH_PHYS_MOB = 2
        private const val CH_TUN_WIFI = 3
        private const val CH_TUN_MOB = 4
        private const val CH_TUN_GEN = 5

        private val RX_IDENT = Regex("""ident=\[(.*?)]""")
        private val RX_UID = Regex("""\buid=(\d+)""")
        private val RX_PACK = Regex("""\bpack=(\S+)""")
        private val RX_SET = Regex("""\bset=(\w+)""")
        private val RX_TAG = Regex("""\btag=(\S+)""")
        private val RX_NET_TYPE = Regex("""type=(-?\d+)""")
        private val RX_NET_TRANSPORTS = Regex("""transports=\{([^}]*)\}""")
        private val RX_NET_ST = Regex("""st=(\d+)\s+rb=(\d+)\s+rp=\d+\s+tb=(\d+)""")
        private val RX_OWNER_UID = Regex("""(?i)\bownerUid\s*[:=]\s*(\d+)""")
        private val RX_VPN_PKG = Regex("""(?:package=|VPN:)([a-zA-Z0-9_.\-]+)""")
        private val RX_HTTP_PROXY = Regex("""HttpProxy:\s*\[([^\]]+)]\s*(\d+)""")

        private val PROXY_KEYWORDS = listOf(
            "flclash", "clash", "mihomo", "singbox", "sing-box", "sing_box",
            "v2ray", "nekobox", "nekoray", "hiddify", "karing", "surfboard",
            "shadowsocks", "trojan", "xray", "bettbox", "sagernet", "exclave",
            "daed", "box4magisk", "metaforandroid", "shadowrocket", "stash",
            "kitsunebi", "v2box", "matsuri", "anxray", "bifrostv", "wireguard",
            "tailscale", "mullvad", "adguard", "follow.clash"
        )

        fun isKnownProxyKeyword(pkg: String, appName: String): Boolean {
            val hay = "${pkg.lowercase(Locale.US)} ${appName.lowercase(Locale.US)}"
            return PROXY_KEYWORDS.any { hay.contains(it) }
        }

        /**
         * 统一活跃 VPN 宿主与本地 HTTP 代理识别命令片段（兼容 Android 12~17）。
         */
        fun buildShellVpnOwnerSnippet(): String =
            """dumpsys connectivity 2>/dev/null | grep -E "VPN:|OwnerUid:|ownerUid=|VpnTransportInfo|VpnInfo|HttpProxy:" | head -n 30"""

        /**
         * 统一全量 netstats 采集命令片段（全程只读管道，零设备落盘）：
         * 单遍流式扫描 dumpsys netstats detail full 的 UID stats 与 OriginOS Pack stats（最高 366 天），
         * 保留 RX/TX 分向字节以实现精确单向 tun0 补齐与 uid=1000 系统子组件实名拆账。
         */
        fun buildShellNetstatsSnippet(todayStartEpochSec: Long): String = """
            if command -v awk >/dev/null 2>&1; then
              dumpsys netstats detail full 2>/dev/null | awk -v ts="$todayStartEpochSec" '
                /^UID stats:/ { sec=1; seen=1; next }
                /^UID tag stats:/ { sec=0; next }
                /^Pack stats:/ { sec=2; next }
                /^Pack tag stats:/ { exit }
                sec==0 { next }
                /ident=/ {
                  ch=0; uid=-1; fg=0; pack=""
                  if (index(${'$'}0, "tag=0x0") > 0 && index(${'$'}0, "set=ALL") == 0) {
                    n=split(${'$'}0, a, " ")
                    for (i=1; i<=n; i++) {
                      if (substr(a[i],1,4)=="uid=") uid=substr(a[i],5)+0
                      else if (a[i]=="set=FOREGROUND") fg=1
                      else if (sec==2 && substr(a[i],1,5)=="pack=") pack=substr(a[i],6)
                    }
                    if ((sec==1 && uid >= 0) || (sec==2 && uid == 1000 && pack != "")) {
                      isvpn=(index(${'$'}0,"type=17")>0 || index(${'$'}0,"transports={4")>0 || index(${'$'}0,", 4}")>0 || index(${'$'}0,",4}")>0 || index(${'$'}0,", 4,")>0 || index(${'$'}0,",4,")>0)
                      hasw=(index(${'$'}0,"transports={1")>0 || index(${'$'}0,", 1}")>0 || index(${'$'}0,",1}")>0 || index(${'$'}0,", 1,")>0 || index(${'$'}0,",1,")>0)
                      hasm=(index(${'$'}0,"transports={0")>0 || index(${'$'}0,", 0}")>0 || index(${'$'}0,",0}")>0 || index(${'$'}0,", 0,")>0 || index(${'$'}0,",0,")>0)
                      if (isvpn && hasw) ch=3
                      else if (isvpn && hasm) ch=4
                      else if (isvpn) ch=5
                      else if (index(${'$'}0,"type=1,")>0 || index(${'$'}0,"type=1}")>0 || hasw) ch=1
                      else if (index(${'$'}0,"type=0,")>0 || index(${'$'}0,"type=0}")>0 || hasm) ch=2
                    }
                  }
                  next
                }
                ch > 0 && /st=/ {
                  n=split(${'$'}0, a, " "); st=0; rb=0; tb=0
                  for (i=1; i<=n; i++) {
                    if (substr(a[i],1,3)=="st=") st=substr(a[i],4)+0
                    else if (substr(a[i],1,3)=="rb=") rb=substr(a[i],4)+0
                    else if (substr(a[i],1,3)=="tb=") tb=substr(a[i],4)+0
                  }
                  if ((rb + tb) > 0 && st > 0) {
                    if (st >= ts) {
                      off = int((st - ts) / 86400)
                    } else {
                      off = -int((ts - st - 1) / 86400) - 1
                    }
                    if (off >= -366 && off <= 0) {
                      if (sec==1) {
                        k = off "|" uid "|" ch "|" fg
                        urx[k] += rb; utx[k] += tb
                      } else {
                        k = off "|" pack "|" ch "|" fg
                        prx[k] += rb; ptx[k] += tb
                      }
                    }
                  }
                }
                END {
                  if (!seen) exit 2
                  for (k in urx) printf "N|%s|%.0f|%.0f\n", k, urx[k], utx[k]
                  for (k in prx) printf "P|%s|%.0f|%.0f\n", k, prx[k], ptx[k]
                }' || dumpsys netstats detail 2>/dev/null
            else
              dumpsys netstats detail 2>/dev/null
            fi
        """.trimIndent()
    }
}
