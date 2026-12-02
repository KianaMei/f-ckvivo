package dev.ganvivo.bgguard.thermal

import java.nio.charset.StandardCharsets

/**
 * 零 Hook MTK thermal_core 原生温控表编解码与合成引擎（纯逻辑，零 Android 依赖）。
 *
 * 依据 PD2545 /vendor/bin/thermal_core 实测机制：
 * 1. exe_change_policy 加载策略 <name> 时先打开 /data/vendor/thermal/<name>，不存在才回退 /vendor/etc/thermal/<name>。
 * 2. 首行严格匹配明文 "[policy_type]" 时直接按明文解析（encrypted_policy = 0），否则走逐行 91-模移位解密。
 * 3. 合成策略始终基于本机真实 `/vendor/etc/thermal/` 策略解密底座，100% 保留硬件级保护段
 *    （[LTF] / [mtk-skin-control] / [mtk-cpu-isolate] / [mtk-apu-table-mapping] / [charger-cooler] / [thermalhal-threshold]），
 *    仅精准调整或移除 [mtk-cpu-table-mapping] 与 [mtk-gpu-table-mapping]。
 */
object ThermalConfCodec {

    const val MARKER_PREFIX = "# generated-by=vivo-bg-guard preset="
    const val HEADER_POLICY_TYPE = "[policy_type]"
    private const val SECTION_CPU_MAP = "mtk-cpu-table-mapping"
    private const val SECTION_GPU_MAP = "mtk-gpu-table-mapping"
    private const val SECTION_SKIN_CTRL = "mtk-skin-control"
    private const val SECTION_LTF = "LTF"

    data class CpuTableSpec(
        val thresholds: List<Int>,
        val hysteresis: List<Int>,
        val cluster2FreqKhz: List<Int>,
        val cluster1FreqKhz: List<Int>,
        val cluster0FreqKhz: List<Int>,
        val sensor: String = "tz_shell"
    ) {
        init {
            val n = thresholds.size
            require(n > 0) { "CPU threshold 不能为空" }
            require(hysteresis.size == n) { "CPU hysteresis 长度不匹配" }
            require(cluster2FreqKhz.size == n) { "CPU cluster2 频率表长度不匹配" }
            require(cluster1FreqKhz.size == n) { "CPU cluster1 频率表长度不匹配" }
            require(cluster0FreqKhz.size == n) { "CPU cluster0 频率表长度不匹配" }
        }
    }

    data class GpuTableSpec(
        val thresholds: List<Int>,
        val hysteresis: List<Int>,
        val freqKhz: List<Int>,
        val sensor: String = "tz_shell"
    ) {
        init {
            val n = thresholds.size
            require(n > 0) { "GPU threshold 不能为空" }
            require(hysteresis.size == n) { "GPU hysteresis 长度不匹配" }
            require(freqKhz.size == n) { "GPU 频率表长度不匹配" }
        }
    }

    enum class ThermalPreset(
        val id: String,
        val title: String,
        val badge: String,
        val summary: String,
        val detail: String,
        val warning: String? = null,
        val cpuTable: CpuTableSpec? = null,
        val gpuTable: GpuTableSpec? = null
    ) {
        STOCK(
            id = "stock",
            title = "原厂默认",
            badge = "出厂",
            summary = "清除覆写，100% 回归 /vendor/etc/thermal/ 原厂策略",
            detail = "壳温 28°C 起步降频，34°C 约锁频 55%，37°C GPU 降半至 884 MHz。"
        ),
        DAILY_SMOOTH(
            id = "daily_smooth",
            title = "日常丝滑",
            badge = "推荐",
            summary = "38°C 以下满血不锁频，专治抖音与日常滑动卡顿",
            detail = "CPU <38°C 满频，38°C→2.5/3.0/3.5 GHz，44°C+ 温和回落；GPU <40°C 满频，40°C→1352 MHz。",
            cpuTable = CpuTableSpec(
                thresholds = listOf(38000, 40000, 42000, 44000, 46000, 48000),
                hysteresis = listOf(2000, 1000, 1000, 1000, 1000, 1000),
                cluster2FreqKhz = listOf(3500000, 3000000, 2450000, 1850000, 1400000, 900000),
                cluster1FreqKhz = listOf(3000000, 2600000, 2200000, 1700000, 1200000, 800000),
                cluster0FreqKhz = listOf(2500000, 2200000, 1800000, 1400000, 1000000, 700000)
            ),
            gpuTable = GpuTableSpec(
                thresholds = listOf(40000, 42000, 44000, 46000),
                hysteresis = listOf(2000, 1000, 1000, 1000),
                freqKhz = listOf(1352000, 1196000, 884000, 624000)
            )
        ),
        PERFORMANCE(
            id = "performance",
            title = "高能持久",
            badge = "进阶",
            summary = "41°C 才起步温和降频，适合直播、录屏与重度多任务",
            detail = "CPU <41°C 满频，41°C→2.5/3.0/3.5 GHz，45°C→1.8/2.0/2.3 GHz；GPU <42°C 满频，42°C→1482 MHz。",
            warning = "重负载连续使用时壳温会略高于日常档，仍保留原厂 48°C 壳温与 95°C 结温兜底。",
            cpuTable = CpuTableSpec(
                thresholds = listOf(41000, 43000, 45000, 47000, 49000),
                hysteresis = listOf(2000, 1000, 1000, 1000, 1000),
                cluster2FreqKhz = listOf(3500000, 2900000, 2300000, 1700000, 1100000),
                cluster1FreqKhz = listOf(3000000, 2500000, 2000000, 1500000, 1000000),
                cluster0FreqKhz = listOf(2500000, 2200000, 1800000, 1300000, 900000)
            ),
            gpuTable = GpuTableSpec(
                thresholds = listOf(42000, 44000, 46000, 48000),
                hysteresis = listOf(2000, 1000, 1000, 1000),
                freqKhz = listOf(1482000, 1196000, 884000, 624000)
            )
        ),
        BENCHMARK_DIRECT(
            id = "benchmark_direct",
            title = "跑分直通",
            badge = "鲁大师同款",
            summary = "移除 CPU/GPU 表限频，无需伪装包名或 Hook system_server",
            detail = "直接下发与原厂 thermal_policy_08（鲁大师档）等效的无表策略，但完整保留原厂 [LTF]、[mtk-skin-control] 与 [charger-cooler] 硬件防烧兜底。",
            warning = "无中温缓冲阶梯，连续重负载可能明显发热，建议仅在跑分或短时极限测试时开启。",
            cpuTable = null,
            gpuTable = null
        );

        companion object {
            fun fromId(id: String?): ThermalPreset? = entries.firstOrNull { it.id == id }
        }
    }

    enum class OverrideOrigin {
        STOCK,
        APP_MANAGED,
        EXTERNAL
    }

    data class LiveTelemetry(
        val supported: Boolean = false,
        val thermalCorePid: Int = 0,
        val thermalIntfReady: Boolean = false,
        val currentPolicyFile: String = "",
        val overrideOrigin: OverrideOrigin = OverrideOrigin.STOCK,
        val activePreset: ThermalPreset? = ThermalPreset.STOCK,
        val customCpuStartC: Int? = null,
        val customGpuStartC: Int? = null,
        val douyinOverrideManaged: Boolean = false,
        val boost07OverrideManaged: Boolean = false,
        val shellTempC: Float? = null,
        val socTempC: Float? = null,
        val batteryTempC: Float? = null,
        val cpu0CapKhz: Int = 0,
        val cpu4CapKhz: Int = 0,
        val cpu7CapKhz: Int = 0,
        val cpu0MaxKhz: Int = 2700000,
        val cpu4MaxKhz: Int = 3500000,
        val cpu7MaxKhz: Int = 4210000,
        val gpuCapKhz: Int = 0,
        val gpuMaxKhz: Int = 1716000,
        val gpuLimiterId: Int = -1
    )

    /**
     * 解码 `/vendor/etc/thermal/` 下的策略文件（自动兼容明文与原厂逐行 91-模移位密文）。
     */
    fun decodeIfEncrypted(raw: ByteArray): String {
        require(raw.isNotEmpty()) { "温控配置内容为空" }
        val offset = if (raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte()) {
            3
        } else {
            0
        }
        val plainCandidate = String(raw, offset, raw.size - offset, StandardCharsets.UTF_8)
        if (firstNonEmptyLine(plainCandidate) == HEADER_POLICY_TYPE) {
            return normalizeNewlines(plainCandidate)
        }

        val sb = StringBuilder(raw.size - offset)
        var linePos = 0
        for (i in offset until raw.size) {
            val b = raw[i].toInt() and 0xFF
            if (b == 10 || b == 13) {
                sb.append(b.toChar())
                linePos = 0
                continue
            }
            val decoded = if (b in 32..122) {
                var c = b - (linePos % 10)
                if (c < 32) c += 91
                c
            } else {
                b
            }
            sb.append(decoded.toChar())
            linePos++
        }
        val decodedText = normalizeNewlines(sb.toString())
        require(firstNonEmptyLine(decodedText) == HEADER_POLICY_TYPE) {
            "无法识别原厂温控文件格式（缺少 $HEADER_POLICY_TYPE 头）"
        }
        return decodedText
    }

    /**
     * 从覆写文件头部文本提取本应用写入的预设 ID；若无标记返回 null。
     */
    fun readGeneratedPresetId(headerText: String?): String? {
        if (headerText.isNullOrBlank()) return null
        for (rawLine in headerText.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith(MARKER_PREFIX)) {
                return line.removePrefix(MARKER_PREFIX).trim().takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    fun parseCustomPresetTag(presetId: String?): Pair<Int, Int>? {
        if (presetId == null) return null
        val m = Regex("""^custom_(\d{2})_(\d{2})$""").matchEntire(presetId.trim()) ?: return null
        val cpu = m.groupValues[1].toIntOrNull() ?: return null
        val gpu = m.groupValues[2].toIntOrNull() ?: return null
        return cpu to gpu
    }

    /**
     * 基于自定义 CPU/GPU 壳温起步点（34~45°C / 35~46°C）生成安全阶梯温控配置。
     */
    fun buildCustomConf(vendorPlainConf: String, cpuStartC: Int, gpuStartC: Int): String {
        val cStart = cpuStartC.coerceIn(34, 45)
        val gStart = gpuStartC.coerceIn(35, 46)
        val cpuTh = listOf(0, 2, 4, 6, 8).map { (cStart + it).coerceAtMost(50) * 1000 }
        val gpuTh = listOf(0, 2, 4, 6).map { (gStart + it).coerceAtMost(50) * 1000 }
        val cpuSpec = CpuTableSpec(
            thresholds = cpuTh,
            hysteresis = listOf(2000, 1000, 1000, 1000, 1000),
            cluster2FreqKhz = listOf(3500000, 2900000, 2300000, 1700000, 1100000),
            cluster1FreqKhz = listOf(3000000, 2500000, 2000000, 1500000, 1000000),
            cluster0FreqKhz = listOf(2500000, 2200000, 1800000, 1300000, 900000)
        )
        val gpuSpec = GpuTableSpec(
            thresholds = gpuTh,
            hysteresis = listOf(2000, 1000, 1000, 1000),
            freqKhz = listOf(1482000, 1196000, 884000, 624000)
        )
        val markerId = "custom_${cStart}_${gStart}"
        return buildOverrideConfWithTables(vendorPlainConf, markerId, cpuSpec, gpuSpec)
    }

    /**
     * 基于本机原厂明文配置生成目标档位的明文覆写文件。
     * 严格保证：
     * 1. 首行精确为 "[policy_type]"（供 thermal_core 走原生明文解析分支）。
     * 2. 完整保留原厂 [LTF] / [mtk-skin-control] / [mtk-cpu-isolate] / [charger-cooler] / [thermalhal-threshold] 等安全段。
     * 3. 仅替换或移除 [mtk-cpu-table-mapping] 与 [mtk-gpu-table-mapping]。
     */
    fun buildOverrideConf(vendorPlainConf: String, preset: ThermalPreset): String {
        require(preset != ThermalPreset.STOCK) { "原厂默认无需生成覆写文件" }
        return buildOverrideConfWithTables(vendorPlainConf, preset.id, preset.cpuTable, preset.gpuTable)
    }

    private fun buildOverrideConfWithTables(
        vendorPlainConf: String,
        markerId: String,
        cpuTable: CpuTableSpec?,
        gpuTable: GpuTableSpec?
    ): String {
        val normalized = normalizeNewlines(vendorPlainConf)
        val sections = splitSections(normalized)
        require(sections.isNotEmpty() && sections[0].name == "policy_type") {
            "原厂温控缺少 [policy_type] 起始段"
        }
        val hasHardwareGuard = sections.any { it.name == SECTION_LTF || it.name == SECTION_SKIN_CTRL }
        require(hasHardwareGuard) { "原厂温控缺少 LTF / mtk-skin-control 硬件保护段，已中止生成" }

        val out = StringBuilder(normalized.length + 512)
        var tablesInserted = false

        fun appendPresetTables() {
            if (tablesInserted) return
            tablesInserted = true
            cpuTable?.let { cpu ->
                appendCpuSection(out, 2, cpu.sensor, cpu.thresholds, cpu.hysteresis, cpu.cluster2FreqKhz)
                appendCpuSection(out, 1, cpu.sensor, cpu.thresholds, cpu.hysteresis, cpu.cluster1FreqKhz)
                appendCpuSection(out, 0, cpu.sensor, cpu.thresholds, cpu.hysteresis, cpu.cluster0FreqKhz)
            }
            gpuTable?.let { gpu ->
                appendGpuSection(out, gpu.sensor, gpu.thresholds, gpu.hysteresis, gpu.freqKhz)
            }
        }

        for (sec in sections) {
            if (sec.name == SECTION_CPU_MAP || sec.name == SECTION_GPU_MAP) {
                continue
            }
            if (sec.name == "policy_type") {
                out.append(HEADER_POLICY_TYPE).append('\n')
                out.append(MARKER_PREFIX).append(markerId).append('\n')
                for (line in sec.bodyLines) {
                    if (!line.trim().startsWith(MARKER_PREFIX)) {
                        out.append(line).append('\n')
                    }
                }
                if (!out.endsWith("\n\n")) out.append('\n')
                continue
            }

            out.append('[').append(sec.name).append("]\n")
            for (line in sec.bodyLines) {
                out.append(line).append('\n')
            }
            if (!out.endsWith("\n\n")) out.append('\n')

            if (sec.name == SECTION_SKIN_CTRL) {
                appendPresetTables()
            }
        }
        appendPresetTables()

        return out.toString()
    }

    /**
     * 解析 `/proc/powerhal_cpu_ctrl/perfserv_freq`（16 个整数，奇数为 8 核上限）。
     * 返回 Triple(Policy0MaxKhz, Policy4MaxKhz, Policy7MaxKhz)。
     */
    fun parsePerfservCpuCaps(raw: String?): Triple<Int, Int, Int> {
        if (raw.isNullOrBlank()) return Triple(0, 0, 0)
        val nums = raw.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
        if (nums.size < 16) return Triple(0, 0, 0)
        return Triple(nums[1], nums[9], nums[15])
    }

    /**
     * 解析 `/proc/gpufreqv2/gpufreq_status` 与 `gpu_working_opp_table`，返回 Triple(capKhz, maxKhz, limiterId)。
     */
    fun parseGpuCeiling(statusRaw: String?, oppTableRaw: String?): Triple<Int, Int, Int> {
        val oppByIndex = LinkedHashMap<Int, Int>()
        if (!oppTableRaw.isNullOrBlank()) {
            val rowRegex = Regex("""\[(\d+)]\s*freq:\s*(\d+)""")
            for (line in oppTableRaw.lineSequence()) {
                val m = rowRegex.find(line) ?: continue
                val idx = m.groupValues[1].toIntOrNull() ?: continue
                val freq = m.groupValues[2].toIntOrNull() ?: continue
                oppByIndex[idx] = freq
            }
        }
        val maxKhz = oppByIndex[0] ?: 1716000
        if (statusRaw.isNullOrBlank()) return Triple(0, maxKhz, -1)

        val ceilingRegex = Regex("""\[PPM Ceiling]\s*LimitIndex:\s*(-?\d+),\s*Limiter:\s*(-?\d+)""")
        val match = ceilingRegex.find(statusRaw) ?: return Triple(maxKhz, maxKhz, -1)
        val limitIdx = match.groupValues[1].toIntOrNull() ?: -1
        val limiterId = match.groupValues[2].toIntOrNull() ?: -1
        val capKhz = if (limitIdx <= 0) {
            maxKhz
        } else {
            oppByIndex[limitIdx] ?: maxKhz
        }
        return Triple(capKhz, maxKhz, limiterId)
    }

    fun parseMilliCelsius(raw: String?): Float? {
        val v = raw?.trim()?.toIntOrNull() ?: return null
        if (v <= -100000 || v > 150000) return null
        return v / 1000f
    }

    private data class ConfSection(val name: String, val bodyLines: List<String>)

    private fun splitSections(text: String): List<ConfSection> {
        val sections = ArrayList<ConfSection>()
        var currentName: String? = null
        var currentBody = ArrayList<String>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
                if (currentName != null) {
                    sections.add(ConfSection(currentName, trimTrailingBlanks(currentBody)))
                }
                currentName = trimmed.substring(1, trimmed.length - 1)
                currentBody = ArrayList()
            } else if (currentName != null) {
                currentBody.add(line)
            }
        }
        if (currentName != null) {
            sections.add(ConfSection(currentName, trimTrailingBlanks(currentBody)))
        }
        return sections
    }

    private fun trimTrailingBlanks(lines: List<String>): List<String> {
        var end = lines.size
        while (end > 0 && lines[end - 1].isBlank()) end--
        return lines.subList(0, end)
    }

    private fun appendCpuSection(
        out: StringBuilder,
        cluster: Int,
        sensor: String,
        thresholds: List<Int>,
        hysteresis: List<Int>,
        freq: List<Int>
    ) {
        out.append('[').append(SECTION_CPU_MAP).append("]\n")
        out.append("mode= enabled\n")
        out.append("sensor= ").append(sensor).append('\n')
        out.append("cluster= ").append(cluster).append('\n')
        out.append("threshold= ").append(formatIntArray(thresholds)).append('\n')
        out.append("hysteresis= ").append(formatIntArray(hysteresis)).append('\n')
        out.append("freq= ").append(formatIntArray(freq)).append("\n\n")
    }

    private fun appendGpuSection(
        out: StringBuilder,
        sensor: String,
        thresholds: List<Int>,
        hysteresis: List<Int>,
        freq: List<Int>
    ) {
        out.append('[').append(SECTION_GPU_MAP).append("]\n")
        out.append("mode= enabled\n")
        out.append("sensor= ").append(sensor).append('\n')
        out.append("threshold= ").append(formatIntArray(thresholds)).append('\n')
        out.append("hysteresis= ").append(formatIntArray(hysteresis)).append('\n')
        out.append("freq= ").append(formatIntArray(freq)).append("\n\n")
    }

    private fun formatIntArray(values: List<Int>): String =
        values.joinToString(prefix = "[", separator = ", ", postfix = "]")

    private fun firstNonEmptyLine(text: String): String =
        text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

    private fun normalizeNewlines(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n')
}
