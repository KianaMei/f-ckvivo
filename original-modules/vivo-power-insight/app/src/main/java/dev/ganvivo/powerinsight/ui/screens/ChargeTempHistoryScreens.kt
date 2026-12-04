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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.ganvivo.powerinsight.boost.ChargeBoostController
import dev.ganvivo.powerinsight.data.AdapterProtocolCapability
import dev.ganvivo.powerinsight.data.ChargeCurveMeta
import dev.ganvivo.powerinsight.data.ChargeCurveRecord
import dev.ganvivo.powerinsight.data.ChargeCurveRecorder
import dev.ganvivo.powerinsight.data.DailyTrendRecord
import dev.ganvivo.powerinsight.data.FoldHardwareInfo
import dev.ganvivo.powerinsight.data.HardwareBlackboxInfo
import dev.ganvivo.powerinsight.data.LiveChargePoller
import dev.ganvivo.powerinsight.data.PowerSnapshot
import dev.ganvivo.powerinsight.data.SnapshotMeta
import dev.ganvivo.powerinsight.ui.components.ChargeCurveRecorderCard
import dev.ganvivo.powerinsight.ui.components.DualCellBalanceCard
import dev.ganvivo.powerinsight.ui.components.EmptyNoticeCard
import dev.ganvivo.powerinsight.ui.components.FoldHardwareBlackboxCard
import dev.ganvivo.powerinsight.ui.components.KeyValueLine
import dev.ganvivo.powerinsight.ui.components.MetricCard
import dev.ganvivo.powerinsight.ui.components.PeriodAggregator
import dev.ganvivo.powerinsight.ui.components.PeriodChartBar
import dev.ganvivo.powerinsight.ui.components.PeriodMetricBarChart
import dev.ganvivo.powerinsight.ui.components.PeriodSelectorBar
import dev.ganvivo.powerinsight.ui.components.SectionTitle
import dev.ganvivo.powerinsight.ui.components.StatsPeriod
import dev.ganvivo.powerinsight.ui.components.StatusPill
import dev.ganvivo.powerinsight.ui.components.TempSensorChannel
import dev.ganvivo.powerinsight.ui.components.TemperatureCurveChart
import dev.ganvivo.powerinsight.util.UnitFormatter
import java.util.Locale

@Composable
fun ChargeAndHealthScreen(
    snapshot: PowerSnapshot,
    trends: List<DailyTrendRecord>,
    isLiveMode: Boolean = true,
    savedCurveMetas: List<ChargeCurveMeta> = emptyList(),
    selectedSavedCurve: ChargeCurveRecord? = null,
    compareCurve: ChargeCurveRecord? = null,
    onStartCurveRecord: (String, Int) -> Unit = { _, _ -> },
    onStopAndSaveCurve: () -> Unit = {},
    onClearLiveCurve: () -> Unit = {},
    onUpdateCurveLabel: (String) -> Unit = {},
    onUpdateCurveInterval: (Int) -> Unit = {},
    onSelectSavedCurve: (Long) -> Unit = {},
    onSetCompareCurve: (Long?) -> Unit = {},
    onDeleteSavedCurve: (Long) -> Unit = {},
    onExportCurveCsv: (ChargeCurveRecord) -> Unit = {},
    contentPadding: PaddingValues
) {
    var period by remember { mutableStateOf(StatsPeriod.DAY) }
    var selectedPeriodKey by remember(period) { mutableStateOf<String?>(null) }
    var expandHealthArchive by remember { mutableStateOf(false) }
    var expandProtocolMore by remember { mutableStateOf(false) }
    var showAllSessions by remember { mutableStateOf(false) }
    val bh = snapshot.batteryHealth
    val chg = snapshot.chargingDetail
    val boostState by ChargeBoostController.state.collectAsState()
    val recorderState by ChargeCurveRecorder.state.collectAsState()
    val useLiveBoost = isLiveMode && boostState.serviceRunning && boostState.lastUpdatedMs > 0L

    // 轻量实时轮询（4 秒一拍，仅前台活跃；优先级：轮询 > 提速守护 > 全量快照）
    val liveTel by LiveChargePoller.state.collectAsState()
    val tel = if (isLiveMode) {
        liveTel?.takeIf { System.currentTimeMillis() - it.timestampMs < 12_000L }
    } else null
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, isLiveMode) {
        if (isLiveMode) {
            val obs = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> LiveChargePoller.start()
                    Lifecycle.Event.ON_PAUSE -> LiveChargePoller.stop()
                    else -> {}
                }
            }
            lifecycleOwner.lifecycle.addObserver(obs)
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                LiveChargePoller.start()
            }
            onDispose {
                LiveChargePoller.stop()
                lifecycleOwner.lifecycle.removeObserver(obs)
            }
        } else {
            onDispose { }
        }
    }

    val liveVoltageV = when {
        tel?.vbatMv != null -> tel.vbatMv!! / 1000.0
        useLiveBoost -> boostState.vbatMv?.takeIf { it > 0 }?.let { it / 1000.0 } ?: chg.currentVoltageV
        else -> chg.currentVoltageV
    }
    val liveCurrentMa = when {
        tel?.ibatNetMa != null -> -(tel.ibatNetMa!!.toDouble())
        useLiveBoost -> boostState.ibatMa?.let { -it.toDouble() } ?: chg.currentMa
        else -> chg.currentMa
    }
    val liveBatteryPowerW = when {
        tel?.batteryPowerW != null -> tel.batteryPowerW
        useLiveBoost -> boostState.batteryPowerW
        chg.currentVoltageV != null && chg.currentMa != null && chg.currentVoltageV > 0.0 ->
            chg.currentVoltageV * (-chg.currentMa) / 1000.0
        else -> null
    }
    val liveVbusV = when {
        tel?.vbusMv != null -> tel.vbusMv!! / 1000.0
        useLiveBoost -> boostState.vbusMv?.takeIf { it > 500 }?.let { it / 1000.0 } ?: chg.vbusV
        else -> chg.vbusV
    }
    val liveIbusMa = when {
        tel?.ibusMa != null -> tel.ibusMa!!.toDouble()
        useLiveBoost -> boostState.ibusMa?.takeIf { it >= 0 }?.toDouble() ?: chg.ibusMa
        else -> chg.ibusMa
    }
    val liveInputPowerW = when {
        tel?.inputPowerW != null -> tel.inputPowerW
        useLiveBoost -> boostState.inputPowerW ?: chg.inputPowerW
        else -> chg.inputPowerW
    }
    val liveBatTempC = when {
        tel?.batTempC != null -> tel.batTempC
        useLiveBoost -> boostState.tbatC ?: chg.currentBatteryTempC
        else -> chg.currentBatteryTempC
    }
    val liveBoardTempC = when {
        tel?.boardTempC != null -> tel.boardTempC
        useLiveBoost -> boostState.realBoardTempC ?: chg.currentBoardTempC
        else -> chg.currentBoardTempC
    }
    val liveStatus = when {
        tel?.status != null -> if (tel.isCharging) "充电中（实时）" else "${tel.status}（实时）"
        useLiveBoost -> if (boostState.isCharging) "充电中（实时）" else "未在充电（实时）"
        else -> chg.currentStatus
    }
    val liveSuffix = if (tel != null || useLiveBoost) "（实时）" else ""

    val mergedRecords = remember(snapshot, trends) { PeriodAggregator.mergedDailyRecords(snapshot, trends) }
    val periodChargeRows = remember(mergedRecords, period, snapshot.dateStr) {
        val sliced = PeriodAggregator.sliceForPeriod(mergedRecords, period, snapshot.dateStr)
        val rows = if (period == StatsPeriod.YEAR) PeriodAggregator.groupByMonth(sliced) else sliced
        rows.filter { it.totalChargePct > 0 || it.chargeSessionCount > 0 || it.chargeDurationMs > 0L }
    }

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
        item {
            SectionTitle(
                title = if (period == StatsPeriod.DAY) "充电数据与电池健康" else "充电周期统计与健康",
                badge = if (period == StatsPeriod.DAY) "+${chg.todayTotalChargePct}%" else period.rangeTitle,
                subtitle = if (period == StatsPeriod.DAY) {
                    "实时协议、VBUS/IBUS 总线功率、今日充电时段与 SOH 健康档案（来源：${bh.sourceLabel}）"
                } else {
                    "独立按日 / 周 / 月 / 年汇总充入电量、充电次数与累计充电时长"
                }
            )
        }

        item {
            PeriodSelectorBar(selected = period, onSelect = { period = it })
        }

        if (period == StatsPeriod.DAY) {
            // 电池健康度 & 循环次数
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = "电池健康度 SOH",
                        value = bh.healthPct?.let { String.format(Locale.US, "%.1f%%", it) } ?: UnitFormatter.NO_RECORD,
                        supporting = bh.usableHealthPct?.let { "可用健康度 ${String.format(Locale.US, "%.1f%%", it)}" }
                            ?: "内核实时健康读数",
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "累计充电循环",
                        value = bh.cycleCount?.let { "$it 次" } ?: UnitFormatter.NO_RECORD,
                        supporting = bh.fullCapacityMah?.let { "当前满充 $it mAh" } ?: "实时循环计数",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            item {
                Card(
                    onClick = { expandHealthArchive = !expandHealthArchive },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "电芯出厂与健康档案",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = listOfNotNull(
                                        bh.designCapacityMah?.let { "设计 $it mAh" },
                                        bh.firstUsageDate?.let { "首用 $it" },
                                        bh.cellVendor
                                    ).joinToString(" · ").ifBlank { "点击展开完整电芯参数" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = if (expandHealthArchive) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AnimatedVisibility(visible = expandHealthArchive) {
                            Column(modifier = Modifier.padding(top = 8.dp)) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                                Spacer(Modifier.height(4.dp))
                                KeyValueLine("真实 / 化学健康度", bh.trueHealthPct?.let { String.format(Locale.US, "%.1f%%", it) } ?: UnitFormatter.NO_RECORD)
                                KeyValueLine("满充估算容量", bh.fullCapacityMah?.let { "$it mAh" } ?: UnitFormatter.NO_RECORD)
                                bh.qmaxMah?.let { KeyValueLine("Qmax 化学容量", "$it mAh") }
                                KeyValueLine("标称/设计容量", bh.designCapacityMah?.let { "$it mAh" } ?: UnitFormatter.NO_RECORD)
                                bh.cellVendor?.let { KeyValueLine("电芯厂商", it) }
                                if (bh.manufactureDate != null || bh.firstUsageDate != null) {
                                    KeyValueLine(
                                        "出厂 / 首次启用",
                                        "${bh.manufactureDate ?: "--"} / ${bh.firstUsageDate ?: "--"}"
                                    )
                                }
                                if (bh.lifeMinTempC != null && bh.lifeMaxTempC != null) {
                                    KeyValueLine(
                                        "生涯温度极值",
                                        String.format(Locale.US, "%.0f ℃ ~ %.0f ℃", bh.lifeMinTempC, bh.lifeMaxTempC)
                                    )
                                }
                                KeyValueLine("记录时间", bh.recordTime ?: UnitFormatter.NO_RECORD)
                            }
                        }
                    }
                }
            }

            // 双电芯主/副均衡监控（纯电池与充电相关，折叠屏卡片已迁至「总览」页）
            val blackbox = snapshot.hardwareBlackbox
            if (blackbox != null && blackbox.dualCell.detected) {
                item {
                    DualCellBalanceCard(
                        blackbox = blackbox,
                        livePoint = if (isLiveMode && recorderState.isRecording) recorderState.latestPoint else null
                    )
                }
            }

            // 详细充电数据
            item {
                SectionTitle(
                    title = "充电协议与充电头能力",
                    subtitle = "① 当前握手协议 · ② 充电头能力清单（实时轮询 + fuelsummary/dmesg 双源）"
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = "今日累计充入",
                        value = "${chg.todayTotalChargePct}%",
                        supporting = "共 ${chg.sessions.size} 个充电时段",
                        modifier = Modifier.weight(1f)
                    )
                    val socText = when {
                        tel?.socPct != null -> "${tel.socPct}%"
                        useLiveBoost && boostState.socPct != null -> "${boostState.socPct}%"
                        else -> chg.socDecimalPct?.let { String.format(Locale.US, "%.2f%%", it) }
                            ?: chg.currentSoc?.let { "$it%" }
                            ?: UnitFormatter.NO_RECORD
                    }
                    MetricCard(
                        label = "当前电量 / 电压",
                        value = UnitFormatter.formatVoltageV(liveVoltageV),
                        supporting = "电量 $socText · ${liveStatus ?: UnitFormatter.NO_RECORD}",
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            item {
                val hs = chg.handshake
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "① 当前握手协议",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = hs?.activeProtocolName ?: chg.protocolName ?: UnitFormatter.NO_RECORD,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val pumpCount = hs?.chargePumpCount ?: tel?.chargePumpCount
                            val pumpActive = when {
                                hs?.chargePumpActive != null -> hs.chargePumpActive
                                tel?.chargePumpActive != null -> tel.chargePumpActive
                                else -> null
                            }
                            if (pumpActive == true) {
                                StatusPill(
                                    text = "电荷泵直充中${pumpCount?.let { "（${it} 泪）" } ?: ""}",
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            } else if (tel?.isCharging == true || (useLiveBoost && boostState.isCharging)) {
                                StatusPill(
                                    text = "充电中",
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                            hs?.mainSmState?.takeIf { it.isNotBlank() }?.let {
                                StatusPill(
                                    text = "状态机 $it",
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    contentColor = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        if (!chg.chargeVoterNote.isNullOrBlank()) {
                            Spacer(Modifier.height(6.dp))
                            StatusPill(
                                text = chg.chargeVoterNote,
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Spacer(Modifier.height(6.dp))
                        // 手机向充电头申请的电压电流（fuelsummary FC_REQ）
                        val reqV = hs?.requestedVbusMv ?: tel?.requestedVbusMv
                        val reqI = hs?.requestedIbusMa ?: tel?.requestedIbusMa
                        KeyValueLine(
                            "向充电头申请",
                            if (reqV != null && reqI != null) {
                                String.format(Locale.US, "%.1fV × %.2fA", reqV / 1000.0, reqI / 1000.0)
                            } else UnitFormatter.NO_RECORD
                        )
                        // 充电头实际回签合同（ADPT_VBUS / ADPT_IBUS）
                        val ctV = hs?.contractVbusMv ?: tel?.contractVbusMv
                        val ctI = hs?.contractIbusMa ?: tel?.contractIbusMa
                        KeyValueLine(
                            "实际回签合同",
                            if (ctV != null && ctI != null) {
                                val cw = ctV.toDouble() * ctI.toDouble() / 1_000_000.0
                                String.format(Locale.US, "%.1fV × %.2fA ≈ %.1fW", ctV / 1000.0, ctI / 1000.0, cw)
                            } else UnitFormatter.NO_RECORD
                        )
                        val batteryPowerText = when {
                            liveBatteryPowerW == null || liveBatteryPowerW.isNaN() -> UnitFormatter.NO_RECORD
                            liveBatteryPowerW >= 0.05 -> String.format(Locale.US, "%.1f W%s", liveBatteryPowerW, liveSuffix)
                            liveBatteryPowerW <= -0.05 -> String.format(Locale.US, "净放电 %.1f W%s", -liveBatteryPowerW, liveSuffix)
                            else -> "0.0 W$liveSuffix"
                        }
                        KeyValueLine("电芯实充功率", batteryPowerText)
                        KeyValueLine(
                            "总线 VBUS / IBUS",
                            if (liveVbusV != null || liveIbusMa != null) {
                                "${UnitFormatter.formatVoltageV(liveVbusV)} · ${UnitFormatter.formatCurrentMa(liveIbusMa)}" +
                                    (liveInputPowerW?.let { String.format(Locale.US, " (%.1f W)", it) } ?: "") +
                                    liveSuffix
                            } else UnitFormatter.NO_RECORD
                        )
                        KeyValueLine(
                            "电池 / 主板温度",
                            "${UnitFormatter.formatTemp(liveBatTempC)} / ${UnitFormatter.formatTemp(liveBoardTempC)}$liveSuffix"
                        )

                        // ═══ ② 充电头能力清单 ═══
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "② 充电头能力清单（手机侧识别）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        if (hs != null && hs.capabilities.isNotEmpty()) {
                            hs.capabilities.forEach { cap ->
                                ProtocolCapabilityRow(capability = cap)
                            }
                        } else {
                            Text(
                                text = UnitFormatter.NO_RECORD,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        hs?.cableMohm?.let { mohm ->
                            KeyValueLine(
                                "线缆阻抗",
                                "${mohm} mΩ${if (mohm > 90) "（偏电阻）" else ""}"
                            )
                        }

                        TextButton(
                            onClick = { expandProtocolMore = !expandProtocolMore },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text(if (expandProtocolMore) "收起完整协议参数" else "展开更多协议参数")
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = if (expandProtocolMore) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        AnimatedVisibility(visible = expandProtocolMore) {
                            Column {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                                Spacer(Modifier.height(4.dp))
                                KeyValueLine(
                                    "快充状态",
                                    chg.fastChargeActive?.let { if (it) "已握手快充" else "未处于快充" } ?: UnitFormatter.NO_RECORD
                                )
                                KeyValueLine(
                                    "协议原始码",
                                    listOfNotNull(
                                        hs?.activeProtocolKey?.let { "fuel=$it" },
                                        hs?.smStatusCode?.let { "SM=$it" },
                                        chg.protocolRawCode?.let { "码=$it" }
                                    ).joinToString(" · ").ifBlank { UnitFormatter.NO_RECORD }
                                )
                                KeyValueLine(
                                    "PD 固定档 / PPS 预算",
                                    listOfNotNull(
                                        hs?.pdRatedPowerW?.let { String.format(Locale.US, "固定档 %.0fW", it) },
                                        hs?.ppsApdoMaxMv?.takeIf { it > 0 }?.let { mv ->
                                            hs.ppsApdoMaxMa?.let { ma ->
                                                String.format(Locale.US, "APDO %dV/%dA", mv / 1000, ma / 1000)
                                            }
                                        },
                                        hs?.ppsBudgetW?.let { String.format(Locale.US, "合同预算≈%.0fW", it) }
                                    ).joinToString(" · ").ifBlank { UnitFormatter.NO_RECORD }
                                )
                                KeyValueLine("USB / 接口识别类型", chg.usbType ?: UnitFormatter.NO_RECORD)
                                KeyValueLine(
                                    "电芯实时电流",
                                    liveCurrentMa?.let { "${UnitFormatter.formatCurrentMa(it)}$liveSuffix" } ?: UnitFormatter.NO_RECORD
                                )
                                KeyValueLine(
                                    "CV 恒压涓流阶段",
                                    chg.cvTrickleActive?.let { if (it) "已进入涓流 (CV)" else "未进入" } ?: UnitFormatter.NO_RECORD
                                )
                            }
                        }
                    }
                }
            }

            // 充电协议三轴曲线录制仪（功率 / 电压 / 温度）
            item {
                ChargeCurveRecorderCard(
                    recorderState = recorderState,
                    pieTodayPoints = snapshot.pieChargeCurve,
                    savedMetas = savedCurveMetas,
                    selectedSavedRecord = selectedSavedCurve,
                    compareRecord = compareCurve,
                    onStartRecord = onStartCurveRecord,
                    onStopAndSave = onStopAndSaveCurve,
                    onClearLive = onClearLiveCurve,
                    onUpdateLabel = onUpdateCurveLabel,
                    onUpdateInterval = onUpdateCurveInterval,
                    onSelectSaved = onSelectSavedCurve,
                    onSetCompare = onSetCompareCurve,
                    onDeleteSaved = onDeleteSavedCurve,
                    onExportCsv = onExportCurveCsv
                )
            }

            // 充电时段分布（超过 3 段默认折叠）
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "今日充电时段分布（${chg.sessions.size} 段）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (chg.sessions.size > 3) {
                        TextButton(onClick = { showAllSessions = !showAllSessions }) {
                            Text(if (showAllSessions) "仅看最近 3 段" else "展开全部 ${chg.sessions.size} 段")
                        }
                    }
                }
            }
            if (chg.sessions.isEmpty()) {
                item { EmptyNoticeCard("今日充电时段：${UnitFormatter.NO_RECORD}") }
            } else {
                val visibleSessions = if (showAllSessions || chg.sessions.size <= 3) {
                    chg.sessions
                } else {
                    chg.sessions.takeLast(3)
                }
                items(visibleSessions) { s ->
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
                                Text(
                                    text = "${s.startTime} – ${s.endTime}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                StatusPill(
                                    text = "+${s.chargedPct}% (${s.startSoc}%→${s.endSoc}%)",
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "持续 ${UnitFormatter.formatDurationMs(s.durationMs)}  ·  类型 ${s.adapterTypeLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val peakLine = listOfNotNull(
                                s.peakVoltageMv?.let { String.format(Locale.US, "峰值电芯 %.3f V", it / 1000.0) },
                                s.peakVbusMv?.let { String.format(Locale.US, "VBUS %.2f V", it / 1000.0) },
                                s.peakIbusMa?.let { "IBUS $it mA" },
                                s.peakPowerW?.let { String.format(Locale.US, "峰值输入 %.1f W", it) }
                            ).joinToString(" · ")
                            if (peakLine.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = peakLine,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        } else {
            val unitWord = if (period == StatsPeriod.YEAR) "个月" else "天"
            val sumChargePct = periodChargeRows.sumOf { it.totalChargePct }
            val avgChargePct = if (periodChargeRows.isNotEmpty()) sumChargePct.toDouble() / periodChargeRows.size else 0.0
            val sumSessions = periodChargeRows.sumOf { it.chargeSessionCount }
            val sumDurMs = periodChargeRows.sumOf { it.chargeDurationMs }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = "${period.rangeTitle}累计充入",
                        value = "+$sumChargePct%",
                        supporting = "实有 ${periodChargeRows.size} $unitWord · 均 +${String.format(Locale.US, "%.1f%%", avgChargePct)}",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "充电次数 / 时长",
                        value = if (sumSessions > 0) "$sumSessions 次" else UnitFormatter.NO_RECORD,
                        supporting = if (sumDurMs > 0L) "累计 ${UnitFormatter.formatDurationMs(sumDurMs)}" else "随每日刷新自动累计",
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
                        label = "当前健康度 SOH",
                        value = bh.healthPct?.let { String.format(Locale.US, "%.1f%%", it) } ?: UnitFormatter.NO_RECORD,
                        supporting = bh.usableHealthPct?.let { "可用 ${String.format(Locale.US, "%.1f%%", it)}" } ?: "内核实时读数",
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "累计充电循环",
                        value = bh.cycleCount?.let { "$it 次" } ?: UnitFormatter.NO_RECORD,
                        supporting = bh.fullCapacityMah?.let { "当前满充 $it mAh" } ?: "实时循环计数",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            val bars = periodChargeRows.map { row ->
                PeriodChartBar(
                    key = row.dateStr,
                    shortLabel = if (period == StatsPeriod.YEAR) row.dateStr.takeLast(2) + "月" else row.dateStr.takeLast(5),
                    fullLabel = row.dateStr,
                    primaryValue = row.totalChargePct.toDouble(),
                    primaryFormatted = "+${row.totalChargePct}%",
                    detailLine = if (row.chargeSessionCount > 0) "${row.chargeSessionCount} 段 · ${UnitFormatter.formatDurationMs(row.chargeDurationMs)}" else "同日放出 ${row.totalDrainPct}%"
                )
            }
            val shownChargeRows = selectedPeriodKey?.let { k -> periodChargeRows.filter { it.dateStr == k } } ?: periodChargeRows
            item {
                PeriodMetricBarChart(
                    title = "${period.rangeTitle}充入电量统计",
                    unitLabel = "%",
                    bars = bars,
                    selectedKey = selectedPeriodKey,
                    onSelectKey = { selectedPeriodKey = it },
                    primaryColor = MaterialTheme.colorScheme.tertiary,
                    primaryLegend = "充入电量 (%)"
                )
            }

            if (shownChargeRows.isEmpty()) {
                item { EmptyNoticeCard("${period.rangeTitle}充电记录：${UnitFormatter.NO_RECORD}") }
            } else {
                items(shownChargeRows, key = { it.dateStr }) { d ->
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
                                    text = "+${d.totalChargePct}%",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            val metaLine = buildList {
                                if (d.chargeSessionCount > 0) add("充电 ${d.chargeSessionCount} 段")
                                if (d.chargeDurationMs > 0L) add("耗时 ${UnitFormatter.formatDurationMs(d.chargeDurationMs)}")
                                if (d.totalDrainPct > 0) add("同日放出 ${d.totalDrainPct}%")
                            }.joinToString(" · ").ifBlank { "来源：${d.source}" }
                            Text(
                                text = metaLine,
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

private enum class TempFilter(val label: String) {
    ALL("全部"),
    CHARGING("充电阶段"),
    DISCHARGING("放电阶段"),
    HOT("偏高 ≥38℃")
}

@Composable
fun TemperatureScreen(
    snapshot: PowerSnapshot,
    trends: List<DailyTrendRecord>,
    contentPadding: PaddingValues
) {
    var period by remember { mutableStateOf(StatsPeriod.DAY) }
    var selectedPeriodKey by remember(period) { mutableStateOf<String?>(null) }
    val ts = snapshot.temperatureSummary
    var channel by remember { mutableStateOf(TempSensorChannel.BATTERY) }
    var filter by remember { mutableStateOf(TempFilter.ALL) }
    var expandTempRows by remember { mutableStateOf(false) }

    val (chgRange, disRange) = when (channel) {
        TempSensorChannel.BATTERY -> ts.chargeBatteryRange to ts.dischargeBatteryRange
        TempSensorChannel.SHELL -> ts.chargeShellRange to ts.dischargeShellRange
        TempSensorChannel.BOARD -> ts.chargeBoardRange to ts.dischargeBoardRange
    }

    val filteredSamples = remember(ts.samples, channel, filter) {
        ts.samples.filter { s ->
            val v = when (channel) {
                TempSensorChannel.BATTERY -> s.batteryTempC
                TempSensorChannel.SHELL -> s.shellTempC
                TempSensorChannel.BOARD -> s.boardTempC
            }
            when (filter) {
                TempFilter.ALL -> true
                TempFilter.CHARGING -> s.isCharging
                TempFilter.DISCHARGING -> !s.isCharging
                TempFilter.HOT -> (v ?: 0.0) >= 38.0
            }
        }.asReversed()
    }

    val mergedRecords = remember(snapshot, trends) { PeriodAggregator.mergedDailyRecords(snapshot, trends) }
    val periodTempRows = remember(mergedRecords, period, snapshot.dateStr) {
        val sliced = PeriodAggregator.sliceForPeriod(mergedRecords, period, snapshot.dateStr)
        val rows = if (period == StatsPeriod.YEAR) PeriodAggregator.groupByMonth(sliced) else sliced
        rows.filter { it.chargeTempMaxC != null || it.dischargeTempMaxC != null || it.tempSampleCount > 0 }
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
            val hasMultiSensor = ts.chargeShellRange.count > 0 || ts.dischargeShellRange.count > 0
            SectionTitle(
                title = if (period == StatsPeriod.DAY) "全天温度采样记录" else "温度周期统计",
                badge = if (period == StatsPeriod.DAY) "${ts.samples.size} 条" else period.rangeTitle,
                subtitle = if (period == StatsPeriod.DAY) {
                    if (hasMultiSensor) {
                        "直接展示具体温度数值，含电池/壳温/主板多通道采样并关联前台应用"
                    } else {
                        "直接展示具体温度数值，关联充放电状态与当时前台应用"
                    }
                } else {
                    "独立按日 / 周 / 月 / 年追踪充电/放电最高温、均温与偏高温度 (≥38℃) 频次"
                }
            )
        }

        item {
            PeriodSelectorBar(selected = period, onSelect = { period = it })
        }

        if (period == StatsPeriod.DAY) {
            // Sensor selector
            item {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    TempSensorChannel.entries.forEachIndexed { idx, ch ->
                        SegmentedButton(
                            selected = channel == ch,
                            onClick = { channel = ch },
                            shape = SegmentedButtonDefaults.itemShape(idx, TempSensorChannel.entries.size)
                        ) {
                            Text(ch.label)
                        }
                    }
                }
            }

            // Charge vs Discharge Range Summary
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = "充电阶段${channel.label}区间",
                        value = formatTempRange(chgRange.minC, chgRange.maxC),
                        supporting = "均值 ${UnitFormatter.formatTemp(chgRange.avgC)} · ${chgRange.count} 次采样",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                        valueColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "放电阶段${channel.label}区间",
                        value = formatTempRange(disRange.minC, disRange.maxC),
                        supporting = "均值 ${UnitFormatter.formatTemp(disRange.avgC)} · ${disRange.count} 次采样",
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        valueColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Temperature Curve Chart
            item {
                TemperatureCurveChart(samples = ts.samples, channel = channel)
            }

            // Filter chips
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TempFilter.entries.forEach { f ->
                        FilterChip(
                            selected = filter == f,
                            onClick = { filter = f },
                            label = { Text(f.label) }
                        )
                    }
                }
            }

            // 逐时刻采样明细折叠条（默认收起，避免数百条明细拉长整页）
            item {
                Card(
                    onClick = { expandTempRows = !expandTempRows },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "逐时刻温度明细（共 ${filteredSamples.size} 条）",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (expandTempRows) "点击收起明细列表" else "点击展开查看每次采样的温度与对应前台应用",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = if (expandTempRows) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (expandTempRows) {
                if (filteredSamples.isEmpty()) {
                    item { EmptyNoticeCard("当前筛选条件下：${UnitFormatter.NO_RECORD}") }
                } else {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("时间", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.width(68.dp))
                                Text("温度", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.width(72.dp))
                                Text("状态", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.width(54.dp))
                                Text("前台应用", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    items(filteredSamples.take(240), key = { it.timestampMs }) { s ->
                        val mainTemp = when (channel) {
                            TempSensorChannel.BATTERY -> s.batteryTempC
                            TempSensorChannel.SHELL -> s.shellTempC
                            TempSensorChannel.BOARD -> s.boardTempC
                        }
                        val isHot = (mainTemp ?: 0.0) >= 38.0
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = s.timeLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(68.dp)
                                )
                                Column(modifier = Modifier.width(72.dp)) {
                                    Text(
                                        text = UnitFormatter.formatTemp(mainTemp),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isHot) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                                    )
                                    val sub = when (channel) {
                                        TempSensorChannel.BATTERY -> s.shellTempC?.let { "壳 ${UnitFormatter.formatTempShort(it)}" }
                                        TempSensorChannel.SHELL -> s.batteryTempC?.let { "电 ${UnitFormatter.formatTempShort(it)}" }
                                        TempSensorChannel.BOARD -> s.batteryTempC?.let { "电 ${UnitFormatter.formatTempShort(it)}" }
                                    }
                                    if (sub != null) {
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                BoxStatusMini(isCharging = s.isCharging, modifier = Modifier.width(54.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = s.foregroundAppName,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    s.soc?.let {
                                        Text(
                                            text = "电量 $it%",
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
        } else {
            val unitWord = if (period == StatsPeriod.YEAR) "个月" else "天"
            val chgMin = periodTempRows.mapNotNull { it.chargeTempMinC }.minOrNull()
            val chgMax = periodTempRows.mapNotNull { it.chargeTempMaxC }.maxOrNull()
            val chgAvg = periodTempRows.mapNotNull { it.chargeTempAvgC }.takeIf { it.isNotEmpty() }?.average()
            val disMin = periodTempRows.mapNotNull { it.dischargeTempMinC }.minOrNull()
            val disMax = periodTempRows.mapNotNull { it.dischargeTempMaxC }.maxOrNull()
            val disAvg = periodTempRows.mapNotNull { it.dischargeTempAvgC }.takeIf { it.isNotEmpty() }?.average()
            val totalSamples = periodTempRows.sumOf { it.tempSampleCount }
            val totalHot = periodTempRows.sumOf { it.hotSampleCount }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricCard(
                        label = "${period.rangeTitle}充电电池温",
                        value = formatTempRange(chgMin, chgMax),
                        supporting = "均温 ${UnitFormatter.formatTemp(chgAvg)}",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                        valueColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "${period.rangeTitle}放电电池温",
                        value = formatTempRange(disMin, disMax),
                        supporting = "均温 ${UnitFormatter.formatTemp(disAvg)}",
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        valueColor = MaterialTheme.colorScheme.onPrimaryContainer,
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
                        label = "周期温度采样总计",
                        value = "$totalSamples 次",
                        supporting = "实有 ${periodTempRows.size} ${unitWord}温度归档",
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        label = "高温偏热 (≥38℃)",
                        value = "$totalHot 次",
                        supporting = if (totalSamples > 0) {
                            "占采样 ${String.format(Locale.US, "%.1f%%", totalHot * 100.0 / totalSamples)}"
                        } else UnitFormatter.NO_RECORD,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            val bars = periodTempRows.map { row ->
                PeriodChartBar(
                    key = row.dateStr,
                    shortLabel = if (period == StatsPeriod.YEAR) row.dateStr.takeLast(2) + "月" else row.dateStr.takeLast(5),
                    fullLabel = row.dateStr,
                    primaryValue = row.chargeTempMaxC ?: 0.0,
                    secondaryValue = row.dischargeTempMaxC ?: 0.0,
                    primaryFormatted = "充最高 ${UnitFormatter.formatTempShort(row.chargeTempMaxC)} / 放最高 ${UnitFormatter.formatTempShort(row.dischargeTempMaxC)}",
                    detailLine = "${row.tempSampleCount} 次采样"
                )
            }
            val shownTempRows = selectedPeriodKey?.let { k -> periodTempRows.filter { it.dateStr == k } } ?: periodTempRows
            item {
                PeriodMetricBarChart(
                    title = "${period.rangeTitle}充 / 放最高电池温度",
                    unitLabel = "℃",
                    bars = bars,
                    selectedKey = selectedPeriodKey,
                    onSelectKey = { selectedPeriodKey = it },
                    primaryColor = MaterialTheme.colorScheme.tertiary,
                    secondaryColor = MaterialTheme.colorScheme.primary,
                    primaryLegend = "充电最高温 (℃)",
                    secondaryLegend = "放电最高温 (℃)"
                )
            }

            if (shownTempRows.isEmpty()) {
                item { EmptyNoticeCard("${period.rangeTitle}温度记录：${UnitFormatter.NO_RECORD}") }
            } else {
                items(shownTempRows, key = { it.dateStr }) { d ->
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
                                    text = "${d.tempSampleCount} 次采样${if (d.hotSampleCount > 0) " · 高温 ${d.hotSampleCount}" else ""}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (d.hotSampleCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "充电：${formatTempRange(d.chargeTempMinC, d.chargeTempMaxC)}（均 ${UnitFormatter.formatTempShort(d.chargeTempAvgC)}）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                            Text(
                                text = "放电：${formatTempRange(d.dischargeTempMinC, d.dischargeTempMaxC)}（均 ${UnitFormatter.formatTempShort(d.dischargeTempAvgC)}）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxStatusMini(isCharging: Boolean, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        StatusPill(
            text = if (isCharging) "充电" else "放电",
            containerColor = if (isCharging) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
            contentColor = if (isCharging) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

/**
 * 顶部「历史快照」入口弹出的完整快照管理与双快照 Δ 对比抽屉（替代原独立历史底栏 Tab）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistorySnapshotsBottomSheet(
    viewingHistoryId: Long?,
    historyMetas: List<SnapshotMeta>,
    isLiveMode: Boolean,
    isSavingSnapshot: Boolean,
    onDismiss: () -> Unit,
    onCaptureAndArchive: () -> Unit,
    onSelectSnapshot: (Long) -> Unit,
    onReturnToLive: () -> Unit,
    onDeleteSnapshot: (Long) -> Unit,
    onRenameSnapshot: (Long, String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var compareMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<Long>()) }
    var editingMeta by remember { mutableStateOf<SnapshotMeta?>(null) }
    var noteDraft by remember { mutableStateOf("") }
    var showCompareDialog by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "历史快照存档 (${historyMetas.size})",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "点击可回看任意静态快照，或勾选 2 份进行指标 Δ 对比",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = {
                        if (compareMode && selectedIds.size == 2) {
                            showCompareDialog = true
                        } else {
                            compareMode = !compareMode
                            selectedIds = emptySet()
                        }
                    }
                ) {
                    Icon(Icons.AutoMirrored.Rounded.CompareArrows, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        when {
                            !compareMode -> "对比"
                            selectedIds.size == 2 -> "查看对比"
                            else -> "已选 ${selectedIds.size}/2"
                        }
                    )
                }
            }

            // 操作按钮：存为新历史快照 / 切回实时
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    enabled = !isSavingSnapshot,
                    onClick = onCaptureAndArchive,
                    modifier = Modifier.weight(1f)
                ) {
                    if (isSavingSnapshot) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("正在存档...")
                    } else {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("将当前实时存为快照")
                    }
                }
                if (!isLiveMode) {
                    FilledTonalButton(
                        onClick = {
                            onReturnToLive()
                            onDismiss()
                        }
                    ) {
                        Text("切回实时")
                    }
                }
            }

            // 当前模式清晰状态条
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (viewingHistoryId == null) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
                    }
                )
            ) {
                Text(
                    text = if (viewingHistoryId == null) {
                        "● 当前主界面处于「实时数据」模式；回看快照不会覆盖实时数据"
                    } else {
                        "当前正在回看静态历史快照（非实时），点上方「切回实时」即可恢复"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }

            if (historyMetas.isEmpty()) {
                EmptyNoticeCard("还没有历史快照，点上方「将当前实时存为快照」即可永久保留一份完整记录")
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(historyMetas, key = { it.id }) { meta ->
                        val isViewing = viewingHistoryId != null && meta.id == viewingHistoryId
                        val isChecked = meta.id in selectedIds
                        Card(
                            onClick = {
                                if (compareMode) {
                                    selectedIds = when {
                                        isChecked -> selectedIds - meta.id
                                        selectedIds.size < 2 -> selectedIds + meta.id
                                        else -> selectedIds
                                    }
                                } else {
                                    onSelectSnapshot(meta.id)
                                    onDismiss()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isViewing) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.surface
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (compareMode) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { checked ->
                                            selectedIds = when {
                                                !checked -> selectedIds - meta.id
                                                selectedIds.size < 2 -> selectedIds + meta.id
                                                else -> selectedIds
                                            }
                                        }
                                    )
                                    Spacer(Modifier.width(4.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = meta.capturedTimeLabel,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        if (isViewing) {
                                            Spacer(Modifier.width(8.dp))
                                            StatusPill(
                                                text = "正在回看",
                                                containerColor = MaterialTheme.colorScheme.tertiary,
                                                contentColor = MaterialTheme.colorScheme.onTertiary
                                            )
                                        }
                                    }
                                    if (meta.note.isNotBlank()) {
                                        Text(
                                            text = "备注：${meta.note}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "放出 ${meta.totalDrainPct}% (${UnitFormatter.formatRatePctPerHour(meta.drainRatePctPerHour)}) · 充入 ${meta.totalChargePct}% · 亮屏 ${UnitFormatter.formatDurationMs(meta.screenOnDurationMs)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "流量 ${UnitFormatter.formatBytes(meta.totalTrafficBytes)} · 电量 ${meta.currentSoc?.let { "$it%" } ?: "--"} · 最高温 充${UnitFormatter.formatTempShort(meta.maxChargeTempC)}/放${UnitFormatter.formatTempShort(meta.maxDischargeTempC)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (!compareMode) {
                                    Column {
                                        IconButton(onClick = {
                                            editingMeta = meta
                                            noteDraft = meta.note
                                        }) {
                                            Icon(Icons.Rounded.Edit, contentDescription = "备注")
                                        }
                                        IconButton(onClick = { onDeleteSnapshot(meta.id) }) {
                                            Icon(Icons.Rounded.Delete, contentDescription = "删除")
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

    // Edit note dialog
    editingMeta?.let { target ->
        AlertDialog(
            onDismissRequest = { editingMeta = null },
            title = { Text("编辑快照备注") },
            text = {
                OutlinedTextField(
                    value = noteDraft,
                    onValueChange = { noteDraft = it },
                    placeholder = { Text("例如：外出5G重度使用 / 换充电头测试") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onRenameSnapshot(target.id, noteDraft.trim())
                    editingMeta = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingMeta = null }) { Text("取消") }
            }
        )
    }

    // Compare 2 snapshots dialog
    if (showCompareDialog && selectedIds.size == 2) {
        val pair = historyMetas.filter { it.id in selectedIds }.sortedBy { it.capturedAtMs }
        if (pair.size == 2) {
            val a = pair[0]
            val b = pair[1]
            AlertDialog(
                onDismissRequest = { showCompareDialog = false },
                title = { Text("双快照指标对比") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "A（较早）：${a.capturedTimeLabel}${if (a.note.isNotBlank()) " · ${a.note}" else ""}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "B（较新）：${b.capturedTimeLabel}${if (b.note.isNotBlank()) " · ${b.note}" else ""}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                        HorizontalDivider()
                        KeyValueLine("总放出电量", "${a.totalDrainPct}% → ${b.totalDrainPct}% (${signedInt(b.totalDrainPct - a.totalDrainPct)}%)")
                        KeyValueLine("综合掉电速率", "${UnitFormatter.formatRatePctPerHour(a.drainRatePctPerHour)} → ${UnitFormatter.formatRatePctPerHour(b.drainRatePctPerHour)}")
                        KeyValueLine("总充入电量", "${a.totalChargePct}% → ${b.totalChargePct}%")
                        KeyValueLine("亮屏时长", "${UnitFormatter.formatDurationMs(a.screenOnDurationMs)} → ${UnitFormatter.formatDurationMs(b.screenOnDurationMs)}")
                        KeyValueLine("今日总流量", "${UnitFormatter.formatBytes(a.totalTrafficBytes)} → ${UnitFormatter.formatBytes(b.totalTrafficBytes)}")
                        KeyValueLine("循环次数", "${a.cycleCount ?: "--"} → ${b.cycleCount ?: "--"}")
                        KeyValueLine("放电最高电池温", "${UnitFormatter.formatTempShort(a.maxDischargeTempC)} → ${UnitFormatter.formatTempShort(b.maxDischargeTempC)}")
                        KeyValueLine("充电最高电池温", "${UnitFormatter.formatTempShort(a.maxChargeTempC)} → ${UnitFormatter.formatTempShort(b.maxChargeTempC)}")
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showCompareDialog = false }) { Text("关闭") }
                }
            )
        }
    }
}

private fun signedInt(v: Int): String = if (v > 0) "+$v" else "$v"

/**
 * ② 充电头能力清单单行：能力指示点 + 协议名/上限 + 当前状态（当前使用 / 未握手 / 未尝试）。
 */
@Composable
private fun ProtocolCapabilityRow(capability: AdapterProtocolCapability) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(
                    color = if (capability.active) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outlineVariant,
                    shape = CircleShape
                )
        )
        Column(modifier = Modifier.weight(1f)) {
            val titleText = capability.displayName +
                (capability.powerMaxW?.let { "  ${it}W" } ?: "")
            Text(
                text = titleText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (capability.active) FontWeight.SemiBold else FontWeight.Normal,
                color = if (capability.active) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface
            )
            if (!capability.note.isNullOrBlank()) {
                Text(
                    text = capability.note,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        val statusText = when {
            capability.active -> "当前使用"
            capability.exReason != null && capability.exReason != 0 -> "未握手"
            else -> "未尝试"
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelSmall,
            color = if (capability.active) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
