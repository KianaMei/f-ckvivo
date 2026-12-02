package dev.ganvivo.bgguard

import android.app.Activity
import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

val SYSTEM_VIP_INFO: Map<String, String> = linkedMapOf(
    "com.tencent.mm" to "微信 · 系统硬编码免强停 + 锁卡第一顺位",
    "com.tencent.mobileqq" to "QQ · 系统锁卡第二顺位优先保活",
    "com.tencent.tmgp.sgame" to "王者荣耀 · 游戏专项后台保活特权",
    "com.ss.android.ugc.aweme" to "抖音 · 系统高频活跃应用优待",
    "com.ss.android.ugc.aweme.lite" to "抖音极速版 · 系统高频活跃优待",
    "com.smile.gifmaker" to "快手 · 系统高频活跃优待",
    "com.kuaishou.nebula" to "快手极速版 · 系统高频活跃优待",
    "com.xunmeng.pinduoduo" to "拼多多 · 系统保活白名单",
    "com.mi.health" to "小米运动健康 · 穿戴设备常驻特权"
)

@Immutable
data class InstalledAppItem(
    val pkg: String,
    val label: String,
    val isSystem: Boolean,
    val icon: ImageBitmap?
)

@Immutable
data class KillLogItem(
    val id: String,
    val timeMs: Long,
    val seq: Int,
    val verdict: String,
    val pkg: String,
    val tier: Int,
    val memAvailMb: Int,
    val actionType: String,
    val reason: String
) {
    val isBlocked: Boolean
        get() = verdict == EventRingBuffer.VERDICT_BLOCKED_IRON ||
            verdict == EventRingBuffer.VERDICT_BLOCKED_STD ||
            verdict == EventRingBuffer.VERDICT_BLOCKED_FREEZE
}

@Immutable
data class ConfigSnapshot(
    val masterEnabled: Boolean = true,
    val syncHighPowerEnabled: Boolean = true,
    val syncLockedAppsEnabled: Boolean = true,
    val oomAdjProtectEnabled: Boolean = true,
    val protectFreezeForIron: Boolean = true,
    val autoYieldOnGame: Boolean = true,
    val memValveMb: Int = 1536,
    val criticalMemMb: Int = 650,
    val ironPackages: Set<String> = emptySet(),
    val standardManualPackages: Set<String> = emptySet(),
    val excludedPackages: Set<String> = emptySet()
) {
    fun effectiveTier(pkg: String, sysHighPower: Set<String>, sysLocked: Set<String>): Int {
        if (pkg.isEmpty()) return GuardConfig.TIER_NONE
        if (excludedPackages.contains(pkg)) return GuardConfig.TIER_NONE
        if (ironPackages.contains(pkg)) return GuardConfig.TIER_IRON
        if (standardManualPackages.contains(pkg)) return GuardConfig.TIER_STANDARD
        if (syncHighPowerEnabled && sysHighPower.contains(pkg)) return GuardConfig.TIER_STANDARD
        if (syncLockedAppsEnabled && sysLocked.contains(pkg)) return GuardConfig.TIER_STANDARD
        return GuardConfig.TIER_NONE
    }

    fun isAutoSynced(pkg: String, sysHighPower: Set<String>, sysLocked: Set<String>): Boolean {
        return (syncHighPowerEnabled && sysHighPower.contains(pkg)) ||
            (syncLockedAppsEnabled && sysLocked.contains(pkg))
    }

    fun toGuardConfig(): GuardConfig = GuardConfig().apply {
        masterEnabled = this@ConfigSnapshot.masterEnabled
        syncHighPowerEnabled = this@ConfigSnapshot.syncHighPowerEnabled
        syncLockedAppsEnabled = this@ConfigSnapshot.syncLockedAppsEnabled
        oomAdjProtectEnabled = this@ConfigSnapshot.oomAdjProtectEnabled
        protectFreezeForIron = this@ConfigSnapshot.protectFreezeForIron
        autoYieldOnGame = this@ConfigSnapshot.autoYieldOnGame
        memValveMb = this@ConfigSnapshot.memValveMb
        criticalMemMb = this@ConfigSnapshot.criticalMemMb
        ironPackages.addAll(this@ConfigSnapshot.ironPackages)
        standardManualPackages.addAll(this@ConfigSnapshot.standardManualPackages)
        excludedPackages.addAll(this@ConfigSnapshot.excludedPackages)
    }

    companion object {
        fun fromGuardConfig(c: GuardConfig): ConfigSnapshot = ConfigSnapshot(
            masterEnabled = c.masterEnabled,
            syncHighPowerEnabled = c.syncHighPowerEnabled,
            syncLockedAppsEnabled = c.syncLockedAppsEnabled,
            oomAdjProtectEnabled = c.oomAdjProtectEnabled,
            protectFreezeForIron = c.protectFreezeForIron,
            autoYieldOnGame = c.autoYieldOnGame,
            memValveMb = c.memValveMb,
            criticalMemMb = c.criticalMemMb,
            ironPackages = c.ironPackages.toSet(),
            standardManualPackages = c.standardManualPackages.toSet(),
            excludedPackages = c.excludedPackages.toSet()
        )
    }
}

enum class RmsStatus {
    WAITING, MAIN_ONLY, OLD_VERSION, CONFIG_PENDING, LOCAL_SAVE_FAILED, HOOK_MISSING, CONFIRMED;

    companion object {
        internal fun fromReply(mainPid: Int, rms: RmsReceipt?, desired: ConfigSnapshot?) = when {
            rms == null || rms.pid <= 0 -> if (mainPid > 0) MAIN_ONLY else WAITING
            rms.version != BuildConfig.VERSION_NAME -> OLD_VERSION
            rms.config == null -> CONFIG_PENDING
            !rms.persisted || (desired != null && desired != rms.config) -> CONFIG_PENDING
            !rms.forceStopReady -> HOOK_MISSING
            else -> CONFIRMED
        }
    }
}

internal data class RmsReceipt(
    val pid: Int, val version: String?, val config: ConfigSnapshot?,
    val persisted: Boolean, val forceStopReady: Boolean
)

@Immutable
data class BgGuardUiState(
    val config: ConfigSnapshot = ConfigSnapshot(),
    val rmsStatus: RmsStatus = RmsStatus.WAITING,
    val isRefreshing: Boolean = false,
    val spsPid: Int = 0,
    val mainVersionMatches: Boolean = false,
    val hookCount: Int = 0,
    val oomCount: Int = 0,
    val skipperCount: Int = 0,
    val memAvailMb: Int = 0,
    val memTotalMb: Int = 0,
    val valveState: Int = GuardPolicyEngine.VALVE_NORMAL,
    val releaseRemSec: Long = 0L,
    val activeGame: String = "",
    val liveBlockedTotal: Int = 0,
    val sysHighPower: Set<String> = emptySet(),
    val sysLocked: Set<String> = emptySet(),
    val runningMemMb: Map<String, Int> = emptyMap(),
    val installedApps: List<InstalledAppItem> = emptyList(),
    val appsLoaded: Boolean = false,
    val logs: List<KillLogItem> = emptyList(),
    val lastSyncedLabel: String = ""
) {
    val serviceAlive: Boolean get() = spsPid > 0
}

class BgGuardController(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val PREF_NAME = "bg_guard_prefs"
        private const val KEY_CFG_JSON = "cfg_json"
        private const val KEY_HAS_LOCAL_CFG = "has_local_cfg"
        private const val KEY_LOGS_JSON = "logs_json"
        private const val MAX_LOCAL_LOGS = 200
        private var lastConfigSequence = 0L
        private val configWriter = Executors.newSingleThreadExecutor()

        @Synchronized private fun nextConfigSequence(): Long {
            lastConfigSequence = maxOf(lastConfigSequence + 1, SystemClock.elapsedRealtimeNanos())
            return lastConfigSequence
        }
    }

    private val appCtx = context.applicationContext
    private val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(BgGuardUiState())
    val state: StateFlow<BgGuardUiState> = _state.asStateFlow()

    private var queryGen = 0
    private var editGeneration = 0
    private var pendingEdit: ConfigSnapshot? = null

    init {
        loadLocalState()
        loadInstalledAppsAsync()
    }

    private fun localConfig() = GuardConfig.parse(prefs.getString(KEY_CFG_JSON, null))?.let(ConfigSnapshot::fromGuardConfig)

    private fun loadLocalState() {
        val loadedCfg = localConfig() ?: runCatching {
            GuardConfig.parse(Settings.Global.getString(appCtx.contentResolver, GuardConfig.SETTINGS_GLOBAL_KEY))
        }.getOrNull()?.let(ConfigSnapshot::fromGuardConfig) ?: ConfigSnapshot()

        val logs = mutableListOf<KillLogItem>()
        val rawLogs = prefs.getString(KEY_LOGS_JSON, "").orEmpty()
        if (rawLogs.isNotBlank()) {
            runCatching {
                val arr = JSONArray(rawLogs)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val t = o.optLong("t", 0L)
                    val s = o.optInt("s", i)
                    val p = o.optString("p", "")
                    logs.add(
                        KillLogItem(
                            id = o.optString("id", "$t#$s#$p"),
                            timeMs = t,
                            seq = s,
                            verdict = o.optString("v", ""),
                            pkg = p,
                            tier = o.optInt("r", 0),
                            memAvailMb = o.optInt("m", 0),
                            actionType = o.optString("a", ""),
                            reason = o.optString("d", "")
                        )
                    )
                }
            }
        }

        _state.update { it.copy(config = loadedCfg, logs = logs) }
    }

    private fun loadInstalledAppsAsync() {
        scope.launch(Dispatchers.IO) {
            val pm = appCtx.packageManager
            val all = runCatching { pm.getInstalledApplications(0) }.getOrNull().orEmpty()
            val list = ArrayList<InstalledAppItem>(all.size)
            for (ai in all) {
                val pkg = ai.packageName ?: continue
                if (pkg == appCtx.packageName || pkg == LibXposedEntry.TARGET_PKG) continue
                val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val isUpdatedSys = (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                val hasLauncher = pm.getLaunchIntentForPackage(pkg) != null
                if (isSys && !isUpdatedSys && !hasLauncher && !SYSTEM_VIP_INFO.containsKey(pkg)) {
                    continue
                }
                val label = runCatching { pm.getApplicationLabel(ai)?.toString()?.trim() }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() } ?: pkg
                val bmp = runCatching { drawableToImageBitmap(pm.getApplicationIcon(ai), 96) }.getOrNull()
                list.add(
                    InstalledAppItem(
                        pkg = pkg,
                        label = label,
                        isSystem = isSys && !isUpdatedSys,
                        icon = bmp
                    )
                )
            }
            list.sortBy { it.label.lowercase(Locale.ROOT) }
            _state.update { it.copy(installedApps = list, appsLoaded = true) }
        }
    }

    fun refresh(includeMem: Boolean = true) {
        if (_state.value.rmsStatus == RmsStatus.LOCAL_SAVE_FAILED) {
            pendingEdit?.let { persistAndPushConfig(it); return }
        }
        sendControl(ControlResponder.CMD_QUERY, includeMem = includeMem, attachConfig = false)
    }

    fun resyncSystemLists() {
        sendControl(ControlResponder.CMD_REFRESH_SYS, includeMem = true, attachConfig = false)
    }

    fun triggerTier1Release() {
        sendControl(ControlResponder.CMD_RELEASE_TIER1, includeMem = true, attachConfig = false)
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList(), liveBlockedTotal = 0) }
        saveLocalLogs(emptyList())
        sendControl(ControlResponder.CMD_CLEAR_LOGS, includeMem = false, attachConfig = false)
    }

    fun updateConfig(transform: (ConfigSnapshot) -> ConfigSnapshot) {
        val updated = transform(pendingEdit ?: localConfig() ?: _state.value.config)
        persistAndPushConfig(updated)
    }

    fun setPackageTier(pkg: String, targetTier: Int) {
        val cur = _state.value
        val config = pendingEdit ?: localConfig() ?: cur.config
        val gc = config.toGuardConfig()
        val inAuto = config.isAutoSynced(pkg, cur.sysHighPower, cur.sysLocked)
        gc.setPackageTier(pkg, targetTier, inAuto)
        val updated = ConfigSnapshot.fromGuardConfig(gc)
        persistAndPushConfig(updated)
    }

    private fun persistAndPushConfig(cfg: ConfigSnapshot) {
        val edit = ++editGeneration
        ++queryGen
        pendingEdit = cfg
        _state.update { it.copy(config = cfg, rmsStatus = RmsStatus.CONFIG_PENDING) }
        configWriter.execute {
            val previous = prefs.getString(KEY_CFG_JSON, null)
            val saved = runCatching {
                prefs.edit().putBoolean(KEY_HAS_LOCAL_CFG, true)
                    .putString(KEY_CFG_JSON, cfg.toGuardConfig().toJsonString()).commit()
            }.getOrDefault(false)
            // A failed SharedPreferences commit still changes the in-memory map.
            if (!saved) prefs.edit().putString(KEY_CFG_JSON, previous).putBoolean(KEY_HAS_LOCAL_CFG, previous != null).apply()
            mainHandler.post {
                if (edit != editGeneration) return@post
                if (saved) {
                    pendingEdit = null
                    sendControl(ControlResponder.CMD_SYNC_CONFIG, includeMem = false, attachConfig = true)
                } else {
                    _state.update { it.copy(rmsStatus = RmsStatus.LOCAL_SAVE_FAILED, isRefreshing = false) }
                }
            }
        }
    }

    private fun saveLocalLogs(logs: List<KillLogItem>) {
        runCatching {
            val arr = JSONArray()
            logs.take(MAX_LOCAL_LOGS).forEach { e ->
                arr.put(
                    JSONObject().apply {
                        put("id", e.id)
                        put("t", e.timeMs)
                        put("s", e.seq)
                        put("v", e.verdict)
                        put("p", e.pkg)
                        put("r", e.tier)
                        put("m", e.memAvailMb)
                        put("a", e.actionType)
                        put("d", e.reason)
                    }
                )
            }
            prefs.edit()
                .putString(KEY_LOGS_JSON, arr.toString())
                .apply()
        }
    }

    private fun sendControl(cmd: String, includeMem: Boolean, attachConfig: Boolean) {
        val gen = ++queryGen
        _state.update { it.copy(isRefreshing = true) }
        val intent = Intent(ControlResponder.ACTION_CONTROL).apply {
            setPackage(LibXposedEntry.TARGET_PKG)
            addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND)
            putExtra(ControlResponder.EXTRA_CMD, cmd)
            putExtra(ControlResponder.EXTRA_INCLUDE_MEM, includeMem)
            if (attachConfig) {
                val latest = localConfig() ?: _state.value.config
                putExtra(ControlResponder.EXTRA_CONFIG_JSON, latest.toGuardConfig().toJsonString())
                putExtra(ControlResponder.EXTRA_CONFIG_SEQUENCE, nextConfigSequence())
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, resultIntent: Intent?) {
                if (gen == queryGen) applyControlReply(getResultExtras(false), resultCode, cmd)
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
                appCtx.sendOrderedBroadcast(intent, null, options, receiver, mainHandler, Activity.RESULT_CANCELED, null, null)
            } else {
                appCtx.sendOrderedBroadcast(intent, null, receiver, mainHandler, Activity.RESULT_CANCELED, null, null)
            }
        } catch (_: RuntimeException) {
            applyControlReply(null, Activity.RESULT_CANCELED, cmd)
        }

        mainHandler.postDelayed({
            if (gen == queryGen && _state.value.isRefreshing) {
                applyControlReply(null, Activity.RESULT_CANCELED, cmd)
            }
        }, 5000L)
    }

    private fun applyControlReply(reply: Bundle?, resultCode: Int, cmd: String) {
        val main = reply?.getBundle(LibXposedEntry.TARGET_PKG)
        val b = reply?.getBundle(LibXposedEntry.RMS_PROCESS)?.takeIf { resultCode == Activity.RESULT_OK }
        val responding = listOfNotNull(main, b)
        if (responding.isNotEmpty()) {
            var logs = _state.value.logs
            for (part in responding) {
                val lines = part.getStringArrayList("events").orEmpty()
                if (lines.isNotEmpty()) logs = mergeLogs(logs, lines, part.getInt("pid"))
            }
            if (logs != _state.value.logs) saveLocalLogs(logs)
            val blocked = responding.sumOf { it.getIntArray("counters")?.firstOrNull() ?: 0 }
            _state.update { it.copy(logs = logs, liveBlockedTotal = blocked) }
        }
        if (pendingEdit != null) {
            _state.update { it.copy(isRefreshing = false) }
            return
        }
        val remoteConfig = GuardConfig.parse(b?.getString("config_json"))?.let(ConfigSnapshot::fromGuardConfig)
        val desired = localConfig()
        val rms = b?.let { RmsReceipt(it.getInt("pid"), it.getString("version"), remoteConfig,
            it.getBoolean("config_persisted"), it.getBoolean("force_stop_ready")) }
        val status = RmsStatus.fromReply(main?.getInt("pid") ?: 0, rms, desired)
        if (b == null || b.getInt("pid") <= 0 || status == RmsStatus.OLD_VERSION) {
            _state.update { it.copy(rmsStatus = status, spsPid = 0, isRefreshing = false) }
            return
        }
        val hp = b.getStringArrayList("sys_high_power")?.toSet() ?: emptySet()
        val locked = b.getStringArrayList("sys_locked")?.toSet() ?: emptySet()
        val memPkgs = b.getStringArrayList("mem_pkgs")
        val memMbs = b.getIntArray("mem_mbs")
        val newMemMap = if (memPkgs != null && memMbs != null) {
            val m = HashMap<String, Int>(memPkgs.size)
            val n = minOf(memPkgs.size, memMbs.size)
            for (i in 0 until n) m[memPkgs[i]] = memMbs[i]
            m
        } else {
            _state.value.runningMemMb
        }

        val syncTime = java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(java.util.Date())
        _state.update {
            it.copy(
                config = desired ?: remoteConfig ?: it.config,
                rmsStatus = status,
                isRefreshing = false,
                spsPid = b.getInt("pid", 0),
                mainVersionMatches = main?.getString("version") == BuildConfig.VERSION_NAME,
                hookCount = b.getInt("hook_count", 0),
                oomCount = b.getInt("oom_count", 0),
                skipperCount = b.getInt("skipper_count", 0),
                memAvailMb = b.getInt("mem_avail_mb", 0),
                memTotalMb = b.getInt("mem_total_mb", 0),
                valveState = b.getInt("valve_state", GuardPolicyEngine.VALVE_NORMAL),
                releaseRemSec = b.getLong("release_rem_sec", 0L),
                activeGame = b.getString("active_game", "").orEmpty(),
                sysHighPower = hp,
                sysLocked = locked,
                runningMemMb = newMemMap,
                lastSyncedLabel = syncTime
            )
        }

        if (status == RmsStatus.CONFIG_PENDING && (desired != null || remoteConfig != null) &&
            cmd != ControlResponder.CMD_SYNC_CONFIG) {
            sendControl(ControlResponder.CMD_SYNC_CONFIG, includeMem = false, attachConfig = true)
        }
    }

    private fun mergeLogs(existing: List<KillLogItem>, rawLines: List<String>, pid: Int): List<KillLogItem> {
        val byId = LinkedHashMap<String, KillLogItem>(existing.size + rawLines.size)
        existing.forEach { byId[it.id] = it }
        for (line in rawLines) {
            val p = line.split("|", limit = 8)
            if (p.size < 8) continue
            val t = p[0].toLongOrNull() ?: continue
            val seq = p[1].toIntOrNull() ?: continue
            val verdict = p[2]
            val pkg = p[3]
            val tier = p[4].toIntOrNull() ?: 0
            val memMb = p[5].toIntOrNull() ?: 0
            val legacyId = "$t#$seq#$pkg"
            byId.remove(legacyId)
            val item = KillLogItem("$pid#$legacyId", t, seq, verdict, pkg, tier, memMb, p[6], p[7])
            byId[item.id] = item
        }
        return byId.values
            .sortedWith(compareByDescending<KillLogItem> { it.timeMs }.thenByDescending { it.seq })
            .take(MAX_LOCAL_LOGS)
    }

    private fun drawableToImageBitmap(drawable: Drawable, sizePx: Int): ImageBitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val scaled = Bitmap.createScaledBitmap(drawable.bitmap, sizePx, sizePx, true)
            return scaled.asImageBitmap()
        }
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bmp.asImageBitmap()
    }
}

object BgGuardLabels {
    fun tierName(tier: Int): String = when (tier) {
        GuardConfig.TIER_IRON -> "铁桶保活"
        GuardConfig.TIER_STANDARD -> "常规护航"
        else -> "不干预"
    }

    fun verdictTitle(v: String): String = when (v) {
        EventRingBuffer.VERDICT_BLOCKED_IRON -> "铁桶挡下"
        EventRingBuffer.VERDICT_BLOCKED_STD -> "常规挡下"
        EventRingBuffer.VERDICT_BLOCKED_FREEZE -> "防冻结挡下"
        EventRingBuffer.VERDICT_ALLOW_MANUAL -> "手动划卡放行"
        EventRingBuffer.VERDICT_ALLOW_LOW_MEM -> "低内存放行"
        EventRingBuffer.VERDICT_ALLOW_GAME -> "游戏让路放行"
        EventRingBuffer.VERDICT_ALLOW_RELEASE -> "一键释放放行"
        EventRingBuffer.VERDICT_ALLOW_PAUSED -> "保护暂停放行"
        else -> "记录"
    }

    fun humanAction(action: String): String = when (action) {
        "force_stop" -> "强制停止"
        "full_kill" -> "全量查杀"
        "kill_proc" -> "结束后台进程"
        "lmk_signal" -> "底层强杀信号"
        "freeze" -> "后台冻结"
        "manual_swipe" -> "手动划卡清理"
        else -> "后台清理"
    }

    fun humanReason(reason: String): String {
        val r = reason.lowercase(Locale.ROOT)
        return when {
            r.contains("手动划") -> reason
            r.contains("com.vivo.pem") -> "vivo 电源管理请求强停"
            r.contains("single-cleaner") -> "单任务自动清理"
            r.contains("cleaner") || r.contains("speedup") -> "一键加速 / 日常清理"
            r.contains("pruner") || r.contains("trim") -> "后台内存修剪"
            r.contains("reclaim") || r.contains("lmk") || r.contains("low_mem") -> "低内存主动回收"
            r.contains("freeze") || r.contains("frozen") -> "切后台防偷跑冻结"
            r.contains("screen_off") || r.contains("doze") || r.contains("idle") -> "息屏省电查杀"
            r.contains("power") || r.contains("thermal") -> "高耗电 / 温控查杀"
            r.contains("preload") -> "预加载回收"
            reason.isBlank() -> "系统日常后台回收"
            else -> reason
        }
    }

    fun humanOutcome(v: String): String = when (v) {
        EventRingBuffer.VERDICT_BLOCKED_IRON -> "已由「铁桶保活」牢牢挡下"
        EventRingBuffer.VERDICT_BLOCKED_STD -> "已由「常规护航」挡下"
        EventRingBuffer.VERDICT_BLOCKED_FREEZE -> "已阻止冻结，保持联网活跃"
        EventRingBuffer.VERDICT_ALLOW_MANUAL -> "识别为你主动划卡，已干净放行"
        EventRingBuffer.VERDICT_ALLOW_LOW_MEM -> "触发低内存安全阀，自动放行防卡顿"
        EventRingBuffer.VERDICT_ALLOW_GAME -> "游戏运行中，常规护航临时让路"
        EventRingBuffer.VERDICT_ALLOW_RELEASE -> "响应你的「一键释放」，已放行"
        EventRingBuffer.VERDICT_ALLOW_PAUSED -> "保护总开关已暂停，按默认放行"
        else -> "已处理"
    }
}
