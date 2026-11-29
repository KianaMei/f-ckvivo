package dev.ganvivo.powerinsight.ui.screens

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import dev.ganvivo.powerinsight.data.PowerSnapshot
import dev.ganvivo.powerinsight.ui.components.EmptyNoticeCard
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

        // 今日按小时时间分布
        item {
            SectionTitle(
                title = "今日按小时时间分布",
                subtitle = "不排除充电时段，展示每小时充入、放出、亮屏时长、灭屏时长及状态（点击柱图筛选小时）"
            )
        }

        item {
            HourlyPowerChart(
                items = snapshot.hourlyItems,
                selectedHour = selectedHour,
                onSelectHour = { selectedHour = it }
            )
        }

        val displayedHours = if (selectedHour != null) {
            snapshot.hourlyItems.filter { it.hour == selectedHour }
        } else {
            snapshot.hourlyItems
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    if (displayedHours.isEmpty()) {
                        Text(
                            text = UnitFormatter.NO_RECORD,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    } else {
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
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            }
                        }
                    }
                }
            }
        }

        // 待机与网络唤醒信息
        item {
            SectionTitle(
                title = "待机分段与系统唤醒",
                subtitle = "统计今日长/短灭屏待机分段与唤醒记录"
            )
        }
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    KeyValueLine("长待机 (≥30分钟)", "${sb.longStandbyCount} 段 · ${UnitFormatter.formatDurationMs(sb.longStandbyDurationMs)}")
                    KeyValueLine("短待机 (<30分钟)", "${sb.shortStandbyCount} 段 · ${UnitFormatter.formatDurationMs(sb.shortStandbyDurationMs)}")
                    KeyValueLine("总唤醒次数", "${sb.totalWakeupCount} 次")
                    if (sb.topNetWakeups.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Top 网络唤醒源",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        sb.topNetWakeups.take(5).forEach { nw ->
                            KeyValueLine(nw.appName, "${nw.count} 次")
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
                items(filteredApps, key = { it.packageName }) { app ->
                    AppUsageCard(app = app, maxDurationMs = maxDur)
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

@Composable
fun NetworkTrafficScreen(
    snapshot: PowerSnapshot,
    trends: List<DailyTrendRecord>,
    contentPadding: PaddingValues
) {
    var period by remember { mutableStateOf(StatsPeriod.DAY) }
    var selectedPeriodKey by remember(period) { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var hideProxyApps by remember { mutableStateOf(true) } // 默认剥离 FlClash / Clash / Bettbox 等代理转发项

    val tr = snapshot.trafficSummary
    val proxyTrafficApps = remember(tr.apps) { tr.apps.filter { it.isProxyApp } }
    val realTrafficApps = remember(tr.apps) { tr.apps.filter { !it.isProxyApp } }
    val filteredTraffic = remember(tr.apps, search, hideProxyApps) {
        val base = if (hideProxyApps) realTrafficApps else tr.apps
        val q = search.trim().lowercase()
        if (q.isEmpty()) base else base.filter {
            it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    val displayBase = if (hideProxyApps && realTrafficApps.isNotEmpty()) realTrafficApps else tr.apps
    val dispWifi = displayBase.sumOf { it.wifiFgBytes + it.wifiBgBytes }
    val dispMob = displayBase.sumOf { it.mobileFgBytes + it.mobileBgBytes }
    val dispFg = displayBase.sumOf { it.fgBytes }
    val dispBg = displayBase.sumOf { it.bgBytes }
    val dispTotal = dispWifi + dispMob
    val dispBgRatio = if (dispTotal > 0L) dispBg * 100.0 / dispTotal else 0.0

    val mergedRecords = remember(snapshot, trends) { PeriodAggregator.mergedDailyRecords(snapshot, trends) }
    val periodTrafficRows = remember(mergedRecords, period, snapshot.dateStr) {
        val sliced = PeriodAggregator.sliceForPeriod(mergedRecords, period, snapshot.dateStr)
        val rows = if (period == StatsPeriod.YEAR) PeriodAggregator.groupByMonth(sliced) else sliced
        rows.filter { it.trafficTotalBytes > 0L }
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
                title = if (period == StatsPeriod.DAY) "真实应用网络流量" else "网络流量周期统计",
                badge = if (period == StatsPeriod.DAY) "${if (hideProxyApps) realTrafficApps.size else tr.apps.size} 个应用" else period.rangeTitle,
                subtitle = if (period == StatsPeriod.DAY) {
                    buildString {
                        append("自动穿透 VPN 隧道（tun0）还原真实应用流量，默认剥离代理转发项")
                        if (tr.trafficSource.isNotBlank()) append(" · ${tr.trafficSource}")
                    }
                } else {
                    "已剥离代理转发重复计量，按日 / 周 / 月 / 年汇总 WiFi、移动数据与前后台流量"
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = if (hideProxyApps && proxyTrafficApps.isNotEmpty()) "真实应用总流量" else "今日总流量",
                        value = UnitFormatter.formatBytes(dispTotal),
                        supporting = "WiFi ${UnitFormatter.formatBytes(dispWifi)}\n移动 ${UnitFormatter.formatBytes(dispMob)}",
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "前台 / 后台",
                        value = UnitFormatter.formatBytes(dispFg),
                        supporting = "后台 ${UnitFormatter.formatBytes(dispBg)}\n后台占比 ${String.format(Locale.US, "%.2f%%", dispBgRatio)}",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (proxyTrafficApps.isNotEmpty() || tr.proxyRecoveredBytes > 0L) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "VPN / 代理流量穿透",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                FilterChip(
                                    selected = hideProxyApps,
                                    onClick = { hideProxyApps = !hideProxyApps },
                                    label = { Text(if (hideProxyApps) "已剥离代理项" else "显示代理项") }
                                )
                            }
                            if (tr.proxyRecoveredBytes > 0L) {
                                Text(
                                    text = "已从系统 tun0 隧道还原 ${UnitFormatter.formatBytes(tr.proxyRecoveredBytes)} 到各真实应用并从代理等额去重。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                            if (proxyTrafficApps.isNotEmpty()) {
                                val proxyDesc = proxyTrafficApps.joinToString("、") {
                                    "${it.appName} (${UnitFormatter.formatBytes(it.totalBytes)})"
                                }
                                Text(
                                    text = if (hideProxyApps) {
                                        "已从排行中剥离 ${proxyTrafficApps.size} 个代理转发项（剩余封装开销 / 未走 tun0 转发）：$proxyDesc"
                                    } else {
                                        "当前包含 ${proxyTrafficApps.size} 个代理应用（标有「代理/VPN」）：$proxyDesc"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                                )
                            }
                        }
                    }
                }
            }

            if (filteredTraffic.isEmpty()) {
                item { EmptyNoticeCard("今日网络流量：${UnitFormatter.NO_RECORD}") }
            } else {
                items(filteredTraffic, key = { "${it.packageName}|${it.appName}" }) { item ->
                    AppTrafficCard(item = item)
                }
            }
        } else {
            val unitWord = if (period == StatsPeriod.YEAR) "个月" else "天"
            val sumTotal = periodTrafficRows.sumOf { it.trafficTotalBytes }
            val sumWifi = periodTrafficRows.sumOf { it.trafficWifiBytes }
            val sumMob = periodTrafficRows.sumOf { it.trafficMobileBytes }
            val sumFg = periodTrafficRows.sumOf { it.trafficFgBytes }
            val sumBg = periodTrafficRows.sumOf { it.trafficBgBytes }
            val avgBytes = if (periodTrafficRows.isNotEmpty()) sumTotal / periodTrafficRows.size else 0L
            val bgRatio = if (sumTotal > 0L) sumBg * 100.0 / sumTotal else 0.0
            val wifiRatio = if (sumTotal > 0L) sumWifi * 100.0 / sumTotal else 0.0

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = "${period.rangeTitle}总流量",
                        value = UnitFormatter.formatBytes(sumTotal),
                        supporting = "WiFi ${UnitFormatter.formatBytes(sumWifi)}\n移动 ${UnitFormatter.formatBytes(sumMob)}",
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = if (period == StatsPeriod.YEAR) "月均流量" else "日均流量",
                        value = UnitFormatter.formatBytes(avgBytes),
                        supporting = "实有 ${periodTrafficRows.size} $unitWord · WiFi占 ${String.format(Locale.US, "%.1f%%", wifiRatio)}",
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
                        label = "周期前台流量",
                        value = UnitFormatter.formatBytes(sumFg),
                        supporting = "占比 ${String.format(Locale.US, "%.1f%%", 100.0 - bgRatio)}",
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "周期后台流量",
                        value = UnitFormatter.formatBytes(sumBg),
                        supporting = "占比 ${String.format(Locale.US, "%.1f%%", bgRatio)}",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            val maxRowBytes = periodTrafficRows.maxOfOrNull { maxOf(it.trafficWifiBytes, it.trafficMobileBytes) } ?: 0L
            val useGb = maxRowBytes >= 1_073_741_824L
            val divisor = if (useGb) 1_073_741_824.0 else 1_048_576.0
            val unitLabel = if (useGb) "GB" else "MB"
            val bars = periodTrafficRows.map { row ->
                PeriodChartBar(
                    key = row.dateStr,
                    shortLabel = if (period == StatsPeriod.YEAR) row.dateStr.takeLast(2) + "月" else row.dateStr.takeLast(5),
                    fullLabel = row.dateStr,
                    primaryValue = row.trafficWifiBytes / divisor,
                    secondaryValue = row.trafficMobileBytes / divisor,
                    primaryFormatted = UnitFormatter.formatBytes(row.trafficTotalBytes),
                    detailLine = "WiFi ${UnitFormatter.formatBytes(row.trafficWifiBytes)} / 移动 ${UnitFormatter.formatBytes(row.trafficMobileBytes)}"
                )
            }
            val shownTrafficRows = selectedPeriodKey?.let { k -> periodTrafficRows.filter { it.dateStr == k } } ?: periodTrafficRows
            item {
                PeriodMetricBarChart(
                    title = "${period.rangeTitle}流量走势（WiFi vs 移动）",
                    unitLabel = unitLabel,
                    bars = bars,
                    selectedKey = selectedPeriodKey,
                    onSelectKey = { selectedPeriodKey = it },
                    primaryColor = MaterialTheme.colorScheme.primary,
                    secondaryColor = MaterialTheme.colorScheme.tertiary,
                    primaryLegend = "WiFi ($unitLabel)",
                    secondaryLegend = "移动数据 ($unitLabel)"
                )
            }

            if (shownTrafficRows.isEmpty()) {
                item { EmptyNoticeCard("${period.rangeTitle}流量记录：${UnitFormatter.NO_RECORD}") }
            } else {
                items(shownTrafficRows, key = { it.dateStr }) { d ->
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
                                    text = UnitFormatter.formatBytes(d.trafficTotalBytes),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "WiFi ${UnitFormatter.formatBytes(d.trafficWifiBytes)} · 移动 ${UnitFormatter.formatBytes(d.trafficMobileBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "前台 ${UnitFormatter.formatBytes(d.trafficFgBytes)} · 后台 ${UnitFormatter.formatBytes(d.trafficBgBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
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
private fun AppTrafficCard(item: AppTrafficItem) {
    val fgRatio = if (item.totalBytes > 0L) (item.fgBytes.toFloat() / item.totalBytes).coerceIn(0f, 1f) else 0f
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
                        } else if (item.vpnTunnelBytes >= 102_400L) {
                            StatusPill(
                                text = "经代理 ${UnitFormatter.formatBytes(item.vpnTunnelBytes)}",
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
                Text(
                    text = UnitFormatter.formatBytes(item.totalBytes),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(8.dp))
            // Dual-color foreground vs background bar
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
                text = "前台 ${UnitFormatter.formatBytes(item.fgBytes)}  ·  后台 ${UnitFormatter.formatBytes(item.bgBytes)} (${String.format(Locale.US, "%.1f%%", item.bgRatioPct)})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "WiFi：前 ${UnitFormatter.formatBytes(item.wifiFgBytes)} / 后 ${UnitFormatter.formatBytes(item.wifiBgBytes)}   |   移动：前 ${UnitFormatter.formatBytes(item.mobileFgBytes)} / 后 ${UnitFormatter.formatBytes(item.mobileBgBytes)}",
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
