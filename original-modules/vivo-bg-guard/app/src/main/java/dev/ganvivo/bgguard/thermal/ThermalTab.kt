package dev.ganvivo.bgguard.thermal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ThermalControlTab(
    state: ThermalUiState,
    contentPadding: PaddingValues,
    onOptInRoot: () -> Unit,
    onOptOutRoot: (restoreStockFirst: Boolean) -> Unit,
    onRefresh: () -> Unit,
    onSelectPreset: (ThermalConfCodec.ThermalPreset) -> Unit,
    onApplyCustomCurve: (cpuStartC: Int, gpuStartC: Int) -> Unit,
    onToggleSyncP06: (Boolean) -> Unit,
    onToggleSyncP07: (Boolean) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 28.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!state.rootOptedIn || state.channelState == RootChannelState.NOT_OPTED_IN) {
            item {
                OptionalRootIntroCard(onOptInRoot = onOptInRoot)
            }
            return@LazyColumn
        }

        if (state.channelState == RootChannelState.CHECKING && !state.telemetry.supported) {
            item {
                CheckingCard()
            }
            return@LazyColumn
        }

        if (state.channelState == RootChannelState.DENIED || state.channelState == RootChannelState.UNSUPPORTED) {
            item {
                UnavailableCard(
                    isDenied = state.channelState == RootChannelState.DENIED,
                    reason = state.errorMessage,
                    onRetry = onRefresh,
                    onOptOut = { onOptOutRoot(false) }
                )
            }
            return@LazyColumn
        }

        // 1. 实时温控与频限遥测看板
        item {
            ThermalTelemetryCard(
                state = state,
                onRefresh = onRefresh,
                onRestoreStock = { onSelectPreset(ThermalConfCodec.ThermalPreset.STOCK) }
            )
        }

        // 状态或错误提示条
        if (state.errorMessage.isNotBlank() || state.statusMessage.isNotBlank()) {
            item {
                val isError = state.errorMessage.isNotBlank()
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (isError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isError) Icons.Rounded.WarningAmber else Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (isError) state.errorMessage else state.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }

        // 2. 四档零 Hook 温控策略选择
        item {
            Text(
                text = "温控性能档位（即时热重载 · 零重启）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp)
            )
        }

        ThermalConfCodec.ThermalPreset.entries.forEach { preset ->
            item(key = preset.id) {
                val selected = state.telemetry.activePreset == preset
                ThermalPresetCard(
                    preset = preset,
                    selected = selected,
                    enabled = !state.isBusy,
                    onClick = { onSelectPreset(preset) }
                )
            }
        }

        // 2.5 自定义壳温起步微调卡
        item {
            CustomThermalCurveCard(
                initialCpuC = state.telemetry.customCpuStartC ?: 39,
                initialGpuC = state.telemetry.customGpuStartC ?: 41,
                isCustomActive = state.telemetry.customCpuStartC != null,
                enabled = !state.isBusy,
                onApply = onApplyCustomCurve
            )
        }

        // 3. 联动覆盖范围与可选 Root 管理
        item {
            ThermalScopeAndSafetyCard(
                state = state,
                onToggleSyncP06 = onToggleSyncP06,
                onToggleSyncP07 = onToggleSyncP07,
                onOptOut = onOptOutRoot
            )
        }
    }
}

@Composable
private fun OptionalRootIntroCard(onOptInRoot: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Thermostat,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(10.dp).size(24.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "可选 Root 温控调控",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "默认关闭 · 不影响无 Root 后台保活",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = "原厂默认温控（thermal.conf 与抖音专属 thermal_policy_06）在壳温仅 28°C 时就开始压制 CPU/GPU，34~36°C 即锁死约一半频率，是日常刷抖音卡顿的重要底因。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "零侵入原生实现机制",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "• 不 Hook system_server，不伪装跑分包名\n" +
                            "• 不修改只读 /vendor，仅利用 thermal_core 原生 /data/vendor/thermal/ 优先读取机制\n" +
                            "• 通过 /vendor/bin/thermal_intf 秒级热重载，不重启任何系统进程\n" +
                            "• 强制保留原厂 LTF 结温、壳温兜底与充电安全保护，随时一键无痕恢复原厂",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Button(
                onClick = onOptInRoot,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("启用可选 Root 并读取温控状态")
            }
        }
    }
}

@Composable
private fun CheckingCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
            Spacer(Modifier.width(14.dp))
            Text(
                text = "正在检测 Root 与 MTK thermal_core 状态…",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun UnavailableCard(
    isDenied: Boolean,
    reason: String,
    onRetry: () -> Unit,
    onOptOut: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = if (isDenied) "未获得 Root 授权" else "当前设备不支持 MTK thermal_core 覆写",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            if (reason.isNotBlank()) {
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = onRetry) {
                    Text("重试检测")
                }
                OutlinedButton(onClick = onOptOut) {
                    Text("关闭可选 Root")
                }
            }
        }
    }
}

@Composable
private fun ThermalTelemetryCard(
    state: ThermalUiState,
    onRefresh: () -> Unit,
    onRestoreStock: () -> Unit
) {
    val t = state.telemetry
    val activeLabel = when {
        t.customCpuStartC != null && t.customGpuStartC != null ->
            "自定义（CPU ${t.customCpuStartC}℃ / GPU ${t.customGpuStartC}℃）"
        t.overrideOrigin == ThermalConfCodec.OverrideOrigin.EXTERNAL -> "外部自定义覆写"
        t.activePreset != null -> t.activePreset.title
        else -> "未知"
    }
    val isOverridden = t.overrideOrigin != ThermalConfCodec.OverrideOrigin.STOCK

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = activeLabel,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (isOverridden) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            }
                        ) {
                            Text(
                                text = if (isOverridden) "覆写生效中" else "原厂态",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (isOverridden) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "当前策略：${t.currentPolicyFile.ifBlank { "未知" }} · thermal_core PID ${t.thermalCorePid}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }

            // 温度指标行
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TempPill("壳温 tz_shell", t.shellTempC, Modifier.weight(1f))
                TempPill("芯片 soc_max", t.socTempC, Modifier.weight(1f))
                TempPill("电池 battery", t.batteryTempC, Modifier.weight(1f))
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // 实时频限对比条（CPU 三簇 + GPU）
            FreqCapBar("小核 Policy 0 上限", t.cpu0CapKhz, t.cpu0MaxKhz)
            FreqCapBar("中核 Policy 4 上限", t.cpu4CapKhz, t.cpu4MaxKhz)
            FreqCapBar("超大核 Policy 7 上限", t.cpu7CapKhz, t.cpu7MaxKhz)
            FreqCapBar("GPU 频率上限", t.gpuCapKhz, t.gpuMaxKhz)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = onRefresh,
                    enabled = !state.isBusy,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("刷新频限")
                }
                OutlinedButton(
                    onClick = onRestoreStock,
                    enabled = !state.isBusy && isOverridden,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("恢复原厂")
                }
            }
        }
    }
}

@Composable
private fun TempPill(label: String, tempC: Float?, modifier: Modifier = Modifier) {
    val valueText = tempC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--"
    val hot = (tempC ?: 0f) >= 42f
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = if (hot) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (hot) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (hot) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun FreqCapBar(label: String, capKhz: Int, maxKhz: Int) {
    val safeMax = maxKhz.coerceAtLeast(1)
    val effectiveCap = if (capKhz <= 0) safeMax else capKhz.coerceAtMost(safeMax)
    val ratio = (effectiveCap.toFloat() / safeMax.toFloat()).coerceIn(0f, 1f)
    val pct = (ratio * 100f).toInt()
    val throttled = ratio < 0.85f
    val barColor: Color = if (throttled) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.primary
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = if (capKhz <= 0) {
                    "未限频 (${formatFreq(safeMax)})"
                } else {
                    "${formatFreq(effectiveCap)} / ${formatFreq(safeMax)} ($pct%)"
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (throttled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
        }
        LinearProgressIndicator(
            progress = { ratio },
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp))
        )
    }
}

private fun formatFreq(khz: Int): String {
    return if (khz >= 1000000) {
        String.format(Locale.US, "%.2f GHz", khz / 1_000_000.0)
    } else {
        "${khz / 1000} MHz"
    }
}

@Composable
private fun ThermalPresetCard(
    preset: ThermalConfCodec.ThermalPreset,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val border = if (selected) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        null
    }

    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        border = border,
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (preset == ThermalConfCodec.ThermalPreset.BENCHMARK_DIRECT) {
                            Icons.Rounded.Bolt
                        } else {
                            Icons.Rounded.Shield
                        },
                        contentDescription = null,
                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = preset.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (preset == ThermalConfCodec.ThermalPreset.BENCHMARK_DIRECT) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        }
                    ) {
                        Text(
                            text = preset.badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (preset == ThermalConfCodec.ThermalPreset.BENCHMARK_DIRECT) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "已选中",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Text(
                text = preset.summary,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = preset.detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (preset.warning != null) {
                Text(
                    text = "提示：${preset.warning}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun CustomThermalCurveCard(
    initialCpuC: Int,
    initialGpuC: Int,
    isCustomActive: Boolean,
    enabled: Boolean,
    onApply: (Int, Int) -> Unit
) {
    var cpuSlider by remember(initialCpuC) { mutableFloatStateOf(initialCpuC.coerceIn(34, 45).toFloat()) }
    var gpuSlider by remember(initialGpuC) { mutableFloatStateOf(initialGpuC.coerceIn(35, 46).toFloat()) }
    val cpuC = cpuSlider.roundToInt()
    val gpuC = gpuSlider.roundToInt()

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        border = if (isCustomActive) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "自定义温控起步点（步进 1℃）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                if (isCustomActive) {
                    Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Text(
                            text = "生效中",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Text(
                text = "低于起步壳温满频不锁；超过起步点后每 +2℃ 平滑降一档，同时强制保留硬件结温与充电保护。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("CPU 限频起步壳温", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                Text("${cpuC}℃", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = cpuSlider,
                onValueChange = { cpuSlider = it },
                valueRange = 34f..45f,
                steps = 10,
                enabled = enabled
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("GPU 限频起步壳温", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                Text("${gpuC}℃", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = gpuSlider,
                onValueChange = { gpuSlider = it },
                valueRange = 35f..46f,
                steps = 10,
                enabled = enabled
            )

            FilledTonalButton(
                onClick = { onApply(cpuC, gpuC) },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("应用自定义曲线（CPU ${cpuC}℃ / GPU ${gpuC}℃）")
            }
        }
    }
}

@Composable
private fun ThermalScopeAndSafetyCard(
    state: ThermalUiState,
    onToggleSyncP06: (Boolean) -> Unit,
    onToggleSyncP07: (Boolean) -> Unit,
    onOptOut: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "覆盖范围与可选 Root 管理",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("同步覆盖抖音专属档（06）", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        text = "覆盖 thermal_policy_06.conf，防止抖音触发 douyin mode boost 后回落 28°C 限频",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.syncDouyinPolicy06,
                    enabled = !state.isBusy,
                    onCheckedChange = onToggleSyncP06
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("同步覆盖启动加速档（07）", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        text = "覆盖 thermal_policy_07.conf，防止冷启/滑动加速瞬态退回 28°C 阶梯",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.syncBoostPolicy07,
                    enabled = !state.isBusy,
                    onCheckedChange = onToggleSyncP07
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp).padding(top = 2.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "所有档位均基于本机原厂配置动态合成，强制保留 [LTF]、[mtk-skin-control]、[mtk-cpu-isolate]、[charger-cooler] 与 [thermalhal-threshold] 硬件防烫底线；修改开关后重新点击当前档位即可热生效。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { onOptOut(true) },
                    enabled = !state.isBusy,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("还原并停用 Root")
                }
                OutlinedButton(
                    onClick = { onOptOut(false) },
                    enabled = !state.isBusy,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("仅停用 Root 入口")
                }
            }
        }
    }
}
