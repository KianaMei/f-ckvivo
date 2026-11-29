package dev.ganvivo.powerinsight.boost

import android.content.Context
import android.content.Intent
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 全局充电提速状态中枢（供应用内 Material You 悬浮菜单、可选桌面悬浮球与 ForegroundService 共享实时状态）。
 * 安全原则：
 * - 持久化仅保存用户阈值与悬浮球位置，不持久化“自动激进覆盖”状态；每次冷启动默认处于 STOCK 原厂模式，由用户显式点开。
 * - 后台看门服务与“桌面跨应用悬浮球”解耦：应用内开启提速无需授予悬浮窗权限，恢复原厂且未开桌面球时自动退出后台。
 */
object ChargeBoostController {
    private const val PREFS_NAME = "charge_boost_prefs"
    private const val KEY_MAX_BAT = "max_bat_t10"
    private const val KEY_MAX_BOARD = "max_board_t10"
    private const val KEY_MAX_CHG = "max_chg_t10"
    private const val KEY_MAX_USB = "max_usb_t10"
    private const val KEY_MAX_SOC = "max_soc"
    private const val KEY_FCHG_MA = "fchg_ma"
    private const val KEY_EN_9V = "enable_9v"
    private const val KEY_BUCK_AICR = "buck_aicr_ma"
    private const val KEY_BUCK_ICC = "buck_icc_ma"
    private const val KEY_SESSION_MIN = "session_min"
    private const val KEY_PILL_Y_RATIO = "pill_y_ratio"
    private const val KEY_PILL_RIGHT = "pill_right_edge"

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _config = MutableStateFlow(BoostConfig())
    val config: StateFlow<BoostConfig> = _config.asStateFlow()

    private val _state = MutableStateFlow(BoostRuntimeState())
    val state: StateFlow<BoostRuntimeState> = _state.asStateFlow()

    @Volatile
    private var prefsLoaded = false

    fun ensureInitialized(context: Context) {
        val appCtx = context.applicationContext
        if (!prefsLoaded) {
            synchronized(this) {
                if (!prefsLoaded) {
                    val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val loaded = BoostConfig(
                        mode = BoostMode.STOCK, // 冷启动一律默认原厂模式，绝不静默自启覆盖
                        maxBatTempT10 = sp.getInt(KEY_MAX_BAT, 405),
                        maxBoardTempT10 = sp.getInt(KEY_MAX_BOARD, 435),
                        maxChargerTempT10 = sp.getInt(KEY_MAX_CHG, 520),
                        maxUsbTempT10 = sp.getInt(KEY_MAX_USB, 450),
                        maxSocPct = sp.getInt(KEY_MAX_SOC, 85),
                        fchgTargetMa = sp.getInt(KEY_FCHG_MA, 6500),
                        enable9vBuckUnlock = sp.getBoolean(KEY_EN_9V, true),
                        buck9vAicrMa = sp.getInt(KEY_BUCK_AICR, 1800),
                        buck9vIccMa = sp.getInt(KEY_BUCK_ICC, 3400),
                        sessionMaxMinutes = sp.getInt(KEY_SESSION_MIN, 90)
                    ).sanitize()
                    _config.value = loaded
                    prefsLoaded = true
                }
            }
        }
        if (!_state.value.capabilities.checked) {
            refreshCapabilities()
        }
    }

    fun refreshCapabilities() {
        appScope.launch {
            val caps = ChargeBoostWatchdog.probeCapabilities()
            _state.update { it.copy(capabilities = caps) }
        }
    }

    fun updateConfig(
        context: Context,
        notifyService: Boolean = true,
        transform: (BoostConfig) -> BoostConfig
    ) {
        val next = transform(_config.value).sanitize()
        _config.value = next
        _state.update { it.copy(configuredMode = next.mode) }
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putInt(KEY_MAX_BAT, next.maxBatTempT10)
            .putInt(KEY_MAX_BOARD, next.maxBoardTempT10)
            .putInt(KEY_MAX_CHG, next.maxChargerTempT10)
            .putInt(KEY_MAX_USB, next.maxUsbTempT10)
            .putInt(KEY_MAX_SOC, next.maxSocPct)
            .putInt(KEY_FCHG_MA, next.fchgTargetMa)
            .putBoolean(KEY_EN_9V, next.enable9vBuckUnlock)
            .putInt(KEY_BUCK_AICR, next.buck9vAicrMa)
            .putInt(KEY_BUCK_ICC, next.buck9vIccMa)
            .putInt(KEY_SESSION_MIN, next.sessionMaxMinutes)
            .apply()

        if (notifyService && _state.value.serviceRunning) {
            val intent = Intent(context.applicationContext, ChargeBoostService::class.java).apply {
                action = ChargeBoostService.ACTION_CONFIG_UPDATED
            }
            runCatching { context.applicationContext.startService(intent) }
        }
    }

    internal fun setModeFromService(mode: BoostMode) {
        _config.update { it.copy(mode = mode).sanitize() }
        _state.update { it.copy(configuredMode = mode) }
    }

    /**
     * 切换充电控温档位：
     * - 选非原厂档时，自动启动看门守护（无需悬浮窗权限，不强制弹桌面球）。
     * - 选原厂档时，若未开启桌面悬浮球，直接归零并彻底退出后台守护（0 后台残留）；
     *   若开启了桌面悬浮球，则归零保持原厂态并继续在悬浮球显示实时功率与温度。
     */
    fun selectMode(context: Context, mode: BoostMode): Boolean {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)
        if (mode == BoostMode.STOCK) {
            if (_state.value.overlayVisible) {
                restoreToStock(appCtx)
            } else {
                stopGuardAndRestore(appCtx)
            }
            return true
        }
        if (!_state.value.serviceRunning) {
            return startGuard(appCtx, initialMode = mode, showOverlay = false)
        }
        updateConfig(appCtx) { it.copy(mode = mode) }
        return true
    }

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    /**
     * 启动看门守护服务。
     * @param showOverlay 是否同时弹出跨应用桌面悬浮球；默认 false（仅在应用内 Material You 悬浮菜单控制，不索要悬浮窗权限）。
     */
    fun startGuard(
        context: Context,
        initialMode: BoostMode? = null,
        showOverlay: Boolean = false
    ): Boolean {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)
        if (showOverlay && !canDrawOverlays(appCtx)) return false
        if (initialMode != null) {
            _config.value = _config.value.copy(mode = initialMode).sanitize()
            _state.update { it.copy(configuredMode = _config.value.mode) }
        }
        val intent = Intent(appCtx, ChargeBoostService::class.java).apply {
            action = ChargeBoostService.ACTION_START
            putExtra(ChargeBoostService.EXTRA_SHOW_OVERLAY, showOverlay)
        }
        return runCatching {
            appCtx.startForegroundService(intent)
            true
        }.getOrElse { err ->
            _state.update { it.copy(lastError = "无法启动看门守护服务：${err.message}") }
            false
        }
    }

    /**
     * 独立开关「跨应用桌面悬浮球」：
     * - 打开：需已授予悬浮窗权限；若守护未跑则以当前档位（默认原厂）拉起并挂载悬浮球。
     * - 关闭：立即撤下桌面悬浮球；若当前为原厂模式则一并退出后台，若正在提速则保留后台看门。
     */
    fun setDesktopFloatingBall(context: Context, enabled: Boolean): Boolean {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)
        if (enabled) {
            if (!canDrawOverlays(appCtx)) return false
            if (_state.value.serviceRunning) {
                val intent = Intent(appCtx, ChargeBoostService::class.java).apply {
                    action = ChargeBoostService.ACTION_SHOW_OVERLAY
                }
                return runCatching { appCtx.startService(intent) != null }.getOrDefault(false)
            }
            return startGuard(appCtx, initialMode = _config.value.mode, showOverlay = true)
        } else {
            if (!_state.value.serviceRunning) {
                _state.update { it.copy(overlayVisible = false) }
                return true
            }
            val intent = Intent(appCtx, ChargeBoostService::class.java).apply {
                action = ChargeBoostService.ACTION_HIDE_OVERLAY
            }
            return runCatching { appCtx.startService(intent) != null }.getOrDefault(false)
        }
    }

    fun restoreToStock(context: Context) {
        val appCtx = context.applicationContext
        _config.update { it.copy(mode = BoostMode.STOCK) }
        _state.update { it.copy(configuredMode = BoostMode.STOCK) }
        if (_state.value.serviceRunning) {
            val intent = Intent(appCtx, ChargeBoostService::class.java).apply {
                action = ChargeBoostService.ACTION_RESTORE_STOCK
            }
            val delivered = runCatching { appCtx.startService(intent) != null }.getOrDefault(false)
            if (delivered) return
        }
        appScope.launch {
            val ok = ChargeBoostWatchdog.emergencyRestoreOnce()
            _state.update {
                it.copy(
                    activeAction = ActiveOverrideAction.NONE,
                    appliedDetail = if (ok) "已恢复原厂" else "恢复命令失败",
                    statusReason = if (ok) "所有覆盖节点已归零" else "请检查 Root 权限"
                )
            }
        }
    }

    fun stopGuardAndRestore(context: Context) {
        val appCtx = context.applicationContext
        _config.update { it.copy(mode = BoostMode.STOCK) }
        _state.update { it.copy(configuredMode = BoostMode.STOCK) }
        if (_state.value.serviceRunning) {
            val intent = Intent(appCtx, ChargeBoostService::class.java).apply {
                action = ChargeBoostService.ACTION_STOP_ALL
            }
            val delivered = runCatching { appCtx.startService(intent) != null }.getOrDefault(false)
            if (delivered) return
        }
        appScope.launch {
            val ok = ChargeBoostWatchdog.emergencyRestoreOnce()
            _state.update {
                it.copy(
                    serviceRunning = false,
                    overlayVisible = false,
                    watchdogAlive = false,
                    activeAction = ActiveOverrideAction.NONE,
                    appliedDetail = if (ok) "原厂运行" else "恢复命令失败",
                    statusReason = if (ok) "已恢复原厂并关闭守护" else "请检查 Root 权限"
                )
            }
        }
    }

    fun loadPillPosition(context: Context): Pair<Float, Boolean> {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val yRatio = sp.getFloat(KEY_PILL_Y_RATIO, 0.36f).coerceIn(0.08f, 0.85f)
        val rightEdge = sp.getBoolean(KEY_PILL_RIGHT, true)
        return yRatio to rightEdge
    }

    fun savePillPosition(context: Context, yRatio: Float, rightEdge: Boolean) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putFloat(KEY_PILL_Y_RATIO, yRatio.coerceIn(0.08f, 0.85f))
            .putBoolean(KEY_PILL_RIGHT, rightEdge)
            .apply()
    }

    internal fun updateRuntimeState(transform: (BoostRuntimeState) -> BoostRuntimeState) {
        _state.update(transform)
    }
}
