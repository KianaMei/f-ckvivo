package dev.ganvivo.powerinsight.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.ganvivo.powerinsight.boost.ActiveOverrideAction
import dev.ganvivo.powerinsight.boost.BoostConfig
import dev.ganvivo.powerinsight.boost.BoostMode
import dev.ganvivo.powerinsight.boost.BoostRuntimeState
import dev.ganvivo.powerinsight.boost.ChargeBoostController
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Material You Expressive 应用内悬浮菜单（FAB + 弹性展开悬浮菜单 + 底部设置抽屉）。
 *
 * 设计要点：
 * - 默认完全在应用内交互，**无需悬浮窗权限、不弹桌面悬浮球**；切回原厂或拔线 5 秒后自动退出后台（0 后台残留）。
 * - 原「跨应用桌面悬浮球」完整保留为菜单内独立可选开关（默认关闭）。
 * - 仅在检测到 vivo VFCS 充电节点时出现；在「充电」Tab 始终显示，其它 Tab 仅在守护运行中显示紧凑状态胶囊。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChargeBoostFloatingMenu(
    isChargeTab: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        ChargeBoostController.ensureInitialized(context)
    }

    val state by ChargeBoostController.state.collectAsState()
    val config by ChargeBoostController.config.collectAsState()
    val caps = state.capabilities

    if (!caps.checked || !caps.isSupported) return
    val visible = isChargeTab || state.serviceRunning
    if (!visible) return

    var menuExpanded by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var hasOverlayPerm by remember { mutableStateOf(ChargeBoostController.canDrawOverlays(context)) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPerm = ChargeBoostController.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* 通知权限可选，不阻断看门服务 */ }

    fun maybeRequestNotifPerm() {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val overlaySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val granted = ChargeBoostController.canDrawOverlays(context)
        hasOverlayPerm = granted
        if (granted) {
            maybeRequestNotifPerm()
            if (ChargeBoostController.setDesktopFloatingBall(context, true)) {
                Toast.makeText(context, "桌面悬浮球已开启（可跨应用显示）", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun toggleDesktopBall(enable: Boolean) {
        if (enable) {
            hasOverlayPerm = ChargeBoostController.canDrawOverlays(context)
            if (!hasOverlayPerm) {
                Toast.makeText(context, "开启桌面悬浮球需授予「显示在其他应用上层」权限", Toast.LENGTH_LONG).show()
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                overlaySettingsLauncher.launch(intent)
                return
            }
            maybeRequestNotifPerm()
            if (ChargeBoostController.setDesktopFloatingBall(context, true)) {
                Toast.makeText(context, "桌面悬浮球已开启", Toast.LENGTH_SHORT).show()
            }
        } else {
            ChargeBoostController.setDesktopFloatingBall(context, false)
            Toast.makeText(context, "已关闭桌面悬浮球", Toast.LENGTH_SHORT).show()
        }
    }

    fun pickMode(mode: BoostMode) {
        if (mode != BoostMode.STOCK) {
            maybeRequestNotifPerm()
        }
        val ok = ChargeBoostController.selectMode(context, mode)
        if (ok) {
            val msg = when {
                mode == BoostMode.STOCK && !state.overlayVisible -> "已恢复原厂并关闭后台守护"
                mode == BoostMode.STOCK -> "已恢复原厂充电策略"
                else -> "已切换：${mode.shortLabel}（息屏/拔线/超温自动还原）"
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            menuExpanded = false
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 展开时的柔和背景蒙层：点击空白处顺滑收起悬浮菜单
        AnimatedVisibility(
            visible = menuExpanded,
            enter = fadeIn(spring(stiffness = Spring.StiffnessMedium)),
            exit = fadeOut(spring(stiffness = Spring.StiffnessMedium))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.28f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { menuExpanded = false }
            )
        }

        // 右下角锚定在底部液态玻璃导航栏上方
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 16.dp, bottom = 92.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Material You Expressive 悬浮展开菜单列表
            AnimatedVisibility(
                visible = menuExpanded,
                enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                    slideInVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioLowBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    ) { it / 3 } +
                    scaleIn(
                        initialScale = 0.86f,
                        transformOrigin = TransformOrigin(1f, 1f),
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioLowBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    ),
                exit = fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
                    slideOutVertically(spring(stiffness = Spring.StiffnessMedium)) { it / 4 } +
                    scaleOut(
                        targetScale = 0.9f,
                        transformOrigin = TransformOrigin(1f, 1f),
                        animationSpec = spring(stiffness = Spring.StiffnessMedium)
                    )
            ) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.widthIn(min = 256.dp, max = 308.dp)
                ) {
                    // 守护运行中：顶部实时遥测胶囊卡（纯瓦数 + 四路真温）
                    if (state.serviceRunning) {
                        LiveTelemetryMenuCard(state = state, config = config)
                    }

                    // 三档模式 Material You 悬浮胶囊项
                    FloatingMenuActionPill(
                        icon = Icons.Rounded.Speed,
                        title = "精准提速 + 9V 解锁",
                        subtitle = "闪充覆写 DCHG_FCC+低温偏置 · 9V 解锁至 16W",
                        selected = state.serviceRunning && config.mode == BoostMode.PRECISE,
                        enabled = caps.supportsPreciseFlash || caps.supportsPreciseBuck9v,
                        containerColor = if (state.serviceRunning && config.mode == BoostMode.PRECISE) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        contentColor = if (state.serviceRunning && config.mode == BoostMode.PRECISE) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        onClick = { pickMode(BoostMode.PRECISE) }
                    )

                    FloatingMenuActionPill(
                        icon = Icons.Rounded.Bolt,
                        title = "温和提速（推荐）",
                        subtitle = "主板温控低温偏置(28–33.5℃) · 全保留电芯保护",
                        selected = state.serviceRunning && config.mode == BoostMode.CONSERVATIVE,
                        enabled = caps.supportsConservative,
                        containerColor = if (state.serviceRunning && config.mode == BoostMode.CONSERVATIVE) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                        contentColor = if (state.serviceRunning && config.mode == BoostMode.CONSERVATIVE) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        onClick = { pickMode(BoostMode.CONSERVATIVE) }
                    )

                    val isBoostingOrActive = state.serviceRunning && config.mode != BoostMode.STOCK
                    FloatingMenuActionPill(
                        icon = Icons.Rounded.Shield,
                        title = if (isBoostingOrActive) "恢复原厂并停止提速" else "原厂模式（当前）",
                        subtitle = if (state.overlayVisible) {
                            "全部节点归零（保持桌面悬浮球监测）"
                        } else {
                            "全部节点归零并退出后台守护"
                        },
                        selected = !isBoostingOrActive,
                        enabled = true,
                        containerColor = if (isBoostingOrActive) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        contentColor = if (isBoostingOrActive) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        onClick = { pickMode(BoostMode.STOCK) }
                    )

                    // 独立工具条：桌面悬浮球开关 + 阈值与熔断清单
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        tonalElevation = 6.dp,
                        shadowElevation = 6.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { toggleDesktopBall(!state.overlayVisible) }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Layers,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text(
                                            text = "桌面悬浮球",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = if (state.overlayVisible) "已开启跨应用贴边显示" else "可选 · 跨应用实时看瓦数",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Switch(
                                    checked = state.overlayVisible,
                                    onCheckedChange = { toggleDesktopBall(it) }
                                )
                            }

                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 4.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        menuExpanded = false
                                        showSettingsSheet = true
                                    }
                                    .padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Rounded.Tune,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = "安全阈值与 6 重熔断清单",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Material You Expressive 主悬浮按钮（点击展开/收起悬浮菜单）
            val fabBg by animateColorAsState(
                targetValue = when {
                    menuExpanded -> MaterialTheme.colorScheme.tertiaryContainer
                    state.cooldownActive || state.buckDroopLocked -> MaterialTheme.colorScheme.errorContainer
                    state.isActivelyBoosting -> MaterialTheme.colorScheme.primary
                    state.serviceRunning -> MaterialTheme.colorScheme.secondaryContainer
                    else -> MaterialTheme.colorScheme.primaryContainer
                },
                label = "fab_bg"
            )
            val fabFg by animateColorAsState(
                targetValue = when {
                    menuExpanded -> MaterialTheme.colorScheme.onTertiaryContainer
                    state.cooldownActive || state.buckDroopLocked -> MaterialTheme.colorScheme.onErrorContainer
                    state.isActivelyBoosting -> MaterialTheme.colorScheme.onPrimary
                    state.serviceRunning -> MaterialTheme.colorScheme.onSecondaryContainer
                    else -> MaterialTheme.colorScheme.onPrimaryContainer
                },
                label = "fab_fg"
            )
            val fabRadius by animateDpAsState(
                targetValue = if (menuExpanded) 28.dp else 20.dp,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                label = "fab_radius"
            )
            val iconRotation by animateFloatAsState(
                targetValue = if (menuExpanded) 90f else 0f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                label = "fab_rot"
            )

            val fabLabel = when {
                menuExpanded -> null
                state.cooldownActive -> {
                    val t = state.tbatC?.let { String.format(Locale.US, "%.1f℃", it) } ?: ""
                    "降温保护 $t".trim()
                }
                state.serviceRunning -> {
                    val w = state.displayPowerW?.let { String.format(Locale.US, "%.1fW", it) }
                        ?: if (state.isCharging) "充电中" else config.mode.shortLabel
                    val t = state.tbatC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--℃"
                    "$w · $t"
                }
                else -> "亮屏控温"
            }

            Surface(
                onClick = { menuExpanded = !menuExpanded },
                shape = RoundedCornerShape(fabRadius),
                color = fabBg,
                contentColor = fabFg,
                shadowElevation = if (menuExpanded) 10.dp else 7.dp,
                tonalElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier.padding(
                        horizontal = if (fabLabel == null) 16.dp else 16.dp,
                        vertical = 14.dp
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (menuExpanded) Icons.Rounded.Close else Icons.Rounded.Bolt,
                        contentDescription = if (menuExpanded) "收起充电控温菜单" else "打开充电控温菜单",
                        modifier = Modifier
                            .size(22.dp)
                            .rotate(iconRotation)
                    )
                    if (fabLabel != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = fabLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }

    // 底部 Material 3 抽屉：安全阈值滑块 + 6 重熔断清单
    if (showSettingsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            ChargeBoostSettingsSheetContent(
                config = config,
                state = state,
                onToggleDesktopBall = { toggleDesktopBall(it) },
                onClose = { showSettingsSheet = false }
            )
        }
    }
}

@Composable
private fun LiveTelemetryMenuCard(
    state: BoostRuntimeState,
    config: BoostConfig
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            val pathTag = when {
                !state.isCharging -> "未在充电"
                state.isWireless && state.isFlashCharge -> "无线闪充"
                state.isWireless -> "无线充"
                state.isFlashCharge -> "电荷泵闪充"
                (state.vbusMv ?: 0) >= 7500 -> "普通 9V 降压"
                else -> "普通 5V"
            }
            val batW = state.batteryPowerW?.let { String.format(Locale.US, "实充 %.1fW", it) }
                ?: state.inputPowerW?.let { String.format(Locale.US, "输入 %.1fW", it) }
                ?: "-- W"
            val socTxt = state.socPct?.let { "$it%" } ?: "--%"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$pathTag · $batW",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                StatusPill(
                    text = "${state.appliedDetail} · $socTxt",
                    containerColor = if (state.cooldownActive || state.buckDroopLocked) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    contentColor = if (state.cooldownActive || state.buckDroopLocked) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    }
                )
            }

            val vbatS = state.vbatMv?.let { String.format(Locale.US, "%.2fV", it / 1000.0) } ?: "--"
            val ibatS = state.ibatMa?.let { String.format(Locale.US, "%.2fA", it / 1000.0) } ?: "--"
            val inWS = state.inputPowerW?.let { String.format(Locale.US, "%.1fW", it) } ?: "--"
            val vbusS = state.vbusMv?.let { String.format(Locale.US, "%.2fV", it / 1000.0) } ?: "--"
            val ibusS = state.ibusMa?.let { String.format(Locale.US, "%.2fA", it / 1000.0) } ?: "--"
            Text(
                text = "电芯 $vbatS×$ibatS · 总线输入 $inWS ($vbusS×$ibusS)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            val normTxt = state.normalChgLimitMa?.let { "${it}mA" } ?: "--"
            val intelTxt = state.intellChgLimitMa?.let { "${it}mA" } ?: "--"
            val effTxt = (if (state.isFlashCharge) state.effectiveDchgMa else state.effectiveFccMa)?.let { "${it}mA" } ?: "--"
            Text(
                text = "电芯阶梯 $normTxt · 亮屏表 $intelTxt · 生效 $effTxt",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            val batT = state.tbatC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--"
            val boardT = state.realBoardTempC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--"
            val icT = state.chargerTempC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--"
            val usbT = state.usbConnTempC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--"
            Text(
                text = "电池 $batT · 主板(真) $boardT · IC $icT · 接口 $usbT",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val remStr = if (config.mode != BoostMode.STOCK && state.sessionRemainingSec > 0) {
                " · 剩余 ${state.sessionRemainingSec / 60} 分钟"
            } else ""
            Text(
                text = "${state.statusReason}$remStr",
                style = MaterialTheme.typography.labelSmall,
                color = if (state.activeAction == ActiveOverrideAction.COOLDOWN_STOCK) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FloatingMenuActionPill(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(22.dp),
        color = if (enabled) containerColor else containerColor.copy(alpha = 0.45f),
        contentColor = if (enabled) contentColor else contentColor.copy(alpha = 0.5f),
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(contentColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "已选中",
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun ChargeBoostSettingsSheetContent(
    config: BoostConfig,
    state: BoostRuntimeState,
    onToggleDesktopBall: (Boolean) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val caps = state.capabilities
    var showSafetySpec by remember { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "亮屏充电控温设置",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "零系统 Hook · 所有上限在 Root 脚本内二次强钳位",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onClose) {
                Text("完成")
            }
        }

        Spacer(Modifier.height(10.dp))

        // 桌面悬浮球独立开关（也在抽屉里同步一份）
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "桌面跨应用悬浮球（可选）",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "平时在应用内用右下角悬浮菜单即可；想刷其它 App 时随时看瓦数再开",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = state.overlayVisible,
                    onCheckedChange = onToggleDesktopBall
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        BoostSliderRow(
            label = "电池停提温度（硬顶 42.0℃）",
            valueText = String.format(Locale.US, "%.1f ℃", config.maxBatTempT10 / 10.0),
            value = config.maxBatTempT10 / 10f,
            valueRange = 37.5f..42.0f,
            steps = 8,
            onValueChange = { v ->
                val t10 = (v * 2f).roundToInt() * 5
                ChargeBoostController.updateConfig(context) { it.copy(maxBatTempT10 = t10) }
            }
        )
        BoostSliderRow(
            label = "真实主板停提温度（硬顶 45.0℃）",
            valueText = String.format(Locale.US, "%.1f ℃", config.maxBoardTempT10 / 10.0),
            value = config.maxBoardTempT10 / 10f,
            valueRange = 40.0f..45.0f,
            steps = 9,
            onValueChange = { v ->
                val t10 = (v * 2f).roundToInt() * 5
                ChargeBoostController.updateConfig(context) { it.copy(maxBoardTempT10 = t10) }
            }
        )
        BoostSliderRow(
            label = "高电量自动停提（硬顶 88%）",
            valueText = "${config.maxSocPct}%",
            value = config.maxSocPct.toFloat(),
            valueRange = 70f..88f,
            steps = 17,
            onValueChange = { v ->
                ChargeBoostController.updateConfig(context) { it.copy(maxSocPct = v.roundToInt()) }
            }
        )
        val estFlashW = (config.fchgTargetMa * 4.4 / 1000.0)
        BoostSliderRow(
            label = "精准模式闪充目标（硬顶 ≈33W）",
            valueText = String.format(Locale.US, "≈%.0f W (%.1fA)", estFlashW, config.fchgTargetMa / 1000.0),
            value = config.fchgTargetMa / 1000f,
            valueRange = 4.0f..7.5f,
            steps = 6,
            onValueChange = { v ->
                val ma = (v * 2f).roundToInt() * 500
                ChargeBoostController.updateConfig(context) { it.copy(fchgTargetMa = ma) }
            }
        )

        if (caps.supportsPreciseBuck9v) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "精准模式解锁普通 9V 头（11.5W → 16W）",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "仅对有线 9V 降压头生效，软爬坡 + 掉压自动退回原厂",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.enable9vBuckUnlock,
                    onCheckedChange = { checked ->
                        ChargeBoostController.updateConfig(context) {
                            it.copy(enable9vBuckUnlock = checked)
                        }
                    }
                )
            }
            if (config.enable9vBuckUnlock) {
                BoostSliderRow(
                    label = "普通 9V 功率上限（硬顶 ≈17W）",
                    valueText = String.format(Locale.US, "≈%.1f W (%.1fA)", config.buck9vAicrMa * 9.0 / 1000.0, config.buck9vAicrMa / 1000.0),
                    value = config.buck9vAicrMa / 1000f,
                    valueRange = 1.5f..1.9f,
                    steps = 3,
                    onValueChange = { v ->
                        val ma = (v * 10f).roundToInt() * 100
                        ChargeBoostController.updateConfig(context) { it.copy(buck9vAicrMa = ma) }
                    }
                )
            }
        }

        BoostSliderRow(
            label = "单次最长提速超时归零",
            valueText = "${config.sessionMaxMinutes} 分钟",
            value = config.sessionMaxMinutes.toFloat(),
            valueRange = 30f..150f,
            steps = 7,
            onValueChange = { v ->
                val mins = (v / 15f).roundToInt() * 15
                ChargeBoostController.updateConfig(context) { it.copy(sessionMaxMinutes = mins) }
            }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { showSafetySpec = !showSafetySpec }) {
                Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (showSafetySpec) "收起 6 重熔断清单" else "查看 6 重熔断清单")
            }
            TextButton(
                onClick = {
                    ChargeBoostController.updateConfig(context) { BoostConfig(mode = it.mode) }
                    Toast.makeText(context, "已恢复推荐安全阈值", Toast.LENGTH_SHORT).show()
                }
            ) {
                Text("恢复默认阈值")
            }
        }

        AnimatedVisibility(
            visible = showSafetySpec,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "已内置的 6 重离线熔断保护（零设备临时文件）",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    val lines = listOf(
                        "1. 失能即归零：Root 看门狗以 4 秒心跳管道监听 App；App 闪退、卡死、被强杀或划掉卡片，立刻全节点写 0 并恢复 MT6379 硬件寄存器。",
                        "2. 四路真实温度硬红线：电池 ≤42℃、真实主板 ap_ntc ≤45℃、充电 IC ≤56℃、USB 口 ≤48℃；任一触顶秒还原原厂，并需回落 2℃ 才解除冷却。",
                        "3. 息屏 / 拔线 / 超时 / 关机自动撤回：拔线 5 秒自动复位原厂并退出后台（0 后台残留）；冷启动默认原厂，绝不静默自启。",
                        "4. 全保留原厂电芯阶梯与 95% 上限：精准模式强钳位在原厂全部安全投票之内，电量 ≥88% 强制退出。",
                        "5. 普通 9V 解锁六重门控：仅限有线 9V 降压头，软爬坡防冲击，掉压自动降档或锁定原厂。",
                        "6. 随时一键撤回：应用内右下角悬浮菜单、通知栏按钮、或可选桌面悬浮球长按均可即时归零。"
                    )
                    lines.forEach { l ->
                        Text(
                            text = l,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BoostSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps
        )
    }
}
