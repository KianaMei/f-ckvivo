package dev.ganvivo.bgguard

import android.app.Activity
import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ControlDeliveryTest {
    private val qq = "com.tencent.mobileqq"
    private val selection = ConfigSnapshot(ironPackages = setOf(qq)).toGuardConfig().toJsonString()

    private class Outgoing(val intent: Intent, val options: Bundle, val callback: BroadcastReceiver) {
        fun reply(results: Bundle, code: Int) {
            val pending = Shadow.newInstanceOf(BroadcastReceiver.PendingResult::class.java)
            ReflectionHelpers.setField(pending, "mResultExtras", results)
            ReflectionHelpers.setField(pending, "mResultCode", code)
            ReflectionHelpers.setField(callback, "mPendingResult", pending)
            callback.onReceive(RuntimeEnvironment.getApplication(), intent)
        }
    }

    private val outgoing = mutableListOf<Outgoing>()
    private var failCommit = false
    private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val real = super.getSharedPreferences(name, mode)
            return object : SharedPreferences by real {
                override fun edit(): SharedPreferences.Editor {
                    val editor = real.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun putString(key: String, value: String?) = apply { editor.putString(key, value) }
                        override fun putBoolean(key: String, value: Boolean) = apply { editor.putBoolean(key, value) }
                        override fun commit(): Boolean = editor.commit() && !failCommit
                    }
                }
            }
        }
        override fun sendOrderedBroadcast(intent: Intent, permission: String?, options: Bundle?,
            resultReceiver: BroadcastReceiver?, scheduler: Handler?, initialCode: Int, initialData: String?, initialExtras: Bundle?) {
            outgoing += Outgoing(intent, requireNotNull(options), requireNotNull(resultReceiver))
        }
    }
    private fun controller() = BgGuardController(context, CoroutineScope(Job().apply { cancel() }))

    private fun finishLocalWrites() {
        val writer = ReflectionHelpers.getStaticField<ExecutorService>(BgGuardController::class.java, "configWriter")
        writer.submit { }.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun receipt(pid: Int, raw: String, saved: Boolean) = Bundle().apply {
        putInt("pid", pid)
        putString("version", BuildConfig.VERSION_NAME)
        putString("config_json", raw)
        putBoolean("config_persisted", saved)
        putBoolean("force_stop_ready", true)
    }

    @Test fun refreshMigratesOldPreferenceWithSharedIdentityAndConfirmsOnlyTheNewReply() {
        context.getSharedPreferences("bg_guard_prefs", 0).edit().putString("cfg_json", selection).commit()
        val controller = controller()
        controller.refresh(false)
        val query = outgoing.single()
        assertTrue(BroadcastOptions.fromBundle(query.options).isShareIdentityEnabled)
        assertEquals(LibXposedEntry.TARGET_PKG, query.intent.`package`)
        assertTrue(query.intent.flags and Intent.FLAG_RECEIVER_REGISTERED_ONLY != 0)
        val old = Bundle().apply { putBundle(LibXposedEntry.RMS_PROCESS, receipt(4117, GuardConfig().toJsonString(), false)) }
        query.reply(old, Activity.RESULT_OK)
        val sync = outgoing.last()
        assertEquals(ControlResponder.CMD_SYNC_CONFIG, sync.intent.getStringExtra(ControlResponder.EXTRA_CMD))
        assertTrue(sync.intent.getLongExtra(ControlResponder.EXTRA_CONFIG_SEQUENCE, 0) > 0)
        assertTrue(GuardConfig.parse(sync.intent.getStringExtra(ControlResponder.EXTRA_CONFIG_JSON)).ironPackages.contains(qq))
        assertEquals(RmsStatus.CONFIG_PENDING, controller.state.value.rmsStatus)
        val current = Bundle().apply { putBundle(LibXposedEntry.RMS_PROCESS, receipt(4117, selection, true)) }
        sync.reply(current, Activity.RESULT_OK)
        query.reply(old, Activity.RESULT_OK)
        assertEquals(RmsStatus.CONFIRMED, controller.state.value.rmsStatus)
        assertFalse(controller.state.value.mainVersionMatches)
    }

    @Test fun mainOnlyEventsSurviveRefreshAndTwoProcessEventsWithEqualTimeAndSequenceRemainDistinct() {
        val controller = controller()
        val event = "123|1|BLOCKED_IRON|$qq|2|2048|force_stop|power"
        val main = receipt(12121, selection, true).apply { putStringArrayList("events", arrayListOf(event)) }
        val results = Bundle().apply { putBundle(LibXposedEntry.TARGET_PKG, main) }
        controller.refresh(false)
        outgoing.last().reply(results, Activity.RESULT_CANCELED)
        assertEquals(RmsStatus.MAIN_ONLY, controller.state.value.rmsStatus)
        assertEquals(1, controller.state.value.logs.size)
        results.putBundle(LibXposedEntry.RMS_PROCESS, receipt(4117, selection, true).apply {
            putStringArrayList("events", arrayListOf(event))
        })
        controller.refresh(false)
        outgoing.last().reply(results, Activity.RESULT_OK)
        assertEquals(2, controller.state.value.logs.size)
        assertTrue(controller.state.value.mainVersionMatches)
        assertEquals(controller.state.value.logs, controller().state.value.logs)
    }

    @Test fun failedLocalSaveCanRetryAndRapidChangesSendTheLatestSelection() {
        val controller = controller()
        failCommit = true
        controller.setPackageTier(qq, GuardConfig.TIER_IRON)
        finishLocalWrites()
        assertEquals(RmsStatus.LOCAL_SAVE_FAILED, controller.state.value.rmsStatus)
        assertTrue(outgoing.isEmpty())
        failCommit = false
        controller.refresh(false)
        finishLocalWrites()
        val first = outgoing.single()
        controller.setPackageTier("another.app", GuardConfig.TIER_IRON)
        controller.setPackageTier(qq, GuardConfig.TIER_NONE)
        finishLocalWrites()
        val last = outgoing.last()
        val c = GuardConfig.parse(last.intent.getStringExtra(ControlResponder.EXTRA_CONFIG_JSON))
        assertEquals(setOf("another.app"), c.ironPackages)
        assertTrue(c.excludedPackages.contains(qq))
        assertTrue(last.intent.getLongExtra(ControlResponder.EXTRA_CONFIG_SEQUENCE, 0) >
            first.intent.getLongExtra(ControlResponder.EXTRA_CONFIG_SEQUENCE, 0))
        first.reply(Bundle().apply { putBundle(LibXposedEntry.RMS_PROCESS, receipt(4117, selection, true)) }, Activity.RESULT_OK)
        assertEquals(RmsStatus.CONFIG_PENDING, controller.state.value.rmsStatus)
    }
}
