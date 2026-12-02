package dev.ganvivo.bgguard.root

import dev.ganvivo.bgguard.LibXposedEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScopeRestarterTest {

    @Test
    fun whitelistMatchesFourZeroSystemServerScopes() {
        assertEquals(
            setOf(
                LibXposedEntry.TARGET_PKG,
                LibXposedEntry.PKG_INSTALLER,
                LibXposedEntry.PKG_IQOO_SECURE,
                LibXposedEntry.PKG_SAFECENTER
            ),
            ScopeRestarter.ALLOWED_PACKAGES
        )
        assertTrue(ScopeRestarter.isAllowedScope(LibXposedEntry.TARGET_PKG))
        assertTrue(ScopeRestarter.isAllowedScope(LibXposedEntry.PKG_INSTALLER))
        assertFalse(ScopeRestarter.isAllowedScope("system_server"))
        assertFalse(ScopeRestarter.isAllowedScope("com.android.systemui"))
        assertFalse(ScopeRestarter.isAllowedScope(ScopeRestarter.OWN_PACKAGE))
    }

    @Test
    fun forbiddenGuardBlocksCoreDaemonsAndSubprocesses() {
        assertTrue(ScopeRestarter.isForbiddenProcessName("system_server"))
        assertTrue(ScopeRestarter.isForbiddenProcessName("zygote64"))
        assertTrue(ScopeRestarter.isForbiddenProcessName("lspd"))
        assertTrue(ScopeRestarter.isForbiddenProcessName("dev.ganvivo.bgguard:bg"))
        assertFalse(ScopeRestarter.isForbiddenProcessName("com.vivo.sps:rms"))
    }

    @Test
    fun killScriptUsesExactProcMatchAndNeverCallsPkillOrForceStop() {
        val script = ScopeRestarter.buildKillScript(
            listOf(LibXposedEntry.TARGET_PKG, LibXposedEntry.PKG_IQOO_SECURE),
            myPid = 12345
        )
        assertTrue(script.contains("MY_PID=12345"))
        assertTrue(script.contains("kill -9 \"\$pid\""))
        assertTrue(script.contains("system_server|system_server:*"))
        assertFalse(script.contains("pkill"))
        assertFalse(script.contains("killall"))
        assertFalse(script.contains("force-stop"))
        assertFalse(script.contains("setprop"))
    }

    @Test
    fun parseInspectAndKillOutputsFormatAccurately() {
        val inspectOut = """
            PROC|com.vivo.sps|4117|com.vivo.sps
            PROC|com.vivo.sps|4280|com.vivo.sps:rms
            PROC|com.iqoo.secure|5010|com.iqoo.secure
            DONE
        """.trimIndent()
        val parsed = ScopeRestarter.parseInspectOutput(inspectOut)
        assertEquals(listOf("4117", "4280(:rms)"), parsed[LibXposedEntry.TARGET_PKG])
        assertEquals(listOf("5010"), parsed[LibXposedEntry.PKG_IQOO_SECURE])
        assertEquals(emptyList<String>(), parsed[LibXposedEntry.PKG_INSTALLER])

        val killOut = """
            KILLED|com.vivo.sps|4117|com.vivo.sps
            KILLED|com.vivo.sps|4280|com.vivo.sps:rms
            DONE
        """.trimIndent()
        val outcome = ScopeRestarter.parseKillOutput(listOf(LibXposedEntry.TARGET_PKG), killOut, 0)
        assertTrue(outcome.ok)
        assertEquals(2, outcome.killedCount)
        assertTrue(outcome.summary.contains("4117,4280"))
    }
}
