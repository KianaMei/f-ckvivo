package dev.ganvivo.bgguard.thermal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class ThermalConfCodecTest {

    private val sampleVendorPlain = """
        [policy_type]
        # If permanent= Yes, this policy is still valid after reboot
        permanent= Yes

        [LTF]
        thermal_zone= soc_max
        mode= enabled

        [mtk-skin-control]
        sensor= tz_shell
        max_target_tj= 95000
        trip_tpcb= 48000
        target_tpcb= 50000

        [mtk-cpu-table-mapping]
        mode= enabled
        sensor= tz_shell
        cluster= 2
        threshold= [28000, 34000]
        hysteresis= [2000, 1000]
        freq= [2750000, 2300000]

        [mtk-cpu-isolate]
        mode= enabled
        sensor= tz_shell
        cpu= [cpu4, cpu5, cpu6, cpu7]
        threshold= [54000, 53000, 52000, 50000]

        [mtk-gpu-table-mapping]
        mode= enabled
        sensor= tz_shell
        threshold= [28000, 37000]
        hysteresis= [2000, 1000]
        freq= [1508000, 884000]

        [charger-cooler]
        mode= enabled
        sensor= tz_shell
        threshold= [43900, 44900]
        current= [1800, 1000]

        [thermalhal-threshold]
        type= SKIN
        sensor= tz_shell
        threshold= [38000, 40000, 43000, 46000, 57000, 80000]
    """.trimIndent() + "\n"

    private fun encryptLikeVendor(plain: String): ByteArray {
        val out = ByteArray(plain.length)
        var pos = 0
        for (i in plain.indices) {
            val b = plain[i].code
            if (b == 10 || b == 13) {
                out[i] = b.toByte()
                pos = 0
            } else if (b in 32..122) {
                var c = b + (pos % 10)
                if (c > 122) c -= 91
                out[i] = c.toByte()
                pos++
            } else {
                out[i] = b.toByte()
                pos++
            }
        }
        return out
    }

    @Test
    fun decodeHandlesBothEncryptedAndPlaintextVendorConf() {
        val encrypted = encryptLikeVendor(sampleVendorPlain)
        assertFalse(String(encrypted, StandardCharsets.UTF_8).startsWith("[policy_type]"))

        val decoded = ThermalConfCodec.decodeIfEncrypted(encrypted)
        assertEquals(sampleVendorPlain, decoded)

        val plainAgain = ThermalConfCodec.decodeIfEncrypted(sampleVendorPlain.toByteArray(StandardCharsets.UTF_8))
        assertEquals(sampleVendorPlain, plainAgain)
    }

    @Test
    fun dailySmoothKeepsHardwareGuardsAndStartsWithPlainPolicyHeader() {
        val built = ThermalConfCodec.buildOverrideConf(sampleVendorPlain, ThermalConfCodec.ThermalPreset.DAILY_SMOOTH)
        val firstLine = built.lineSequence().first()
        assertEquals("[policy_type]", firstLine)
        assertEquals("daily_smooth", ThermalConfCodec.readGeneratedPresetId(built))
        assertTrue(built.contains("[LTF]"))
        assertTrue(built.contains("[mtk-skin-control]"))
        assertTrue(built.contains("[mtk-cpu-isolate]"))
        assertTrue(built.contains("[charger-cooler]"))
        assertTrue(built.contains("[thermalhal-threshold]"))
        assertTrue(built.contains("threshold= [38000, 40000, 42000, 44000, 46000, 48000]"))
        assertTrue(built.contains("freq= [1352000, 1196000, 884000, 624000]"))
        assertFalse(built.contains("28000"))
        assertFalse(built.contains("\r"))
    }

    @Test
    fun benchmarkDirectRemovesTableMappingsButKeepsHardwareSafetyGuards() {
        val built = ThermalConfCodec.buildOverrideConf(sampleVendorPlain, ThermalConfCodec.ThermalPreset.BENCHMARK_DIRECT)
        assertEquals("[policy_type]", built.lineSequence().first())
        assertEquals("benchmark_direct", ThermalConfCodec.readGeneratedPresetId(built))
        assertFalse(built.contains("[mtk-cpu-table-mapping]"))
        assertFalse(built.contains("[mtk-gpu-table-mapping]"))
        assertTrue(built.contains("[LTF]"))
        assertTrue(built.contains("[mtk-skin-control]"))
        assertTrue(built.contains("[mtk-cpu-isolate]"))
        assertTrue(built.contains("[charger-cooler]"))
    }

    @Test
    fun parsePerfservAndGpuCeilingExtractExactLimits() {
        val perfserv = "300000 1500000 300000 1500000 300000 1500000 300000 1500000 300000 1800000 300000 1800000 300000 1800000 300000 2300000"
        assertEquals(Triple(1500000, 1800000, 2300000), ThermalConfCodec.parsePerfservCpuCaps(perfserv))

        val gpuStatus = """
            [GPUFREQ-DEBUG] Current Status of GPUFREQ
            [PPM Ceiling]    LimitIndex: 20, Limiter: 12, Priority:  2
        """.trimIndent()
        val oppTable = """
            [00] freq: 1716000, volt:  85000, vsram:  75000
            [20] freq: 1482000, volt:  81000, vsram:  75000
        """.trimIndent()
        assertEquals(Triple(1482000, 1716000, 12), ThermalConfCodec.parseGpuCeiling(gpuStatus, oppTable))
        assertNull(ThermalConfCodec.parseMilliCelsius("-274000"))
        assertEquals(36.106f, ThermalConfCodec.parseMilliCelsius("36106")!!, 0.001f)
    }

    @Test
    fun customThermalCurveClampsRangeAndPreservesGuards() {
        val built = ThermalConfCodec.buildCustomConf(sampleVendorPlain, cpuStartC = 39, gpuStartC = 41)
        assertEquals("[policy_type]", built.lineSequence().first())
        val tag = ThermalConfCodec.readGeneratedPresetId(built)
        assertEquals("custom_39_41", tag)
        assertEquals(39 to 41, ThermalConfCodec.parseCustomPresetTag(tag))
        assertTrue(built.contains("threshold= [39000, 41000, 43000, 45000, 47000]"))
        assertTrue(built.contains("threshold= [41000, 43000, 45000, 47000]"))
        assertTrue(built.contains("[LTF]"))
        assertTrue(built.contains("[mtk-skin-control]"))
        assertTrue(built.contains("[charger-cooler]"))
    }
}
