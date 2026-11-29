package dev.ganvivo.powerinsight.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ganvivo.powerinsight.data.DailyTrendRecord
import dev.ganvivo.powerinsight.data.PowerSnapshot
import dev.ganvivo.powerinsight.data.toDailyTrendRecord
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

enum class StatsPeriod(val label: String, val rangeTitle: String) {
    DAY("日", "今日实时"),
    WEEK("周", "近 7 天"),
    MONTH("月", "近 30 天"),
    YEAR("年", "近 12 个月")
}

data class PeriodChartBar(
    val key: String,
    val shortLabel: String,
    val fullLabel: String,
    val primaryValue: Double,
    val secondaryValue: Double? = null,
    val primaryFormatted: String,
    val detailLine: String
)

/**
 * 通用「日 / 周 / 月 / 年」四维周期切换条（用于耗电、充电、流量、温度四大独立板块）。
 */
@Composable
fun PeriodSelectorBar(
    selected: StatsPeriod,
    onSelect: (StatsPeriod) -> Unit,
    modifier: Modifier = Modifier
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        StatsPeriod.entries.forEachIndexed { idx, p ->
            SegmentedButton(
                selected = selected == p,
                onClick = { onSelect(p) },
                shape = SegmentedButtonDefaults.itemShape(idx, StatsPeriod.entries.size)
            ) {
                Text(p.label, maxLines = 1)
            }
        }
    }
}

/**
 * 通用周期柱状趋势图（支持单柱或双对比柱，直接点击任意柱子或底部刻度即可高亮查看具体数值并联动下方列表）。
 */
@Composable
fun PeriodMetricBarChart(
    title: String,
    unitLabel: String,
    bars: List<PeriodChartBar>,
    selectedKey: String? = null,
    onSelectKey: ((String?) -> Unit)? = null,
    primaryColor: Color = MaterialTheme.colorScheme.primary,
    secondaryColor: Color? = null,
    primaryLegend: String? = null,
    secondaryLegend: String? = null,
    modifier: Modifier = Modifier
) {
    if (bars.isEmpty()) {
        EmptyNoticeCard("该周期暂无已归档记录（持续使用后自动每日沉淀周/月/年数据）")
        return
    }
    var localSelected by remember(bars) { mutableStateOf<String?>(null) }
    val activeKey = if (onSelectKey != null) selectedKey else localSelected
    val toggleSelect: (String?) -> Unit = { next ->
        if (onSelectKey != null) onSelectKey(next) else localSelected = next
    }
    val view = LocalView.current
    val latestActive by rememberUpdatedState(activeKey)
    val latestToggle by rememberUpdatedState(toggleSelect)

    val ordered = remember(bars) { bars.asReversed() } // 从旧到新
    val selectedBar = activeKey?.let { k -> ordered.firstOrNull { it.key == k } }
    val maxVal = max(
        0.1,
        ordered.maxOf { max(it.primaryValue, it.secondaryValue ?: 0.0) }
    )
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val selectedBg = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "峰值 ${String.format(Locale.US, "%.1f", maxVal)} $unitLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (primaryLegend != null) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("● $primaryLegend", style = MaterialTheme.typography.labelSmall, color = primaryColor)
                        if (secondaryLegend != null && secondaryColor != null) {
                            Text("● $secondaryLegend", style = MaterialTheme.typography.labelSmall, color = secondaryColor)
                        }
                    }
                    if (selectedBar == null) {
                        Text(
                            text = "点击柱体查看详情",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    }
                }
            }
            if (selectedBar != null) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    onClick = { toggleSelect(null) },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${selectedBar.fullLabel} · ${selectedBar.primaryFormatted}${if (selectedBar.detailLine.isNotBlank()) " · ${selectedBar.detailLine}" else ""}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "取消",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(142.dp)
                    .pointerInput(ordered) {
                        detectTapGestures { offset ->
                            if (ordered.isEmpty() || size.width <= 0) return@detectTapGestures
                            val idx = ((offset.x / size.width.toFloat()) * ordered.size)
                                .toInt()
                                .coerceIn(0, ordered.lastIndex)
                            val key = ordered[idx].key
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            latestToggle(if (latestActive == key) null else key)
                        }
                    }
            ) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val h = size.height - 6.dp.toPx()
                    val w = size.width
                    for (i in 0..2) {
                        val y = h * (i / 2f)
                        drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1.dp.toPx())
                    }
                    val n = ordered.size.coerceAtLeast(1)
                    val slotW = w / n
                    val secColor = secondaryColor
                    val hasSecond = secColor != null && ordered.any { (it.secondaryValue ?: 0.0) > 0.0 }
                    ordered.forEachIndexed { idx, bar ->
                        val left = idx * slotW
                        val isSel = activeKey == bar.key
                        val dimAlpha = if (activeKey != null && !isSel) 0.32f else 1f
                        if (isSel) {
                            drawRoundRect(
                                color = selectedBg,
                                topLeft = Offset(left + 1.5.dp.toPx(), 0f),
                                size = Size((slotW - 3.dp.toPx()).coerceAtLeast(4.dp.toPx()), h),
                                cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx())
                            )
                        }
                        if (hasSecond && secColor != null) {
                            val bw = (slotW * 0.34f).coerceIn(3.dp.toPx(), 14.dp.toPx())
                            val gap = (bw * 0.2f).coerceAtLeast(1.dp.toPx())
                            val cx = left + slotW / 2f
                            val h1 = (bar.primaryValue / maxVal).toFloat().coerceIn(0f, 1f) * h
                            val h2 = ((bar.secondaryValue ?: 0.0) / maxVal).toFloat().coerceIn(0f, 1f) * h
                            if (h1 > 1f) {
                                drawRoundRect(
                                    color = primaryColor.copy(alpha = dimAlpha),
                                    topLeft = Offset(cx - bw - gap / 2f, h - h1),
                                    size = Size(bw, h1),
                                    cornerRadius = CornerRadius(bw / 2f, bw / 2f)
                                )
                            }
                            if (h2 > 1f) {
                                drawRoundRect(
                                    color = secColor.copy(alpha = dimAlpha),
                                    topLeft = Offset(cx + gap / 2f, h - h2),
                                    size = Size(bw, h2),
                                    cornerRadius = CornerRadius(bw / 2f, bw / 2f)
                                )
                            }
                        } else {
                            val bw = (slotW * 0.56f).coerceIn(4.dp.toPx(), 20.dp.toPx())
                            val h1 = (bar.primaryValue / maxVal).toFloat().coerceIn(0f, 1f) * h
                            if (h1 > 1f) {
                                drawRoundRect(
                                    color = primaryColor.copy(alpha = dimAlpha),
                                    topLeft = Offset(left + (slotW - bw) / 2f, h - h1),
                                    size = Size(bw, h1),
                                    cornerRadius = CornerRadius(bw / 2f, bw / 2f)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                val labelStep = when {
                    ordered.size <= 7 -> 1
                    ordered.size <= 14 -> 2
                    else -> (ordered.size / 5).coerceAtLeast(3)
                }
                ordered.forEachIndexed { idx, bar ->
                    val isSel = activeKey == bar.key
                    val show = isSel || idx == 0 || idx == ordered.lastIndex || idx % labelStep == 0
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                toggleSelect(if (isSel) null else bar.key)
                            }
                            .padding(vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (show) bar.shortLabel else "",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Clip
                        )
                    }
                }
            }
        }
    }
}

/**
 * 将当前快照与 daily_archive 列表融合，并按「周 / 月 / 年」切片或按月聚合。
 */
object PeriodAggregator {
    fun mergedDailyRecords(
        snapshot: PowerSnapshot,
        storedTrends: List<DailyTrendRecord>
    ): List<DailyTrendRecord> {
        val byDate = LinkedHashMap<String, DailyTrendRecord>()
        val todayRec = snapshot.toDailyTrendRecord("live")
        byDate[todayRec.dateStr] = todayRec
        for (r in storedTrends) {
            if (r.dateStr == todayRec.dateStr) continue
            byDate[r.dateStr] = r
        }
        return byDate.values.sortedByDescending { it.dateStr }
    }

    fun sliceForPeriod(
        allRecordsDesc: List<DailyTrendRecord>,
        period: StatsPeriod,
        anchorDateStr: String
    ): List<DailyTrendRecord> {
        val anchor = runCatching { LocalDate.parse(anchorDateStr) }.getOrElse { LocalDate.now() }
        val cutoff = when (period) {
            StatsPeriod.DAY -> anchor
            StatsPeriod.WEEK -> anchor.minusDays(6)
            StatsPeriod.MONTH -> anchor.minusDays(29)
            StatsPeriod.YEAR -> anchor.minusMonths(11).withDayOfMonth(1)
        }
        val cutoffStr = cutoff.format(DateTimeFormatter.ISO_LOCAL_DATE)
        return allRecordsDesc.filter { it.dateStr >= cutoffStr && it.dateStr <= anchorDateStr }
    }

    /**
     * 按月聚合（用于「年」周期统计，将同一 YYYY-MM 下的每日记录聚合成单月条目）。
     */
    fun groupByMonth(recordsDesc: List<DailyTrendRecord>): List<DailyTrendRecord> {
        val grouped = recordsDesc.groupBy { it.dateStr.take(7) }
        return grouped.entries.sortedByDescending { it.key }.map { (ym, list) ->
            val drainSum = list.sumOf { it.totalDrainPct }
            val chgSum = list.sumOf { it.totalChargePct }
            val drainMs = list.sumOf { it.drainDurationMs }
            val rate = if (drainMs > 0L) drainSum / (drainMs / 3_600_000.0)
            else list.filter { it.drainRatePctPerHour > 0 }.map { it.drainRatePctPerHour }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
            val chgMins = list.mapNotNull { it.chargeTempMinC }
            val chgMaxs = list.mapNotNull { it.chargeTempMaxC }
            val chgAvgs = list.mapNotNull { it.chargeTempAvgC }
            val disMins = list.mapNotNull { it.dischargeTempMinC }
            val disMaxs = list.mapNotNull { it.dischargeTempMaxC }
            val disAvgs = list.mapNotNull { it.dischargeTempAvgC }
            DailyTrendRecord(
                dateStr = ym,
                totalDrainPct = drainSum,
                totalChargePct = chgSum,
                drainDurationMs = drainMs,
                drainRatePctPerHour = rate,
                screenOnDurationMs = list.sumOf { it.screenOnDurationMs },
                screenOnDrainPct = list.sumOf { it.screenOnDrainPct },
                screenOffDurationMs = list.sumOf { it.screenOffDurationMs },
                screenOffDrainPct = list.sumOf { it.screenOffDrainPct },
                source = "${list.size}天汇总",
                chargeSessionCount = list.sumOf { it.chargeSessionCount },
                chargeDurationMs = list.sumOf { it.chargeDurationMs },
                trafficTotalBytes = list.sumOf { it.trafficTotalBytes },
                trafficWifiBytes = list.sumOf { it.trafficWifiBytes },
                trafficMobileBytes = list.sumOf { it.trafficMobileBytes },
                trafficFgBytes = list.sumOf { it.trafficFgBytes },
                trafficBgBytes = list.sumOf { it.trafficBgBytes },
                trafficWifiFgBytes = list.sumOf { it.trafficWifiFgBytes },
                trafficWifiBgBytes = list.sumOf { it.trafficWifiBgBytes },
                trafficMobileFgBytes = list.sumOf { it.trafficMobileFgBytes },
                trafficMobileBgBytes = list.sumOf { it.trafficMobileBgBytes },
                trafficVpnWifiBytes = list.sumOf { it.trafficVpnWifiBytes },
                trafficVpnMobileBytes = list.sumOf { it.trafficVpnMobileBytes },
                trafficProxyRecoveredBytes = list.sumOf { it.trafficProxyRecoveredBytes },
                chargeTempMinC = chgMins.minOrNull(),
                chargeTempMaxC = chgMaxs.maxOrNull(),
                chargeTempAvgC = chgAvgs.takeIf { it.isNotEmpty() }?.average(),
                dischargeTempMinC = disMins.minOrNull(),
                dischargeTempMaxC = disMaxs.maxOrNull(),
                dischargeTempAvgC = disAvgs.takeIf { it.isNotEmpty() }?.average(),
                tempSampleCount = list.sumOf { it.tempSampleCount },
                hotSampleCount = list.sumOf { it.hotSampleCount }
            )
        }
    }
}
