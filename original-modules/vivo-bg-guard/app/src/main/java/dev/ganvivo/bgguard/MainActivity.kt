package dev.ganvivo.bgguard

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ganvivo.bgguard.root.InstallerAndRootTab
import dev.ganvivo.bgguard.root.SystemControlManager
import dev.ganvivo.bgguard.thermal.ThermalControlManager
import dev.ganvivo.bgguard.thermal.ThermalControlTab
import dev.ganvivo.bgguard.ui.theme.BgGuardTheme
import dev.ganvivo.bgguard.ui.theme.ThemeMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private enum class MainDestination(val label: String, val icon: ImageVector) {
    BACKGROUND("后台", Icons.Rounded.Shield),
    THERMAL("温控", Icons.Rounded.Thermostat),
    INSTALLER("免检", Icons.Rounded.VerifiedUser)
}

private enum class BgSubTab(val label: String) {
    PROTECT("保护"),
    ACTIVITY("动态"),
    POLICY("策略")
}

private enum class PickerFilter(val label: String) {
    ALL("全部"),
    PROTECTED("已保护"),
    RUNNING("运行中"),
    HIGH_POWER("系统高耗电"),
    LOCKED("最近任务已锁"),
    VIP("系统特权")
}

private enum class LogFilter(val label: String) {
    ALL("全部"),
    BLOCKED("已拦下"),
    ALLOWED("已放行")
}

class MainActivity : ComponentActivity() {

    private var controllerRef: BgGuardController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var themeMode by remember { mutableStateOf(ThemeMode.SYSTEM) }
            val systemDark = isSystemInDarkTheme()
            val effectiveDark = when (themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            LaunchedEffect(effectiveDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (effectiveDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (effectiveDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    }
                )
            }

            val scope = rememberCoroutineScope()
            val controller = remember {
                BgGuardController(applicationContext, scope).also { controllerRef = it }
            }
            val thermalManager = remember {
                ThermalControlManager(applicationContext, scope)
            }
            val systemManager = remember {
                SystemControlManager(applicationContext, scope)
            }

            BgGuardTheme(themeMode = themeMode, dynamicColor = true) {
                BgGuardRootScreen(
                    controller = controller,
                    thermalManager = thermalManager,
                    systemManager = systemManager,
                    themeMode = themeMode,
                    effectiveDark = effectiveDark,
                    onToggleTheme = {
                        themeMode = if (effectiveDark) ThemeMode.LIGHT else ThemeMode.DARK
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        controllerRef?.refresh(includeMem = true)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BgGuardRootScreen(
    controller: BgGuardController,
    thermalManager: ThermalControlManager,
    systemManager: SystemControlManager,
    themeMode: ThemeMode,
    effectiveDark: Boolean,
    onToggleTheme: () -> Unit
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val useNavRail = configuration.screenWidthDp >= 600
    val state by controller.state.collectAsState()
    val thermalState by thermalManager.state.collectAsState()
    val systemState by systemManager.state.collectAsState()
    var activeTab by remember { mutableStateOf(MainDestination.BACKGROUND) }
    var bgSubTab by remember { mutableStateOf(BgSubTab.PROTECT) }
    var showAppPickerSheet by remember { mutableStateOf(false) }
    var editingAppPkg by remember { mutableStateOf<String?>(null) }

    val appByPkg = remember(state.installedApps) {
        state.installedApps.associateBy { it.pkg }
    }

    LaunchedEffect(Unit) {
        controller.refresh(includeMem = true)
    }

    LaunchedEffect(activeTab, thermalState.rootOptedIn) {
        when (activeTab) {
            MainDestination.THERMAL -> thermalManager.refreshIfOptedIn()
            MainDestination.INSTALLER -> systemManager.refresh(thermalState.rootOptedIn)
            else -> Unit
        }
    }

    val navIcon: @Composable (MainDestination) -> Unit = { dest ->
        if (dest == MainDestination.BACKGROUND && state.logs.isNotEmpty()) {
            BadgedBox(
                badge = {
                    Badge {
                        Text(if (state.logs.size > 99) "99+" else "${state.logs.size}")
                    }
                }
            ) {
                Icon(dest.icon, contentDescription = dest.label)
            }
        } else {
            Icon(dest.icon, contentDescription = dest.label)
        }
    }

    val mainScaffold: @Composable (Modifier) -> Unit = { scaffoldModifier ->
        Scaffold(
            modifier = scaffoldModifier,
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "OriginOS性能救星",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    text = "v${LibXposedEntry.VERSION}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            when (activeTab) {
                                MainDestination.THERMAL -> {
                                    if (thermalState.rootOptedIn) thermalManager.refreshNow()
                                    else controller.refresh(includeMem = true)
                                }
                                MainDestination.INSTALLER -> systemManager.refresh(thermalState.rootOptedIn)
                                MainDestination.BACKGROUND -> controller.refresh(includeMem = true)
                            }
                        }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
                        }
                        IconButton(onClick = onToggleTheme) {
                            Icon(
                                imageVector = if (effectiveDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                                contentDescription = "切换深浅主题"
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar {
                        MainDestination.entries.forEach { dest ->
                            NavigationBarItem(
                                selected = activeTab == dest,
                                onClick = { activeTab = dest },
                                icon = { navIcon(dest) },
                                label = { Text(dest.label, maxLines = 1) }
                            )
                        }
                    }
                }
            },
            floatingActionButton = {
                if (activeTab == MainDestination.BACKGROUND && bgSubTab == BgSubTab.PROTECT) {
                    ExtendedFloatingActionButton(
                        onClick = { showAppPickerSheet = true },
                        icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                        text = { Text("管理保护应用") },
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter
            ) {
                Box(
                    modifier = if (useNavRail) {
                        Modifier.fillMaxSize().widthIn(max = 780.dp)
                    } else {
                        Modifier.fillMaxSize()
                    }
                ) {
                    when (activeTab) {
                        MainDestination.BACKGROUND -> {
                            val subPadding = PaddingValues(
                                top = 0.dp,
                                bottom = innerPadding.calculateBottomPadding()
                            )
                            Column(modifier = Modifier.fillMaxSize()) {
                                SingleChoiceSegmentedButtonRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            top = innerPadding.calculateTopPadding() + 4.dp,
                                            start = 16.dp,
                                            end = 16.dp,
                                            bottom = 8.dp
                                        )
                                ) {
                                    BgSubTab.entries.forEachIndexed { idx, sub ->
                                        val label = if (sub == BgSubTab.ACTIVITY && state.logs.isNotEmpty()) {
                                            "${sub.label} (${if (state.logs.size > 99) "99+" else state.logs.size})"
                                        } else {
                                            sub.label
                                        }
                                        SegmentedButton(
                                            selected = bgSubTab == sub,
                                            onClick = { bgSubTab = sub },
                                            shape = SegmentedButtonDefaults.itemShape(idx, BgSubTab.entries.size)
                                        ) {
                                            Text(label, maxLines = 1)
                                        }
                                    }
                                }

                                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    when (bgSubTab) {
                                        BgSubTab.PROTECT -> ProtectHomeTab(
                                            state = state,
                                            appByPkg = appByPkg,
                                            contentPadding = subPadding,
                                            onToggleMaster = { enabled ->
                                                controller.updateConfig { it.copy(masterEnabled = enabled) }
                                            },
                                            onReleaseTier1 = {
                                                if (!state.serviceAlive) {
                                                    Toast.makeText(context, "保护服务尚未激活", Toast.LENGTH_SHORT).show()
                                                } else {
                                                    controller.triggerTier1Release()
                                                    Toast.makeText(context, "已请求临时放行常规护航 30 秒", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            onOpenAppPicker = { showAppPickerSheet = true },
                                            onTapApp = { pkg -> editingAppPkg = pkg }
                                        )

                                        BgSubTab.ACTIVITY -> ActivityLogTab(
                                            state = state,
                                            appByPkg = appByPkg,
                                            contentPadding = subPadding,
                                            onClearLogs = {
                                                controller.clearLogs()
                                                Toast.makeText(context, "已清空拦截与放行动态", Toast.LENGTH_SHORT).show()
                                            },
                                            onTapApp = { pkg -> editingAppPkg = pkg }
                                        )

                                        BgSubTab.POLICY -> PolicySettingsTab(
                                            state = state,
                                            contentPadding = subPadding,
                                            onUpdateConfig = { transform -> controller.updateConfig(transform) },
                                            onResyncSystemLists = {
                                                controller.resyncSystemLists()
                                                Toast.makeText(context, "已请求同步系统高耗电与锁卡名单", Toast.LENGTH_SHORT).show()
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        MainDestination.THERMAL -> ThermalControlTab(
                            state = thermalState,
                            contentPadding = innerPadding,
                            onOptInRoot = { thermalManager.optInAndProbe() },
                            onOptOutRoot = { restoreFirst ->
                                thermalManager.optOut(restoreFirst) { msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onRefresh = { thermalManager.refreshNow() },
                            onSelectPreset = { preset ->
                                thermalManager.applyPreset(preset) { _, msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onApplyCustomCurve = { cpuC, gpuC ->
                                thermalManager.applyCustomCurve(cpuC, gpuC) { _, msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onToggleSyncP06 = { thermalManager.setSyncDouyinPolicy06(it) },
                            onToggleSyncP07 = { thermalManager.setSyncBoostPolicy07(it) }
                        )

                        MainDestination.INSTALLER -> InstallerAndRootTab(
                            state = systemState,
                            rootOptedIn = thermalState.rootOptedIn,
                            contentPadding = innerPadding,
                            onOptInRoot = {
                                thermalManager.optInAndProbe()
                                systemManager.refresh(rootOptedIn = true)
                            },
                            onRefresh = { systemManager.refresh(thermalState.rootOptedIn) },
                            onToggleSetting = { key, value, label ->
                                systemManager.setGlobalIntSetting(key, value, label, thermalState.rootOptedIn) { _, msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onGrantWriteSecure = {
                                systemManager.grantWriteSecureViaRoot(thermalState.rootOptedIn) { _, msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onPushBgGuardConfig = {
                                systemManager.pushBgGuardConfigViaRoot(state.config, thermalState.rootOptedIn) { _, msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onRestartScopes = { targets ->
                                systemManager.restartScopes(targets, thermalState.rootOptedIn) { _, msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    if (LibXposedEntry.TARGET_PKG in targets) {
                                        controller.refresh(includeMem = true)
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (useNavRail) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
        ) {
            NavigationRail(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                windowInsets = NavigationRailDefaults.windowInsets
            ) {
                Spacer(Modifier.height(12.dp))
                MainDestination.entries.forEach { dest ->
                    NavigationRailItem(
                        selected = activeTab == dest,
                        onClick = { activeTab = dest },
                        icon = { navIcon(dest) },
                        label = { Text(dest.label, maxLines = 1) }
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            mainScaffold(Modifier.weight(1f).fillMaxHeight())
        }
    } else {
        mainScaffold(Modifier.fillMaxSize())
    }

    // 单个应用级别快速调整抽屉（点首页或动态中的任意应用弹出）
    val targetPkg = editingAppPkg
    if (targetPkg != null) {
        val app = appByPkg[targetPkg]
        val currentTier = state.config.effectiveTier(targetPkg, state.sysHighPower, state.sysLocked)
        val memMb = state.runningMemMb[targetPkg] ?: 0
        val isHp = state.sysHighPower.contains(targetPkg)
        val isLock = state.sysLocked.contains(targetPkg)
        val vipNote = SYSTEM_VIP_INFO[targetPkg]

        ModalBottomSheet(
            onDismissRequest = { editingAppPkg = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            AppTierEditSheetContent(
                pkg = targetPkg,
                label = app?.label ?: targetPkg,
                icon = app?.icon,
                currentTier = currentTier,
                runningMemMb = memMb,
                isSysHighPower = isHp,
                isSysLocked = isLock,
                vipNote = vipNote,
                onSelectTier = { newTier ->
                    controller.setPackageTier(targetPkg, newTier)
                    editingAppPkg = null
                    Toast.makeText(
                        context,
                        "「${app?.label ?: targetPkg}」→ ${BgGuardLabels.tierName(newTier)}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }
    }

    // 独立的「添加与管理保护应用」全量筛选抽屉（首页不再平铺 150 个未选应用）
    if (showAppPickerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAppPickerSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            AppPickerSheetContent(
                state = state,
                onSetTier = { pkg, label, newTier ->
                    controller.setPackageTier(pkg, newTier)
                    Toast.makeText(
                        context,
                        "「$label」→ ${BgGuardLabels.tierName(newTier)}",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onClose = { showAppPickerSheet = false }
            )
        }
    }
}

// ==================== Tab 1: 首页概览（清爽聚焦，仅展示受保护应用） ====================
@Composable
private fun ProtectHomeTab(
    state: BgGuardUiState,
    appByPkg: Map<String, InstalledAppItem>,
    contentPadding: PaddingValues,
    onToggleMaster: (Boolean) -> Unit,
    onReleaseTier1: () -> Unit,
    onOpenAppPicker: () -> Unit,
    onTapApp: (String) -> Unit
) {
    var expandAllStandard by remember { mutableStateOf(false) }

    val allKnownPkgs = remember(state.config, state.sysHighPower, state.sysLocked) {
        linkedSetOf<String>().apply {
            addAll(state.config.ironPackages)
            addAll(state.config.standardManualPackages)
            addAll(state.sysHighPower)
            addAll(state.sysLocked)
        }
    }
    val ironList = remember(allKnownPkgs, state.config, state.sysHighPower, state.sysLocked, state.runningMemMb, appByPkg) {
        allKnownPkgs
            .filter { state.config.effectiveTier(it, state.sysHighPower, state.sysLocked) == GuardConfig.TIER_IRON }
            .sortedWith(
                compareByDescending<String> { state.runningMemMb[it] ?: 0 }
                    .thenBy { appByPkg[it]?.label?.lowercase(Locale.ROOT) ?: it }
            )
    }
    val standardList = remember(allKnownPkgs, state.config, state.sysHighPower, state.sysLocked, state.runningMemMb, appByPkg) {
        allKnownPkgs
            .filter { state.config.effectiveTier(it, state.sysHighPower, state.sysLocked) == GuardConfig.TIER_STANDARD }
            .sortedWith(
                compareByDescending<String> { state.runningMemMb[it] ?: 0 }
                    .thenBy { appByPkg[it]?.label?.lowercase(Locale.ROOT) ?: it }
            )
    }
    val blockedDisplay = maxOf(state.liveBlockedTotal, state.logs.count { it.isBlocked })
    val protectedRunningRamMb = remember(state.runningMemMb, state.config, state.sysHighPower, state.sysLocked) {
        state.runningMemMb.entries
            .filter { state.config.effectiveTier(it.key, state.sysHighPower, state.sysLocked) > GuardConfig.TIER_NONE }
            .sumOf { it.value }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 92.dp
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Hero 主控卡（Material You Primary Container）
        item {
            val containerColor = when {
                !state.serviceAlive -> MaterialTheme.colorScheme.surfaceContainerHigh
                !state.config.masterEnabled -> MaterialTheme.colorScheme.surfaceContainerHigh
                state.valveState == GuardPolicyEngine.VALVE_CRITICAL -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
            }
            val onContainer = when {
                !state.serviceAlive || !state.config.masterEnabled -> MaterialTheme.colorScheme.onSurface
                state.valveState == GuardPolicyEngine.VALVE_CRITICAL -> MaterialTheme.colorScheme.onErrorContainer
                else -> MaterialTheme.colorScheme.onPrimaryContainer
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = containerColor)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val statusText = when {
                                state.rmsStatus == RmsStatus.MAIN_ONLY -> "仅 SPS 主进程已响应"
                                state.rmsStatus == RmsStatus.OLD_VERSION -> "清理进程仍在运行旧版模块"
                                state.rmsStatus == RmsStatus.HOOK_MISSING -> "RMS 强停拦截未就绪"
                                state.rmsStatus == RmsStatus.CONFIG_PENDING -> "名单等待 RMS 确认"
                                state.rmsStatus == RmsStatus.LOCAL_SAVE_FAILED -> "本机保存失败"
                                state.rmsStatus == RmsStatus.WAITING -> "等待 RMS 清理进程响应"
                                !state.config.masterEnabled -> "后台保护已暂停"
                                state.valveState == GuardPolicyEngine.VALVE_CRITICAL -> "极限低内存 · 全量泄压中"
                                state.valveState == GuardPolicyEngine.VALVE_LOW_MEM -> "低内存安全阀 · 常规暂放行"
                                state.valveState == GuardPolicyEngine.VALVE_RELEASE -> "一键释放中（剩 ${state.releaseRemSec}s）"
                                state.valveState == GuardPolicyEngine.VALVE_GAME -> "游戏前台运行 · 常规让路"
                                else -> "RMS 已确认保护名单"
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (state.rmsStatus == RmsStatus.CONFIRMED && state.config.masterEnabled) {
                                        Icons.Rounded.VerifiedUser
                                    } else {
                                        Icons.Rounded.Security
                                    },
                                    contentDescription = null,
                                    tint = onContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = onContainer
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = when (state.rmsStatus) {
                                    RmsStatus.WAITING, RmsStatus.MAIN_ONLY, RmsStatus.OLD_VERSION ->
                                        "LSPosed 作用域选 com.vivo.sps。清理进程 :rms 加载本版后，点刷新查看回执。"
                                    RmsStatus.CONFIG_PENDING -> "正在核对本机选择和 RMS 名单。刷新可重试。"
                                    RmsStatus.LOCAL_SAVE_FAILED -> "本次修改等待保存，点刷新重试。"
                                    RmsStatus.HOOK_MISSING -> "清理进程已收到名单，当前系统的强停入口未全部挂接。"
                                    RmsStatus.CONFIRMED -> if (state.mainVersionMatches) {
                                        "RMS PID ${state.spsPid} · OOM 护航 ${state.oomCount} 个 · ${state.lastSyncedLabel} 确认"
                                    } else {
                                        "RMS PID ${state.spsPid} 已确认强停拦截。OOM 护航等待 SPS 主进程版本确认。"
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = onContainer.copy(alpha = 0.82f)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = state.config.masterEnabled,
                            onCheckedChange = onToggleMaster
                        )
                    }

                    // 实时可用内存条
                    if (state.serviceAlive && state.memTotalMb > 0) {
                        Spacer(Modifier.height(14.dp))
                        val usedMb = (state.memTotalMb - state.memAvailMb).coerceAtLeast(0)
                        val usedFraction = (usedMb.toFloat() / state.memTotalMb.toFloat()).coerceIn(0.05f, 1f)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "可用内存 %.2f GB / %.0f GB",
                                    state.memAvailMb / 1024.0,
                                    state.memTotalMb / 1024.0
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = onContainer
                            )
                            if (protectedRunningRamMb > 0) {
                                Text(
                                    text = String.format(Locale.US, "受保护占 %.2f GB", protectedRunningRamMb / 1024.0),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = onContainer.copy(alpha = 0.8f)
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { usedFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(RoundedCornerShape(999.dp)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = onContainer.copy(alpha = 0.16f)
                        )
                    }

                    // 三格紧凑统计
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HeroMiniMetric("铁桶名单", "${ironList.size}", Modifier.weight(1f))
                        HeroMiniMetric("常规护航", "${standardList.size}", Modifier.weight(1f))
                        HeroMiniMetric("累计拦下", "$blockedDisplay", Modifier.weight(1f))
                    }

                    // 快捷回血操作栏
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onReleaseTier1,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (state.releaseRemSec > 0) "释放中 (${state.releaseRemSec}s)" else "一键释放常规 (30s)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenAppPicker,
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("添加")
                        }
                    }
                }
            }
        }

        // 铁桶过多温和提醒
        if (ironList.size > 8) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f)
                    )
                ) {
                    Text(
                        text = "提示：当前铁桶应用已有 ${ironList.size} 个，建议把最怕掉后台的 5–8 个核心应用留在铁桶，其余放「常规护航」，体验最跟手。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        // 2. 🔴 铁桶保活分组（仅显示已选铁桶，绝不平铺无关应用）
        item {
            GroupSectionHeader(
                title = "铁桶保活",
                subtitle = "最高存活优先级 · 禁止后台冻结防断网",
                count = ironList.size,
                accentColor = MaterialTheme.colorScheme.error
            )
        }
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                if (ironList.isEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenAppPicker)
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "尚未指定铁桶应用。点击右下角「管理保护应用」挑选最怕掉后台的 5–8 个主力 App。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        ironList.forEachIndexed { idx, pkg ->
                            ProtectedAppCompactRow(
                                pkg = pkg,
                                app = appByPkg[pkg],
                                tier = GuardConfig.TIER_IRON,
                                memMb = state.runningMemMb[pkg] ?: 0,
                                sourceTag = buildSourceTag(pkg, state),
                                onClick = { onTapApp(pkg) }
                            )
                            if (idx < ironList.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. 🟢 常规护航分组（自动同步高耗电/锁卡 + 手动，超 6 项折叠）
        item {
            GroupSectionHeader(
                title = "常规护航",
                subtitle = "自动继承高耗电 (${state.sysHighPower.size}) 与锁卡 (${state.sysLocked.size}) · 低内存优先让路",
                count = standardList.size,
                accentColor = MaterialTheme.colorScheme.primary
            )
        }
        item {
            val visibleStd = if (expandAllStandard || standardList.size <= 6) {
                standardList
            } else {
                standardList.take(6)
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                if (standardList.isEmpty()) {
                    Text(
                        text = if (state.serviceAlive) {
                            "当前没有常规护航应用。可在「策略」开启系统高耗电自动同步，或点右下角手动添加。"
                        } else {
                            "激活保护服务后，将自动同步你在系统设置中允许后台高耗电的应用到这里。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                } else {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        visibleStd.forEachIndexed { idx, pkg ->
                            ProtectedAppCompactRow(
                                pkg = pkg,
                                app = appByPkg[pkg],
                                tier = GuardConfig.TIER_STANDARD,
                                memMb = state.runningMemMb[pkg] ?: 0,
                                sourceTag = buildSourceTag(pkg, state),
                                onClick = { onTapApp(pkg) }
                            )
                            if (idx < visibleStd.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                )
                            }
                        }
                        if (standardList.size > 6) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            )
                            TextButton(
                                onClick = { expandAllStandard = !expandAllStandard },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp)
                            ) {
                                Text(
                                    if (expandAllStandard) "收起常规护航列表" else "展开全部 ${standardList.size} 个常规护航应用"
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = if (expandAllStandard) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroMiniMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun GroupSectionHeader(
    title: String,
    subtitle: String,
    count: Int,
    accentColor: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Text(
                text = "$count 个",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun ProtectedAppCompactRow(
    pkg: String,
    app: InstalledAppItem?,
    tier: Int,
    memMb: Int,
    sourceTag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppIconBox(icon = app?.icon, sizeDp = 38)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app?.label ?: pkg,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = sourceTag.ifBlank { pkg },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (memMb > 0) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = "${memMb}MB",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            Spacer(Modifier.width(6.dp))
        }
        TierBadgePill(tier = tier)
    }
}

private fun buildSourceTag(pkg: String, state: BgGuardUiState): String {
    val tags = buildList {
        if (state.sysHighPower.contains(pkg)) add("系统高耗电")
        if (state.sysLocked.contains(pkg)) add("最近任务已锁")
        if (SYSTEM_VIP_INFO.containsKey(pkg)) add("系统特权")
        if (isEmpty()) add("手动加入")
    }
    return tags.joinToString(" · ")
}

// ==================== Tab 2: 谁想杀我（动态时间线） ====================
@Composable
private fun ActivityLogTab(
    state: BgGuardUiState,
    appByPkg: Map<String, InstalledAppItem>,
    contentPadding: PaddingValues,
    onClearLogs: () -> Unit,
    onTapApp: (String) -> Unit
) {
    var filter by remember { mutableStateOf(LogFilter.ALL) }
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.US) }

    val filteredLogs = remember(state.logs, filter) {
        when (filter) {
            LogFilter.ALL -> state.logs
            LogFilter.BLOCKED -> state.logs.filter { it.isBlocked }
            LogFilter.ALLOWED -> state.logs.filter { !it.isBlocked }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                    LogFilter.entries.forEachIndexed { idx, f ->
                        SegmentedButton(
                            selected = filter == f,
                            onClick = { filter = f },
                            shape = SegmentedButtonDefaults.itemShape(idx, LogFilter.entries.size)
                        ) {
                            Text(f.label, maxLines = 1)
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = onClearLogs) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = "清空记录")
                }
            }
        }

        if (filteredLogs.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "暂时风平浪静",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (state.logs.isEmpty()) {
                                "系统还没有对受保护应用发起后台清理。正常使用一段时间后再点右上角刷新，就能看到每次谁想杀谁、有没有帮你拦下来。"
                            } else {
                                "当前筛选条件下没有匹配记录。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(filteredLogs.take(120), key = { it.id }) { ev ->
                val app = appByPkg[ev.pkg]
                val appName = app?.label ?: ev.pkg
                val curTier = state.config.effectiveTier(ev.pkg, state.sysHighPower, state.sysLocked)
                val (badgeBg, badgeFg) = when {
                    ev.verdict == EventRingBuffer.VERDICT_BLOCKED_IRON ->
                        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
                    ev.isBlocked ->
                        MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                    else ->
                        MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
                }

                Card(
                    onClick = { onTapApp(ev.pkg) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(shape = RoundedCornerShape(999.dp), color = badgeBg) {
                                    Text(
                                        text = BgGuardLabels.verdictTitle(ev.verdict),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeFg,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = timeFmt.format(Date(ev.timeMs)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (ev.memAvailMb > 0) {
                                Text(
                                    text = String.format(Locale.US, "余 %.1fGB", ev.memAvailMb / 1024.0),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AppIconBox(icon = app?.icon, sizeDp = 32)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "系统对「$appName」发起${BgGuardLabels.humanAction(ev.actionType)}（${BgGuardLabels.humanReason(ev.reason)}）",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "${BgGuardLabels.humanOutcome(ev.verdict)} · 点此调整级别（当前：${BgGuardLabels.tierName(curTier)}）",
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
}

// ==================== Tab 3: 策略与安全阀 ====================
@Composable
private fun PolicySettingsTab(
    state: BgGuardUiState,
    contentPadding: PaddingValues,
    onUpdateConfig: ((ConfigSnapshot) -> ConfigSnapshot) -> Unit,
    onResyncSystemLists: () -> Unit
) {
    var expandVipList by remember { mutableStateOf(false) }
    var sliderGb by remember(state.config.memValveMb) {
        mutableFloatStateOf((state.config.memValveMb / 1024f).coerceIn(1.0f, 3.0f))
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 28.dp
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 免 Root 实时生效透明说明卡
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "保护设置由清理进程确认",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = "应用保存你的选择，再发给 com.vivo.sps:rms。首页会显示这个进程的配置回执和强停拦截状态。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.88f)
                        )
                    }
                }
            }
        }

        // 卡片 1：系统名单自动同步
        item {
            SettingsGroupCard(title = "系统名单自动同步") {
                SettingSwitchRow(
                    title = "自动同步「允许后台高耗电」",
                    subtitle = "已读取 ${state.sysHighPower.size} 个应用进入常规护航，仍可单独升铁桶或移出",
                    checked = state.config.syncHighPowerEnabled,
                    onCheckedChange = { c -> onUpdateConfig { it.copy(syncHighPowerEnabled = c) } }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                SettingSwitchRow(
                    title = "同时同步「最近任务加锁」应用",
                    subtitle = "已读取 ${state.sysLocked.size} 个下拉加锁应用进入常规护航",
                    checked = state.config.syncLockedAppsEnabled,
                    onCheckedChange = { c -> onUpdateConfig { it.copy(syncLockedAppsEnabled = c) } }
                )
                Spacer(Modifier.height(6.dp))
                FilledTonalButton(
                    onClick = onResyncSystemLists,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("立即重新同步系统名单")
                }
            }
        }

        // 卡片 2：保活强度
        item {
            SettingsGroupCard(title = "双层保活强度") {
                SettingSwitchRow(
                    title = "底层防低内存误杀护航（推荐）",
                    subtitle = "抬高受保护应用的系统存活优先级（铁桶 445 / 常规 515），低内存时先清理普通缓存应用",
                    checked = state.config.oomAdjProtectEnabled,
                    onCheckedChange = { c -> onUpdateConfig { it.copy(oomAdjProtectEnabled = c) } }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                SettingSwitchRow(
                    title = "铁桶应用禁止后台冻结",
                    subtitle = "防止聊天、代理、下载器、音乐应用切后台几分钟后被系统冻结断网",
                    checked = state.config.protectFreezeForIron,
                    onCheckedChange = { c -> onUpdateConfig { it.copy(protectFreezeForIron = c) } }
                )
            }
        }

        // 卡片 3：防卡死安全阀
        item {
            SettingsGroupCard(title = "防卡死安全阀（自动兜底）") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "低内存泄压警戒线",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = String.format(Locale.US, "%.1f GB", sliderGb),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                }
                Slider(
                    value = sliderGb,
                    onValueChange = { raw ->
                        sliderGb = (raw * 2f).roundToInt() / 2f
                    },
                    onValueChangeFinished = {
                        val mb = (sliderGb * 1024f).roundToInt()
                        onUpdateConfig { it.copy(memValveMb = mb) }
                    },
                    valueRange = 1.0f..3.0f,
                    steps = 3
                )
                Text(
                    text = "可用内存低于警戒线时，自动先放行「常规护航」释放空间，同时继续保住「铁桶」；若跌破 650 MB 极限线则全面放行防止卡死。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                SettingSwitchRow(
                    title = "大型游戏时自动临时放行常规护航",
                    subtitle = "检测到系统游戏名单应用在前台运行时给游戏让路，退出后自动恢复",
                    checked = state.config.autoYieldOnGame,
                    onCheckedChange = { c -> onUpdateConfig { it.copy(autoYieldOnGame = c) } }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Row(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "手动划卡必杀（常驻开启）：在最近任务主动上划任何应用都会干净杀掉，绝不赖在后台。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 卡片 4：系统自带特权白名单（可折叠）
        item {
            Card(
                onClick = { expandVipList = !expandVipList },
                modifier = Modifier.fillMaxWidth(),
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
                                text = "vivo 系统自带特权白名单（参考）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "OriginOS 原本已为微信/QQ/抖音等 ${SYSTEM_VIP_INFO.size} 款应用开过小灶",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = if (expandVipList) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    AnimatedVisibility(visible = expandVipList) {
                        Column(
                            modifier = Modifier.padding(top = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            Spacer(Modifier.height(2.dp))
                            SYSTEM_VIP_INFO.values.forEach { line ->
                                Text(
                                    text = "• $line",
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
}

@Composable
private fun SettingsGroupCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

// ==================== 底部抽屉 1：单应用保护级别切换 ====================
@Composable
private fun AppTierEditSheetContent(
    pkg: String,
    label: String,
    icon: androidx.compose.ui.graphics.ImageBitmap?,
    currentTier: Int,
    runningMemMb: Int,
    isSysHighPower: Boolean,
    isSysLocked: Boolean,
    vipNote: String?,
    onSelectTier: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconBox(icon = icon, sizeDp = 44)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = pkg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (runningMemMb > 0) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = "运行中 ${runningMemMb}MB",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        val notes = buildList {
            if (isSysHighPower) add("已在系统电池设置允许后台高耗电")
            if (isSysLocked) add("已在最近任务加锁")
            if (vipNote != null) add(vipNote)
        }
        if (notes.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = notes.joinToString("\n"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        TierOptionTile(
            title = "铁桶保活",
            subtitle = "最高底层存活优先级 + 禁止后台冻结，仅在极限低内存或手动划卡时放行（建议核心 5–8 个）",
            selected = currentTier == GuardConfig.TIER_IRON,
            accentBg = MaterialTheme.colorScheme.errorContainer,
            accentFg = MaterialTheme.colorScheme.onErrorContainer,
            onClick = { onSelectTier(GuardConfig.TIER_IRON) }
        )
        TierOptionTile(
            title = "常规护航",
            subtitle = "挡下系统日常清理与轻度低内存误杀；内存紧张或玩大型游戏时优先让路",
            selected = currentTier == GuardConfig.TIER_STANDARD,
            accentBg = MaterialTheme.colorScheme.primaryContainer,
            accentFg = MaterialTheme.colorScheme.onPrimaryContainer,
            onClick = { onSelectTier(GuardConfig.TIER_STANDARD) }
        )
        TierOptionTile(
            title = "不干预",
            subtitle = "交还系统默认后台管理（若在系统高耗电/锁卡名单中将自动跳过同步）",
            selected = currentTier == GuardConfig.TIER_NONE,
            accentBg = MaterialTheme.colorScheme.surfaceContainerHighest,
            accentFg = MaterialTheme.colorScheme.onSurface,
            onClick = { onSelectTier(GuardConfig.TIER_NONE) }
        )
    }
}

@Composable
private fun TierOptionTile(
    title: String,
    subtitle: String,
    selected: Boolean,
    accentBg: Color,
    accentFg: Color,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) accentBg else MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) accentFg else MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) accentFg.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = accentFg
                )
            }
        }
    }
}

// ==================== 底部抽屉 2：独立的「管理保护应用」选择器 ====================
@Composable
private fun AppPickerSheetContent(
    state: BgGuardUiState,
    onSetTier: (pkg: String, label: String, tier: Int) -> Unit,
    onClose: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(PickerFilter.ALL) }

    val filtered = remember(state.installedApps, search, filter, state.config, state.sysHighPower, state.sysLocked, state.runningMemMb) {
        val q = search.trim().lowercase(Locale.ROOT)
        state.installedApps
            .filter { app ->
                val tier = state.config.effectiveTier(app.pkg, state.sysHighPower, state.sysLocked)
                val matchFilter = when (filter) {
                    PickerFilter.ALL -> true
                    PickerFilter.PROTECTED -> tier > GuardConfig.TIER_NONE
                    PickerFilter.RUNNING -> state.runningMemMb.containsKey(app.pkg)
                    PickerFilter.HIGH_POWER -> state.sysHighPower.contains(app.pkg)
                    PickerFilter.LOCKED -> state.sysLocked.contains(app.pkg)
                    PickerFilter.VIP -> SYSTEM_VIP_INFO.containsKey(app.pkg)
                }
                val matchQuery = q.isEmpty() ||
                    app.label.lowercase(Locale.ROOT).contains(q) ||
                    app.pkg.lowercase(Locale.ROOT).contains(q)
                matchFilter && matchQuery
            }
            .sortedWith(
                compareByDescending<InstalledAppItem> {
                    state.config.effectiveTier(it.pkg, state.sysHighPower, state.sysLocked)
                }
                    .thenByDescending { state.runningMemMb[it.pkg] ?: 0 }
                    .thenBy { it.label.lowercase(Locale.ROOT) }
            )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.88f)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "管理保护应用",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "共 ${filtered.size} 个应用 · 点击按钮实时切换保护级别",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onClose) {
                Text("完成")
            }
        }

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("搜索应用名或包名") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp)
        )

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PickerFilter.entries.forEach { f ->
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = f },
                    label = { Text(f.label) }
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        if (!state.appsLoaded) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("正在加载应用列表…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(filtered, key = { it.pkg }) { app ->
                    val tier = state.config.effectiveTier(app.pkg, state.sysHighPower, state.sysLocked)
                    val memMb = state.runningMemMb[app.pkg] ?: 0
                    val metaTags = buildList {
                        if (memMb > 0) add("运行 ${memMb}MB")
                        if (state.sysHighPower.contains(app.pkg)) add("高耗电")
                        if (state.sysLocked.contains(app.pkg)) add("已锁卡")
                        if (SYSTEM_VIP_INFO.containsKey(app.pkg)) add("系统特权")
                    }.joinToString(" · ")

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AppIconBox(icon = app.icon, sizeDp = 36)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = metaTags.ifBlank { app.pkg },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                val options = listOf(
                                    GuardConfig.TIER_IRON to "铁桶",
                                    GuardConfig.TIER_STANDARD to "常规",
                                    GuardConfig.TIER_NONE to "不干预"
                                )
                                options.forEachIndexed { idx, (tVal, tLbl) ->
                                    SegmentedButton(
                                        selected = tier == tVal,
                                        onClick = {
                                            if (tier != tVal) onSetTier(app.pkg, app.label, tVal)
                                        },
                                        shape = SegmentedButtonDefaults.itemShape(idx, options.size)
                                    ) {
                                        Text(tLbl, maxLines = 1)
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
private fun AppIconBox(icon: androidx.compose.ui.graphics.ImageBitmap?, sizeDp: Int) {
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(RoundedCornerShape(10.dp))
        )
    } else {
        Box(
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Apps,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size((sizeDp * 0.55f).dp)
            )
        }
    }
}

@Composable
private fun TierBadgePill(tier: Int) {
    val (bg, fg, txt) = when (tier) {
        GuardConfig.TIER_IRON -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            "铁桶"
        )
        GuardConfig.TIER_STANDARD -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            "常规"
        )
        else -> Triple(
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
            "不干预"
        )
    }
    Surface(shape = RoundedCornerShape(999.dp), color = bg) {
        Text(
            text = txt,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = fg,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
        )
    }
}
