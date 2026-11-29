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

// 跨机型 VPN / 代理流量穿透与真实应用归因引擎：
// 1. 通过三路信号精准识别 VPN / 代理应用（FlClash / Clash / Mihomo / Bettbox / sing-box / v2rayNG / NekoBox 等）：
//    - Android 系统 android.net.VpnService 服务声明查询（零猜测，自动覆盖所有已安装 VPN 客户端）
//    - dumpsys connectivity 中的活跃 VpnInfo ownerUid
//    - 常见代理内核/包名关键字兜底
// 2. 流式解析 dumpsys netstats detail，同时统计物理接口（type=1 WiFi / type=0 移动）与 VPN 隧道（type=17 tun0）：
//    - 若系统未完成 migrateTun（例如 FlClash 未绑定 underlyingNetworks 产生 transports={4}，或部分隧道未迁移），
//      直接把 tun0 上的未迁移流量按原前/后台比例还原给真实应用，并从代理应用物理流量中等额扣除（总量守恒不重复计费）
//    - 为真实应用标注经代理隧道传输的字节数（vpnTunnelBytes），为代理应用标注 isProxyApp=true 以便默认剥离不占榜首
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

    private class UidTrafficAcc(val uid: Int) {
        var physWifiFg: Long = 0L
        var physWifiBg: Long = 0L
        var physMobFg: Long = 0L
        var physMobBg: Long = 0L

        var tunWifiFg: Long = 0L
        var tunWifiBg: Long = 0L
        var tunMobFg: Long = 0L
        var tunMobBg: Long = 0L
        var tunGenFg: Long = 0L
        var tunGenBg: Long = 0L
    }

    // 流式解析状态（同时收集今日逐应用明细 + 系统 netstats 保留的全部历史日期真实流量汇总，用于周/月/年统计）
    private var inUidStats = false
    private var curChannel = CH_IGNORE
    private var curUid = -1
    private var curFg = false
    private val uidMap = HashMap<Int, UidTrafficAcc>()
    private val histDayUidMap = HashMap<String, HashMap<Int, UidTrafficAcc>>()
    private val zone = ZoneId.systemDefault()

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
        // 也兼容 "VpnInfo{ownerUid=10175" 或 "package=com.follow.clash"
        for (m in RX_VPN_PKG.findAll(line)) {
            val pkg = m.groupValues[1]
            runCatching { pm.getApplicationInfo(pkg, 0).uid }.getOrNull()?.let { u ->
                activeVpnOwnerUids.add(u % 100_000)
            }
        }
    }

    fun feedNetstatsLine(line: String) {
        val trimmed = line.trim()
        if (trimmed.startsWith("UID stats:")) {
            inUidStats = true
            return
        }
        if (trimmed.startsWith("UID tag stats:")) {
            inUidStats = false
            curChannel = CH_IGNORE
            return
        }
        if (!inUidStats) return

        if (trimmed.startsWith("ident=")) {
            val hm = RX_NET_HDR.find(trimmed)
            if (hm == null) {
                curChannel = CH_IGNORE
                return
            }
            val identStr = hm.groupValues[1]
            val uid = hm.groupValues[2].toIntOrNull() ?: -1
            val setStr = hm.groupValues[3]
            val tagStr = hm.groupValues[4]
            if (tagStr != "0x0" || uid < 0) {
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
                typeVal == 1 -> CH_PHYS_WIFI
                typeVal == 0 -> CH_PHYS_MOB
                else -> CH_IGNORE
            }
            curUid = uid
            curFg = setStr.equals("FOREGROUND", ignoreCase = true)
            return
        }

        if (curChannel != CH_IGNORE && trimmed.startsWith("st=")) {
            val sm = RX_NET_ST.find(trimmed) ?: return
            val stSec = sm.groupValues[1].toLongOrNull() ?: return
            val rx = sm.groupValues[2].toLongOrNull() ?: 0L
            val tx = sm.groupValues[3].toLongOrNull() ?: 0L
            val total = rx + tx
            if (total <= 0L) return

            if (stSec in todayStartEpochSec until todayEndEpochSec) {
                val acc = uidMap.getOrPut(curUid) { UidTrafficAcc(curUid) }
                accumulateChannel(acc, curChannel, curFg, total)
            } else if (stSec < todayStartEpochSec && stSec >= todayStartEpochSec - 45L * 86_400L) {
                val dayStr = Instant.ofEpochSecond(stSec).atZone(zone).toLocalDate()
                    .format(DateTimeFormatter.ISO_LOCAL_DATE)
                val dayUids = histDayUidMap.getOrPut(dayStr) { HashMap() }
                val acc = dayUids.getOrPut(curUid) { UidTrafficAcc(curUid) }
                accumulateChannel(acc, curChannel, curFg, total)
            }
        }
    }

    private fun accumulateChannel(acc: UidTrafficAcc, channel: Int, fg: Boolean, bytes: Long) {
        when (channel) {
            CH_PHYS_WIFI -> if (fg) acc.physWifiFg += bytes else acc.physWifiBg += bytes
            CH_PHYS_MOB -> if (fg) acc.physMobFg += bytes else acc.physMobBg += bytes
            CH_TUN_WIFI -> if (fg) acc.tunWifiFg += bytes else acc.tunWifiBg += bytes
            CH_TUN_MOB -> if (fg) acc.tunMobFg += bytes else acc.tunMobBg += bytes
            CH_TUN_GEN -> if (fg) acc.tunGenFg += bytes else acc.tunGenBg += bytes
        }
    }

    /**
     * 提取系统 netstats 中保留的过去多日真实流量（剥离代理转发），开箱直接点亮「流量」的周/月统计。
     */
    fun buildHistoricalDailyTraffic(): List<DailyTrendRecord> {
        if (histDayUidMap.isEmpty()) return emptyList()
        val out = ArrayList<DailyTrendRecord>(histDayUidMap.size)
        for ((dayStr, map) in histDayUidMap) {
            val summary = buildSummaryFromMap(map, "netstats_hist")
            val real = summary.apps.filter { !it.isProxyApp }
            val base = if (real.isNotEmpty()) real else summary.apps
            val w = base.sumOf { it.wifiFgBytes + it.wifiBgBytes }
            val m = base.sumOf { it.mobileFgBytes + it.mobileBgBytes }
            val fg = base.sumOf { it.fgBytes }
            val bg = base.sumOf { it.bgBytes }
            if (w + m > 0L) {
                out.add(
                    DailyTrendRecord(
                        dateStr = dayStr,
                        source = "netstats_hist",
                        trafficTotalBytes = w + m,
                        trafficWifiBytes = w,
                        trafficMobileBytes = m,
                        trafficFgBytes = fg,
                        trafficBgBytes = bg
                    )
                )
            }
        }
        return out.sortedBy { it.dateStr }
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

    fun buildSummary(sourceLabel: String = "netstats (tun0 穿透)"): TrafficSummary =
        buildSummaryFromMap(uidMap, sourceLabel)

    private fun buildSummaryFromMap(
        sourceUidMap: Map<Int, UidTrafficAcc>,
        sourceLabel: String
    ): TrafficSummary {
        if (sourceUidMap.isEmpty()) {
            return TrafficSummary(0L, 0L, 0L, 0L, 0L, emptyList(), 0L, 0L, sourceLabel)
        }

        class ResolvedRow(
            val uid: Int,
            val pkg: String,
            val appName: String,
            val isProxy: Boolean,
            var wifiFg: Long,
            var wifiBg: Long,
            var mobFg: Long,
            var mobBg: Long,
            val vpnTunnelBytes: Long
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
            val pm = acc.physMobFg + acc.physMobBg
            allPhysWifiSum += pw
            allPhysMobSum += pm
            if (proxy) {
                proxyPhysWifiSum += pw
                proxyPhysMobSum += pm
            }
        }

        // 未标明底层传输类型（transports={4}）的 tun0 流量按代理物理 WiFi/移动占比切分
        val wifiShareForGen = when {
            proxyPhysWifiSum + proxyPhysMobSum > 0L ->
                proxyPhysWifiSum.toDouble() / (proxyPhysWifiSum + proxyPhysMobSum).toDouble()
            allPhysWifiSum + allPhysMobSum > 0L ->
                allPhysWifiSum.toDouble() / (allPhysWifiSum + allPhysMobSum).toDouble()
            else -> 1.0
        }.coerceIn(0.0, 1.0)

        var totalRecoveredWifi = 0L
        var totalRecoveredMob = 0L
        val rows = ArrayList<ResolvedRow>(sourceUidMap.size)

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
            val tunTotal = tunW + tunM + tunG

            if (!proxy) {
                // 1. 补齐未完成 migrateTun 的 WiFi 隧道差额
                val physW = wFg + wBg
                if (tunW > physW) {
                    val delta = tunW - physW
                    val fgRatio = acc.tunWifiFg.toDouble() / tunW.toDouble()
                    val addFg = (delta * fgRatio).roundToLong()
                    wFg += addFg
                    wBg += (delta - addFg)
                    totalRecoveredWifi += delta
                }
                // 2. 补齐未完成 migrateTun 的移动网络隧道差额
                val physM = mFg + mBg
                if (tunM > physM) {
                    val delta = tunM - physM
                    val fgRatio = acc.tunMobFg.toDouble() / tunM.toDouble()
                    val addFg = (delta * fgRatio).roundToLong()
                    mFg += addFg
                    mBg += (delta - addFg)
                    totalRecoveredMob += delta
                }
                // 3. 还原未绑定 underlyingNetworks 的通用 tun0 流量（FlClash 常见 transports={4} 场景）
                if (tunG > 0L) {
                    val addW = (tunG * wifiShareForGen).roundToLong()
                    val addM = tunG - addW
                    val fgRatio = acc.tunGenFg.toDouble() / tunG.toDouble()
                    val addWFg = (addW * fgRatio).roundToLong()
                    val addMFg = (addM * fgRatio).roundToLong()
                    wFg += addWFg
                    wBg += (addW - addWFg)
                    mFg += addMFg
                    mBg += (addM - addMFg)
                    totalRecoveredWifi += addW
                    totalRecoveredMob += addM
                }
            }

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
                    vpnTunnelBytes = if (proxy) 0L else tunTotal
                )
            )
        }

        // 从代理应用的物理流量中等额扣除已还原给真实应用的 tun0 字节，避免总流量重复统计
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
                    vpnTunnelBytes = r.vpnTunnelBytes
                )
            }
            .filter { it.totalBytes > 0L }
            .sortedByDescending { it.totalBytes }

        val wifiTot = items.sumOf { it.wifiFgBytes + it.wifiBgBytes }
        val mobTot = items.sumOf { it.mobileFgBytes + it.mobileBgBytes }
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
            trafficSource = sourceLabel
        )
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
        private const val CH_IGNORE = 0
        private const val CH_PHYS_WIFI = 1
        private const val CH_PHYS_MOB = 2
        private const val CH_TUN_WIFI = 3
        private const val CH_TUN_MOB = 4
        private const val CH_TUN_GEN = 5

        private val RX_NET_HDR = Regex("""ident=\[(.*?)]\s+uid=(\d+)\s+set=(\w+)\s+tag=(\S+)""")
        private val RX_NET_TYPE = Regex("""type=(-?\d+)""")
        private val RX_NET_TRANSPORTS = Regex("""transports=\{([^}]*)\}""")
        private val RX_NET_ST = Regex("""st=(\d+)\s+rb=(\d+)\s+rp=\d+\s+tb=(\d+)""")
        private val RX_OWNER_UID = Regex("""ownerUid=(\d+)""")
        private val RX_VPN_PKG = Regex("""package=([a-zA-Z0-9_.\-]+)""")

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
    }
}
