package dev.ganvivo.powerinsight.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 充电页轻量实时轮询器（4 秒一拍，仅 vivo VFCS 机型数据源）。
 *
 * 解决「充电页实时功率实为冻结快照」的问题：完整采集（sqlite3 PIE / netstats / dmesg 全量）一次要十几秒，
 * 不适合秒级刷新；本轮询器只读 battery / cms_class / fuelsummary 共约 20 个节点（单次 su 管道 <200ms），
 * 覆盖功率、电压电流、状态、协议与实时合同，全程只读、零设备落盘。
 */
object LiveChargePoller {

    data class Telemetry(
        val timestampMs: Long,
        val status: String?,          // Charging / Discharging / Full / Not charging
        val socPct: Int?,
        val vbatMv: Int?,
        /** 电芯净充入电流（mA，正=充电，负=插电仍净掉电） */
        val ibatNetMa: Int?,
        val vbusMv: Int?,
        val ibusMa: Int?,
        val batTempC: Double?,
        val boardTempC: Double?,
        /** 当前握手协议码（1=VFCP 2=UFCS 3=PPS 4=PD 5=QC 6=常规 7=Qi 8=无线闪充） */
        val protocolCode: Int?,
        val chargePumpActive: Boolean?,
        val chargePumpCount: Int?,
        val requestedVbusMv: Int?,
        val requestedIbusMa: Int?,
        val contractVbusMv: Int?,
        val contractIbusMa: Int?
    ) {
        /** 电芯实充功率（VBAT × IBAT，与 Scene 同口径，正=净充入） */
        val batteryPowerW: Double?
            get() {
                val v = vbatMv ?: return null
                val i = ibatNetMa ?: return null
                if (v <= 0) return null
                return (v.toDouble() * i.toDouble()) / 1_000_000.0
            }

        val inputPowerW: Double?
            get() {
                val v = vbusMv ?: return null
                val i = ibusMa ?: return null
                if (v <= 0 || i <= 0) return null
                return (v.toDouble() * i.toDouble()) / 1_000_000.0
            }

        val isCharging: Boolean
            get() = status?.equals("Charging", true) == true || status?.equals("Full", true) == true
    }

    private val _state = MutableStateFlow<Telemetry?>(null)
    val state: StateFlow<Telemetry?> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    fun start() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive) {
                pollOnce()
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
    }

    fun isStale(maxAgeMs: Long = 12_000L): Boolean {
        val t = _state.value ?: return true
        return System.currentTimeMillis() - t.timestampMs > maxAgeMs
    }

    private suspend fun pollOnce() {
        val res = RootShell.runScript(LIVE_SCRIPT, timeoutSec = 6L)
        if (!res.isSuccess) return
        val kv = HashMap<String, String>(24)
        for (line in res.stdout.lineSequence()) {
            if (line.startsWith("F:")) {
                val body = line.removePrefix("F:")
                val eq = body.indexOf('=')
                if (eq > 0) kv[body.substring(0, eq)] = body.substring(eq + 1)
            } else {
                val eq = line.indexOf('=')
                if (eq > 0) kv[line.substring(0, eq)] = line.substring(eq + 1)
            }
        }

        val vbatRaw = kv["VBAT"]?.toLongOrNull()
        val vbatMv = when {
            vbatRaw != null && vbatRaw > 100_000L -> (vbatRaw / 1000L).toInt()
            vbatRaw != null && vbatRaw > 0L -> vbatRaw.toInt()
            else -> null
        }
        // vivo 电池节点约定：current_now 负=净充入，正=净放电
        val ibatRaw = kv["IBAT"]?.toLongOrNull()
        val ibatNetMa = when {
            ibatRaw == null -> null
            abs(ibatRaw) > 50_000L -> (-(ibatRaw / 1000L)).toInt()
            else -> (-ibatRaw).toInt()
        }
        val vbusMv = kv["VBUS"]?.toLongOrNull()?.takeIf { it in 3_000..24_000L }?.toInt()
        val ibusMa = kv["IBUS"]?.toLongOrNull()?.takeIf { it in 0..10_000L }?.toInt()
        val batTempC = kv["BTEM"]?.toIntOrNull()?.takeIf { it in -300..1000 }?.let { it / 10.0 }
        val boardTempC = kv["BOARD"]?.toIntOrNull()?.takeIf { it in -300..1100 }?.let { it / 10.0 }
        val fchgEn = kv["ID_BYTE__FCHG_EN"]?.trim()?.toIntOrNull()
        val pumpActive = fchgEn?.let { (it and 0x03) != 0 }

        _state.value = Telemetry(
            timestampMs = System.currentTimeMillis(),
            status = kv["STATUS"]?.trim()?.takeIf { it.isNotBlank() },
            socPct = kv["SOC"]?.trim()?.toIntOrNull()?.takeIf { it in 0..100 },
            vbatMv = vbatMv,
            ibatNetMa = ibatNetMa,
            vbusMv = vbusMv,
            ibusMa = ibusMa,
            batTempC = batTempC,
            boardTempC = boardTempC,
            protocolCode = kv["ID_BYTE__VFCS_PROTOCOL"]?.trim()?.toIntOrNull(),
            chargePumpActive = pumpActive,
            chargePumpCount = kv["ID_BYTE__FCHG_IC_NUM"]?.trim()?.toIntOrNull()?.takeIf { it in 1..4 },
            requestedVbusMv = kv["ID_COMB__FC_REQ_VBUS"]?.trim()?.toIntOrNull()?.takeIf { it in 3000..20000 },
            requestedIbusMa = kv["ID_COMB__FC_REQ_IBUS"]?.trim()?.toIntOrNull()?.takeIf { it in 0..10000 },
            contractVbusMv = kv["ID_INT__ADPT_VBUS"]?.trim()?.toIntOrNull()?.takeIf { it in 3000..20000 },
            contractIbusMa = kv["ID_INT__ADPT_IBUS"]?.trim()?.toIntOrNull()?.takeIf { it in 0..10000 }
        )
    }

    private fun abs(v: Long): Long = if (v < 0) -v else v

    private const val POLL_INTERVAL_MS = 4000L

    /**
     * 轻量只读脚本：battery 5 节点 + cms_class 3 节点 + fuelsummary item/item_ex 与 data/data_ex
     * 拼接后单遍 awk 提取 7 个协议/合同键（与完整采集同源同解析规则）。
     */
    private val LIVE_SCRIPT = """
        S=""; [ -r /sys/class/power_supply/battery/status ] && S=${'$'}(head -n 1 /sys/class/power_supply/battery/status 2>/dev/null | tr -d '\r\n')
        C=""; [ -r /sys/class/power_supply/battery/capacity ] && C=${'$'}(head -n 1 /sys/class/power_supply/battery/capacity 2>/dev/null | tr -d '\r\n')
        BV=""; [ -r /sys/class/power_supply/battery/voltage_now ] && BV=${'$'}(head -n 1 /sys/class/power_supply/battery/voltage_now 2>/dev/null | tr -d '\r\n')
        BI=""; [ -r /sys/class/power_supply/battery/current_now ] && BI=${'$'}(head -n 1 /sys/class/power_supply/battery/current_now 2>/dev/null | tr -d '\r\n')
        BT=""; [ -r /sys/class/power_supply/battery/temp ] && BT=${'$'}(head -n 1 /sys/class/power_supply/battery/temp 2>/dev/null | tr -d '\r\n')
        VB=""; [ -r /sys/class/cms_class/chg_voltage ] && VB=${'$'}(head -n 1 /sys/class/cms_class/chg_voltage 2>/dev/null | tr -d '\r\n')
        IB=""; [ -r /sys/class/cms_class/ibus ] && IB=${'$'}(head -n 1 /sys/class/cms_class/ibus 2>/dev/null | tr -d '\r\n')
        BD=""; [ -r /sys/class/cms_class/primary_board_temp ] && BD=${'$'}(head -n 1 /sys/class/cms_class/primary_board_temp 2>/dev/null | tr -d '\r\n')
        echo "STATUS=${'$'}S"
        echo "SOC=${'$'}C"
        echo "VBAT=${'$'}BV"
        echo "IBAT=${'$'}BI"
        echo "BTEM=${'$'}BT"
        echo "VBUS=${'$'}VB"
        echo "IBUS=${'$'}IB"
        echo "BOARD=${'$'}BD"
        K=${'$'}( (cat /sys/class/fuelsummary/item 2>/dev/null; cat /sys/class/fuelsummary/item_ex 2>/dev/null) | tr -d '\r\n' )
        V=${'$'}( (cat /sys/class/fuelsummary/data 2>/dev/null; cat /sys/class/fuelsummary/data_ex 2>/dev/null) | tr -d '\r\n' )
        printf '%s\n%s\n' "${'$'}K" "${'$'}V" | awk 'NR==1{nk=split(${'$'}0,keys,/ *, */)} NR==2{nv=split(${'$'}0,vals,/ *, */)} END{n=(nk<nv)?nk:nv; for(i=1;i<=n;i++){k=keys[i]; sub(/^ +/,"",k); if(k=="ID_BYTE__VFCS_PROTOCOL"||k=="ID_BYTE__FCHG_EN"||k=="ID_BYTE__FCHG_IC_NUM"||k=="ID_COMB__FC_REQ_VBUS"||k=="ID_COMB__FC_REQ_IBUS"||k=="ID_INT__ADPT_VBUS"||k=="ID_INT__ADPT_IBUS") print "F:"k"="vals[i]}}'
    """.trimIndent()
}
