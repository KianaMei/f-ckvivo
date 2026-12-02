package dev.ganvivo.bgguard.thermal

import android.content.Context
import android.util.Base64
import androidx.compose.runtime.Immutable
import dev.ganvivo.bgguard.root.RootShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets

enum class RootChannelState {
    /** 用户尚未主动启用可选 Root 温控通道（绝不主动弹 Root 申请框）。 */
    NOT_OPTED_IN,
    CHECKING,
    READY,
    DENIED,
    UNSUPPORTED
}

@Immutable
data class ThermalUiState(
    val rootOptedIn: Boolean = false,
    val channelState: RootChannelState = RootChannelState.NOT_OPTED_IN,
    val isBusy: Boolean = false,
    val syncDouyinPolicy06: Boolean = true,
    val syncBoostPolicy07: Boolean = true,
    val telemetry: ThermalConfCodec.LiveTelemetry = ThermalConfCodec.LiveTelemetry(),
    val statusMessage: String = "",
    val errorMessage: String = ""
)

/**
 * 可选 Root 零 Hook 温控管理器。
 *
 * 原则：
 * 1. 默认静默（rootOptedIn=false），绝不在应用冷启动或后台保护页触碰 su。
 * 2. 零 system_server Hook、零改只读 /vendor、零重启 thermal_core、零设备临时文件。
 * 3. 写入 /data/vendor/thermal/{thermal.conf, thermal_policy_06.conf, thermal_policy_07.conf}
 *    后通过 /vendor/bin/thermal_intf 热切跳板立即生效；恢复原厂仅删除带本应用标记的文件。
 */
class ThermalControlManager(
    context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val PREF_NAME = "bg_guard_prefs"
        private const val KEY_ROOT_OPTED_IN = "thermal_root_opted_in"
        private const val KEY_SYNC_P06 = "thermal_sync_p06"
        private const val KEY_SYNC_P07 = "thermal_sync_p07"
        private const val CMD_TIMEOUT_SEC = 10L
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<ThermalUiState> = _state.asStateFlow()

    private fun loadInitialState(): ThermalUiState {
        val optedIn = prefs.getBoolean(KEY_ROOT_OPTED_IN, false)
        return ThermalUiState(
            rootOptedIn = optedIn,
            channelState = if (optedIn) RootChannelState.CHECKING else RootChannelState.NOT_OPTED_IN,
            syncDouyinPolicy06 = prefs.getBoolean(KEY_SYNC_P06, true),
            syncBoostPolicy07 = prefs.getBoolean(KEY_SYNC_P07, true)
        )
    }

    /** 仅当用户已显式启用可选 Root 时，切入「温控」页自动刷新一次遥测。 */
    fun refreshIfOptedIn() {
        if (!_state.value.rootOptedIn) return
        refreshNow()
    }

    /** 用户主动点击「启用可选 Root 温控」时调用。 */
    fun optInAndProbe() {
        prefs.edit().putBoolean(KEY_ROOT_OPTED_IN, true).apply()
        _state.update {
            it.copy(
                rootOptedIn = true,
                channelState = RootChannelState.CHECKING,
                errorMessage = "",
                statusMessage = ""
            )
        }
        refreshNow()
    }

    /** 关闭可选 Root 通道，回到纯无 Root 静默状态（可选是否先恢复原厂温控）。 */
    fun optOut(restoreStockFirst: Boolean, onDone: ((String) -> Unit)? = null) {
        if (restoreStockFirst && _state.value.channelState == RootChannelState.READY) {
            scope.launch {
                val msg = runRestoreStockInternal()
                prefs.edit().putBoolean(KEY_ROOT_OPTED_IN, false).apply()
                _state.update {
                    it.copy(
                        rootOptedIn = false,
                        channelState = RootChannelState.NOT_OPTED_IN,
                        isBusy = false,
                        statusMessage = msg,
                        errorMessage = ""
                    )
                }
                onDone?.invoke(msg)
            }
        } else {
            prefs.edit().putBoolean(KEY_ROOT_OPTED_IN, false).apply()
            _state.update {
                it.copy(
                    rootOptedIn = false,
                    channelState = RootChannelState.NOT_OPTED_IN,
                    isBusy = false,
                    statusMessage = "已关闭可选 Root 温控通道",
                    errorMessage = ""
                )
            }
            onDone?.invoke("已关闭可选 Root 温控通道")
        }
    }

    fun setSyncDouyinPolicy06(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SYNC_P06, enabled).apply()
        _state.update { it.copy(syncDouyinPolicy06 = enabled) }
    }

    fun setSyncBoostPolicy07(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SYNC_P07, enabled).apply()
        _state.update { it.copy(syncBoostPolicy07 = enabled) }
    }

    fun refreshNow() {
        if (_state.value.isBusy) return
        scope.launch {
            _state.update { it.copy(isBusy = true, errorMessage = "") }
            val result = withContext(Dispatchers.IO) { probeTelemetry() }
            _state.update { cur ->
                when (result) {
                    is ProbeResult.Ok -> cur.copy(
                        isBusy = false,
                        channelState = if (result.telemetry.supported) RootChannelState.READY else RootChannelState.UNSUPPORTED,
                        telemetry = result.telemetry,
                        errorMessage = if (result.telemetry.supported) "" else "未检测到 MTK thermal_core / thermal_intf，本机不支持该原生温控通道"
                    )
                    is ProbeResult.Denied -> cur.copy(
                        isBusy = false,
                        channelState = RootChannelState.DENIED,
                        errorMessage = result.reason
                    )
                }
            }
        }
    }

    fun applyPreset(preset: ThermalConfCodec.ThermalPreset, onResult: (Boolean, String) -> Unit) {
        if (!_state.value.rootOptedIn || _state.value.isBusy) return
        scope.launch {
            _state.update { it.copy(isBusy = true, errorMessage = "", statusMessage = "正在应用「${preset.title}」…") }
            val (ok, msg) = if (preset == ThermalConfCodec.ThermalPreset.STOCK) {
                val res = runRestoreStockInternal()
                true to res
            } else {
                withContext(Dispatchers.IO) {
                    applyOverrideInternal(
                        preset = preset,
                        syncP06 = _state.value.syncDouyinPolicy06,
                        syncP07 = _state.value.syncBoostPolicy07
                    )
                }
            }
            val probe = withContext(Dispatchers.IO) { probeTelemetry() }
            _state.update { cur ->
                val updatedTelemetry = (probe as? ProbeResult.Ok)?.telemetry ?: cur.telemetry
                cur.copy(
                    isBusy = false,
                    telemetry = updatedTelemetry,
                    statusMessage = if (ok) msg else "",
                    errorMessage = if (ok) "" else msg
                )
            }
            onResult(ok, msg)
        }
    }

    private suspend fun runRestoreStockInternal(): String = withContext(Dispatchers.IO) {
        val script = """
            removed=0
            for f in thermal.conf thermal_policy_06.conf thermal_policy_07.conf; do
              p="/data/vendor/thermal/${'$'}f"
              if [ -f "${'$'}p" ] && head -n 5 "${'$'}p" 2>/dev/null | grep -q "generated-by=vivo-bg-guard"; then
                rm -f "${'$'}p"
                removed=$((removed + 1))
              fi
            done
            CUR=$(cat /data/vendor/thermal/.current_tp 2>/dev/null | tr -d '\r\n\0 ')
            [ -z "${'$'}CUR" ] && CUR="thermal.conf"
            if [ "${'$'}CUR" = "thermal_policy_02.conf" ]; then
              HOP="thermal_policy_07.conf"
            else
              HOP="thermal_policy_02.conf"
            fi
            if [ -x /vendor/bin/thermal_intf ]; then
              /vendor/bin/thermal_intf apply "${'$'}HOP" >/dev/null 2>&1 || true
              sleep 0.15
              /vendor/bin/thermal_intf apply "${'$'}CUR" >/dev/null 2>&1 || /vendor/bin/thermal_intf apply thermal.conf >/dev/null 2>&1 || true
              sleep 0.2
            fi
            echo "REMOVED=${'$'}removed"
        """.trimIndent()
        val res = RootShell.runScript(script, CMD_TIMEOUT_SEC)
        if (res.exitCode != 0) {
            "恢复原厂失败：${res.stderr.ifBlank { "exit=${res.exitCode}" }}"
        } else {
            "已清除覆写并热重载为原厂默认温控"
        }
    }

    fun applyCustomCurve(cpuStartC: Int, gpuStartC: Int, onResult: (Boolean, String) -> Unit) {
        if (!_state.value.rootOptedIn || _state.value.isBusy) return
        val cStart = cpuStartC.coerceIn(34, 45)
        val gStart = gpuStartC.coerceIn(35, 46)
        scope.launch {
            _state.update {
                it.copy(isBusy = true, errorMessage = "", statusMessage = "正在应用自定义温控（CPU ${cStart}℃ / GPU ${gStart}℃）…")
            }
            val (ok, msg) = withContext(Dispatchers.IO) {
                applyOverrideWithBuilder(
                    label = "自定义（CPU ${cStart}℃ / GPU ${gStart}℃）",
                    syncP06 = _state.value.syncDouyinPolicy06,
                    syncP07 = _state.value.syncBoostPolicy07
                ) { basePlain -> ThermalConfCodec.buildCustomConf(basePlain, cStart, gStart) }
            }
            val probe = withContext(Dispatchers.IO) { probeTelemetry() }
            _state.update { cur ->
                val updatedTelemetry = (probe as? ProbeResult.Ok)?.telemetry ?: cur.telemetry
                cur.copy(
                    isBusy = false,
                    telemetry = updatedTelemetry,
                    statusMessage = if (ok) msg else "",
                    errorMessage = if (ok) "" else msg
                )
            }
            onResult(ok, msg)
        }
    }

    private fun applyOverrideInternal(
        preset: ThermalConfCodec.ThermalPreset,
        syncP06: Boolean,
        syncP07: Boolean
    ): Pair<Boolean, String> = applyOverrideWithBuilder(
        label = preset.title,
        syncP06 = syncP06,
        syncP07 = syncP07
    ) { basePlain -> ThermalConfCodec.buildOverrideConf(basePlain, preset) }

    private fun applyOverrideWithBuilder(
        label: String,
        syncP06: Boolean,
        syncP07: Boolean,
        builder: (String) -> String
    ): Pair<Boolean, String> {
        val readBase = RootShell.runScript("base64 /vendor/etc/thermal/thermal.conf 2>/dev/null | tr -d '\\r\\n'", CMD_TIMEOUT_SEC)
        if (readBase.exitCode != 0 || readBase.stdout.isBlank()) {
            return false to "无法读取原厂 /vendor/etc/thermal/thermal.conf（请确认 Root 权限）"
        }
        val baseBytes = runCatching { Base64.decode(readBase.stdout.trim(), Base64.DEFAULT) }
            .getOrElse { return false to "解码原厂 thermal.conf Base64 失败" }
        val basePlain = runCatching { ThermalConfCodec.decodeIfEncrypted(baseBytes) }
            .getOrElse { return false to (it.message ?: "原厂温控解码失败") }
        val overrideMain = runCatching { builder(basePlain) }
            .getOrElse { return false to (it.message ?: "生成温控配置失败") }
        val mainB64 = Base64.encodeToString(overrideMain.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)

        // 若需要同步覆盖 07 启动加速档，基于本机真实 thermal_policy_07.conf 合成；不存在则回退使用主底座
        val p07B64: String? = if (syncP07) {
            val read07 = RootShell.runScript("base64 /vendor/etc/thermal/thermal_policy_07.conf 2>/dev/null | tr -d '\\r\\n'", CMD_TIMEOUT_SEC)
            val plain07 = if (read07.exitCode == 0 && read07.stdout.isNotBlank()) {
                runCatching {
                    ThermalConfCodec.decodeIfEncrypted(Base64.decode(read07.stdout.trim(), Base64.DEFAULT))
                }.getOrDefault(basePlain)
            } else {
                basePlain
            }
            val built07 = runCatching { builder(plain07) }.getOrDefault(overrideMain)
            Base64.encodeToString(built07.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        } else {
            null
        }

        val sb = StringBuilder()
        sb.append("set -e\n")
        sb.append("umask 022\n")
        appendDirectWrite(sb, "/data/vendor/thermal/thermal.conf", mainB64)
        if (syncP06) {
            appendDirectWrite(sb, "/data/vendor/thermal/thermal_policy_06.conf", mainB64)
        } else {
            appendManagedRemove(sb, "/data/vendor/thermal/thermal_policy_06.conf")
        }
        if (p07B64 != null) {
            appendDirectWrite(sb, "/data/vendor/thermal/thermal_policy_07.conf", p07B64)
        } else {
            appendManagedRemove(sb, "/data/vendor/thermal/thermal_policy_07.conf")
        }

        // 热切跳板强制 thermal_core 重读 /data/vendor/thermal/，绝不重启守护进程
        sb.append(
            """
            CUR=$(cat /data/vendor/thermal/.current_tp 2>/dev/null | tr -d '\r\n\0 ')
            TARGET="thermal.conf"
            if [ "${'$'}CUR" = "thermal_policy_06.conf" ] && [ -f /data/vendor/thermal/thermal_policy_06.conf ]; then
              TARGET="thermal_policy_06.conf"
            fi
            if [ "${'$'}CUR" = "thermal_policy_02.conf" ]; then
              HOP="thermal_policy_07.conf"
            else
              HOP="thermal_policy_02.conf"
            fi
            /vendor/bin/thermal_intf apply "${'$'}HOP" >/dev/null 2>&1
            sleep 0.15
            /vendor/bin/thermal_intf apply "${'$'}TARGET" >/dev/null 2>&1
            sleep 0.25
            """.trimIndent()
        ).append('\n')

        val writeRes = RootShell.runScript(sb.toString(), CMD_TIMEOUT_SEC)
        if (writeRes.exitCode != 0) {
            return false to "写入或热重载失败：${writeRes.stderr.ifBlank { "exit=${writeRes.exitCode}" }}"
        }
        val extra = buildList {
            if (syncP06) add("抖音 06")
            if (syncP07) add("启动 07")
        }.joinToString(" / ")
        val scopeNote = if (extra.isNotEmpty()) "（含 $extra 档）" else ""
        return true to "已热切换至「$label」$scopeNote"
    }

    private fun appendDirectWrite(sb: StringBuilder, path: String, b64: String) {
        sb.append("printf '%s' '").append(b64).append("' | base64 -d > ").append(path).append('\n')
        sb.append("chmod 644 ").append(path).append('\n')
        sb.append("chown root:system ").append(path).append(" 2>/dev/null || true\n")
        sb.append("chcon u:object_r:thermal_core_data_file:s0 ").append(path).append(" 2>/dev/null || true\n")
    }

    private fun appendManagedRemove(sb: StringBuilder, path: String) {
        sb.append("if [ -f ").append(path).append(" ] && head -n 5 ").append(path)
            .append(" 2>/dev/null | grep -q 'generated-by=vivo-bg-guard'; then rm -f ").append(path).append("; fi\n")
    }

    private sealed class ProbeResult {
        data class Ok(val telemetry: ThermalConfCodec.LiveTelemetry) : ProbeResult()
        data class Denied(val reason: String) : ProbeResult()
    }

    private fun probeTelemetry(): ProbeResult {
        val script = """
            echo "UID=$(id -u)"
            echo "TC_PID=$(pidof thermal_core 2>/dev/null | awk '{print $1}')"
            if [ -x /vendor/bin/thermal_intf ] && [ -f /vendor/etc/thermal/thermal.conf ]; then
              echo "INTF=1"
            else
              echo "INTF=0"
            fi
            echo "CUR_TP=$(cat /data/vendor/thermal/.current_tp 2>/dev/null | tr -d '\r\n\0 ')"
            if [ -f /data/vendor/thermal/thermal.conf ]; then
              echo "OVR_MAIN_EXIST=1"
              echo "OVR_MAIN_HDR=$(head -n 5 /data/vendor/thermal/thermal.conf 2>/dev/null | grep 'generated-by=vivo-bg-guard' | head -n 1)"
            else
              echo "OVR_MAIN_EXIST=0"
            fi
            if [ -f /data/vendor/thermal/thermal_policy_06.conf ] && head -n 5 /data/vendor/thermal/thermal_policy_06.conf 2>/dev/null | grep -q 'generated-by=vivo-bg-guard'; then
              echo "OVR_P06=1"
            else
              echo "OVR_P06=0"
            fi
            if [ -f /data/vendor/thermal/thermal_policy_07.conf ] && head -n 5 /data/vendor/thermal/thermal_policy_07.conf 2>/dev/null | grep -q 'generated-by=vivo-bg-guard'; then
              echo "OVR_P07=1"
            else
              echo "OVR_P07=0"
            fi
            for z in /sys/class/thermal/thermal_zone*; do
              t=$(cat "${'$'}z/type" 2>/dev/null)
              case "${'$'}t" in
                tz_shell) echo "TZ_SHELL=$(cat "${'$'}z/temp" 2>/dev/null)" ;;
                soc_max) echo "TZ_SOC=$(cat "${'$'}z/temp" 2>/dev/null)" ;;
                battery) echo "TZ_BAT=$(cat "${'$'}z/temp" 2>/dev/null)" ;;
              esac
            done
            echo "PERFSERV=$(cat /proc/powerhal_cpu_ctrl/perfserv_freq 2>/dev/null | tr '\n' ' ')"
            echo "CPU0_MAX=$(cat /sys/devices/system/cpu/cpufreq/policy0/cpuinfo_max_freq 2>/dev/null)"
            echo "CPU4_MAX=$(cat /sys/devices/system/cpu/cpufreq/policy4/cpuinfo_max_freq 2>/dev/null)"
            echo "CPU7_MAX=$(cat /sys/devices/system/cpu/cpufreq/policy7/cpuinfo_max_freq 2>/dev/null)"
            echo "<<<GPU_STATUS>>>"
            cat /proc/gpufreqv2/gpufreq_status 2>/dev/null | head -n 15
            echo "<<<GPU_OPP>>>"
            cat /proc/gpufreqv2/gpu_working_opp_table 2>/dev/null
            echo "<<<END>>>"
        """.trimIndent()

        val res = RootShell.runScript(script, CMD_TIMEOUT_SEC)
        if (res.exitCode != 0 || !res.stdout.contains("UID=0")) {
            val detail = res.stderr.trim().ifEmpty { "未能获取 Root 权限（请在 KernelSU / Magisk 授权后重试）" }
            return ProbeResult.Denied(detail)
        }

        val out = res.stdout
        val gpuStatus = extractBlock(out, "<<<GPU_STATUS>>>", "<<<GPU_OPP>>>")
        val gpuOpp = extractBlock(out, "<<<GPU_OPP>>>", "<<<END>>>")
        val kv = LinkedHashMap<String, String>()
        for (line in out.substringBefore("<<<GPU_STATUS>>>").lineSequence()) {
            val idx = line.indexOf('=')
            if (idx > 0) {
                kv[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
            }
        }

        val tcPid = kv["TC_PID"]?.toIntOrNull() ?: 0
        val intfReady = kv["INTF"] == "1"
        val mainExists = kv["OVR_MAIN_EXIST"] == "1"
        val presetId = ThermalConfCodec.readGeneratedPresetId(kv["OVR_MAIN_HDR"])
        val parsedPreset = ThermalConfCodec.ThermalPreset.fromId(presetId)
        val customPair = ThermalConfCodec.parseCustomPresetTag(presetId)
        val origin = when {
            !mainExists -> ThermalConfCodec.OverrideOrigin.STOCK
            parsedPreset != null || customPair != null -> ThermalConfCodec.OverrideOrigin.APP_MANAGED
            else -> ThermalConfCodec.OverrideOrigin.EXTERNAL
        }
        val activePreset = when {
            origin == ThermalConfCodec.OverrideOrigin.STOCK -> ThermalConfCodec.ThermalPreset.STOCK
            parsedPreset != null -> parsedPreset
            else -> null
        }

        val (c0Cap, c4Cap, c7Cap) = ThermalConfCodec.parsePerfservCpuCaps(kv["PERFSERV"])
        val c0Max = kv["CPU0_MAX"]?.toIntOrNull()?.takeIf { it > 0 } ?: 2700000
        val c4Max = kv["CPU4_MAX"]?.toIntOrNull()?.takeIf { it > 0 } ?: 3500000
        val c7Max = kv["CPU7_MAX"]?.toIntOrNull()?.takeIf { it > 0 } ?: 4210000
        val (gpuCap, gpuMax, gpuLimiter) = ThermalConfCodec.parseGpuCeiling(gpuStatus, gpuOpp)

        return ProbeResult.Ok(
            ThermalConfCodec.LiveTelemetry(
                supported = tcPid > 0 && intfReady,
                thermalCorePid = tcPid,
                thermalIntfReady = intfReady,
                currentPolicyFile = kv["CUR_TP"].orEmpty(),
                overrideOrigin = origin,
                activePreset = activePreset,
                customCpuStartC = customPair?.first,
                customGpuStartC = customPair?.second,
                douyinOverrideManaged = kv["OVR_P06"] == "1",
                boost07OverrideManaged = kv["OVR_P07"] == "1",
                shellTempC = ThermalConfCodec.parseMilliCelsius(kv["TZ_SHELL"]),
                socTempC = ThermalConfCodec.parseMilliCelsius(kv["TZ_SOC"]),
                batteryTempC = ThermalConfCodec.parseMilliCelsius(kv["TZ_BAT"]),
                cpu0CapKhz = c0Cap,
                cpu4CapKhz = c4Cap,
                cpu7CapKhz = c7Cap,
                cpu0MaxKhz = c0Max,
                cpu4MaxKhz = c4Max,
                cpu7MaxKhz = c7Max,
                gpuCapKhz = gpuCap,
                gpuMaxKhz = gpuMax,
                gpuLimiterId = gpuLimiter
            )
        )
    }

    private fun extractBlock(text: String, startTag: String, endTag: String): String {
        val s = text.indexOf(startTag)
        if (s < 0) return ""
        val afterStart = s + startTag.length
        val e = text.indexOf(endTag, afterStart)
        return if (e < 0) text.substring(afterStart) else text.substring(afterStart, e)
    }
}
