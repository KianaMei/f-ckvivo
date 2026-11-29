package dev.ganvivo.powerinsight.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ganvivo.powerinsight.data.AppPowerUsage
import dev.ganvivo.powerinsight.data.AppTrafficItem
import dev.ganvivo.powerinsight.data.DailyTrendRecord
import dev.ganvivo.powerinsight.data.FoldHardwareInfo
import dev.ganvivo.powerinsight.data.PowerSnapshot
import dev.ganvivo.powerinsight.data.TrafficSummary
import dev.ganvivo.powerinsight.ui.components.EmptyNoticeCard
import dev.ganvivo.powerinsight.ui.components.FoldHardwareBlackboxCard
import dev.ganvivo.powerinsight.ui.components.HourlyPowerChart
import dev.ganvivo.powerinsight.ui.components.KeyValueLine
import dev.ganvivo.powerinsight.ui.components.MetricCard
import dev.ganvivo.powerinsight.ui.components.PeriodAggregator
import dev.ganvivo.powerinsight.ui.components.PeriodChartBar
import dev.ganvivo.powerinsight.ui.components.PeriodMetricBarChart
import dev.ganvivo.powerinsight.ui.components.PeriodSelectorBar
import dev.ganvivo.powerinsight.ui.components.SectionTitle
import dev.ganvivo.powerinsight.ui.components.SocGaugeRing
import dev.ganvivo.powerinsight.ui.components.StatsPeriod
import dev.ganvivo.powerinsight.ui.components.StatusPill
import dev.ganvivo.powerinsight.util.UnitFormatter
import java.util.Locale

@Composable
fun OverviewScreen(
    snapshot: PowerSnapshot,
    trends: List<DailyTrendRecord>,
    isWide: Boolean,
    isLiveMode: Boolean,
    onOpenCardTopic: (OverviewCardTopic) -> Unit,
    onOpenTemperature: () -> Unit,
    contentPadding: PaddingValues
) {
    var selectedHour by remember(snapshot.id, snapshot.capturedAtMs) { mutableStateOf<Int?>(null) }
    var expandHourlyList by remember(snapshot.id, snapshot.capturedAtMs) { mutableStateOf(false) }
    var expandWakeups by remember(snapshot.id, snapshot.capturedAtMs) { mutableStateOf(false) }
    val ov = snapshot.overview
    val chg = snapshot.chargingDetail
    val bh = snapshot.batteryHealth
    val ts = snapshot.temperatureSummary
    val sb = snapshot.standbySummary
    val last7Avg = trends.take(7).takeIf { it.isNotEmpty() }?.map { it.drainRatePctPerHour }?.average()
    val isChargingNow = chg.currentStatus?.contains("充电") == true

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 104.dp
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Live Telemetry Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SocGaugeRing(soc = chg.currentSoc, isCharging = isChargingNow)
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = snapshot.deviceModel.ifBlank { "Android 设备" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            StatusPill(
                                text = if (isLiveMode) "● 实时" else "历史存档",
                                containerColor = if (isLiveMode) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.tertiaryContainer
                                },
                                contentColor = if (isLiveMode) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                }
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (isLiveMode) {
                                "实时刷新于 ${snapshot.capturedTimeLabel}"
                            } else {
                                "历史快照采集于 ${snapshot.capturedTimeLabel}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            StatusPill(
                                text = chg.currentStatus ?: UnitFormatter.NO_RECORD,
                                containerColor = if (isChargingNow) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = if (isChargingNow) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            chg.currentVoltageV?.let {
                                StatusPill(
                                    text = UnitFormatter.formatVoltageV(it),
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    contentColor = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            chg.currentBatteryTempC?.let {
                                StatusPill(
                                    text = UnitFormatter.formatTemp(it),
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    contentColor = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        if (!chg.protocolName.isNullOrBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "协议：${chg.protocolName}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Core KPI Grid（全部 6 张卡片均可点击进入深度详情）
        item {
            data class KpiTileSpec(
                val label: String,
                val value: String,
                val supporting: String,
                val topic: OverviewCardTopic
            )
            val cols = if (isWide) 3 else 2
            val realTrafficTotal = snapshot.trafficSummary.apps
                .filter { !it.isProxyApp }
                .sumOf { it.totalBytes }
                .takeIf { it > 0L } ?: snapshot.trafficSummary.totalBytes
            val tiles = listOf(
                KpiTileSpec(
                    "今日总放出",
                    "${ov.totalDrainPct}%",
                    "速率 ${UnitFormatter.formatRatePctPerHour(ov.drainRatePctPerHour)}",
                    OverviewCardTopic.DRAIN
                ),
                KpiTileSpec(
                    "今日总充入",
                    "${chg.todayTotalChargePct}%",
                    "${chg.sessions.size} 次充电时段",
                    OverviewCardTopic.CHARGE
                ),
                KpiTileSpec(
                    "亮屏时长 / 掉电",
                    UnitFormatter.formatDurationMs(ov.screenOnDurationMs),
                    "${ov.screenOnDrainPct}% · ${UnitFormatter.formatRatePctPerHour(ov.screenOnDrainRatePctPerHour)}",
                    OverviewCardTopic.SCREEN_ON
                ),
                KpiTileSpec(
                    "灭屏时长 / 掉电",
                    UnitFormatter.formatDurationMs(ov.screenOffDurationMs),
                    "${ov.screenOffDrainPct}% · ${UnitFormatter.formatRatePctPerHour(ov.screenOffDrainRatePctPerHour)}",
                    OverviewCardTopic.SCREEN_OFF
                ),
                KpiTileSpec(
                    "电池健康 / 循环",
                    bh.healthPct?.let { String.format(Locale.US, "%.0f%%", it) } ?: UnitFormatter.NO_RECORD,
                    "循环 ${bh.cycleCount?.let { "$it 次" } ?: UnitFormatter.NO_RECORD}",
                    OverviewCardTopic.BATTERY_HEALTH
                ),
                KpiTileSpec(
                    "今日流量 / 7天均速",
                    UnitFormatter.formatBytes(realTrafficTotal),
                    last7Avg?.let { "7天均速 ${UnitFormatter.formatRatePctPerHour(it)}" } ?: "持续记录以生成趋势",
                    OverviewCardTopic.TRAFFIC_TREND
                )
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                tiles.chunked(cols).forEach { rowTiles ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowTiles.forEach { spec ->
                            MetricCard(
                                label = spec.label,
                                value = spec.value,
                                supporting = spec.supporting,
                                onClick = { onOpenCardTopic(spec.topic) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(cols - rowTiles.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // Quick Temperature Overview Banner（点击直达温度页）
        item {
            Card(
                onClick = onOpenTemperature,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "今日电池温度区间（共 ${ts.samples.size} 次采样）",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "查看详情 ›",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    KeyValueLine(
                        label = "充电阶段温度区间",
                        value = formatTempRange(ts.chargeBatteryRange.minC, ts.chargeBatteryRange.maxC),
                        highlightColor = MaterialTheme.colorScheme.tertiary
                    )
                    KeyValueLine(
                        label = "放电阶段温度区间",
                        value = formatTempRange(ts.dischargeBatteryRange.minC, ts.dischargeBatteryRange.maxC),
                        highlightColor = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // 折叠屏铰链 & 生涯计数器（整机硬件维度，从充电页迁移至总览）
        val foldInfo = snapshot.hardwareBlackbox?.foldInfo ?: FoldHardwareInfo()
        val hasFoldData = foldInfo.foldCount != null ||
            foldInfo.relayTotalFolded != null ||
            foldInfo.cycleFoldedCount != null ||
            foldInfo.fingerprintUnlockCount != null ||
            foldInfo.currentDeviceState != null
        if (hasFoldData) {
            item {
                FoldHardwareBlackboxCard(foldInfo = foldInfo)
            }
        }

        // 今日按小时时间分布（柱图常驻，逐小时长明细默认折叠，点柱图仅展示所选单小时）
        item {
            SectionTitle(
                title = "今日按小时时间分布",
                badge = selectedHour?.let { String.format(Locale.US, "%02d:00", it) } ?: "${snapshot.hourlyItems.size} 时段",
                subtitle = "点击柱图聚焦单小时明细，完整 24 小时逐条列表按需展开"
            )
        }

        item {
            HourlyPowerChart(
                items = snapshot.hourlyItems,
                selectedHour = selectedHour,
                onSelectHour = { selectedHour = it }
            )
        }

        val displayedHours = when {
            selectedHour != null -> snapshot.hourlyItems.filter { it.hour == selectedHour }
            expandHourlyList -> snapshot.hourlyItems
            else -> emptyList()
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (selectedHour != null) {
                                String.format(Locale.US, "已聚焦 %02d:00 时段", selectedHour)
                            } else {
                                "逐小时明细（共 ${snapshot.hourlyItems.size} 条）"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (selectedHour != null) {
                            TextButton(onClick = { selectedHour = null }) {
                                Text("取消筛选")
                            }
                        } else {
                            TextButton(onClick = { expandHourlyList = !expandHourlyList }) {
                                Text(if (expandHourlyList) "收起明细" else "展开全部")
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = if (expandHourlyList) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    AnimatedVisibility(visible = displayedHours.isNotEmpty()) {
                        Column {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            displayedHours.forEachIndexed { idx, h ->
                                Column(modifier = Modifier.padding(vertical = 8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = h.label,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            StatusPill(
                                                text = h.statusText,
                                                containerColor = if (h.chargePct > 0 || h.chargeDurationMs > 0L) {
                                                    MaterialTheme.colorScheme.tertiaryContainer
                                                } else if (h.dischargePct >= 8) {
                                                    MaterialTheme.colorScheme.errorContainer
                                                } else {
                                                    MaterialTheme.colorScheme.secondaryContainer
                                                },
                                                contentColor = if (h.chargePct > 0 || h.chargeDurationMs > 0L) {
                                                    MaterialTheme.colorScheme.onTertiaryContainer
                                                } else if (h.dischargePct >= 8) {
                                                    MaterialTheme.colorScheme.onErrorContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSecondaryContainer
                                                }
                                            )
                                        }
                                        Text(
                                            text = "充 +${h.chargePct}% · 放 -${h.dischargePct}%",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "亮屏 ${UnitFormatter.formatDurationMs(h.screenOnMs)}   ·   灭屏 ${UnitFormatter.formatDurationMs(h.screenOffMs)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (idx < displayedHours.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                                }
                            }
                        }
                    }
                }
            }
        }

        // 待机与网络唤醒信息
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "待机分段与系统唤醒",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(8.dp))
                    KeyValueLine("长待机 (≥30分钟)", "${sb.longStandbyCount} 段 · ${UnitFormatter.formatDurationMs(sb.longStandbyDurationMs)}")
                    KeyValueLine("短待机 (<30分钟)", "${sb.shortStandbyCount} 段 · ${UnitFormatter.formatDurationMs(sb.shortStandbyDurationMs)}")
                    KeyValueLine("总唤醒次数", "${sb.totalWakeupCount} 次")
                    if (sb.topNetWakeups.isNotEmpty()) {
                        TextButton(
                            onClick = { expandWakeups = !expandWakeups },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text(if (expandWakeups) "收起网络唤醒排行" else "查看 Top 网络唤醒源 (${sb.topNetWakeups.take(5).size})")
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = if (expandWakeups) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        AnimatedVisibility(visible = expandWakeups) {
                            Column {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                                Spacer(Modifier.height(4.dp))
                                sb.topNetWakeups.take(5).forEach { nw ->
                                    KeyValueLine(nw.appName, "${nw.count} 次")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class AppSortMode(val label: String) {
    DRAIN("掉电量"),
    DURATION("前台时长"),
    CURRENT("平均电流"),
    RATE("掉电速率")
}

@Composable
fun AppPowerScreen(
    snapshot: PowerSnapshot,
    trends: List<DailyTrendRecord>,
    initialSortByDuration: Boolean,
    initialPeriod: StatsPeriod = StatsPeriod.DAY,
    contentPadding: PaddingValues
) {
    var period by remember(initialPeriod) { mutableStateOf(initialPeriod) }
    var selectedPeriodKey by remember(period) { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var showAllPowerApps by remember { mutableStateOf(false) }
    var sortMode by remember(initialSortByDuration) {
        mutableStateOf(if (initialSortByDuration) AppSortMode.DURATION else AppSortMode.DRAIN)
    }

    val filteredApps = remember(snapshot.appUsages, search, sortMode) {
        val q = search.trim().lowercase()
        val base = if (q.isEmpty()) snapshot.appUsages else snapshot.appUsages.filter {
            it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
        when (sortMode) {
            AppSortMode.DRAIN -> base.sortedWith(compareByDescending<AppPowerUsage> { it.drainPct }.thenByDescending { it.foregroundDurationMs })
            AppSortMode.DURATION -> base.sortedByDescending { it.foregroundDurationMs }
            AppSortMode.CURRENT -> base.sortedByDescending { it.avgCurrentMa }
            AppSortMode.RATE -> base.sortedByDescending { it.drainRatePctPerHour }
        }
    }

    val mergedRecords = remember(snapshot, trends) { PeriodAggregator.mergedDailyRecords(snapshot, trends) }
    val periodRows = remember(mergedRecords, period, snapshot.dateStr) {
        val sliced = PeriodAggregator.sliceForPeriod(mergedRecords, period, snapshot.dateStr)
        val rows = if (period == StatsPeriod.YEAR) PeriodAggregator.groupByMonth(sliced) else sliced
        rows.filter { it.totalDrainPct > 0 || it.drainDurationMs > 0L || it.screenOnDurationMs > 0L }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 104.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionTitle(
                title = if (period == StatsPeriod.DAY) "应用耗电明细" else "耗电 / 放电周期统计",
                badge = if (period == StatsPeriod.DAY) "${snapshot.appUsages.size} 个应用" else period.rangeTitle,
                subtitle = if (period == StatsPeriod.DAY) {
                    "今日全部有记录应用（不截断）；带 * 为前台使用不足 5 分钟，电流受启动峰值影响仅供参考"
                } else {
                    "独立按日 / 周 / 月 / 年聚合放电量、掉电速率与亮灭屏时长（融合系统历史与本机归档）"
                }
            )
        }

        item {
            PeriodSelectorBar(selected = period, onSelect = { period = it })
        }

        if (period == StatsPeriod.DAY) {
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜索应用名称或包名") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp)
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AppSortMode.entries.forEach { mode ->
                        FilterChip(
                            selected = sortMode == mode,
                            onClick = { sortMode = mode },
                            label = { Text(mode.label, maxLines = 1) }
                        )
                    }
                }
            }

            if (filteredApps.isEmpty()) {
                item { EmptyNoticeCard("今日应用耗电：${UnitFormatter.NO_RECORD}") }
            } else {
                val maxDur = filteredApps.maxOf { it.foregroundDurationMs }.coerceAtLeast(1L)
                val visibleApps = if (search.isNotBlank() || showAllPowerApps || filteredApps.size <= 10) {
                    filteredApps
                } else {
                    filteredApps.take(10)
                }
                items(visibleApps, key = { it.packageName }) { app ->
                    AppUsageCard(app = app, maxDurationMs = maxDur)
                }
                if (search.isBlank() && filteredApps.size > 10) {
                    item {
                        FilledTonalButton(
                            onClick = { showAllPowerApps = !showAllPowerApps },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Text(
                                if (showAllPowerApps) {
                                    "收起应用列表（仅看前 10 项）"
                                } else {
                                    "展开全部 ${filteredApps.size} 个应用（其余 ${filteredApps.size - 10} 个）"
                                }
                            )
                        }
                    }
                }
            }
        } else {
            val unitWord = if (period == StatsPeriod.YEAR) "个月" else "天"
            val sumDrain = periodRows.sumOf { it.totalDrainPct }
            val sumOnMs = periodRows.sumOf { it.screenOnDurationMs }
            val sumOnPct = periodRows.sumOf { it.screenOnDrainPct }
            val sumOffMs = periodRows.sumOf { it.screenOffDurationMs }
            val sumOffPct = periodRows.sumOf { it.screenOffDrainPct }
            val avgRate = periodRows.filter { it.drainRatePctPerHour > 0.0 }
                .takeIf { it.isNotEmpty() }?.map { it.drainRatePctPerHour }?.average()
            val deltaVsToday = avgRate?.let { snapshot.overview.drainRatePctPerHour - it }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = "${period.rangeTitle}累计放出",
                        value = "$sumDrain%",
                        supporting = "实有 ${periodRows.size} $unitWord · 均 ${if (periodRows.isNotEmpty()) "${sumDrain / periodRows.size}%" else UnitFormatter.NO_RECORD}",
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "周期平均掉电速率",
                        value = UnitFormatter.formatRatePctPerHour(avgRate),
                        supporting = deltaVsToday?.let { "今日 ${UnitFormatter.formatSignedDelta(it, "%/h")}" } ?: "持续记录中",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = "周期亮屏总时长",
                        value = UnitFormatter.formatDurationMs(sumOnMs),
                        supporting = "亮屏消耗 $sumOnPct%",
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "周期灭屏总时长",
                        value = UnitFormatter.formatDurationMs(sumOffMs),
                        supporting = "灭屏消耗 $sumOffPct%",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            val bars = periodRows.map { row ->
                PeriodChartBar(
                    key = row.dateStr,
                    shortLabel = if (period == StatsPeriod.YEAR) row.dateStr.takeLast(2) + "月" else row.dateStr.takeLast(5),
                    fullLabel = row.dateStr,
                    primaryValue = row.drainRatePctPerHour,
                    primaryFormatted = UnitFormatter.formatRatePctPerHour(row.drainRatePctPerHour),
                    detailLine = "放出 ${row.totalDrainPct}% · 亮屏 ${UnitFormatter.formatDurationMs(row.screenOnDurationMs)}"
                )
            }
            val shownPeriodRows = selectedPeriodKey?.let { k -> periodRows.filter { it.dateStr == k } } ?: periodRows
            item {
                PeriodMetricBarChart(
                    title = "${period.rangeTitle}综合掉电速率趋势",
                    unitLabel = "%/h",
                    bars = bars,
                    selectedKey = selectedPeriodKey,
                    onSelectKey = { selectedPeriodKey = it },
                    primaryColor = MaterialTheme.colorScheme.primary,
                    primaryLegend = "综合掉电速率 (%/h)"
                )
            }

            if (shownPeriodRows.isEmpty()) {
                item { EmptyNoticeCard("${period.rangeTitle}耗电记录：${UnitFormatter.NO_RECORD}") }
            } else {
                items(shownPeriodRows, key = { it.dateStr }) { d ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = when {
                                        d.dateStr == snapshot.dateStr -> "${d.dateStr} · 今日"
                                        period == StatsPeriod.YEAR -> "${d.dateStr}（${d.source}）"
                                        else -> d.dateStr
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = UnitFormatter.formatRatePctPerHour(d.drainRatePctPerHour),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "放出 ${d.totalDrainPct}% · 充入 ${d.totalChargePct}% · 亮屏 ${UnitFormatter.formatDurationMs(d.screenOnDurationMs)} · 灭屏 ${UnitFormatter.formatDurationMs(d.screenOffDurationMs)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

private enum class TrafficChannel(val label: String, val shortLabel: String) {
    ALL("全部流量", "全部"),
    WIFI("WiFi 流量", "WiFi"),
    MOBILE("移动数据", "移动")
}

private fun appChannelBytes(item: AppTrafficItem, ch: TrafficChannel): Long = when (ch) {
    TrafficChannel.ALL -> item.totalBytes
    TrafficChannel.WIFI -> item.wifiTotalBytes
    TrafficChannel.MOBILE -> item.mobileTotalBytes
}

private fun appChannelFgBytes(item: AppTrafficItem, ch: TrafficChannel): Long = when (ch) {
    TrafficChannel.ALL -> item.fgBytes
    TrafficChannel.WIFI -> item.wifiFgBytes
    TrafficChannel.MOBILE -> item.mobileFgBytes
}

private fun appChannelBgBytes(item: AppTrafficItem, ch: TrafficChannel): Long = when (ch) {
    TrafficChannel.ALL -> item.bgBytes
    TrafficChannel.WIFI -> item.wifiBgBytes
    TrafficChannel.MOBILE -> item.mobileBgBytes
}

private fun appChannelVpnBytes(item: AppTrafficItem, ch: TrafficChannel): Long = when (ch) {
    TrafficChannel.ALL -> item.vpnTunnelBytes
    TrafficChannel.WIFI -> item.vpnWifiBytes
    TrafficChannel.MOBILE -> item.vpnMobileBytes
}

private fun rowChannelBytes(row: DailyTrendRecord, ch: TrafficChannel): Long = when (ch) {
    TrafficChannel.ALL -> row.trafficTotalBytes
    TrafficChannel.WIFI -> row.trafficWifiBytes
    TrafficChannel.MOBILE -> row.trafficMobileBytes
}

private fun rowChannelFgBytes(row: DailyTrendRecord, ch: TrafficChannel): Long = when (ch) {
    TrafficChannel.ALL -> row.trafficFgBytes
    TrafficChannel.WIFI -> row.trafficWifiFgBytes
    TrafficChannel.MOBILE -> row.trafficMobileFgBytes
}

private fun rowChannelBgBytes(row: DailyTrendRecord, ch: TrafficChannel): Long = when (ch) {
    TrafficChannel.ALL -> row.trafficBgBytes
    TrafficChannel.WIFI -> row.trafficWifiBgBytes
    TrafficChannel.MOBILE -> row.trafficMobileBgBytes
}

private fun rowChannelVpnBytes(row: DailyTrendRecord, ch: TrafficChannel): Long = when (ch) {
    TrafficChannel.ALL -> row.trafficVpnWifiBytes + row.trafficVpnMobileBytes
    TrafficChannel.WIFI -> row.trafficVpnWifiBytes
    TrafficChannel.MOBILE -> row.trafficVpnMobileBytes
}

private fun summaryChannelRecoveredBytes(tr: TrafficSummary, ch: TrafficChannel): Long = when (ch) {
    TrafficChannel.ALL -> tr.proxyRecoveredBytes
    TrafficChannel.WIFI -> tr.proxyRecoveredWifiBytes
    TrafficChannel.MOBILE -> tr.proxyRecoveredMobileBytes
}

@Composable
fun NetworkTrafficScreen(
    snapshot: PowerSnapshot,
    trends: List<DailyTrendRecord>,
    contentPadding: PaddingValues
) {
    var period by remember { mutableStateOf(StatsPeriod.DAY) }
    var channel by remember { mutableStateOf(TrafficChannel.ALL) }
    var selectedPeriodKey by remember(period, channel) { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var hideProxyApps by remember { mutableStateOf(true) } // 默认剥离 FlClash / Clash / Bettbox 等代理转发项
    var expandProxyDetail by remember { mutableStateOf(false) }
    var showAllTrafficApps by remember(period, channel) { mutableStateOf(false) }
    var showAllPeriodRows by remember(period, channel) { mutableStateOf(false) }

    val periodKey = when (period) {
        StatsPeriod.DAY -> "day"
        StatsPeriod.WEEK -> "week"
        StatsPeriod.MONTH -> "month"
        StatsPeriod.YEAR -> "year"
    }
    val activeSummary: TrafficSummary? = if (period == StatsPeriod.DAY) {
        snapshot.trafficSummary
    } else {
        snapshot.periodTrafficSummaries[periodKey]
    }

    val allApps = activeSummary?.apps.orEmpty()
    val proxyAppsInChannel = remember(allApps, channel) {
        allApps.filter { it.isProxyApp && appChannelBytes(it, channel) > 0L }
            .sortedByDescending { appChannelBytes(it, channel) }
    }
    val realAppsInChannel = remember(allApps, channel) {
        allApps.filter { !it.isProxyApp && appChannelBytes(it, channel) > 0L }
            .sortedByDescending { appChannelBytes(it, channel) }
    }
    val filteredApps = remember(allApps, channel, search, hideProxyApps) {
        val base = (if (hideProxyApps) allApps.filter { !it.isProxyApp } else allApps)
            .filter { appChannelBytes(it, channel) > 0L }
            .sortedByDescending { appChannelBytes(it, channel) }
        val q = search.trim().lowercase()
        if (q.isEmpty()) base else base.filter {
            it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    // 今日汇总（按通道与是否剥离代理实时联动）
    val dayTr = snapshot.trafficSummary
    val dayRealAll = remember(dayTr.apps) { dayTr.apps.filter { !it.isProxyApp } }
    val dayDisplayBase = if (hideProxyApps && dayRealAll.isNotEmpty()) dayRealAll else dayTr.apps
    val dayAllWifi = dayDisplayBase.sumOf { it.wifiTotalBytes }
    val dayAllMob = dayDisplayBase.sumOf { it.mobileTotalBytes }
    val dayAllTotal = dayAllWifi + dayAllMob
    val dayChanTotal = dayDisplayBase.sumOf { appChannelBytes(it, channel) }
    val dayChanFg = dayDisplayBase.sumOf { appChannelFgBytes(it, channel) }
    val dayChanBg = dayDisplayBase.sumOf { appChannelBgBytes(it, channel) }
    val dayChanBgRatio = if (dayChanTotal > 0L) dayChanBg * 100.0 / dayChanTotal else 0.0
    val dayChanSharePct = if (dayAllTotal > 0L) dayChanTotal * 100.0 / dayAllTotal else 0.0
    val dayChanVpnAttributed = dayRealAll.sumOf { appChannelVpnBytes(it, channel) }

    // 周期汇总（周 / 月 / 年趋势行，保留完整 SQLite 长期归档）
    val mergedRecords = remember(snapshot, trends) { PeriodAggregator.mergedDailyRecords(snapshot, trends) }
    val periodTrafficRows = remember(mergedRecords, period, snapshot.dateStr, channel) {
        val sliced = PeriodAggregator.sliceForPeriod(mergedRecords, period, snapshot.dateStr)
        val rows = if (period == StatsPeriod.YEAR) PeriodAggregator.groupByMonth(sliced) else sliced
        rows.filter { rowChannelBytes(it, channel) > 0L || (channel == TrafficChannel.ALL && it.trafficTotalBytes > 0L) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 104.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionTitle(
                title = if (period == StatsPeriod.DAY) "真实应用${channel.label}" else "${channel.label}周期统计",
                badge = if (period == StatsPeriod.DAY) {
                    "${if (hideProxyApps) realAppsInChannel.size else (realAppsInChannel.size + proxyAppsInChannel.size)} 个应用"
                } else {
                    "${period.rangeTitle} · ${channel.shortLabel}"
                },
                subtitle = if (period == StatsPeriod.DAY) {
                    buildString {
                        append("自动穿透 VPN 隧道（tun0）还原真实应用 WiFi / 移动流量，默认剥离代理转发项")
                        if (dayTr.trafficSource.isNotBlank()) append(" · ${dayTr.trafficSource}")
                    }
                } else {
                    "逐日独立穿透代理并去重，支持日 / 周 / 月 / 年全通道（WiFi / 移动 / 全部）趋势与应用排行"
                }
            )
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PeriodSelectorBar(selected = period, onSelect = { period = it })
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    TrafficChannel.entries.forEachIndexed { idx, ch ->
                        SegmentedButton(
                            selected = channel == ch,
                            onClick = { channel = ch },
                            shape = SegmentedButtonDefaults.itemShape(idx, TrafficChannel.entries.size)
                        ) {
                            Text(ch.label, maxLines = 1)
                        }
                    }
                }
            }
        }

        if (period == StatsPeriod.DAY) {
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜索应用名称或包名（当前：${channel.label}）") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp)
                )
            }

            item {
                val primaryLabel = when (channel) {
                    TrafficChannel.ALL -> if (hideProxyApps && proxyAppsInChannel.isNotEmpty()) "真实应用总流量" else "今日总流量"
                    TrafficChannel.WIFI -> if (hideProxyApps && proxyAppsInChannel.isNotEmpty()) "今日 WiFi（真实应用）" else "今日 WiFi 总流量"
                    TrafficChannel.MOBILE -> if (hideProxyApps && proxyAppsInChannel.isNotEmpty()) "今日移动（真实应用）" else "今日移动总流量"
                }
                val primarySupporting = when (channel) {
                    TrafficChannel.ALL -> "WiFi ${UnitFormatter.formatBytes(dayAllWifi)}\n移动 ${UnitFormatter.formatBytes(dayAllMob)}"
                    TrafficChannel.WIFI, TrafficChannel.MOBILE -> buildString {
                        append("占今日总流量 ${String.format(Locale.US, "%.1f%%", dayChanSharePct)}")
                        if (dayChanVpnAttributed > 0L) {
                            append("\n经代理归因 ${UnitFormatter.formatBytes(dayChanVpnAttributed)}")
                        } else {
                            append("\n未检测到代理隧道流量")
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = primaryLabel,
                        value = UnitFormatter.formatBytes(dayChanTotal),
                        supporting = primarySupporting,
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "前台 / 后台（${channel.shortLabel}）",
                        value = UnitFormatter.formatBytes(dayChanFg),
                        supporting = "后台 ${UnitFormatter.formatBytes(dayChanBg)}\n后台占比 ${String.format(Locale.US, "%.2f%%", dayChanBgRatio)}",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            val dayRecoveredChan = summaryChannelRecoveredBytes(dayTr, channel)
            if (proxyAppsInChannel.isNotEmpty() || dayRecoveredChan > 0L || dayChanVpnAttributed > 0L) {
                item {
                    ProxyPenetrationBanner(
                        channel = channel,
                        vpnAttributedBytes = dayChanVpnAttributed,
                        recoveredBytes = dayRecoveredChan,
                        proxyApps = proxyAppsInChannel,
                        hideProxyApps = hideProxyApps,
                        expandDetail = expandProxyDetail,
                        onToggleHideProxy = { hideProxyApps = !hideProxyApps },
                        onToggleExpand = { expandProxyDetail = !expandProxyDetail },
                        localHttpProxyNote = dayTr.localHttpProxyNote
                    )
                }
            }

            if (filteredApps.isEmpty()) {
                item { EmptyNoticeCard("今日${channel.label}：${UnitFormatter.NO_RECORD}") }
            } else {
                val visibleTraffic = if (search.isNotBlank() || showAllTrafficApps || filteredApps.size <= 10) {
                    filteredApps
                } else {
                    filteredApps.take(10)
                }
                items(visibleTraffic, key = { "day|${channel.name}|${it.packageName}|${it.appName}|${it.isProxyApp}" }) { item ->
                    AppTrafficCard(item = item, channel = channel)
                }
                if (search.isBlank() && filteredApps.size > 10) {
                    item {
                        FilledTonalButton(
                            onClick = { showAllTrafficApps = !showAllTrafficApps },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Text(
                                if (showAllTrafficApps) {
                                    "收起流量列表（仅看前 10 项）"
                                } else {
                                    "展开全部 ${filteredApps.size} 个应用（其余 ${filteredApps.size - 10} 个）"
                                }
                            )
                        }
                    }
                }
            }
        } else {
            val unitWord = if (period == StatsPeriod.YEAR) "个月" else "天"
            val sumAllTotal = periodTrafficRows.sumOf { it.trafficTotalBytes }
            val sumAllWifi = periodTrafficRows.sumOf { it.trafficWifiBytes }
            val sumAllMob = periodTrafficRows.sumOf { it.trafficMobileBytes }
            val sumChanTotal = periodTrafficRows.sumOf { rowChannelBytes(it, channel) }
            val sumChanFg = periodTrafficRows.sumOf { rowChannelFgBytes(it, channel) }
            val sumChanBg = periodTrafficRows.sumOf { rowChannelBgBytes(it, channel) }
            val hasGranularFgBg = channel == TrafficChannel.ALL || (sumChanFg + sumChanBg > 0L)
            val sumChanVpnFromRows = periodTrafficRows.sumOf { rowChannelVpnBytes(it, channel) }
            val sumChanVpnFromApps = activeSummary?.apps
                ?.filter { !it.isProxyApp }
                ?.sumOf { appChannelVpnBytes(it, channel) } ?: 0L
            val displayVpnAttributed = maxOf(sumChanVpnFromRows, sumChanVpnFromApps)
            val periodRecoveredChan = activeSummary?.let { summaryChannelRecoveredBytes(it, channel) }
                ?: if (channel == TrafficChannel.ALL) periodTrafficRows.sumOf { it.trafficProxyRecoveredBytes } else 0L

            val avgBytes = if (periodTrafficRows.isNotEmpty()) sumChanTotal / periodTrafficRows.size else 0L
            val peakBytes = periodTrafficRows.maxOfOrNull { rowChannelBytes(it, channel) } ?: 0L
            val fgBgBase = (sumChanFg + sumChanBg).coerceAtLeast(if (channel == TrafficChannel.ALL) sumChanTotal else 0L)
            val bgRatio = if (fgBgBase > 0L) sumChanBg * 100.0 / fgBgBase else 0.0
            val wifiRatio = if (sumAllTotal > 0L) sumAllWifi * 100.0 / sumAllTotal else 0.0
            val chanSharePct = if (sumAllTotal > 0L) sumChanTotal * 100.0 / sumAllTotal else 0.0

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = "${period.rangeTitle}${channel.label}",
                        value = UnitFormatter.formatBytes(sumChanTotal),
                        supporting = when (channel) {
                            TrafficChannel.ALL -> "WiFi ${UnitFormatter.formatBytes(sumAllWifi)}\n移动 ${UnitFormatter.formatBytes(sumAllMob)}"
                            TrafficChannel.WIFI, TrafficChannel.MOBILE -> buildString {
                                append("占周期总流量 ${String.format(Locale.US, "%.1f%%", chanSharePct)}")
                                if (displayVpnAttributed > 0L) {
                                    append("\n经代理归因 ${UnitFormatter.formatBytes(displayVpnAttributed)}")
                                }
                            }
                        },
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "${if (period == StatsPeriod.YEAR) "月均" else "日均"}${channel.shortLabel}",
                        value = UnitFormatter.formatBytes(avgBytes),
                        supporting = if (channel == TrafficChannel.ALL) {
                            "实有 ${periodTrafficRows.size} $unitWord · WiFi占 ${String.format(Locale.US, "%.1f%%", wifiRatio)}"
                        } else {
                            "实有 ${periodTrafficRows.size} $unitWord · 峰值 ${UnitFormatter.formatBytes(peakBytes)}"
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = "周期前台（${channel.shortLabel}）",
                        value = if (hasGranularFgBg) UnitFormatter.formatBytes(sumChanFg) else UnitFormatter.NO_RECORD,
                        supporting = if (hasGranularFgBg && fgBgBase > 0L) {
                            "占比 ${String.format(Locale.US, "%.1f%%", 100.0 - bgRatio)}"
                        } else {
                            "旧归档行未细分通道前后台"
                        },
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "周期后台（${channel.shortLabel}）",
                        value = if (hasGranularFgBg) UnitFormatter.formatBytes(sumChanBg) else UnitFormatter.NO_RECORD,
                        supporting = if (hasGranularFgBg && fgBgBase > 0L) {
                            "占比 ${String.format(Locale.US, "%.1f%%", bgRatio)}"
                        } else {
                            "后续每日自动沉淀完整明细"
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (proxyAppsInChannel.isNotEmpty() || displayVpnAttributed > 0L || periodRecoveredChan > 0L) {
                item {
                    ProxyPenetrationBanner(
                        channel = channel,
                        vpnAttributedBytes = displayVpnAttributed,
                        recoveredBytes = periodRecoveredChan,
                        proxyApps = proxyAppsInChannel,
                        hideProxyApps = hideProxyApps,
                        expandDetail = expandProxyDetail,
                        onToggleHideProxy = { hideProxyApps = !hideProxyApps },
                        onToggleExpand = { expandProxyDetail = !expandProxyDetail },
                        periodHint = activeSummary?.let { "周期明细覆盖 ${it.coveredDays} 天" },
                        localHttpProxyNote = activeSummary?.localHttpProxyNote.orEmpty().ifBlank { snapshot.trafficSummary.localHttpProxyNote }
                    )
                }
            }

            val maxBarBytes = when (channel) {
                TrafficChannel.ALL -> periodTrafficRows.maxOfOrNull { maxOf(it.trafficWifiBytes, it.trafficMobileBytes) } ?: 0L
                TrafficChannel.WIFI -> periodTrafficRows.maxOfOrNull { it.trafficWifiBytes } ?: 0L
                TrafficChannel.MOBILE -> periodTrafficRows.maxOfOrNull { it.trafficMobileBytes } ?: 0L
            }
            val useGb = maxBarBytes >= 1_073_741_824L
            val divisor = if (useGb) 1_073_741_824.0 else 1_048_576.0
            val unitLabel = if (useGb) "GB" else "MB"
            val bars = periodTrafficRows.map { row ->
                val shortLbl = if (period == StatsPeriod.YEAR) row.dateStr.takeLast(2) + "月" else row.dateStr.takeLast(5)
                when (channel) {
                    TrafficChannel.ALL -> PeriodChartBar(
                        key = row.dateStr,
                        shortLabel = shortLbl,
                        fullLabel = row.dateStr,
                        primaryValue = row.trafficWifiBytes / divisor,
                        secondaryValue = row.trafficMobileBytes / divisor,
                        primaryFormatted = UnitFormatter.formatBytes(row.trafficTotalBytes),
                        detailLine = "WiFi ${UnitFormatter.formatBytes(row.trafficWifiBytes)} / 移动 ${UnitFormatter.formatBytes(row.trafficMobileBytes)}"
                    )
                    TrafficChannel.WIFI -> {
                        val vpnW = row.trafficVpnWifiBytes
                        PeriodChartBar(
                            key = row.dateStr,
                            shortLabel = shortLbl,
                            fullLabel = row.dateStr,
                            primaryValue = row.trafficWifiBytes / divisor,
                            secondaryValue = null,
                            primaryFormatted = UnitFormatter.formatBytes(row.trafficWifiBytes),
                            detailLine = buildString {
                                if (row.trafficWifiFgBytes + row.trafficWifiBgBytes > 0L) {
                                    append("前 ${UnitFormatter.formatBytes(row.trafficWifiFgBytes)} / 后 ${UnitFormatter.formatBytes(row.trafficWifiBgBytes)}")
                                } else {
                                    append("占当日 ${String.format(Locale.US, "%.0f%%", if (row.trafficTotalBytes > 0L) row.trafficWifiBytes * 100.0 / row.trafficTotalBytes else 0.0)}")
                                }
                                if (vpnW >= 102_400L) append(" · 代理 ${UnitFormatter.formatBytes(vpnW)}")
                            }
                        )
                    }
                    TrafficChannel.MOBILE -> {
                        val vpnM = row.trafficVpnMobileBytes
                        PeriodChartBar(
                            key = row.dateStr,
                            shortLabel = shortLbl,
                            fullLabel = row.dateStr,
                            primaryValue = row.trafficMobileBytes / divisor,
                            secondaryValue = null,
                            primaryFormatted = UnitFormatter.formatBytes(row.trafficMobileBytes),
                            detailLine = buildString {
                                if (row.trafficMobileFgBytes + row.trafficMobileBgBytes > 0L) {
                                    append("前 ${UnitFormatter.formatBytes(row.trafficMobileFgBytes)} / 后 ${UnitFormatter.formatBytes(row.trafficMobileBgBytes)}")
                                } else {
                                    append("占当日 ${String.format(Locale.US, "%.0f%%", if (row.trafficTotalBytes > 0L) row.trafficMobileBytes * 100.0 / row.trafficTotalBytes else 0.0)}")
                                }
                                if (vpnM >= 102_400L) append(" · 代理 ${UnitFormatter.formatBytes(vpnM)}")
                            }
                        )
                    }
                }
            }
            val shownTrafficRows = selectedPeriodKey?.let { k -> periodTrafficRows.filter { it.dateStr == k } } ?: periodTrafficRows
            item {
                PeriodMetricBarChart(
                    title = when (channel) {
                        TrafficChannel.ALL -> "${period.rangeTitle}流量走势（WiFi vs 移动）"
                        TrafficChannel.WIFI -> "${period.rangeTitle} WiFi 流量走势"
                        TrafficChannel.MOBILE -> "${period.rangeTitle}移动数据走势"
                    },
                    unitLabel = unitLabel,
                    bars = bars,
                    selectedKey = selectedPeriodKey,
                    onSelectKey = { selectedPeriodKey = it },
                    primaryColor = if (channel == TrafficChannel.MOBILE) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                    secondaryColor = if (channel == TrafficChannel.ALL) MaterialTheme.colorScheme.tertiary else null,
                    primaryLegend = when (channel) {
                        TrafficChannel.ALL, TrafficChannel.WIFI -> "WiFi ($unitLabel)"
                        TrafficChannel.MOBILE -> "移动数据 ($unitLabel)"
                    },
                    secondaryLegend = if (channel == TrafficChannel.ALL) "移动数据 ($unitLabel)" else null
                )
            }

            // 周期内真实应用排行（由 dumpsys netstats detail full 逐日代理穿透聚合，支持 WiFi / 移动 / 全部与代理剥离）
            if (activeSummary != null && allApps.isNotEmpty()) {
                item {
                    SectionTitle(
                        title = "${period.rangeTitle}${channel.shortLabel}应用排行",
                        badge = "覆盖 ${activeSummary.coveredDays} 天 · ${filteredApps.size} 个应用",
                        subtitle = if (hideProxyApps) {
                            "已剥离代理转发项，按真实应用实际消耗排序"
                        } else {
                            "当前含代理应用残余流量，可在上方芯片一键剥离"
                        }
                    )
                }
                item {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("搜索${period.rangeTitle}应用名称或包名") },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp)
                    )
                }
                if (filteredApps.isEmpty()) {
                    item { EmptyNoticeCard("${period.rangeTitle}${channel.label}无匹配应用") }
                } else {
                    val visiblePeriodApps = if (search.isNotBlank() || showAllTrafficApps || filteredApps.size <= 10) {
                        filteredApps
                    } else {
                        filteredApps.take(10)
                    }
                    items(
                        visiblePeriodApps,
                        key = { "p|${period.name}|${channel.name}|${it.packageName}|${it.appName}|${it.isProxyApp}" }
                    ) { item ->
                        AppTrafficCard(item = item, channel = channel)
                    }
                    if (search.isBlank() && filteredApps.size > 10) {
                        item {
                            FilledTonalButton(
                                onClick = { showAllTrafficApps = !showAllTrafficApps },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Text(
                                    if (showAllTrafficApps) {
                                        "收起周期应用排行（仅看前 10 项）"
                                    } else {
                                        "展开全部 ${filteredApps.size} 个应用（其余 ${filteredApps.size - 10} 个）"
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 按日 / 按月归档明细（默认折叠展示最近 5 条，可按需展开全部）
            item {
                SectionTitle(
                    title = if (period == StatsPeriod.YEAR) "按月${channel.shortLabel}归档明细" else "按日${channel.shortLabel}归档明细",
                    badge = "${shownTrafficRows.size} $unitWord"
                )
            }
            if (shownTrafficRows.isEmpty()) {
                item { EmptyNoticeCard("${period.rangeTitle}${channel.label}记录：${UnitFormatter.NO_RECORD}") }
            } else {
                val visibleRows = if (selectedPeriodKey != null || showAllPeriodRows || shownTrafficRows.size <= 5) {
                    shownTrafficRows
                } else {
                    shownTrafficRows.take(5)
                }
                items(visibleRows, key = { "row|${period.name}|${channel.name}|${it.dateStr}" }) { d ->
                    val rTot = rowChannelBytes(d, channel)
                    val rFg = rowChannelFgBytes(d, channel)
                    val rBg = rowChannelBgBytes(d, channel)
                    val rVpn = rowChannelVpnBytes(d, channel)
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = when {
                                        d.dateStr == snapshot.dateStr -> "${d.dateStr} · 今日"
                                        period == StatsPeriod.YEAR -> "${d.dateStr}（${d.source}）"
                                        else -> d.dateStr
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = UnitFormatter.formatBytes(rTot),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (channel == TrafficChannel.MOBILE) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = when (channel) {
                                    TrafficChannel.ALL -> "WiFi ${UnitFormatter.formatBytes(d.trafficWifiBytes)} · 移动 ${UnitFormatter.formatBytes(d.trafficMobileBytes)}"
                                    TrafficChannel.WIFI -> {
                                        val pct = if (d.trafficTotalBytes > 0L) d.trafficWifiBytes * 100.0 / d.trafficTotalBytes else 0.0
                                        "占当日总流量 ${String.format(Locale.US, "%.1f%%", pct)} · 移动 ${UnitFormatter.formatBytes(d.trafficMobileBytes)}"
                                    }
                                    TrafficChannel.MOBILE -> {
                                        val pct = if (d.trafficTotalBytes > 0L) d.trafficMobileBytes * 100.0 / d.trafficTotalBytes else 0.0
                                        "占当日总流量 ${String.format(Locale.US, "%.1f%%", pct)} · WiFi ${UnitFormatter.formatBytes(d.trafficWifiBytes)}"
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val fgBgText = if (channel == TrafficChannel.ALL || rFg + rBg > 0L) {
                                "前台 ${UnitFormatter.formatBytes(rFg)} · 后台 ${UnitFormatter.formatBytes(rBg)}"
                            } else {
                                "前后台细分：待新日归档沉淀"
                            }
                            val vpnSuffix = if (rVpn >= 102_400L) " · 经代理 ${UnitFormatter.formatBytes(rVpn)}" else ""
                            Text(
                                text = fgBgText + vpnSuffix,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (selectedPeriodKey == null && shownTrafficRows.size > 5) {
                    item {
                        FilledTonalButton(
                            onClick = { showAllPeriodRows = !showAllPeriodRows },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Text(
                                if (showAllPeriodRows) {
                                    "收起明细（仅看最近 5 $unitWord）"
                                } else {
                                    "展开全部 ${shownTrafficRows.size} ${unitWord}明细"
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProxyPenetrationBanner(
    channel: TrafficChannel,
    vpnAttributedBytes: Long,
    recoveredBytes: Long,
    proxyApps: List<AppTrafficItem>,
    hideProxyApps: Boolean,
    expandDetail: Boolean,
    onToggleHideProxy: () -> Unit,
    onToggleExpand: () -> Unit,
    periodHint: String? = null,
    localHttpProxyNote: String = ""
) {
    val proxyResidualChan = proxyApps.sumOf { appChannelBytes(it, channel) }
    val showHttpProxyWarn = localHttpProxyNote.isNotBlank() && proxyResidualChan >= 5_242_880L
    Card(
        onClick = onToggleExpand,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "VPN / 代理穿透已算清（${channel.shortLabel}）",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    val summaryLine = buildString {
                        if (vpnAttributedBytes > 0L) {
                            append("已归还各应用 ${UnitFormatter.formatBytes(vpnAttributedBytes)}")
                        }
                        if (recoveredBytes > 0L) {
                            if (isNotEmpty()) append(" · ")
                            append("补齐未迁移 ${UnitFormatter.formatBytes(recoveredBytes)}")
                        }
                        if (proxyResidualChan > 0L) {
                            if (isNotEmpty()) append(" · ")
                            append("代理残余 ${UnitFormatter.formatBytes(proxyResidualChan)}")
                        }
                        if (isEmpty() && proxyApps.isNotEmpty()) {
                            append("已识别 ${proxyApps.size} 个代理应用")
                        }
                        if (periodHint != null) {
                            if (isNotEmpty()) append(" · ")
                            append(periodHint)
                        }
                    }
                    if (summaryLine.isNotBlank()) {
                        Text(
                            text = summaryLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                FilterChip(
                    selected = hideProxyApps,
                    onClick = onToggleHideProxy,
                    label = { Text(if (hideProxyApps) "已剥离代理" else "含代理项") }
                )
            }
            if (showHttpProxyWarn) {
                Text(
                    text = "⚠️ 检测到同时开启了系统 HTTP 代理（$localHttpProxyNote）：走本地回环（lo）绕开 tun0 的应用（如 X、微信部分连接、浏览器、Google）不被内核记入 UID，导致约 ${UnitFormatter.formatBytes(proxyResidualChan)} 残留在代理名下。在 FlClash 关闭「系统代理」（仅保留 TUN）后，未来流量将 100% 精准归还各应用。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            AnimatedVisibility(visible = expandDetail) {
                val proxyDesc = if (proxyApps.isNotEmpty()) {
                    proxyApps.joinToString("、") {
                        "${it.appName} (残余 ${UnitFormatter.formatBytes(appChannelBytes(it, channel))})"
                    }
                } else {
                    "当前通道下代理应用已全部扣除归零"
                }
                Text(
                    text = if (hideProxyApps) {
                        "已剥离 ${proxyApps.size} 个代理残余项（不含在上方真实应用排行内）：$proxyDesc"
                    } else {
                        "当前在列表中保留 ${proxyApps.size} 个代理残余项（已扣除所有已归还真实应用的 tun0 字节）：$proxyDesc"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun AppUsageCard(app: AppPowerUsage, maxDurationMs: Long) {
    val isShort = app.foregroundDurationMs < 300_000L
    val drainText = if (app.drainPct > 0) "${app.drainPct}%" else "<1%"
    val brightText = app.avgBrightnessNit?.let { String.format(Locale.US, "%.0f nit", it) } ?: UnitFormatter.NO_RECORD

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isShort) "${app.appName} *" else app.appName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = app.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "掉电 $drainText",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = UnitFormatter.formatDurationMs(app.foregroundDurationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { (app.foregroundDurationMs.toFloat() / maxDurationMs).coerceIn(0.02f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "速率 ${UnitFormatter.formatRatePctPerHour(app.drainRatePctPerHour)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "电流 ${UnitFormatter.formatCurrentMa(app.avgCurrentMa)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "亮度 $brightText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AppTrafficCard(
    item: AppTrafficItem,
    channel: TrafficChannel = TrafficChannel.ALL
) {
    val chanTotal = appChannelBytes(item, channel)
    val chanFg = appChannelFgBytes(item, channel)
    val chanBg = appChannelBgBytes(item, channel)
    val chanVpn = appChannelVpnBytes(item, channel)
    val fgRatio = if (chanTotal > 0L) (chanFg.toFloat() / chanTotal).coerceIn(0f, 1f) else 0f
    val bgRatioPct = if (chanTotal > 0L) chanBg * 100.0 / chanTotal else 0.0
    val vpnPillLabel = when (channel) {
        TrafficChannel.ALL -> "经代理 ${UnitFormatter.formatBytes(chanVpn)}"
        TrafficChannel.WIFI -> "WiFi代理 ${UnitFormatter.formatBytes(chanVpn)}"
        TrafficChannel.MOBILE -> "移动代理 ${UnitFormatter.formatBytes(chanVpn)}"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = item.appName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (item.isProxyApp) {
                            StatusPill(
                                text = "代理/VPN",
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        } else if (chanVpn >= 102_400L) {
                            StatusPill(
                                text = vpnPillLabel,
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                    Text(
                        text = item.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = UnitFormatter.formatBytes(chanTotal),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (channel == TrafficChannel.MOBILE) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(8.dp))
            // Dual-color foreground vs background bar (adapts to ALL / WiFi / Mobile)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            ) {
                if (fgRatio > 0f) {
                    Box(
                        modifier = Modifier
                            .weight(fgRatio.coerceAtLeast(0.01f))
                            .height(6.dp)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
                val bgRatio = 1f - fgRatio
                if (bgRatio > 0f) {
                    Box(
                        modifier = Modifier
                            .weight(bgRatio.coerceAtLeast(0.01f))
                            .height(6.dp)
                            .background(MaterialTheme.colorScheme.tertiary)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "前台 ${UnitFormatter.formatBytes(chanFg)}  ·  后台 ${UnitFormatter.formatBytes(chanBg)} (${String.format(Locale.US, "%.1f%%", bgRatioPct)})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = when (channel) {
                    TrafficChannel.ALL ->
                        "WiFi：前 ${UnitFormatter.formatBytes(item.wifiFgBytes)} / 后 ${UnitFormatter.formatBytes(item.wifiBgBytes)}   |   移动：前 ${UnitFormatter.formatBytes(item.mobileFgBytes)} / 后 ${UnitFormatter.formatBytes(item.mobileBgBytes)}"
                    TrafficChannel.WIFI -> {
                        val share = if (item.totalBytes > 0L) item.wifiTotalBytes * 100.0 / item.totalBytes else 0.0
                        "WiFi 占该应用 ${String.format(Locale.US, "%.1f%%", share)}  ·  同周期移动 ${UnitFormatter.formatBytes(item.mobileTotalBytes)}"
                    }
                    TrafficChannel.MOBILE -> {
                        val share = if (item.totalBytes > 0L) item.mobileTotalBytes * 100.0 / item.totalBytes else 0.0
                        "移动占该应用 ${String.format(Locale.US, "%.1f%%", share)}  ·  同周期 WiFi ${UnitFormatter.formatBytes(item.wifiTotalBytes)}"
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

internal fun formatTempRange(minC: Double?, maxC: Double?): String {
    if (minC == null || maxC == null) return UnitFormatter.NO_RECORD
    return String.format(Locale.US, "%.1f ℃ ~ %.1f ℃", minC, maxC)
}
