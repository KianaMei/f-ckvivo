package dev.ganvivo.powerinsight.boost

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import dev.ganvivo.powerinsight.MainActivity
import dev.ganvivo.powerinsight.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 亮屏充电提速前台守护服务（零系统 Hook，纯 Root 本地看门）。
 *
 * 负责：
 * 1. 维护常驻通知（含「立即恢复原厂」和「停止并关闭」两个快捷按钮）。
 * 2. 托管可拖拽悬浮按钮（FloatingChargeOverlay），屏幕折叠/展开自动重算边缘。
 * 3. 每 1.2s 向常驻 Root Watchdog 发送 TICK 心跳；一旦息屏、拔线、关机或服务销毁，
 *    立即发送 RESTORE / STOP 并在销毁时做兜底归零。
 */
class ChargeBoostService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val watchdogRef = AtomicReference<ChargeBoostWatchdog?>(null)
    private val stopping = AtomicBoolean(false)
    private var overlay: FloatingChargeOverlay? = null
    private var tickJob: Job? = null

    @Volatile
    private var screenInteractive: Boolean = true
    @Volatile
    private var boostSessionStartElapsedMs: Long = 0L
    @Volatile
    private var lastBoostMode: BoostMode = BoostMode.STOCK
    @Volatile
    private var seenChargingInBoostSession: Boolean = false
    @Volatile
    private var unpluggedSinceElapsedMs: Long = 0L
    private var lastNotifyUpdateMs: Long = 0L

    private val sysReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    serviceScope.launch(Dispatchers.IO) {
                        watchdogRef.get()?.sendHold()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    triggerImmediateTick()
                }
                Intent.ACTION_POWER_DISCONNECTED,
                Intent.ACTION_SHUTDOWN -> {
                    serviceScope.launch(Dispatchers.IO) {
                        watchdogRef.get()?.sendHold()
                    }
                }
            }
        }
    }
    private var receiverRegistered = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ChargeBoostController.ensureInitialized(this)
        val pm = getSystemService(PowerManager::class.java)
        screenInteractive = pm?.isInteractive ?: true

        createNotificationChannel()
        val notification = buildNotification(ChargeBoostController.state.value)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_SHUTDOWN)
        }
        registerReceiver(sysReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true

        ChargeBoostController.updateRuntimeState {
            it.copy(
                serviceRunning = true,
                configuredMode = ChargeBoostController.config.value.mode,
                statusReason = "正在连接 Root 守护进程…",
                lastError = null
            )
        }

        startWatchdogLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val wantOverlay = intent.getBooleanExtra(EXTRA_SHOW_OVERLAY, false)
                if (wantOverlay) {
                    showOverlayIfPermitted()
                }
                resetSessionClockIfNeeded(ChargeBoostController.config.value.mode)
                triggerImmediateTick()
            }
            ACTION_SHOW_OVERLAY -> {
                showOverlayIfPermitted()
                triggerImmediateTick()
            }
            ACTION_HIDE_OVERLAY -> {
                hideOverlayOnly()
                if (ChargeBoostController.config.value.mode == BoostMode.STOCK) {
                    shutdownSafelyAndStopSelf()
                    return START_NOT_STICKY
                }
            }
            ACTION_CONFIG_UPDATED -> {
                val mode = ChargeBoostController.config.value.mode
                resetSessionClockIfNeeded(mode)
                triggerImmediateTick()
            }
            ACTION_RESTORE_STOCK -> {
                ChargeBoostController.setModeFromService(BoostMode.STOCK)
                boostSessionStartElapsedMs = 0L
                lastBoostMode = BoostMode.STOCK
                seenChargingInBoostSession = false
                unpluggedSinceElapsedMs = 0L
                if (overlay == null) {
                    Toast.makeText(this, "已恢复原厂并关闭后台守护", Toast.LENGTH_SHORT).show()
                    shutdownSafelyAndStopSelf()
                    return START_NOT_STICKY
                }
                serviceScope.launch(Dispatchers.IO) {
                    val sent = watchdogRef.get()?.sendRestore() == true
                    if (!sent) ChargeBoostWatchdog.emergencyRestoreOnce()
                }
                Toast.makeText(this, "已恢复原厂充电策略", Toast.LENGTH_SHORT).show()
            }
            ACTION_STOP_ALL -> {
                shutdownSafelyAndStopSelf()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onDisplayConfigChanged()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 用户划掉 App 卡片时，为了安全绝不留后台隐蔽覆盖：立刻恢复原厂并关闭悬浮球与服务
        shutdownSafelyAndStopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        tickJob?.cancel()
        tickJob = null
        if (receiverRegistered) {
            runCatching { unregisterReceiver(sysReceiver) }
            receiverRegistered = false
        }
        overlay?.dismiss()
        overlay = null

        val wd = watchdogRef.getAndSet(null)
        // 同步等待 Root 看门狗完成 restore_all，彻底杜绝退出残留覆盖
        wd?.stop(waitRestore = true)

        ChargeBoostController.setModeFromService(BoostMode.STOCK)
        ChargeBoostController.updateRuntimeState {
            it.copy(
                serviceRunning = false,
                overlayVisible = false,
                watchdogAlive = false,
                configuredMode = BoostMode.STOCK,
                activeAction = ActiveOverrideAction.NONE,
                appliedDetail = "原厂运行",
                statusReason = "悬浮守护已关闭（已恢复原厂）",
                sessionRemainingSec = 0
            )
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun shutdownSafelyAndStopSelf() {
        if (!stopping.compareAndSet(false, true)) return
        tickJob?.cancel()
        ChargeBoostController.setModeFromService(BoostMode.STOCK)
        serviceScope.launch {
            withContext(Dispatchers.IO) {
                val wd = watchdogRef.getAndSet(null)
                if (wd != null) {
                    wd.stop(waitRestore = true)
                } else {
                    ChargeBoostWatchdog.emergencyRestoreOnce()
                }
            }
            overlay?.dismiss()
            overlay = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun showOverlayIfPermitted() {
        if (!Settings.canDrawOverlays(this)) {
            ChargeBoostController.updateRuntimeState {
                it.copy(overlayVisible = false, lastError = "未授予悬浮窗权限，请先在应用内开启")
            }
            return
        }
        if (overlay == null) {
            overlay = FloatingChargeOverlay(
                context = this,
                onSelectMode = { mode ->
                    ChargeBoostController.setModeFromService(mode)
                    resetSessionClockIfNeeded(mode)
                    overlay?.render(ChargeBoostController.state.value)
                    triggerImmediateTick()
                },
                onEmergencyRestore = {
                    ChargeBoostController.setModeFromService(BoostMode.STOCK)
                    boostSessionStartElapsedMs = 0L
                    lastBoostMode = BoostMode.STOCK
                    seenChargingInBoostSession = false
                    unpluggedSinceElapsedMs = 0L
                    serviceScope.launch(Dispatchers.IO) {
                        val sent = watchdogRef.get()?.sendRestore() == true
                        if (!sent) ChargeBoostWatchdog.emergencyRestoreOnce()
                    }
                    Toast.makeText(this, "已一键恢复原厂充电策略", Toast.LENGTH_SHORT).show()
                },
                onStopAndClose = {
                    Toast.makeText(this, "已恢复原厂并关闭悬浮按钮", Toast.LENGTH_SHORT).show()
                    shutdownSafelyAndStopSelf()
                },
                onOpenApp = {
                    val launch = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(MainActivity.EXTRA_OPEN_TAB, 2)
                    }
                    runCatching { startActivity(launch) }
                }
            )
        }
        val shown = overlay?.show() == true
        ChargeBoostController.updateRuntimeState { it.copy(overlayVisible = shown) }
    }

    private fun hideOverlayOnly() {
        overlay?.dismiss()
        overlay = null
        ChargeBoostController.updateRuntimeState { it.copy(overlayVisible = false) }
    }

    private fun resetSessionClockIfNeeded(mode: BoostMode) {
        if (mode == BoostMode.STOCK) {
            boostSessionStartElapsedMs = 0L
            seenChargingInBoostSession = false
            unpluggedSinceElapsedMs = 0L
        } else if (lastBoostMode == BoostMode.STOCK || boostSessionStartElapsedMs == 0L) {
            boostSessionStartElapsedMs = SystemClock.elapsedRealtime()
            seenChargingInBoostSession = false
            unpluggedSinceElapsedMs = 0L
        }
        lastBoostMode = mode
    }

    private fun computeSessionRemainingSec(cfg: BoostConfig): Int {
        if (cfg.mode == BoostMode.STOCK) return 0
        if (boostSessionStartElapsedMs == 0L) {
            boostSessionStartElapsedMs = SystemClock.elapsedRealtime()
        }
        val maxSec = cfg.sessionMaxMinutes * 60
        val elapsedSec = ((SystemClock.elapsedRealtime() - boostSessionStartElapsedMs) / 1000L).toInt()
        return (maxSec - elapsedSec).coerceAtLeast(0)
    }

    private fun startWatchdogLoop() {
        tickJob?.cancel()
        tickJob = serviceScope.launch(Dispatchers.IO) {
            val wd = ChargeBoostWatchdog(
                onStateLine = { kv -> handleWatchdogState(kv) },
                onStopped = { err ->
                    ChargeBoostController.updateRuntimeState {
                        it.copy(
                            watchdogAlive = false,
                            activeAction = ActiveOverrideAction.NONE,
                            appliedDetail = "原厂运行",
                            statusReason = if (err != null) "守护中断已还原原厂" else "守护已退出",
                            lastError = err
                        )
                    }
                }
            )
            watchdogRef.getAndSet(wd)?.stop(waitRestore = true)
            val started = wd.start()
            ChargeBoostController.updateRuntimeState {
                it.copy(
                    watchdogAlive = started,
                    lastError = if (started) null else "Root 守护启动失败，请确认已授予 su 权限"
                )
            }
            if (!started) return@launch

            while (isActive && !stopping.get()) {
                val cfg = ChargeBoostController.config.value.sanitize()
                val pm = getSystemService(PowerManager::class.java)
                val isInteractive = pm?.isInteractive ?: screenInteractive
                screenInteractive = isInteractive
                val remSec = computeSessionRemainingSec(cfg)
                if (cfg.mode != BoostMode.STOCK && remSec <= 0) {
                    // 超时自动将模式切回原厂并触发还原
                    ChargeBoostController.setModeFromService(BoostMode.STOCK)
                    boostSessionStartElapsedMs = 0L
                    lastBoostMode = BoostMode.STOCK
                    seenChargingInBoostSession = false
                    wd.sendRestore()
                } else {
                    val ok = wd.sendTick(cfg, isInteractive, remSec)
                    if (!ok) {
                        // 看门狗意外断连时立即退回 STOCK 并尝试紧急兜底归零
                        ChargeBoostController.setModeFromService(BoostMode.STOCK)
                        ChargeBoostWatchdog.emergencyRestoreOnce()
                        ChargeBoostController.updateRuntimeState {
                            it.copy(
                                watchdogAlive = false,
                                activeAction = ActiveOverrideAction.NONE,
                                appliedDetail = "断连已归零",
                                statusReason = "Root 通道断开，已安全恢复原厂",
                                lastError = "Root 通道断开，可重新启动悬浮守护"
                            )
                        }
                        break
                    }
                }
                delay(TICK_INTERVAL_MS)
            }
        }
    }

    private fun triggerImmediateTick() {
        serviceScope.launch(Dispatchers.IO) {
            val wd = watchdogRef.get() ?: return@launch
            if (!wd.isAlive()) return@launch
            val cfg = ChargeBoostController.config.value.sanitize()
            val pm = getSystemService(PowerManager::class.java)
            val isInteractive = pm?.isInteractive ?: screenInteractive
            screenInteractive = isInteractive
            val remSec = computeSessionRemainingSec(cfg)
            wd.sendTick(cfg, isInteractive, remSec)
        }
    }

    private fun handleWatchdogState(kv: Map<String, String>) {
        val cfg = ChargeBoostController.config.value.sanitize()
        val action = ActiveOverrideAction.fromWireId(kv["act"])
        val detail = kv["detail"].orEmpty().ifBlank { action.label }
        val reason = kv["reason"].orEmpty()
        val isChg = kv["chg"] == "1"
        val isFchg = kv["fchg"] == "1"
        val isWls = kv["wls"] == "1"
        val soc = kv["soc"]?.toIntOrNull()?.takeIf { it in 0..100 }
        val vbus = kv["vbus"]?.toIntOrNull()?.takeIf { it > 0 }
        val ibus = kv["ibus"]?.toIntOrNull()?.takeIf { it >= 0 }
        val ibat = kv["ibat"]?.toIntOrNull()
        val vbat = kv["vbat"]?.toIntOrNull()?.takeIf { it > 0 }
        val tbat = kv["tbat"]?.toIntOrNull()?.takeIf { it > -400 && it < 1200 }?.let { it / 10.0 }
        val rboard = kv["rboard"]?.toIntOrNull()?.takeIf { it > -400 && it < 1200 }?.let { it / 10.0 }
        val repboard = kv["repboard"]?.toIntOrNull()?.takeIf { it > -400 && it < 1200 }?.let { it / 10.0 }
        val chgt = kv["chgt"]?.toIntOrNull()?.takeIf { it > -400 && it < 1300 }?.let { it / 10.0 }
        val usbt = kv["usbt"]?.toIntOrNull()?.takeIf { it > -400 && it < 1200 }?.let { it / 10.0 }
        val norm = kv["norm"]?.toIntOrNull()?.takeIf { it >= 0 }
        val intel = kv["intel"]?.toIntOrNull()?.takeIf { it >= 0 }
        val sibat = kv["sibat"]?.toIntOrNull()?.takeIf { it >= 0 }
        val sdchg = kv["sdchg"]?.toIntOrNull()?.takeIf { it >= 0 }
        val edchg = kv["edchg"]?.toIntOrNull()?.takeIf { it >= 0 }
        val efcc = kv["efcc"]?.toIntOrNull()?.takeIf { it >= 0 }
        val eicl = kv["eicl"]?.toIntOrNull()?.takeIf { it >= 0 }
        val voter = kv["voter"].orEmpty()
        val cool = kv["cool"] == "1"
        val droop = kv["droop"] == "1"
        val remSec = computeSessionRemainingSec(cfg)

        // 若已在本轮提速中充过电、随后持续拔线超过 5 秒，自动切回原厂；若未开桌面悬浮球则顺手自动退出后台（0 后台残留）
        val elapsedNow = SystemClock.elapsedRealtime()
        var effectiveMode = cfg.mode
        var finalReason = reason
        var autoStopNoOverlay = false
        if (cfg.mode != BoostMode.STOCK) {
            if (isChg) {
                seenChargingInBoostSession = true
                unpluggedSinceElapsedMs = 0L
            } else if (seenChargingInBoostSession) {
                if (unpluggedSinceElapsedMs == 0L) {
                    unpluggedSinceElapsedMs = elapsedNow
                } else if (elapsedNow - unpluggedSinceElapsedMs >= 5000L) {
                    ChargeBoostController.setModeFromService(BoostMode.STOCK)
                    effectiveMode = BoostMode.STOCK
                    boostSessionStartElapsedMs = 0L
                    lastBoostMode = BoostMode.STOCK
                    seenChargingInBoostSession = false
                    unpluggedSinceElapsedMs = 0L
                    finalReason = "已拔线，自动切回原厂模式"
                    if (overlay == null) {
                        autoStopNoOverlay = true
                    }
                }
            } else {
                // 尚未插电，保持倒计时满额等待用户插线
                boostSessionStartElapsedMs = elapsedNow
            }
        } else {
            seenChargingInBoostSession = false
            unpluggedSinceElapsedMs = 0L
        }

        val now = System.currentTimeMillis()
        ChargeBoostController.updateRuntimeState { prev ->
            prev.copy(
                watchdogAlive = true,
                configuredMode = effectiveMode,
                activeAction = action,
                appliedDetail = detail,
                statusReason = finalReason,
                isCharging = isChg,
                isScreenOn = screenInteractive,
                isWireless = isWls,
                isFlashCharge = isFchg,
                socPct = soc,
                vbusMv = vbus,
                ibusMa = ibus,
                ibatMa = ibat,
                vbatMv = vbat,
                tbatC = tbat,
                realBoardTempC = rboard,
                reportedBoardTempC = repboard,
                chargerTempC = chgt,
                usbConnTempC = usbt,
                normalChgLimitMa = norm,
                intellChgLimitMa = intel,
                safeIbatCapMa = sibat,
                safeDchgCapMa = sdchg,
                effectiveDchgMa = edchg,
                effectiveFccMa = efcc,
                effectiveIclMa = eicl,
                limitingVoter = voter,
                cooldownActive = cool,
                buckDroopLocked = droop,
                sessionRemainingSec = remSec,
                lastUpdatedMs = now,
                lastError = null
            )
        }

        val snapshot = ChargeBoostController.state.value
        serviceScope.launch(Dispatchers.Main.immediate) {
            if (autoStopNoOverlay) {
                shutdownSafelyAndStopSelf()
                return@launch
            }
            overlay?.render(snapshot)
            if (now - lastNotifyUpdateMs >= 2500L) {
                lastNotifyUpdateMs = now
                val nm = getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIFICATION_ID, buildNotification(snapshot))
            }
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "亮屏充电控温守护",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示实时充电功率、温度并提供一键恢复原厂按钮"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(st: BoostRuntimeState): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_OPEN_TAB, 2)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val restoreIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ChargeBoostService::class.java).apply { action = ACTION_RESTORE_STOCK },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, ChargeBoostService::class.java).apply { action = ACTION_STOP_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val powerTxt = st.batteryPowerW?.let { String.format(Locale.US, "实充%.1fW", it) }
            ?: st.inputPowerW?.let { String.format(Locale.US, "输入%.1fW", it) }
            ?: "--W"
        val inTxt = if (st.batteryPowerW != null && st.inputPowerW != null) {
            String.format(Locale.US, " (输入%.1fW)", st.inputPowerW)
        } else ""
        val batTxt = st.tbatC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--℃"
        val boardTxt = st.realBoardTempC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--℃"
        val title = "${st.appliedDetail} · $powerTxt$inTxt"
        val content = "电池 $batTxt · 主板 $boardTxt · ${st.statusReason}"

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "恢复原厂", restoreIntent).build())
            .addAction(Notification.Action.Builder(null, "停止并关闭", stopIntent).build())
            .build()
    }

    companion object {
        const val ACTION_START = "dev.ganvivo.powerinsight.boost.START"
        const val ACTION_SHOW_OVERLAY = "dev.ganvivo.powerinsight.boost.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "dev.ganvivo.powerinsight.boost.HIDE_OVERLAY"
        const val ACTION_CONFIG_UPDATED = "dev.ganvivo.powerinsight.boost.CONFIG_UPDATED"
        const val ACTION_RESTORE_STOCK = "dev.ganvivo.powerinsight.boost.RESTORE_STOCK"
        const val ACTION_STOP_ALL = "dev.ganvivo.powerinsight.boost.STOP_ALL"
        const val EXTRA_SHOW_OVERLAY = "extra_show_overlay"

        private const val CHANNEL_ID = "charge_boost_guard"
        private const val NOTIFICATION_ID = 2101
        private const val TICK_INTERVAL_MS = 1200L
    }
}
