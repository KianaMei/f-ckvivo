package dev.ganvivo.powerinsight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ganvivo.powerinsight.data.DailyTrendRecord
import dev.ganvivo.powerinsight.data.PowerSnapshot
import dev.ganvivo.powerinsight.ui.components.KeyValueLine
import dev.ganvivo.powerinsight.ui.components.StatusPill
import dev.ganvivo.powerinsight.util.UnitFormatter
import java.util.Locale

enum class OverviewCardTopic(val title: String) {
    DRAIN("今日放电深度拆解"),
    CHARGE("今日充电与协议详情"),
    SCREEN_ON("亮屏使用耗电分析"),
    SCREEN_OFF("灭屏待机与唤醒诊断"),
    BATTERY_HEALTH("电池健康体检报告"),
    TRAFFIC_TREND("真实流量与近期趋势")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverviewDetailBottomSheet(
    topic: OverviewCardTopic,
    snapshot: PowerSnapshot,
    trends: List<DailyTrendRecord>,
    onDismiss: () -> Unit,
    onJumpToAppPower: (sortByDuration: Boolean) -> Unit,
    onJumpToTraffic: () -> Unit,
    onJumpToCharge: () -> Unit,
    onJumpToDrainWeek: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = topic.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            when (topic) {
                OverviewCardTopic.DRAIN -> DrainDetailContent(
                    snapshot = snapshot,
                    onJump = {
                        onDismiss()
                        onJumpToAppPower(false)
                    }
                )
                OverviewCardTopic.CHARGE -> ChargeDetailContent(
                    snapshot = snapshot,
                    onJump = {
                        onDismiss()
                        onJumpToCharge()
                    }
                )
                OverviewCardTopic.SCREEN_ON -> ScreenOnDetailContent(
                    snapshot = snapshot,
                    onJump = {
                        onDismiss()
                        onJumpToAppPower(true)
                    }
                )
                OverviewCardTopic.SCREEN_OFF -> ScreenOffDetailContent(snapshot = snapshot)
                OverviewCardTopic.BATTERY_HEALTH -> BatteryHealthDetailContent(
                    snapshot = snapshot,
                    onJump = {
                        onDismiss()
                        onJumpToCharge()
                    }
                )
                OverviewCardTopic.TRAFFIC_TREND -> TrafficTrendDetailContent(
                    snapshot = snapshot,
                    trends = trends,
                    onJumpTraffic = {
                        onDismiss()
                        onJumpToTraffic()
                    },
                    onJumpDrainWeek = {
                        onDismiss()
                        onJumpToDrainWeek()
                    }
                )
            }
        }
    }
}

@Composable
private fun SheetSectionCard(
    title: String? = null,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(6.dp))
            }
            content()
        }
    }
}

@Composable
private fun DrainDetailContent(
    snapshot: PowerSnapshot,
    onJump: () -> Unit
) {
    val ov = snapshot.overview
    val onRatio = if (ov.totalDrainPct > 0) (ov.screenOnDrainPct.toFloat() / ov.totalDrainPct).coerceIn(0f, 1f) else 0f
    val peakHours = snapshot.hourlyItems.filter { it.dischargePct > 0 }.sortedByDescending { it.dischargePct }.take(3)
    val topApps = snapshot.appUsages.take(5)

    SheetSectionCard("整体放电指标") {
        KeyValueLine("今日总放出电量", "${ov.totalDrainPct}%", MaterialTheme.colorScheme.primary)
        if (ov.totalGasGaugeMah > 1.0) {
            KeyValueLine("库仑计实测耗电", String.format(Locale.US, "%.1f mAh", ov.totalGasGaugeMah))
        }
        KeyValueLine("有效放电时长", UnitFormatter.formatDurationMs(ov.drainDurationMs))
        KeyValueLine("综合掉电速率", UnitFormatter.formatRatePctPerHour(ov.drainRatePctPerHour))
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        ) {
            if (onRatio > 0f) {
                Box(
                    modifier = Modifier
                        .weight(onRatio.coerceAtLeast(0.02f))
                        .height(8.dp)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
            val offRatio = 1f - onRatio
            if (offRatio > 0f) {
                Box(
                    modifier = Modifier
                        .weight(offRatio.coerceAtLeast(0.02f))
                        .height(8.dp)
                        .background(MaterialTheme.colorScheme.tertiary)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "亮屏消耗 ${ov.screenOnDrainPct}% (${String.format(Locale.US, "%.0f%%", onRatio * 100f)})  ·  灭屏消耗 ${ov.screenOffDrainPct}% (${String.format(Locale.US, "%.0f%%", (1f - onRatio) * 100f)})",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    if (peakHours.isNotEmpty()) {
        SheetSectionCard("今日耗电高峰时段 Top ${peakHours.size}") {
            peakHours.forEach { h ->
                KeyValueLine(
                    "${h.label}（${h.statusText}）",
                    "-${h.dischargePct}% · 亮屏 ${UnitFormatter.formatDurationMs(h.screenOnMs)}"
                )
            }
        }
    }

    if (topApps.isNotEmpty()) {
        SheetSectionCard("耗电最高应用 Top ${topApps.size}") {
            topApps.forEach { a ->
                val drainStr = if (a.drainPct > 0) "${a.drainPct}%" else "<1%"
                KeyValueLine(
                    a.appName,
                    "$drainStr · ${UnitFormatter.formatDurationMs(a.foregroundDurationMs)} · ${UnitFormatter.formatCurrentMa(a.avgCurrentMa)}"
                )
            }
        }
    }

    Button(onClick = onJump, modifier = Modifier.fillMaxWidth()) {
        Text("查看全部 ${snapshot.appUsages.size} 个应用耗电明细")
    }
}

@Composable
private fun ChargeDetailContent(
    snapshot: PowerSnapshot,
    onJump: () -> Unit
) {
    val chg = snapshot.chargingDetail
    SheetSectionCard("当前充电与协议快照") {
        KeyValueLine("今日累计充入", "+${chg.todayTotalChargePct}%（共 ${chg.sessions.size} 段）", MaterialTheme.colorScheme.tertiary)
        val socText = chg.socDecimalPct?.let { String.format(Locale.US, "%.2f%%", it) }
            ?: chg.currentSoc?.let { "$it%" }
            ?: UnitFormatter.NO_RECORD
        KeyValueLine("当前电量 / 状态", "$socText · ${chg.currentStatus ?: UnitFormatter.NO_RECORD}")
        KeyValueLine("当前充电协议", chg.protocolName ?: UnitFormatter.NO_RECORD, MaterialTheme.colorScheme.primary)
        if (chg.vbusV != null || chg.ibusMa != null) {
            val bus = "${UnitFormatter.formatVoltageV(chg.vbusV)} · ${UnitFormatter.formatCurrentMa(chg.ibusMa)}" +
                (chg.inputPowerW?.let { String.format(Locale.US, " (%.1fW)", it) } ?: "")
            KeyValueLine("总线 VBUS / IBUS", bus)
        }
        KeyValueLine("电池电压 / 电流", "${UnitFormatter.formatVoltageV(chg.currentVoltageV)} · ${UnitFormatter.formatCurrentMa(chg.currentMa)}")
        if (!chg.chargeVoterNote.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            StatusPill(
                text = chg.chargeVoterNote,
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
            )
        }
    }

    SheetSectionCard("今日充电时段明细（${chg.sessions.size} 段）") {
        if (chg.sessions.isEmpty()) {
            Text(UnitFormatter.NO_RECORD, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            chg.sessions.forEachIndexed { idx, s ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${s.startTime} – ${s.endTime}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "持续 ${UnitFormatter.formatDurationMs(s.durationMs)} · ${s.adapterTypeLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    StatusPill(
                        text = "+${s.chargedPct}% (${s.startSoc}%→${s.endSoc}%)",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
                if (idx < chg.sessions.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
            }
        }
    }

    Button(onClick = onJump, modifier = Modifier.fillMaxWidth()) {
        Text("进入充电与健康完整页")
    }
}

@Composable
private fun ScreenOnDetailContent(
    snapshot: PowerSnapshot,
    onJump: () -> Unit
) {
    val ov = snapshot.overview
    val longestApps = snapshot.appUsages.sortedByDescending { it.foregroundDurationMs }.take(5)
    val busiestHours = snapshot.hourlyItems.filter { it.screenOnMs > 0L }.sortedByDescending { it.screenOnMs }.take(3)

    SheetSectionCard("亮屏核心指标") {
        KeyValueLine("今日亮屏总时长", UnitFormatter.formatDurationMs(ov.screenOnDurationMs), MaterialTheme.colorScheme.primary)
        KeyValueLine("亮屏放出电量", "${ov.screenOnDrainPct}%")
        KeyValueLine("亮屏掉电速率", UnitFormatter.formatRatePctPerHour(ov.screenOnDrainRatePctPerHour))
        KeyValueLine(
            "亮屏平均亮度",
            ov.avgBrightnessNit?.let { String.format(Locale.US, "%.0f nit", it) } ?: UnitFormatter.NO_RECORD
        )
    }

    if (longestApps.isNotEmpty()) {
        SheetSectionCard("亮屏使用最久 Top ${longestApps.size}") {
            longestApps.forEach { a ->
                val drainStr = if (a.drainPct > 0) "${a.drainPct}%" else "<1%"
                val briStr = a.avgBrightnessNit?.let { String.format(Locale.US, " · %.0fnit", it) } ?: ""
                KeyValueLine(
                    a.appName,
                    "${UnitFormatter.formatDurationMs(a.foregroundDurationMs)} · 掉$drainStr$briStr"
                )
            }
        }
    }

    if (busiestHours.isNotEmpty()) {
        SheetSectionCard("亮屏最集中时段 Top ${busiestHours.size}") {
            busiestHours.forEach { h ->
                KeyValueLine(
                    h.label,
                    "亮屏 ${UnitFormatter.formatDurationMs(h.screenOnMs)} · 放 -${h.dischargePct}%"
                )
            }
        }
    }

    Button(onClick = onJump, modifier = Modifier.fillMaxWidth()) {
        Text("按前台时长查看全部应用")
    }
}

@Composable
private fun ScreenOffDetailContent(snapshot: PowerSnapshot) {
    val ov = snapshot.overview
    val sb = snapshot.standbySummary
    val rate = ov.screenOffDrainRatePctPerHour
    val (gradeText, gradeGood) = when {
        ov.screenOffDurationMs < 600_000L -> "样本时长较短" to true
        rate <= 0.8 -> "待机表现优秀 (≤0.8%/h)" to true
        rate <= 1.6 -> "待机功耗正常" to true
        rate <= 2.6 -> "待机耗电略偏高" to false
        else -> "待机掉电偏快，建议排查后台唤醒" to false
    }
    val offPeakHours = snapshot.hourlyItems
        .filter { it.screenOffMs >= 1_200_000L && it.dischargePct > 0 }
        .sortedByDescending { it.dischargePct }
        .take(3)

    SheetSectionCard("灭屏待机评估") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("待机功耗评级", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            StatusPill(
                text = gradeText,
                containerColor = if (gradeGood) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                contentColor = if (gradeGood) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
            )
        }
        Spacer(Modifier.height(4.dp))
        KeyValueLine("今日灭屏总时长", UnitFormatter.formatDurationMs(ov.screenOffDurationMs))
        KeyValueLine("灭屏放出电量", "${ov.screenOffDrainPct}%")
        KeyValueLine("灭屏掉电速率", UnitFormatter.formatRatePctPerHour(rate), MaterialTheme.colorScheme.primary)
    }

    SheetSectionCard("待机分段与系统唤醒") {
        KeyValueLine("长待机 (≥30分钟)", "${sb.longStandbyCount} 段 · ${UnitFormatter.formatDurationMs(sb.longStandbyDurationMs)}")
        KeyValueLine("短待机 (<30分钟)", "${sb.shortStandbyCount} 段 · ${UnitFormatter.formatDurationMs(sb.shortStandbyDurationMs)}")
        KeyValueLine("总唤醒次数", "${sb.totalWakeupCount} 次")
        if (sb.topNetWakeups.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Spacer(Modifier.height(6.dp))
            Text("Top 网络唤醒源", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            sb.topNetWakeups.take(5).forEach { nw ->
                KeyValueLine(nw.appName, "${nw.count} 次")
            }
        }
    }

    if (offPeakHours.isNotEmpty()) {
        SheetSectionCard("灭屏掉电较多时段") {
            offPeakHours.forEach { h ->
                KeyValueLine(h.label, "灭屏 ${UnitFormatter.formatDurationMs(h.screenOffMs)} · 放 -${h.dischargePct}%")
            }
        }
    }
}

@Composable
private fun BatteryHealthDetailContent(
    snapshot: PowerSnapshot,
    onJump: () -> Unit
) {
    val bh = snapshot.batteryHealth
    val wearMah = if (bh.designCapacityMah != null && bh.fullCapacityMah != null && bh.designCapacityMah > bh.fullCapacityMah) {
        bh.designCapacityMah - bh.fullCapacityMah
    } else null

    SheetSectionCard("电池健康与衰减评估") {
        KeyValueLine(
            "电池健康度 SOH",
            bh.healthPct?.let { String.format(Locale.US, "%.1f%%", it) } ?: UnitFormatter.NO_RECORD,
            MaterialTheme.colorScheme.primary
        )
        bh.usableHealthPct?.let { KeyValueLine("可用健康度", String.format(Locale.US, "%.1f%%", it)) }
        bh.trueHealthPct?.let { KeyValueLine("真实 / 化学健康度", String.format(Locale.US, "%.1f%%", it)) }
        KeyValueLine("累计充电循环", bh.cycleCount?.let { "$it 次" } ?: UnitFormatter.NO_RECORD)
        KeyValueLine("当前满充容量", bh.fullCapacityMah?.let { "$it mAh" } ?: UnitFormatter.NO_RECORD)
        bh.qmaxMah?.let { KeyValueLine("Qmax 化学容量", "$it mAh") }
        KeyValueLine("标称 / 设计容量", bh.designCapacityMah?.let { "$it mAh" } ?: UnitFormatter.NO_RECORD)
        wearMah?.let { KeyValueLine("累计容量折损估算", "-$it mAh") }
    }

    if (bh.cellVendor != null || bh.manufactureDate != null || bh.firstUsageDate != null || bh.lifeMaxTempC != null) {
        SheetSectionCard("电芯档案与生命周期") {
            bh.cellVendor?.let { KeyValueLine("电芯厂商", it) }
            bh.manufactureDate?.let { KeyValueLine("电芯出厂日期", it) }
            bh.firstUsageDate?.let { KeyValueLine("首次启用日期", it) }
            if (bh.lifeMinTempC != null && bh.lifeMaxTempC != null) {
                KeyValueLine("生涯温度极值", String.format(Locale.US, "%.0f ℃ ~ %.0f ℃", bh.lifeMinTempC, bh.lifeMaxTempC))
            }
        }
    }

    Button(onClick = onJump, modifier = Modifier.fillMaxWidth()) {
        Text("进入充电与电池健康页")
    }
}

@Composable
private fun TrafficTrendDetailContent(
    snapshot: PowerSnapshot,
    trends: List<DailyTrendRecord>,
    onJumpTraffic: () -> Unit,
    onJumpDrainWeek: () -> Unit
) {
    val tr = snapshot.trafficSummary
    val realApps = tr.apps.filter { !it.isProxyApp }
    val base = if (realApps.isNotEmpty()) realApps else tr.apps
    val totalB = base.sumOf { it.totalBytes }
    val wifiB = base.sumOf { it.wifiFgBytes + it.wifiBgBytes }
    val mobB = base.sumOf { it.mobileFgBytes + it.mobileBgBytes }
    val fgB = base.sumOf { it.fgBytes }
    val bgB = base.sumOf { it.bgBytes }

    val last7 = trends.take(7)
    val last30 = trends.take(30)
    val avg7 = last7.takeIf { it.isNotEmpty() }?.map { it.drainRatePctPerHour }?.average()
    val avg30 = last30.takeIf { it.isNotEmpty() }?.map { it.drainRatePctPerHour }?.average()

    SheetSectionCard("今日真实流量速览（已剥离代理）") {
        KeyValueLine("真实应用总流量", UnitFormatter.formatBytes(totalB), MaterialTheme.colorScheme.primary)
        KeyValueLine("WiFi / 移动数据", "${UnitFormatter.formatBytes(wifiB)} / ${UnitFormatter.formatBytes(mobB)}")
        KeyValueLine("前台 / 后台流量", "${UnitFormatter.formatBytes(fgB)} / ${UnitFormatter.formatBytes(bgB)}")
        if (tr.proxyRecoveredBytes > 0L) {
            KeyValueLine("tun0 穿透还原量", UnitFormatter.formatBytes(tr.proxyRecoveredBytes))
        }
        if (base.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Spacer(Modifier.height(6.dp))
            Text("消耗流量 Top 5 真实应用", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            base.take(5).forEach { a ->
                val viaTag = if (a.vpnTunnelBytes >= 102_400L) "（经代理）" else ""
                KeyValueLine("${a.appName}$viaTag", UnitFormatter.formatBytes(a.totalBytes))
            }
        }
    }

    SheetSectionCard("近期耗电趋势对比") {
        KeyValueLine("今日掉电速率", UnitFormatter.formatRatePctPerHour(snapshot.overview.drainRatePctPerHour), MaterialTheme.colorScheme.primary)
        KeyValueLine("近 7 天日均（${last7.size}天）", UnitFormatter.formatRatePctPerHour(avg7))
        KeyValueLine("近 30 天日均（${last30.size}天）", UnitFormatter.formatRatePctPerHour(avg30))
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Button(onClick = onJumpTraffic, modifier = Modifier.weight(1f)) {
            Text("进入网络流量")
        }
        FilledTonalButton(onClick = onJumpDrainWeek, modifier = Modifier.weight(1f)) {
            Text("查看周/月耗电")
        }
    }
}
