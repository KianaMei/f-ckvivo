package dev.ganvivo.bgguard

import org.junit.Assert.assertEquals
import org.junit.Test

class RmsReceiptTest {
    private val qq = "com.tencent.mobileqq"
    private val selected = ConfigSnapshot(ironPackages = setOf(qq))
    private val receipt = RmsReceipt(4117, BuildConfig.VERSION_NAME, selected, persisted = true, forceStopReady = true)

    @Test fun mainProcessAloneCannotConfirmQq() {
        assertEquals(RmsStatus.MAIN_ONLY, RmsStatus.fromReply(12121, null, selected))
        assertEquals(RmsStatus.WAITING, RmsStatus.fromReply(0, null, selected))
    }

    @Test fun upgradeReusesTheLocalV1SelectionUntilRmsHasStoredIt() {
        val v1 = GuardConfig.parse("""{"v":1,"master":true,"iron":["$qq"],"std":[],"excl":[]}""")
        val local = ConfigSnapshot.fromGuardConfig(v1)
        assertEquals(selected, local)
        assertEquals(RmsStatus.CONFIG_PENDING, RmsStatus.fromReply(0, receipt.copy(config = ConfigSnapshot()), local))
        assertEquals(RmsStatus.CONFIG_PENDING, RmsStatus.fromReply(0, receipt.copy(persisted = false), local))
        assertEquals(RmsStatus.CONFIRMED, RmsStatus.fromReply(0, receipt, local))
    }

    @Test fun staleProcessMissingHooksAndStaleEditsStayUnconfirmed() {
        assertEquals(RmsStatus.OLD_VERSION, RmsStatus.fromReply(0, receipt.copy(version = "0.2.0"), selected))
        assertEquals(RmsStatus.HOOK_MISSING, RmsStatus.fromReply(0, receipt.copy(forceStopReady = false), selected))
        assertEquals(RmsStatus.CONFIG_PENDING, RmsStatus.fromReply(0, receipt, selected.copy(masterEnabled = false)))
    }

    @Test fun freshInstallReadsTheRmsConfigurationAndRequiresAReply() {
        assertEquals(RmsStatus.CONFIG_PENDING, RmsStatus.fromReply(0, receipt.copy(persisted = false), null))
        assertEquals(RmsStatus.CONFIG_PENDING, RmsStatus.fromReply(0, receipt.copy(config = null), null))
    }
}
