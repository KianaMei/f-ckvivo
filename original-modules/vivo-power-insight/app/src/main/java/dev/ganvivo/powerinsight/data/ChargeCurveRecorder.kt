package dev.ganvivo.powerinsight.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

data class ChargeCurveRecorderState(
    val isRecording: Boolean = false,
    val label: String = "原装闪充测试",
    val intervalSec: Int = 2,
    val startedAtMs: Long = 0L,
    val elapsedSec: Int = 0,
    val points: List<ChargeCurvePoint> = emptyList(),
    val latestProtocol: String = "",
    val latestCableMohm: Int? = null,
    val lastError: String? = null
) {
    val latestPoint: ChargeCurvePoint? get() = points.lastOrNull()
    val peakBatteryPowerW: Double? get() = points.mapNotNull { it.batteryPowerW }.filter { it > 0.0 }.maxOrNull()
    val peakInputPowerW: Double? get() = points.mapNotNull { it.inputPowerW }.filter { it > 0.0 }.maxOrNull()
    val avgBatteryPowerW: Double?
        get() {
            val pos = points.mapNotNull { it.batteryPowerW }.filter { it > 0.1 }
            return if (pos.isNotEmpty()) pos.average() else null
        }
    val maxTempC: Double? get() = points.mapNotNull { it.batteryTempC }.maxOrNull()
    val minTempC: Double? get() = points.mapNotNull { it.batteryTempC }.minOrNull()
    val startSoc: Int? get() = points.firstOrNull { it.socPct != null }?.socPct
    val endSoc: Int? get() = points.lastOrNull { it.socPct != null }?.socPct
}

/**
 * 纯只读、零设备临时文件的充电协议三轴曲线实时录制仪（功率 / 电压 / 温度 + 双电芯实时监测）。
 *
 * 与亮屏控温守护完全独立解耦：仅执行只读 sysfs 采集，绝不写任何内核节点；
 * 通过单条 `su` 常驻管道按 1s / 2s / 5s 采样，应用退出或停止时自动优雅退出进程（0 残留）。
 */
object ChargeCurveRecorder {
    private val _state = MutableStateFlow(ChargeCurveRecorderState())
    val state: StateFlow<ChargeCurveRecorderState> = _state.asStateFlow()

    private val running = AtomicBoolean(false)
    @Volatile
    private var process: Process? = null
    @Volatile
    private var stdinWriter: BufferedWriter? = null
    private var readerThread: Thread? = null
    private var stderrThread: Thread? = null
    private val lock = Any()

    private const val MAX_POINTS = 7200 // 2 秒一采可连录 4 小时
    private val timeFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US).withZone(ZoneId.systemDefault())

    fun updateLabel(label: String) {
        _state.update { it.copy(label = label) }
    }

    fun updateIntervalSec(sec: Int) {
        val clamped = sec.coerceIn(1, 10)
        _state.update { it.copy(intervalSec = clamped) }
    }

    fun startRecording(label: String? = null, intervalSec: Int? = null): Boolean {
        if (running.get()) return true
        val chosenLabel = label?.trim()?.takeIf { it.isNotEmpty() } ?: _state.value.label.ifBlank { "充电协议测试" }
        val chosenInterval = (intervalSec ?: _state.value.intervalSec).coerceIn(1, 10)
        val startMs = System.currentTimeMillis()

        _state.value = ChargeCurveRecorderState(
            isRecording = true,
            label = chosenLabel,
            intervalSec = chosenInterval,
            startedAtMs = startMs,
            elapsedSec = 0,
            points = emptyList(),
            latestProtocol = "",
            latestCableMohm = null,
            lastError = null
        )

        return try {
            val proc = ProcessBuilder("su", "-c", BOOTSTRAP_CMD)
                .redirectErrorStream(false)
                .start()
            val writer = BufferedWriter(OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8))
            writer.write("INTERVAL=$chosenInterval\n")
            writer.write(SAMPLER_SCRIPT)
            writer.write("\n__REC_END__\n")
            writer.flush()

            synchronized(lock) {
                process = proc
                stdinWriter = writer
                running.set(true)
            }

            val errBuf = StringBuilder()
            stderrThread = Thread({
                runCatching {
                    BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8)).use { br ->
                        while (true) {
                            val line = br.readLine() ?: break
                            if (errBuf.length < 300) {
                                if (errBuf.isNotEmpty()) errBuf.append('\n')
                                errBuf.append(line)
                            }
                        }
                    }
                }
            }, "ChargeCurveRecorder-err").apply { isDaemon = true; start() }

            readerThread = Thread({
                try {
                    BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { br ->
                        while (true) {
                            val line = br.readLine() ?: break
                            if (line.startsWith("SAMPLE ")) {
                                handleSampleLine(line.removePrefix("SAMPLE "), startMs)
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    val wasRunning = running.getAndSet(false)
                    val err = errBuf.toString().trim().takeIf { it.isNotBlank() }
                    _state.update { cur ->
                        cur.copy(
                            isRecording = false,
                            lastError = if (wasRunning && cur.points.isEmpty()) (err ?: "Root 采集管道已退出") else cur.lastError
                        )
                    }
                }
            }, "ChargeCurveRecorder-out").apply { isDaemon = true; start() }

            true
        } catch (e: Exception) {
            running.set(false)
            _state.update {
                it.copy(isRecording = false, lastError = e.message ?: "无法启动 Root 采样进程")
            }
            false
        }
    }

    /**
     * 停止录制并返回可持久化的 ChargeCurveRecord（若至少有 2 个采样点）。
     */
    fun stopRecording(): ChargeCurveRecord? {
        running.set(false)
        val proc: Process?
        val writer: BufferedWriter?
        synchronized(lock) {
            proc = process
            writer = stdinWriter
            process = null
            stdinWriter = null
        }
        runCatching {
            writer?.write("STOP\n")
            writer?.flush()
            writer?.close()
        }
        if (proc != null) {
            runCatching {
                if (!proc.waitFor(1200, TimeUnit.MILLISECONDS)) {
                    proc.destroy()
                    if (!proc.waitFor(600, TimeUnit.MILLISECONDS)) {
                        proc.destroyForcibly()
                    }
                }
            }
        }
        val cur = _state.value
        _state.update { it.copy(isRecording = false) }
        if (cur.points.size < 2) return null

        val endMs = cur.points.last().timestampMs.coerceAtLeast(cur.startedAtMs)
        val protoCounts = cur.points.mapNotNull { it.protocolTag?.takeIf { p -> p.isNotBlank() && p != "放电" } }
            .groupingBy { it }.eachCount()
        val dominantProto = protoCounts.maxByOrNull { it.value }?.key
            ?: cur.latestProtocol.ifBlank { "常规充电" }

        return ChargeCurveRecord(
            id = 0L,
            label = cur.label.ifBlank { "充电测试" },
            startedAtMs = cur.startedAtMs,
            endedAtMs = endMs,
            protocolSummary = dominantProto,
            startSoc = cur.startSoc,
            endSoc = cur.endSoc,
            peakBatteryPowerW = cur.peakBatteryPowerW,
            peakInputPowerW = cur.peakInputPowerW,
            avgBatteryPowerW = cur.avgBatteryPowerW,
            maxTempC = cur.maxTempC,
            points = cur.points
        )
    }

    fun clearLivePoints() {
        if (!running.get()) {
            _state.update { it.copy(points = emptyList(), elapsedSec = 0, lastError = null) }
        }
    }

    fun toCsv(record: ChargeCurveRecord): String {
        val sb = StringBuilder(record.points.size * 96 + 256)
        sb.appendLine("# Vivo Power Insight Charge Curve Export")
        sb.appendLine("# Label: ${record.label} | Protocol: ${record.protocolSummary} | Points: ${record.points.size}")
        sb.appendLine("elapsed_sec,time,soc_pct,battery_power_w,input_power_w,vbus_v,ibus_ma,vbat_v,ibat_ma,battery_temp_c,board_temp_c,protocol,master_v,slave_v,master_ma,slave_ma")
        for (p in record.points) {
            sb.append(p.elapsedSec).append(',')
            sb.append(p.timeLabel).append(',')
            sb.append(p.socPct?.toString() ?: "").append(',')
            sb.append(p.batteryPowerW?.let { String.format(Locale.US, "%.2f", it) } ?: "").append(',')
            sb.append(p.inputPowerW?.let { String.format(Locale.US, "%.2f", it) } ?: "").append(',')
            sb.append(p.vbusV?.let { String.format(Locale.US, "%.3f", it) } ?: "").append(',')
            sb.append(p.ibusMa?.let { String.format(Locale.US, "%.1f", it) } ?: "").append(',')
            sb.append(p.vbatV?.let { String.format(Locale.US, "%.3f", it) } ?: "").append(',')
            sb.append(p.ibatMa?.let { String.format(Locale.US, "%.1f", it) } ?: "").append(',')
            sb.append(p.batteryTempC?.let { String.format(Locale.US, "%.1f", it) } ?: "").append(',')
            sb.append(p.boardTempC?.let { String.format(Locale.US, "%.1f", it) } ?: "").append(',')
            sb.append(p.protocolTag.orEmpty().replace(',', ' ')).append(',')
            sb.append(p.masterVoltV?.let { String.format(Locale.US, "%.3f", it) } ?: "").append(',')
            sb.append(p.slaveVoltV?.let { String.format(Locale.US, "%.3f", it) } ?: "").append(',')
            sb.append(p.masterCurrMa?.let { String.format(Locale.US, "%.1f", it) } ?: "").append(',')
            sb.append(p.slaveCurrMa?.let { String.format(Locale.US, "%.1f", it) } ?: "")
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun handleSampleLine(body: String, startMs: Long) {
        val kv = LinkedHashMap<String, String>(24)
        for (tok in body.split('\t')) {
            val eq = tok.indexOf('=')
            if (eq > 0) kv[tok.substring(0, eq)] = tok.substring(eq + 1)
        }
        val nowMs = System.currentTimeMillis()
        val elapsed = ((nowMs - startMs) / 1000L).toInt().coerceAtLeast(0)

        val vbatMv = kv["vbat"]?.toIntOrNull()?.takeIf { it > 1000 }
        val ibatMa = kv["ibat"]?.toIntOrNull() // 正值=净充入电芯
        val vbusMv = kv["vbus"]?.toIntOrNull()?.takeIf { it > 500 }
        val ibusMa = kv["ibus"]?.toIntOrNull()?.takeIf { it >= 0 }
        val tbatC = kv["tbat"]?.toIntOrNull()?.takeIf { it in -300..1000 }?.let { it / 10.0 }
        val tboardC = kv["tboard"]?.toIntOrNull()?.takeIf { it in -300..1100 }?.let { it / 10.0 }
        val soc = kv["soc"]?.toIntOrNull()?.takeIf { it in 0..100 }
        val status = kv["status"].orEmpty()
        val sm = kv["sm"].orEmpty()
        val adptW = kv["adptw"]?.toIntOrNull()?.takeIf { it > 0 }
        val cableMohm = kv["cmohm"]?.toIntOrNull()?.takeIf { it in 1..5000 }

        val vbatV = vbatMv?.let { it / 1000.0 }
        val vbusV = vbusMv?.let { it / 1000.0 }
        val batPowerW = if (vbatV != null && ibatMa != null) (vbatV * ibatMa) / 1000.0 else null
        val inPowerW = if (vbusV != null && ibusMa != null && ibusMa > 0) (vbusV * ibusMa) / 1000.0 else null

        val mv = normalizeVoltV(kv["mv"]?.toLongOrNull())
        val sv = normalizeVoltV(kv["sv"]?.toLongOrNull())
        val mc = normalizeCurrMa(kv["mc"]?.toLongOrNull())
        val sc = normalizeCurrMa(kv["sc"]?.toLongOrNull())

        val protoTag = inferProtocolTag(status, sm, vbusV, adptW, kv["wls"] == "1")

        val pt = ChargeCurvePoint(
            timestampMs = nowMs,
            elapsedSec = elapsed,
            timeLabel = timeFmt.format(Instant.ofEpochMilli(nowMs)),
            batteryPowerW = batPowerW,
            inputPowerW = inPowerW,
            vbusV = vbusV,
            ibusMa = ibusMa?.toDouble(),
            vbatV = vbatV,
            ibatMa = ibatMa?.toDouble(),
            batteryTempC = tbatC,
            boardTempC = tboardC,
            socPct = soc,
            protocolTag = protoTag,
            masterVoltV = mv,
            slaveVoltV = sv,
            masterCurrMa = mc,
            slaveCurrMa = sc
        )

        _state.update { cur ->
            val nextPts = if (cur.points.size >= MAX_POINTS) {
                cur.points.drop(1) + pt
            } else {
                cur.points + pt
            }
            cur.copy(
                elapsedSec = elapsed,
                points = nextPts,
                latestProtocol = protoTag,
                latestCableMohm = cableMohm ?: cur.latestCableMohm
            )
        }
    }

    private fun normalizeVoltV(raw: Long?): Double? {
        if (raw == null || raw <= 0L) return null
        return when {
            raw > 100_000L -> raw / 1_000_000.0
            raw > 1_000L -> raw / 1_000.0
            else -> null
        }
    }

    private fun normalizeCurrMa(raw: Long?): Double? {
        if (raw == null || raw == -999999L) return null
        return if (abs(raw) > 50_000L) raw / 1_000.0 else raw.toDouble()
    }

    private fun inferProtocolTag(status: String, sm: String, vbusV: Double?, adptW: Int?, isWls: Boolean): String {
        val up = sm.uppercase(Locale.US)
        if (status.equals("Discharging", true)) return "放电"
        if (isWls || up.contains("WLS")) return if (up.contains("FCHG")) "vivo 无线闪充" else "Qi 无线充"
        return when {
            up.contains("VFCP") -> if (adptW != null) "VFCP ${adptW}W" else "vivo VFCP"
            up.contains("UFCS") -> if (adptW != null) "UFCS ${adptW}W" else "UFCS 融合快充"
            up.contains("PPS") -> if (adptW != null) "PD PPS ${adptW}W" else "PD 3.0 PPS"
            up.contains("PD") -> if (vbusV != null && vbusV >= 14.0) "PD 高压" else "PD 9V"
            up.contains("QC") -> "QC 快充"
            vbusV != null && vbusV >= 15.0 -> "HV ${String.format(Locale.US, "%.0fV", vbusV)}"
            vbusV != null && vbusV >= 7.5 -> "9V 降压充"
            status.equals("Full", true) -> "充满保持"
            else -> "5V 常规"
        }
    }

    private const val BOOTSTRAP_CMD =
        "s=\"\"; nl=\$(printf \"\\n.\"); nl=\${nl%.}; " +
            "while IFS= read -r l; do [ \"\$l\" = \"__REC_END__\" ] && break; s=\"\$s\$l\$nl\"; done; " +
            "eval \"\$s\""

    /**
     * 纯只读极简采样循环（零写入、零设备临时文件、支持 stdin STOP 立刻中断退出）。
     */
    private val SAMPLER_SCRIPT = """
        PATH=/system/bin:/vendor/bin:/data/adb/ksu/bin:${'$'}PATH
        CR=${'$'}(printf '\r')
        AP_NTC=""
        for z in /sys/class/thermal/thermal_zone*; do
          [ -r "${'$'}z/type" ] || continue
          t=""
          IFS= read -r t < "${'$'}z/type" 2>/dev/null
          t="${'$'}{t%${'$'}CR}"
          if [ "${'$'}t" = "ap_ntc" ]; then AP_NTC="${'$'}z/temp"; break; fi
        done

        read_int() {
          _v=""
          if [ -r "${'$'}2" ] && IFS= read -r _v < "${'$'}2" 2>/dev/null; then
            _v="${'$'}{_v#"${'$'}{_v%%[! 	]*}"}"
            _v="${'$'}{_v%%[!0-9-]*}"
            case "${'$'}_v" in ""|-|?*[-]*|*[!0-9-]*) _v="${'$'}3" ;; esac
          else
            _v="${'$'}3"
          fi
          eval "${'$'}1=\${'$'}_v"
        }

        [ -z "${'$'}INTERVAL" ] && INTERVAL=2
        while true; do
          ST=""
          [ -r /sys/class/power_supply/battery/status ] && IFS= read -r ST < /sys/class/power_supply/battery/status 2>/dev/null
          ST="${'$'}{ST%${'$'}CR}"
          read_int SOC /sys/class/power_supply/battery/capacity -1
          read_int TBAT /sys/class/power_supply/battery/temp -999
          read_int VBAT_R /sys/class/power_supply/battery/voltage_now 0
          read_int IBAT_R /sys/class/power_supply/battery/current_now 0
          if [ "${'$'}VBAT_R" -gt 100000 ]; then
            VBAT=${'$'}((VBAT_R / 1000))
            IBAT_MA=${'$'}((IBAT_R / 1000))
          else
            VBAT="${'$'}VBAT_R"
            if [ "${'$'}IBAT_R" -gt 20000 ] || [ "${'$'}IBAT_R" -lt -20000 ]; then
              IBAT_MA=${'$'}((IBAT_R / 1000))
            else
              IBAT_MA="${'$'}IBAT_R"
            fi
          fi
          IBAT=${'$'}((0 - IBAT_MA))

          read_int VBUS /sys/class/cms_class/chg_voltage 0
          if [ "${'$'}VBUS" -le 0 ]; then
            read_int VBUS_U /sys/class/power_supply/usb/voltage_now 0
            [ "${'$'}VBUS_U" -gt 100000 ] && VBUS=${'$'}((VBUS_U / 1000)) || VBUS="${'$'}VBUS_U"
          fi
          read_int IBUS /sys/class/cms_class/ibus -1
          if [ "${'$'}IBUS" -lt 0 ]; then
            read_int IBUS_U /sys/class/power_supply/usb/current_now -1
            if [ "${'$'}IBUS_U" -gt 20000 ]; then IBUS=${'$'}((IBUS_U / 1000)); else IBUS="${'$'}IBUS_U"; fi
          fi
          read_int ADPTW /sys/class/cms_class/adapter_power 0
          read_int CMOHM /sys/class/vfcs_class/cable_mohm -1

          TBOARD=-999
          if [ -n "${'$'}AP_NTC" ]; then
            read_int MC "${'$'}AP_NTC" -99900
            [ "${'$'}MC" -gt -40000 ] && [ "${'$'}MC" -lt 120000 ] && TBOARD=${'$'}((MC / 100))
          fi
          if [ "${'$'}TBOARD" -le -900 ]; then
            read_int RB /sys/class/cms_class/primary_board_temp -999
            [ "${'$'}RB" -gt -300 ] && [ "${'$'}RB" -lt 1100 ] && TBOARD="${'$'}RB"
          fi

          read_int MV /sys/class/power_supply/fg_sh366101_main/voltage_now 0
          [ "${'$'}MV" -le 0 ] && read_int MV /sys/class/cms_class/mbat_volt 0
          [ "${'$'}MV" -le 0 ] && read_int MV /sys/class/cms_class/cell1_voltage 0
          read_int SV /sys/class/power_supply/fg_sh366101_sub/voltage_now 0
          [ "${'$'}SV" -le 0 ] && read_int SV /sys/class/cms_class/sbat_volt 0
          [ "${'$'}SV" -le 0 ] && read_int SV /sys/class/cms_class/cell2_voltage 0
          read_int MC_A /sys/class/power_supply/fg_sh366101_main/current_now -999999
          if [ "${'$'}MC_A" != "-999999" ]; then MC_A=${'$'}((0 - MC_A)); else read_int MC_A /sys/class/cms_class/mbat_curr -999999; fi
          read_int SC_A /sys/class/power_supply/fg_sh366101_sub/current_now -999999
          if [ "${'$'}SC_A" != "-999999" ]; then SC_A=${'$'}((0 - SC_A)); else read_int SC_A /sys/class/cms_class/sbat_curr -999999; fi

          read_int WLS /sys/class/power_supply/wls/online 0
          read_int WLS2 /sys/class/power_supply/wireless/online 0
          [ "${'$'}WLS2" = "1" ] && WLS=1

          SM=""
          [ -r /sys/class/vfcs_class/debug_main_sm ] && IFS= read -r SM < /sys/class/vfcs_class/debug_main_sm 2>/dev/null
          SM="${'$'}{SM%${'$'}CR}"
          SM="${'$'}(printf '%s' "${'$'}SM" | tr '\t\r\n' '   ')"

          printf 'SAMPLE status=%s\tsoc=%s\tvbat=%s\tibat=%s\tvbus=%s\tibus=%s\ttbat=%s\ttboard=%s\tadptw=%s\tcmohm=%s\tmv=%s\tsv=%s\tmc=%s\tsc=%s\twls=%s\tsm=%s\n' \
            "${'$'}ST" "${'$'}SOC" "${'$'}VBAT" "${'$'}IBAT" "${'$'}VBUS" "${'$'}IBUS" "${'$'}TBAT" "${'$'}TBOARD" "${'$'}ADPTW" "${'$'}CMOHM" "${'$'}MV" "${'$'}SV" "${'$'}MC_A" "${'$'}SC_A" "${'$'}WLS" "${'$'}SM"

          if read -r -t "${'$'}INTERVAL" cmd; then
            [ "${'$'}cmd" = "STOP" ] && break
          fi
        done
    """.trimIndent()
}
