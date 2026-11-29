package dev.ganvivo.powerinsight.data

import android.content.Context
import android.os.Build

interface PowerCollector {
    suspend fun collectToday(note: String = ""): Result<CollectionBundle>
}

enum class CollectorBackend(val displayName: String) {
    VIVO_PIE("OriginOS PIE + fuelsummary"),
    XIAOMI_HYPEROS("HyperOS / MIUI + xm_power + batterystats"),
    GENERIC_AOSP("AOSP batterystats + netstats + power_supply")
}

// 跨机型自适应调度器：
// - vivo / iQOO（OriginOS）优先走 PiePowerCollector（/data/system/pie + /sys/class/fuelsummary）
// - Xiaomi / Redmi / POCO（HyperOS / MIUI）走 XiaomiPowerCollector（/sys/class/xm_power + /sys/class/qcom-battery + dumpsys batterystats/netstats）
// - 其他 Root Android 设备自动兼容走 XiaomiPowerCollector 的通用 AOSP 降级路径
class AdaptivePowerCollector(context: Context) : PowerCollector {

    private val appContext = context.applicationContext
    private val vivoCollector by lazy { PiePowerCollector(appContext) }
    private val xiaomiCollector by lazy { XiaomiPowerCollector(appContext) }

    val detectedBackend: CollectorBackend by lazy {
        val mfg = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        when {
            mfg.contains("vivo") || brand.contains("vivo") || brand.contains("iqoo") ->
                CollectorBackend.VIVO_PIE
            mfg.contains("xiaomi") || brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") ->
                CollectorBackend.XIAOMI_HYPEROS
            else -> CollectorBackend.GENERIC_AOSP
        }
    }

    override suspend fun collectToday(note: String): Result<CollectionBundle> {
        return when (detectedBackend) {
            CollectorBackend.VIVO_PIE -> vivoCollector.collectToday(note)
            CollectorBackend.XIAOMI_HYPEROS,
            CollectorBackend.GENERIC_AOSP -> xiaomiCollector.collectToday(note)
        }
    }
}
