package dev.ganvivo.powerinsight.ui.components

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ganvivo.powerinsight.data.ChargeCurveMeta
import dev.ganvivo.powerinsight.data.ChargeCurvePoint
import dev.ganvivo.powerinsight.data.ChargeCurveRecord
import dev.ganvivo.powerinsight.data.ChargeCurveRecorderState
import dev.ganvivo.powerinsight.data.FoldHardwareInfo
import dev.ganvivo.powerinsight.data.HardwareBlackboxInfo
import dev.ganvivo.powerinsight.util.UnitFormatter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 双电芯（主/副电池）实时充放电均衡状态 + 硅碳负极/线缆阻抗黑匣子卡片。
 */
@Composable
fun DualCellBalanceCard(
    blackbox: HardwareBlackboxInfo,
    livePoint: ChargeCurvePoint? = null,
    modifier: Modifier = Modifier
) {
    val dc = blackbox.dualCell
    var showExtraHardware by remember { mutableStateOf(false) }
    val masterV = livePoint?.masterVoltV ?: dc.masterVoltageV
    val slaveV = livePoint?.slaveVoltV ?: dc.slaveVoltageV
    val masterCurr = livePoint?.masterCurrMa ?: dc.masterCurrentMa
    val slaveCurr = livePoint?.slaveCurrMa ?: dc.slaveCurrentMa
    val diffMv = if (masterV != null && slaveV != null) {
        kotlin.math.round(abs(masterV - slaveV) * 1000.0).toInt()
    } else {
        dc.voltageDiffMv
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "双电芯主 / 副电池均衡监控",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (dc.detected || (masterV != null && slaveV != null)) {
                            "直连 vfcs-cms / fuelsummary 硬件并联双电芯节点"
                        } else {
                            "未检测到并联双电芯节点（单电芯机型或节点未开放）"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val (badgeText, badgeBg, badgeFg) = when {
                    dc.balanceChargingActive == true -> Triple(
                        "均衡充电中",
                        MaterialTheme.colorScheme.tertiaryContainer,
                        MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    diffMv != null && diffMv <= 15 -> Triple(
                        "压差 ${diffMv}mV · 均衡",
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    diffMv != null && diffMv <= 40 -> Triple(
                        "压差 ${diffMv}mV · 正常",
                        MaterialTheme.colorScheme.secondaryContainer,
                        MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    diffMv != null -> Triple(
                        "压差 ${diffMv}mV · 偏大",
                        MaterialTheme.colorScheme.errorContainer,
                        MaterialTheme.colorScheme.onErrorContainer
                    )
                    dc.slaveConnected == true -> Triple(
                        "双芯在线",
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    else -> Triple(
                        "常规电芯",
                        MaterialTheme.colorScheme.surfaceContainerHighest,
                        MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusPill(text = badgeText, containerColor = badgeBg, contentColor = badgeFg)
            }

            Spacer(Modifier.height(12.dp))

            // 左右双栏：主电芯 vs 副电芯
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CellColumnBox(
                    title = dc.masterModelName?.let { "主芯 · $it" } ?: "主电芯 · Cell 1",
                    voltageV = masterV,
                    currentMa = masterCurr,
                    rawSocPct = dc.masterRawSocPct,
                    tempC = dc.masterTempC,
                    cycleCount = dc.masterCycleCount,
                    fullMah = dc.masterFullMah,
                    remainMah = dc.masterRemainMah,
                    r25Mohm = dc.cell0ResistanceMohm,
                    accent = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                CellColumnBox(
                    title = dc.slaveModelName?.let { "副芯 · $it" } ?: "副电芯 · Cell 2",
                    voltageV = slaveV,
                    currentMa = slaveCurr,
                    rawSocPct = dc.slaveRawSocPct,
                    tempC = dc.slaveTempC,
                    cycleCount = dc.slaveCycleCount,
                    fullMah = dc.slaveFullMah,
                    remainMah = dc.slaveRemainMah,
                    r25Mohm = dc.cell1ResistanceMohm,
                    accent = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.weight(1f)
                )
            }

            // 分流比例条（当主副电流均有效且非零时）
            if (masterCurr != null && slaveCurr != null) {
                val sumAbs = abs(masterCurr) + abs(slaveCurr)
                if (sumAbs >= 20.0) {
                    val masterRatio = (abs(masterCurr) / sumAbs).toFloat().coerceIn(0.05f, 0.95f)
                    val masterPct = kotlin.math.round(masterRatio * 100f).toInt()
                    val slavePct = 100 - masterPct
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "主芯分流 $masterPct%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "实时充放电流均衡比",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "副芯分流 $slavePct%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(masterRatio)
                                .height(8.dp)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Spacer(Modifier.width(2.dp))
                        Box(
                            modifier = Modifier
                                .weight(1f - masterRatio)
                                .height(8.dp)
                                .background(MaterialTheme.colorScheme.tertiary)
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            TextButton(
                onClick = { showExtraHardware = !showExtraHardware },
                modifier = Modifier.align(Alignment.End)
            ) {
                Text(if (showExtraHardware) "收起更多电芯与线缆底层参数" else "展开更多电芯与线缆底层参数")
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = if (showExtraHardware) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            AnimatedVisibility(visible = showExtraHardware) {
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Spacer(Modifier.height(4.dp))
                    if (dc.termVcell1Mv != null || dc.termVcell2Mv != null) {
                        val tDiff = if (dc.termVcell1Mv != null && dc.termVcell2Mv != null) {
                            "（差 ${abs(dc.termVcell1Mv - dc.termVcell2Mv)} mV）"
                        } else ""
                        KeyValueLine(
                            "上次满充截止主 / 副压",
                            "${dc.termVcell1Mv?.let { "${it}mV" } ?: "--"} / ${dc.termVcell2Mv?.let { "${it}mV" } ?: "--"}$tDiff"
                        )
                    }
                    dc.fgBalanceCount?.let {
                        KeyValueLine("电量计累计均衡次数", "$it 次")
                    }
                    dc.parallelBoardTempC?.let {
                        KeyValueLine("并联充电路 / 副板温度", UnitFormatter.formatTemp(it))
                    }
                    dc.btbResistanceMohm?.let {
                        KeyValueLine("电池 BTB 扣座接触内阻", String.format(Locale.US, "%.1f mΩ", it))
                    }
                    if (blackbox.cableResistanceMohm != null || blackbox.cableMatched != null) {
                        val cableStr = buildList {
                            blackbox.cableResistanceMohm?.let { add("$it mΩ") }
                            blackbox.cableMatched?.let { add(if (it) "原装/高规线已匹配" else "常规第三方线") }
                        }.joinToString(" · ")
                        KeyValueLine("当前线缆阻抗 / 识别", cableStr)
                    }
                    if (blackbox.siliconBatterySupported == true || !blackbox.siliconBatteryInfo.isNullOrBlank()) {
                        KeyValueLine(
                            "硅碳负极电芯体系",
                            blackbox.siliconBatteryInfo?.take(32) ?: "已启用硅碳负极算法"
                        )
                    }
                    blackbox.lifeLossSohPct?.let {
                        KeyValueLine("动态寿命模型 SOH", String.format(Locale.US, "%.1f%%", it))
                    }
                    if (blackbox.remainingCapacityMah != null || blackbox.fullChargeCapacityMah != null) {
                        KeyValueLine(
                            "实时剩余 / 满充容量 (RM/FCC)",
                            "${blackbox.remainingCapacityMah?.let { "$it mAh" } ?: "--"} / ${blackbox.fullChargeCapacityMah?.let { "$it mAh" } ?: "--"}"
                        )
                    }
                    if (blackbox.lowBatteryCount != null || blackbox.bottomBatteryCount != null || blackbox.fgResetCount != null) {
                        KeyValueLine(
                            "生涯低电 / 耗尽 / 复位计数",
                            "${blackbox.lowBatteryCount ?: "--"} / ${blackbox.bottomBatteryCount ?: "--"} / ${blackbox.fgResetCount ?: "--"}"
                        )
                    }
                    blackbox.batteryEncryptorInfo?.let {
                        KeyValueLine("电池加密芯片信息", it.take(36))
                    }
                }
            }
        }
    }
}

@Composable
private fun CellColumnBox(
    title: String,
    voltageV: Double?,
    currentMa: Double?,
    rawSocPct: Double?,
    tempC: Double?,
    cycleCount: Int?,
    fullMah: Int?,
    remainMah: Int?,
    r25Mohm: Double?,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = voltageV?.let { String.format(Locale.US, "%.3f V", it) } ?: UnitFormatter.NO_RECORD,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            MiniKv("电流", currentMa?.let { String.format(Locale.US, "%+.0f mA", it) } ?: "--")
            MiniKv("电量", rawSocPct?.let { String.format(Locale.US, "%.0f%%", it) } ?: "--")
            MiniKv("温度", tempC?.let { String.format(Locale.US, "%.1f ℃", it) } ?: "--")
            cycleCount?.let { MiniKv("循环", "$it 次") }
            if (remainMah != null || fullMah != null) {
                MiniKv("容量", "${remainMah ?: "--"}/${fullMah ?: "--"} mAh")
            }
            r25Mohm?.let { MiniKv("25℃ 内阻", String.format(Locale.US, "%.1f mΩ", it)) }
        }
    }
}

@Composable
private fun MiniKv(k: String, v: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = k,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = v,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/**
 * 折叠屏硬件黑匣子卡片：本周期开合与内外屏时长 + 本机防清零接力永久台账 + 出厂累计指纹解锁 + 实时铰链角度表盘。
 */
@Composable
fun FoldHardwareBlackboxCard(
    foldInfo: FoldHardwareInfo,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var liveHingeAngle by remember { mutableStateOf<Float?>(null) }
    var hasHingeSensor by remember { mutableStateOf(false) }
    var showDailyHistory by remember { mutableStateOf(false) }
    var showSensorDetails by remember { mutableStateOf(false) }
    var showRawProbes by remember { mutableStateOf(false) }

    DisposableEffect(context) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val hingeSensor = sm?.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)
        hasHingeSensor = hingeSensor != null
        val listener = if (hingeSensor != null) {
            object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent?) {
                    val deg = event?.values?.firstOrNull() ?: return
                    if (!deg.isNaN() && deg in 0f..360f) {
                        liveHingeAngle = deg
                    }
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
        } else null
        if (sm != null && hingeSensor != null && listener != null) {
            sm.registerListener(listener, hingeSensor, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose {
            if (sm != null && listener != null) {
                sm.unregisterListener(listener)
            }
        }
    }

    val angleStateLabel = when (val a = liveHingeAngle) {
        null -> when (foldInfo.hallSwitchClosed) {
            true -> "完全合盖 · 外屏态"
            false -> "完全展开 · 内屏态"
            null -> foldInfo.currentDeviceState ?: if (hasHingeSensor) "等待铰链角度回传…" else "非折叠或无铰链传感器"
        }
        in 0f..15f -> "完全合盖 · 外屏态"
        in 15f..155f -> "悬停半折态"
        else -> "完全展开 · 内屏态"
    }

    val relayTotalFlips: Int? = if (foldInfo.relayTotalFolded != null || foldInfo.relayTotalUnfold != null) {
        (foldInfo.relayTotalFolded ?: 0) + (foldInfo.relayTotalUnfold ?: 0)
    } else null
    val cycleTotalFlips: Int? = if (foldInfo.cycleFoldedCount != null || foldInfo.cycleUnfoldCount != null) {
        (foldInfo.cycleFoldedCount ?: 0) + (foldInfo.cycleUnfoldCount ?: 0)
    } else null

    val heroTitle = if (foldInfo.foldCount != null) "出厂至今累计折叠" else "本机接力累计开合"
    val heroValue = foldInfo.foldCount ?: relayTotalFlips

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "折叠屏铰链 & 生涯黑匣子",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "本周期开合、防清零本机接力台账与出厂累计指纹解锁",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusPill(
                    text = liveHingeAngle?.let { String.format(Locale.US, "%.1f°", it) }
                        ?: (foldInfo.currentDeviceState ?: "只读探针"),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 实时铰链角度弧形仪表
                HingeAngleGauge(
                    angleDeg = liveHingeAngle,
                    modifier = Modifier.size(92.dp)
                )

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = heroTitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = heroValue?.let { String.format(Locale.US, "%,d 次", it) }
                            ?: UnitFormatter.NO_RECORD,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (heroValue != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    if (foldInfo.foldCount == null && relayTotalFlips != null) {
                        Text(
                            text = "合盖 ${foldInfo.relayTotalFolded ?: 0} · 展开 ${foldInfo.relayTotalUnfold ?: 0} · 悬停 ${foldInfo.relayTotalHover ?: 0}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = angleStateLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (foldInfo.foldCount != null && foldInfo.expectedHingeLifespan != null && foldInfo.expectedHingeLifespan > 0) {
                        val ratio = (foldInfo.foldCount.toFloat() / foldInfo.expectedHingeLifespan.toFloat()).coerceIn(0f, 1f)
                        Spacer(Modifier.height(2.dp))
                        LinearProgressIndicator(
                            progress = { ratio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "已用 %.2f%% · 标称寿命 %,d 次",
                                ratio * 100f,
                                foldInfo.expectedHingeLifespan
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 防清零本地接力护盾提示条
            if (foldInfo.relayStartedDate != null) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        val catchNote = if (foldInfo.relayResetCatchCount > 0) {
                            "已成功拦截系统清零 ${foldInfo.relayResetCatchCount} 次"
                        } else {
                            "已开启每 3 小时后台静默备份接力"
                        }
                        Text(
                            text = "防清零接力运行中（自 ${foldInfo.relayStartedDate} 起）· $catchNote",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = "系统会在每日上报后清空 sdc_fold_info；设备洞察已将增量持久留存在本地私有库，系统清零也不会丢计数。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                        )
                    }
                }
            }

            // 双核心生涯指标卡片：出厂累计指纹解锁 + 本周期系统开合
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "出厂累计指纹解锁",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                        Text(
                            text = foldInfo.fingerprintUnlockCount?.let { String.format(Locale.US, "%,d 次", it) }
                                ?: UnitFormatter.NO_RECORD,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "fp_count 硬件持久化",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "本周期系统开合",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = cycleTotalFlips?.let { String.format(Locale.US, "%,d 次", it) }
                                ?: UnitFormatter.NO_RECORD,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (cycleTotalFlips != null) {
                                "合 ${foldInfo.cycleFoldedCount ?: 0} · 展 ${foldInfo.cycleUnfoldCount ?: 0} · 悬停 ${foldInfo.cycleHoverCount ?: 0}"
                            } else {
                                "等待周期库上报"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // 本周期 & 接力累计 内外屏亮屏时长比例条
            val displayUnfoldSec = foldInfo.relayTotalUnfoldSec ?: foldInfo.cycleUnfoldSec
            val displayFoldedSec = foldInfo.relayTotalFoldedSec ?: foldInfo.cycleFoldedSec
            if (displayUnfoldSec != null && displayFoldedSec != null && (displayUnfoldSec + displayFoldedSec) > 0L) {
                val totalSec = (displayUnfoldSec + displayFoldedSec).toDouble()
                val innerRatio = (displayUnfoldSec / totalSec).toFloat().coerceIn(0.05f, 0.95f)
                val innerPct = kotlin.math.round(innerRatio * 100f).toInt()
                val outerPct = 100 - innerPct
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "展开内屏 $innerPct% · ${UnitFormatter.formatDurationMs(displayUnfoldSec * 1000L)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "合盖外屏 $outerPct% · ${UnitFormatter.formatDurationMs(displayFoldedSec * 1000L)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(5.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                ) {
                    Box(
                        modifier = Modifier
                            .weight(innerRatio)
                            .height(8.dp)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                    Spacer(Modifier.width(2.dp))
                    Box(
                        modifier = Modifier
                            .weight(1f - innerRatio)
                            .height(8.dp)
                            .background(MaterialTheme.colorScheme.tertiary)
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (foldInfo.relayDailyRecords.isNotEmpty()) {
                    TextButton(onClick = { showDailyHistory = !showDailyHistory }) {
                        Text(if (showDailyHistory) "收起按日台账" else "按日台账 (${foldInfo.relayDailyRecords.size}天)")
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            imageVector = if (showDailyHistory) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                TextButton(onClick = { showSensorDetails = !showSensorDetails }) {
                    Text(if (showSensorDetails) "收起传感器详情" else "传感器与探针详情")
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        imageVector = if (showSensorDetails) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            AnimatedVisibility(visible = showDailyHistory && foldInfo.relayDailyRecords.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        foldInfo.relayDailyRecords.take(14).forEach { rec ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${rec.dateStr}  ·  共 ${rec.totalFlipCount} 次开合",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "合 ${rec.foldedCount} · 展 ${rec.unfoldCount} · 悬停 ${rec.hoverCount}  |  内屏 ${UnitFormatter.formatDurationCompactMs(rec.unfoldSec * 1000L)} · 外屏 ${UnitFormatter.formatDurationCompactMs(rec.foldedSec * 1000L)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = showSensorDetails) {
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Spacer(Modifier.height(4.dp))
                    if (foldInfo.cycleUnfoldSec != null || foldInfo.cycleFoldedSec != null) {
                        KeyValueLine(
                            "本周期内屏 / 外屏时长",
                            "${UnitFormatter.formatDurationMs((foldInfo.cycleUnfoldSec ?: 0L) * 1000L)} / ${UnitFormatter.formatDurationMs((foldInfo.cycleFoldedSec ?: 0L) * 1000L)}"
                        )
                    }
                    if (foldInfo.relayTotalUnfoldSec != null || foldInfo.relayTotalFoldedSec != null) {
                        KeyValueLine(
                            "接力累计内屏 / 外屏时长",
                            "${UnitFormatter.formatDurationMs((foldInfo.relayTotalUnfoldSec ?: 0L) * 1000L)} / ${UnitFormatter.formatDurationMs((foldInfo.relayTotalFoldedSec ?: 0L) * 1000L)}"
                        )
                    }
                    foldInfo.relayLastSyncLabel?.let {
                        KeyValueLine("最近一次本地接力备份", it)
                    }
                    KeyValueLine("折叠计数来源", foldInfo.foldCountSource ?: UnitFormatter.NO_RECORD)
                    KeyValueLine(
                        "实时铰链角度 (TYPE_HINGE_ANGLE)",
                        liveHingeAngle?.let { String.format(Locale.US, "%.1f°", it) }
                            ?: if (hasHingeSensor) "等待弯折触发传感器回调" else UnitFormatter.NO_RECORD
                    )
                    foldInfo.hallSwitchClosed?.let {
                        KeyValueLine("霍尔硬件开关 (hall_status)", if (it) "1 · 已合盖" else "0 · 已展开")
                    }
                    foldInfo.currentDeviceState?.let { KeyValueLine("系统设备形态 (devicestate)", it) }
                    foldInfo.magneticHallMode?.let { KeyValueLine("磁吸霍尔状态", it) }
                    foldInfo.holsterState?.let { KeyValueLine("保护套霍尔开关", it) }

                    if (foldInfo.rawProbeLines.isNotEmpty()) {
                        TextButton(
                            onClick = { showRawProbes = !showRawProbes },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text(if (showRawProbes) "收起底层原始探针" else "查看底层原始探针 (${foldInfo.rawProbeLines.size})")
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = if (showRawProbes) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        AnimatedVisibility(visible = showRawProbes) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    foldInfo.rawProbeLines.forEach { line ->
                                        Text(
                                            text = line,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HingeAngleGauge(
    angleDeg: Float?,
    modifier: Modifier = Modifier
) {
    val trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val arcColor = MaterialTheme.colorScheme.primary
    val handColor = MaterialTheme.colorScheme.tertiary
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val stroke = 7.dp.toPx()
            val pad = stroke / 2f + 4.dp.toPx()
            val arcSize = Size(size.width - pad * 2f, size.height - pad * 2f)
            val topLeft = Offset(pad, pad)
            // 半圆底轨 (180° -> 360°)
            drawArc(
                color = trackColor,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
            val clamped = (angleDeg ?: 0f).coerceIn(0f, 180f)
            if (angleDeg != null) {
                drawArc(
                    color = arcColor,
                    startAngle = 180f,
                    sweepAngle = clamped,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
                // 铰链双翼示意线段
                val cx = size.width / 2f
                val cy = size.height * 0.62f
                val arm = size.width * 0.28f
                val rad = Math.toRadians((180.0 - clamped))
                drawLine(
                    color = handColor,
                    start = Offset(cx, cy),
                    end = Offset(cx + arm, cy),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = arcColor,
                    start = Offset(cx, cy),
                    end = Offset(cx + (arm * cos(rad)).toFloat(), cy - (arm * sin(rad)).toFloat()),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawCircle(color = arcColor, radius = 4.dp.toPx(), center = Offset(cx, cy))
            }
        }
        Text(
            text = angleDeg?.let { String.format(Locale.US, "%.0f°", it) } ?: "--°",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp)
        )
    }
}

private enum class CurveViewSource(val label: String) {
    LIVE("实时录制"),
    PIE_TODAY("今日系统"),
    SAVED("已保存")
}

private val CHARGER_PRESETS = listOf(
    "原装闪充",
    "第三方 UFCS",
    "第三方 PD PPS",
    "普通 PD 9V/20V",
    "无线闪充"
)

/**
 * 充电协议三轴曲线录制仪（功率 W / 电压 V / 温度 ℃）+ 多充电头存档叠加对比。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChargeCurveRecorderCard(
    recorderState: ChargeCurveRecorderState,
    pieTodayPoints: List<ChargeCurvePoint>,
    savedMetas: List<ChargeCurveMeta>,
    selectedSavedRecord: ChargeCurveRecord?,
    compareRecord: ChargeCurveRecord?,
    onStartRecord: (String, Int) -> Unit,
    onStopAndSave: () -> Unit,
    onClearLive: () -> Unit,
    onUpdateLabel: (String) -> Unit,
    onUpdateInterval: (Int) -> Unit,
    onSelectSaved: (Long) -> Unit,
    onSetCompare: (Long?) -> Unit,
    onDeleteSaved: (Long) -> Unit,
    onExportCsv: (ChargeCurveRecord) -> Unit,
    modifier: Modifier = Modifier
) {
    var source by remember {
        mutableStateOf(
            when {
                recorderState.isRecording || recorderState.points.isNotEmpty() -> CurveViewSource.LIVE
                pieTodayPoints.isNotEmpty() -> CurveViewSource.PIE_TODAY
                else -> CurveViewSource.LIVE
            }
        )
    }
    var useInputPower by remember { mutableStateOf(false) }
    var useVbatVoltage by remember { mutableStateOf(false) }
    var showPower by remember { mutableStateOf(true) }
    var showVoltage by remember { mutableStateOf(true) }
    var showTemp by remember { mutableStateOf(true) }

    val activePoints: List<ChargeCurvePoint> = when (source) {
        CurveViewSource.LIVE -> recorderState.points
        CurveViewSource.PIE_TODAY -> pieTodayPoints
        CurveViewSource.SAVED -> selectedSavedRecord?.points.orEmpty()
    }
    val overlayPoints: List<ChargeCurvePoint> =
        if (source == CurveViewSource.SAVED && compareRecord != null && compareRecord.id != selectedSavedRecord?.id) {
            compareRecord.points
        } else {
            emptyList()
        }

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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "充电协议三轴曲线录制仪",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "同步绘制 功率 (W) · 电压 (V) · 温度 (℃)，横评不同 PD / PPS / UFCS 头",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (recorderState.isRecording) {
                    StatusPill(
                        text = "● 录制中 ${formatSecShort(recorderState.elapsedSec)}",
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                CurveViewSource.entries.forEachIndexed { idx, s ->
                    val lbl = when (s) {
                        CurveViewSource.LIVE -> if (recorderState.isRecording) "实时(${recorderState.points.size})" else s.label
                        CurveViewSource.PIE_TODAY -> "${s.label}(${pieTodayPoints.size})"
                        CurveViewSource.SAVED -> "${s.label}(${savedMetas.size})"
                    }
                    SegmentedButton(
                        selected = source == s,
                        onClick = { source = s },
                        shape = SegmentedButtonDefaults.itemShape(idx, CurveViewSource.entries.size)
                    ) {
                        Text(lbl, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (source == CurveViewSource.LIVE) {
                Spacer(Modifier.height(12.dp))
                // 快捷充电头标签 + 名称编辑
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CHARGER_PRESETS.forEach { preset ->
                        FilterChip(
                            selected = recorderState.label == preset,
                            enabled = !recorderState.isRecording,
                            onClick = { onUpdateLabel(preset) },
                            label = { Text(preset, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = recorderState.label,
                    onValueChange = onUpdateLabel,
                    enabled = !recorderState.isRecording,
                    singleLine = true,
                    label = { Text("本次测试充电头名称（如 酷态科 100W PPS）") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 5).forEach { sec ->
                            FilterChip(
                                selected = recorderState.intervalSec == sec,
                                enabled = !recorderState.isRecording,
                                onClick = { onUpdateInterval(sec) },
                                label = { Text("${sec}s 采样", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!recorderState.isRecording && recorderState.points.isNotEmpty()) {
                            OutlinedButton(onClick = onClearLive) {
                                Text("清空")
                            }
                        }
                        if (recorderState.isRecording) {
                            Button(
                                onClick = {
                                    onStopAndSave()
                                    source = CurveViewSource.SAVED
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                )
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("停止并保存")
                            }
                        } else {
                            Button(
                                onClick = { onStartRecord(recorderState.label, recorderState.intervalSec) }
                            ) {
                                Icon(Icons.Rounded.FiberManualRecord, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("开始录制")
                            }
                        }
                    }
                }

                recorderState.lastError?.let { err ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "录制提示：$err",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                // 实时录制跳动 KPI
                recorderState.latestPoint?.let { lp ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = lp.protocolTag ?: "协议探测中",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "已采 ${recorderState.points.size} 点 · ${formatSecShort(recorderState.elapsedSec)}" +
                                        (recorderState.latestCableMohm?.let { " · 线阻 ${it}mΩ" } ?: ""),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = "电芯 ${lp.batteryPowerW?.let { String.format(Locale.US, "%.1fW", it) } ?: "--"}  ·  " +
                                    "输入 ${lp.inputPowerW?.let { String.format(Locale.US, "%.1fW", it) } ?: "--"}  ·  " +
                                    "VBUS ${lp.vbusV?.let { String.format(Locale.US, "%.2fV", it) } ?: "--"}  ·  " +
                                    "温度 ${lp.batteryTempC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--"}  ·  " +
                                    "SOC ${lp.socPct?.let { "$it%" } ?: "--"}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            // 通道开关与轴口径切换
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = showPower,
                    onClick = { showPower = !showPower },
                    label = { Text(if (useInputPower) "输入功率 W" else "电芯功率 W", style = MaterialTheme.typography.labelSmall) }
                )
                FilterChip(
                    selected = showVoltage,
                    onClick = { showVoltage = !showVoltage },
                    label = { Text(if (useVbatVoltage) "电芯 VBAT" else "总线 VBUS", style = MaterialTheme.typography.labelSmall) }
                )
                FilterChip(
                    selected = showTemp,
                    onClick = { showTemp = !showTemp },
                    label = { Text("电池温度 ℃", style = MaterialTheme.typography.labelSmall) }
                )
                FilterChip(
                    selected = useInputPower,
                    onClick = { useInputPower = !useInputPower },
                    label = { Text("切功率口径", style = MaterialTheme.typography.labelSmall) }
                )
                FilterChip(
                    selected = useVbatVoltage,
                    onClick = { useVbatVoltage = !useVbatVoltage },
                    label = { Text("切电压轴", style = MaterialTheme.typography.labelSmall) }
                )
            }

            Spacer(Modifier.height(8.dp))

            // 三轴主图表
            ChargeThreeAxisChart(
                points = activePoints,
                overlayPoints = overlayPoints,
                overlayLabel = compareRecord?.label,
                useInputPower = useInputPower,
                useVbatVoltage = useVbatVoltage,
                showPower = showPower,
                showVoltage = showVoltage,
                showTemp = showTemp
            )

            // 已保存曲线管理与叠加对比区
            if (source == CurveViewSource.SAVED) {
                Spacer(Modifier.height(12.dp))
                if (selectedSavedRecord != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "当前：${selectedSavedRecord.label}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            onClick = { onExportCsv(selectedSavedRecord) }
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("导出 CSV")
                        }
                    }

                    // 若选定了对比曲线 B，显示 A vs B 横评卡
                    if (compareRecord != null && compareRecord.id != selectedSavedRecord.id) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "叠加对比：${selectedSavedRecord.label} vs ${compareRecord.label}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = { onSetCompare(null) }) { Text("取消对比") }
                                }
                                Text(
                                    text = "峰值功率：${fmtW(selectedSavedRecord.peakBatteryPowerW)} vs ${fmtW(compareRecord.peakBatteryPowerW)}  ·  " +
                                        "均功：${fmtW(selectedSavedRecord.avgBatteryPowerW)} vs ${fmtW(compareRecord.avgBatteryPowerW)}  ·  " +
                                        "最高温：${UnitFormatter.formatTempShort(selectedSavedRecord.maxTempC)} vs ${UnitFormatter.formatTempShort(compareRecord.maxTempC)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                if (savedMetas.isEmpty()) {
                    Text(
                        text = "暂无已保存充电头录制曲线；切到「实时录制」插上不同充电头录一段即可永久存档与对比。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val dtFmt = remember {
                        DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US).withZone(ZoneId.systemDefault())
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        savedMetas.forEach { m ->
                            val isSelected = selectedSavedRecord?.id == m.id
                            val isCompared = compareRecord?.id == m.id
                            Surface(
                                onClick = { onSelectSaved(m.id) },
                                shape = RoundedCornerShape(16.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = m.label,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (isCompared) {
                                                Spacer(Modifier.width(6.dp))
                                                StatusPill(
                                                    text = "对比 B",
                                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = "${dtFmt.format(Instant.ofEpochMilli(m.startedAtMs))} · ${m.protocolSummary} · " +
                                                "峰值 ${fmtW(m.peakBatteryPowerW)} · 最高 ${UnitFormatter.formatTempShort(m.maxTempC)} · " +
                                                "${m.startSoc ?: "--"}%→${m.endSoc ?: "--"}% (${m.pointCount}点)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (!isSelected) {
                                        IconButton(onClick = { onSetCompare(if (isCompared) null else m.id) }) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Rounded.CompareArrows,
                                                contentDescription = "叠加对比",
                                                tint = if (isCompared) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    IconButton(onClick = { onDeleteSaved(m.id) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Delete,
                                            contentDescription = "删除曲线",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 专业三轴充电协议 Canvas 曲线图（左轴功率 W / 右轴电压 V / 暖色温度 ℃），支持拖动十字准星与双曲线叠加。
 */
@Composable
fun ChargeThreeAxisChart(
    points: List<ChargeCurvePoint>,
    overlayPoints: List<ChargeCurvePoint> = emptyList(),
    overlayLabel: String? = null,
    useInputPower: Boolean = false,
    useVbatVoltage: Boolean = false,
    showPower: Boolean = true,
    showVoltage: Boolean = true,
    showTemp: Boolean = true,
    modifier: Modifier = Modifier
) {
    val powerColor = MaterialTheme.colorScheme.primary
    val voltageColor = Color(0xFF0EA5E9)
    val tempColor = Color(0xFFF97316)
    val compareColor = MaterialTheme.colorScheme.tertiary
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
    val view = LocalView.current

    if (points.size < 2) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f)
        ) {
            Text(
                text = if (points.isEmpty()) {
                    "暂无曲线采样点。点击「开始录制」并插上任意充电头，将自动绘制功率 / 电压 / 温度三轴同步曲线。"
                } else {
                    "已采 1 个点，等待下一个采样点以连成三轴曲线…"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp)
            )
        }
        return
    }

    var selectedIdx by remember(points.size) { mutableIntStateOf(-1) }
    val latestPoints by rememberUpdatedState(points)

    fun extractPower(p: ChargeCurvePoint): Double? =
        if (useInputPower) (p.inputPowerW ?: p.batteryPowerW) else (p.batteryPowerW ?: p.inputPowerW)

    fun extractVoltage(p: ChargeCurvePoint): Double? =
        if (useVbatVoltage) p.vbatV else (p.vbusV ?: p.vbatV)

    val allPowerVals = (points + overlayPoints).mapNotNull { extractPower(it) }
    val maxPower = max(15.0, (allPowerVals.maxOrNull() ?: 30.0) * 1.12)
    val minPower = min(0.0, (allPowerVals.minOrNull() ?: 0.0))

    val voltVals = points.mapNotNull { extractVoltage(it) }
    val maxVolt = max(if (useVbatVoltage) 5.0 else 12.0, (voltVals.maxOrNull() ?: 10.0) * 1.1)
    val minVolt = if (useVbatVoltage) 3.0 else 0.0

    val tempVals = points.mapNotNull { it.batteryTempC }
    val maxTemp = max(45.0, (tempVals.maxOrNull() ?: 40.0) + 3.0)
    val minTemp = min(22.0, (tempVals.minOrNull() ?: 25.0) - 2.0)

    val activePt = selectedIdx.takeIf { it in points.indices }?.let { points[it] } ?: points.last()

    Column(modifier = modifier.fillMaxWidth()) {
        // 图例与极值栏
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showPower) AxisLegendDot(powerColor, if (useInputPower) "输入W" else "电芯W")
                if (showVoltage) AxisLegendDot(voltageColor, if (useVbatVoltage) "VBAT" else "VBUS")
                if (showTemp) AxisLegendDot(tempColor, "温度℃")
                if (overlayPoints.size >= 2) AxisLegendDot(compareColor, "对比:${overlayLabel?.take(6) ?: "B"}")
            }
            Text(
                text = "峰值 ${String.format(Locale.US, "%.1fW", allPowerVals.maxOrNull() ?: 0.0)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(6.dp))

        // 十字准星选中点读数条
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f),
            modifier = Modifier.fillMaxWidth()
        ) {
            val idxTag = if (selectedIdx in points.indices) "选中 ${activePt.timeLabel}" else "最新 ${activePt.timeLabel}"
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                Text(
                    text = "$idxTag (+${formatSecShort(activePt.elapsedSec)}) · ${activePt.protocolTag ?: "--"} · SOC ${activePt.socPct?.let { "$it%" } ?: "--"}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "电芯 ${fmtW(activePt.batteryPowerW)} · 输入 ${fmtW(activePt.inputPowerW)} · " +
                        "VBUS ${activePt.vbusV?.let { String.format(Locale.US, "%.2fV", it) } ?: "--"} · " +
                        "VBAT ${activePt.vbatV?.let { String.format(Locale.US, "%.3fV", it) } ?: "--"} · " +
                        "温度 ${UnitFormatter.formatTempShort(activePt.batteryTempC)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(196.dp)
                .pointerInput(points.size) {
                    detectTapGestures { offset ->
                        val list = latestPoints
                        if (list.size < 2 || size.width <= 0) return@detectTapGestures
                        val idx = ((offset.x / size.width.toFloat()) * (list.size - 1))
                            .toInt()
                            .coerceIn(0, list.lastIndex)
                        selectedIdx = idx
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                .pointerInput(points.size) {
                    detectHorizontalDragGestures { change, _ ->
                        val list = latestPoints
                        if (list.size < 2 || size.width <= 0) return@detectHorizontalDragGestures
                        val idx = ((change.position.x / size.width.toFloat()) * (list.size - 1))
                            .toInt()
                            .coerceIn(0, list.lastIndex)
                        if (idx != selectedIdx) {
                            selectedIdx = idx
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val topPad = 10.dp.toPx()
                val bottomPad = 14.dp.toPx()
                val chartH = (size.height - topPad - bottomPad).coerceAtLeast(10f)
                val w = size.width

                // 3 条水平参考网格线
                for (step in 0..3) {
                    val y = topPad + chartH * step / 3f
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                    )
                }

                val maxElapsed = max(1, points.last().elapsedSec - points.first().elapsedSec)
                val firstElapsed = points.first().elapsedSec
                fun xForIndex(i: Int, total: Int, elapsedSec: Int, baseElapsed: Int, span: Int): Float {
                    return if (span > 0) {
                        ((elapsedSec - baseElapsed).toFloat() / span.toFloat()).coerceIn(0f, 1f) * w
                    } else {
                        (i.toFloat() / max(1, total - 1).toFloat()) * w
                    }
                }

                fun yNorm(value: Double, minV: Double, maxV: Double): Float {
                    val span = (maxV - minV).coerceAtLeast(0.01)
                    val ratio = ((value - minV) / span).toFloat().coerceIn(0f, 1f)
                    return topPad + chartH * (1f - ratio)
                }

                // 1. 功率主曲线（带渐变面积填充）
                if (showPower) {
                    val strokePath = Path()
                    val fillPath = Path()
                    var started = false
                    var lastX = 0f
                    var firstX = 0f
                    for (i in points.indices) {
                        val v = extractPower(points[i]) ?: continue
                        val x = xForIndex(i, points.size, points[i].elapsedSec, firstElapsed, maxElapsed)
                        val y = yNorm(v, minPower, maxPower)
                        if (!started) {
                            strokePath.moveTo(x, y)
                            fillPath.moveTo(x, topPad + chartH)
                            fillPath.lineTo(x, y)
                            firstX = x
                            started = true
                        } else {
                            strokePath.lineTo(x, y)
                            fillPath.lineTo(x, y)
                        }
                        lastX = x
                    }
                    if (started) {
                        fillPath.lineTo(lastX, topPad + chartH)
                        fillPath.lineTo(firstX, topPad + chartH)
                        fillPath.close()
                        drawPath(
                            path = fillPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(powerColor.copy(alpha = 0.28f), powerColor.copy(alpha = 0.02f)),
                                startY = topPad,
                                endY = topPad + chartH
                            )
                        )
                        drawPath(
                            path = strokePath,
                            color = powerColor,
                            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }

                    // 叠加对比曲线 B（虚线）
                    if (overlayPoints.size >= 2) {
                        val ovPath = Path()
                        var ovStarted = false
                        val ovFirst = overlayPoints.first().elapsedSec
                        val ovSpan = max(1, overlayPoints.last().elapsedSec - ovFirst)
                        for (i in overlayPoints.indices) {
                            val v = extractPower(overlayPoints[i]) ?: continue
                            val x = xForIndex(i, overlayPoints.size, overlayPoints[i].elapsedSec, ovFirst, ovSpan)
                            val y = yNorm(v, minPower, maxPower)
                            if (!ovStarted) {
                                ovPath.moveTo(x, y)
                                ovStarted = true
                            } else {
                                ovPath.lineTo(x, y)
                            }
                        }
                        if (ovStarted) {
                            drawPath(
                                path = ovPath,
                                color = compareColor,
                                style = Stroke(
                                    width = 2.2.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                                )
                            )
                        }
                    }
                }

                // 2. 电压曲线（右内轴）
                if (showVoltage) {
                    val vPath = Path()
                    var started = false
                    for (i in points.indices) {
                        val v = extractVoltage(points[i]) ?: continue
                        val x = xForIndex(i, points.size, points[i].elapsedSec, firstElapsed, maxElapsed)
                        val y = yNorm(v, minVolt, maxVolt)
                        if (!started) {
                            vPath.moveTo(x, y)
                            started = true
                        } else {
                            vPath.lineTo(x, y)
                        }
                    }
                    if (started) {
                        drawPath(
                            path = vPath,
                            color = voltageColor,
                            style = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }

                // 3. 温度曲线（右外轴）
                if (showTemp) {
                    val tPath = Path()
                    var started = false
                    for (i in points.indices) {
                        val t = points[i].batteryTempC ?: continue
                        val x = xForIndex(i, points.size, points[i].elapsedSec, firstElapsed, maxElapsed)
                        val y = yNorm(t, minTemp, maxTemp)
                        if (!started) {
                            tPath.moveTo(x, y)
                            started = true
                        } else {
                            tPath.lineTo(x, y)
                        }
                    }
                    if (started) {
                        drawPath(
                            path = tPath,
                            color = tempColor,
                            style = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }

                // 4. 选中准星垂线与高亮圆点
                if (selectedIdx in points.indices) {
                    val sp = points[selectedIdx]
                    val sx = xForIndex(selectedIdx, points.size, sp.elapsedSec, firstElapsed, maxElapsed)
                    drawLine(
                        color = powerColor.copy(alpha = 0.55f),
                        start = Offset(sx, topPad),
                        end = Offset(sx, topPad + chartH),
                        strokeWidth = 1.2.dp.toPx()
                    )
                    if (showPower) {
                        extractPower(sp)?.let {
                            drawCircle(powerColor, 4.5.dp.toPx(), Offset(sx, yNorm(it, minPower, maxPower)))
                        }
                    }
                    if (showVoltage) {
                        extractVoltage(sp)?.let {
                            drawCircle(voltageColor, 4.dp.toPx(), Offset(sx, yNorm(it, minVolt, maxVolt)))
                        }
                    }
                    if (showTemp) {
                        sp.batteryTempC?.let {
                            drawCircle(tempColor, 4.dp.toPx(), Offset(sx, yNorm(it, minTemp, maxTemp)))
                        }
                    }
                }
            }
        }

        // 底轴时间范围 + 左右轴标尺提示
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = points.first().timeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = String.format(
                    Locale.US,
                    "功率 %.0f~%.0fW · 电压 %.0f~%.0fV · 温度 %.0f~%.0f℃",
                    minPower, maxPower, minVolt, maxVolt, minTemp, maxTemp
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = points.last().timeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AxisLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun fmtW(w: Double?): String =
    if (w == null || w.isNaN()) "--" else String.format(Locale.US, "%.1fW", w)

private fun formatSecShort(sec: Int): String {
    val s = sec.coerceAtLeast(0)
    val m = s / 60
    val rem = s % 60
    return if (m >= 60) {
        val h = m / 60
        val mm = m % 60
        String.format(Locale.US, "%dh%02dm", h, mm)
    } else if (m > 0) {
        String.format(Locale.US, "%dm%02ds", m, rem)
    } else {
        "${rem}s"
    }
}
