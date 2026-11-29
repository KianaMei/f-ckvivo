package dev.ganvivo.powerinsight.boost

enum class BoostMode(
    val wireId: String,
    val shortLabel: String,
    val title: String,
    val summary: String
) {
    STOCK(
        wireId = "STOCK",
        shortLabel = "原厂",
        title = "原厂模式",
        summary = "所有内核覆盖节点归零，100% 交还系统原厂策略"
    ),
    CONSERVATIVE(
        wireId = "CONSERVATIVE",
        shortLabel = "温和提速",
        title = "温和提速（推荐）",
        summary = "主板温控低温偏置（28–33.5℃），解除亮屏主板限流并完整保留电芯阶梯/USB/CV 保护"
    ),
    PRECISE(
        wireId = "PRECISE",
        shortLabel = "精准+9V",
        title = "精准提速 + 9V 解锁",
        summary = "闪充强覆写 DCHG_FCC 并联动低温偏置；普通 9V 降压头解锁 1.3A 硬顶并带压降保护"
    );

    companion object {
        fun fromWireId(id: String?): BoostMode =
            entries.firstOrNull { it.wireId == id } ?: STOCK
    }
}

enum class ActiveOverrideAction(val wireId: String, val label: String) {
    NONE("NONE", "原厂运行"),
    BOARD_TEMP_BIAS("BOARD_TEMP_BIAS", "主板温控偏置中"),
    FCHG_FCC_OVERRIDE("FCHG_FCC_OVERRIDE", "闪充动态钳位中"),
    BUCK_9V_LOCK("BUCK_9V_LOCK", "普通 9V 解锁中"),
    COOLDOWN_STOCK("COOLDOWN_STOCK", "高温冷却保护（已还原原厂）"),
    SAFE_HOLD_STOCK("SAFE_HOLD_STOCK", "条件外待机（原厂）");

    companion object {
        fun fromWireId(id: String?): ActiveOverrideAction =
            entries.firstOrNull { it.wireId == id } ?: NONE
    }
}

/**
 * 亮屏充电提速配置。
 * 所有高危上限均在 sanitize() 与 Root Watchdog 脚本中做双重不可突破硬钳位。
 */
data class BoostConfig(
    val mode: BoostMode = BoostMode.STOCK,
    /** 电池温度停提阈值（单位 0.1℃，默认 40.5℃，硬上限 42.0℃） */
    val maxBatTempT10: Int = 405,
    /** 真实主板 ap_ntc 停提阈值（单位 0.1℃，默认 43.5℃，硬上限 45.0℃） */
    val maxBoardTempT10: Int = 435,
    /** 充电 IC charger_ntc 停提阈值（单位 0.1℃，默认 52.0℃，硬上限 56.0℃） */
    val maxChargerTempT10: Int = 520,
    /** USB 接口温度停提阈值（单位 0.1℃，默认 45.0℃，硬上限 48.0℃） */
    val maxUsbTempT10: Int = 450,
    /** 最高允许提速电量（默认 85%，硬上限 88%，绝不干预高电量 CV 末端） */
    val maxSocPct: Int = 85,
    /** 精准模式下电荷泵闪充目标电池电流（mA，默认 6500mA，硬上限 7500mA） */
    val fchgTargetMa: Int = 6500,
    /** 精准模式下是否对普通 9V 降压头解锁 1.3A 硬顶 */
    val enable9vBuckUnlock: Boolean = true,
    /** 普通 9V 降压头输入电流上限 AICR（mA，默认 1800mA≈16.2W，硬上限 1900mA） */
    val buck9vAicrMa: Int = 1800,
    /** 普通 9V 降压头电池电流上限 ICC（mA，默认 3400mA，硬上限 3500mA） */
    val buck9vIccMa: Int = 3400,
    /** 单次提速最长持续时间（分钟，默认 90 分钟，硬上限 180 分钟，超时自动恢复原厂） */
    val sessionMaxMinutes: Int = 90
) {
    fun sanitize(): BoostConfig = copy(
        maxBatTempT10 = maxBatTempT10.coerceIn(HARD_MIN_BAT_T10, HARD_MAX_BAT_T10),
        maxBoardTempT10 = maxBoardTempT10.coerceIn(HARD_MIN_BOARD_T10, HARD_MAX_BOARD_T10),
        maxChargerTempT10 = maxChargerTempT10.coerceIn(HARD_MIN_CHG_T10, HARD_MAX_CHG_T10),
        maxUsbTempT10 = maxUsbTempT10.coerceIn(HARD_MIN_USB_T10, HARD_MAX_USB_T10),
        maxSocPct = maxSocPct.coerceIn(HARD_MIN_SOC, HARD_MAX_SOC),
        fchgTargetMa = fchgTargetMa.coerceIn(HARD_MIN_FCHG_MA, HARD_MAX_FCHG_MA),
        buck9vAicrMa = buck9vAicrMa.coerceIn(HARD_MIN_BUCK_AICR_MA, HARD_MAX_BUCK_AICR_MA),
        buck9vIccMa = buck9vIccMa.coerceIn(HARD_MIN_BUCK_ICC_MA, HARD_MAX_BUCK_ICC_MA),
        sessionMaxMinutes = sessionMaxMinutes.coerceIn(HARD_MIN_SESSION_MIN, HARD_MAX_SESSION_MIN)
    )

    companion object {
        const val HARD_MIN_BAT_T10 = 370
        const val HARD_MAX_BAT_T10 = 420
        const val HARD_MIN_BOARD_T10 = 390
        const val HARD_MAX_BOARD_T10 = 450
        const val HARD_MIN_CHG_T10 = 460
        const val HARD_MAX_CHG_T10 = 560
        const val HARD_MIN_USB_T10 = 400
        const val HARD_MAX_USB_T10 = 480
        const val HARD_MIN_SOC = 65
        const val HARD_MAX_SOC = 88
        const val HARD_MIN_FCHG_MA = 3500
        const val HARD_MAX_FCHG_MA = 7500
        const val HARD_MIN_BUCK_AICR_MA = 1400
        const val HARD_MAX_BUCK_AICR_MA = 1900
        const val HARD_MIN_BUCK_ICC_MA = 2200
        const val HARD_MAX_BUCK_ICC_MA = 3500
        const val HARD_MIN_SESSION_MIN = 15
        const val HARD_MAX_SESSION_MIN = 180
    }
}

data class BoostCapabilities(
    val checked: Boolean = false,
    val rootGranted: Boolean = false,
    val hasFchgNode: Boolean = false,
    val hasBoardTempNode: Boolean = false,
    val hasBuckLockNode: Boolean = false,
    val hasRealApNtc: Boolean = false,
    val hasDebugfsVotables: Boolean = false,
    val apNtcPath: String = "",
    val chgNtcPath: String = "",
    val debugfsPath: String = ""
) {
    val supportsConservative: Boolean get() = rootGranted && hasBoardTempNode && hasRealApNtc
    val supportsPreciseFlash: Boolean get() = rootGranted && hasFchgNode && hasDebugfsVotables
    val supportsPreciseBuck9v: Boolean get() = rootGranted && hasBuckLockNode && hasDebugfsVotables
    val isSupported: Boolean get() = supportsConservative || supportsPreciseFlash
}

data class BoostRuntimeState(
    val serviceRunning: Boolean = false,
    val overlayVisible: Boolean = false,
    val watchdogAlive: Boolean = false,
    val capabilities: BoostCapabilities = BoostCapabilities(),
    val configuredMode: BoostMode = BoostMode.STOCK,
    val activeAction: ActiveOverrideAction = ActiveOverrideAction.NONE,
    val appliedDetail: String = "原厂运行",
    val statusReason: String = "未启动守护",
    val isCharging: Boolean = false,
    val isScreenOn: Boolean = true,
    val isWireless: Boolean = false,
    val isFlashCharge: Boolean = false,
    val socPct: Int? = null,
    val vbusMv: Int? = null,
    val ibusMa: Int? = null,
    val ibatMa: Int? = null,
    val vbatMv: Int? = null,
    val tbatC: Double? = null,
    val realBoardTempC: Double? = null,
    val reportedBoardTempC: Double? = null,
    val chargerTempC: Double? = null,
    val usbConnTempC: Double? = null,
    val normalChgLimitMa: Int? = null,
    val intellChgLimitMa: Int? = null,
    val safeIbatCapMa: Int? = null,
    val safeDchgCapMa: Int? = null,
    val effectiveDchgMa: Int? = null,
    val effectiveFccMa: Int? = null,
    val effectiveIclMa: Int? = null,
    val limitingVoter: String = "",
    val cooldownActive: Boolean = false,
    val buckDroopLocked: Boolean = false,
    val sessionRemainingSec: Int = 0,
    val lastUpdatedMs: Long = 0L,
    val lastError: String? = null
) {
    val inputPowerW: Double?
        get() {
            val v = vbusMv ?: return null
            val i = ibusMa ?: return null
            if (v <= 0 || i <= 0) return null
            return (v.toDouble() * i.toDouble()) / 1_000_000.0
        }

    /**
     * 电芯净充入功率（VBAT × IBAT，与 Scene 读 /sys/class/power_supply/battery 同口径）。
     * 正值表示净充入电芯，负值表示插电但整机负载过高仍在净掉电。
     */
    val batteryPowerW: Double?
        get() {
            val v = vbatMv ?: return null
            val i = ibatMa ?: return null
            if (v <= 0) return null
            return (v.toDouble() * i.toDouble()) / 1_000_000.0
        }

    /** 胶囊与主标题优先显示电芯实充功率（与 Scene 同口径），避免拿总线输入功率误导。 */
    val displayPowerW: Double?
        get() = batteryPowerW ?: inputPowerW

    val isActivelyBoosting: Boolean
        get() = activeAction == ActiveOverrideAction.BOARD_TEMP_BIAS ||
            activeAction == ActiveOverrideAction.FCHG_FCC_OVERRIDE ||
            activeAction == ActiveOverrideAction.BUCK_9V_LOCK
}
