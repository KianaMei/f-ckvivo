package dev.ganvivo.bgguard;

import android.app.Application;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import com.sp.sdk.SpCallerRecord;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class RmsPolicyTest {
    private static final String QQ = "com.tencent.mobileqq";
    private final Map<String, XposedInterface.Hooker> hooks = new HashMap<>();
    private final Application app = RuntimeEnvironment.getApplication();
    private final ClassLoader loader = getClass().getClassLoader();
    private final XposedModule module = new XposedModule() { };

    @Before public void setUp() {
        ReflectionHelpers.<Set<?>>getStaticField(Hooks.class, "INSTALLED").clear();
        ReflectionHelpers.<Map<?, ?>>getStaticField(GuardPolicyEngine.class, "sManualSwipeTickets").clear();
        ReflectionHelpers.setStaticField(GuardPolicyEngine.class, "sNewestConfigSequence", 0L);
        ReflectionHelpers.setStaticField(GuardPolicyEngine.class, "sTier1ReleaseUntilMs", 0L);
        ReflectionHelpers.setStaticField(GuardPolicyEngine.class, "sConfig", new GuardConfig());
        EventRingBuffer.clear();
        module.attachFramework(proxy(XposedInterface.class, (self, method, args) -> {
            if (method.getName().equals("log")) return null;
            assertEquals("hook", method.getName());
            String target = ((Method) args[0]).getName();
            return proxy(XposedInterface.HookBuilder.class, (builder, call, params) -> {
                if (call.getName().equals("setExceptionMode")) return builder;
                assertEquals("intercept", call.getName());
                assertNull("hook installed twice: " + target, hooks.put(target, (XposedInterface.Hooker) params[0]));
                return null;
            });
        }), () -> {});
        SpsKillInterceptor.install(module, loader, true);
        // The test supplies the SPS context and OEM bridges, without a host process or worker threads.
        ReflectionHelpers.setStaticField(GuardPolicyEngine.class, "sContext", app);
        ReflectionHelpers.setStaticField(GuardPolicyEngine.class, "sRmsProcess", true);
        OomBridge.init(loader);
        memory(2048);
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static void memory(int mb) {
        ReflectionHelpers.setStaticField(GuardPolicyEngine.class, "sCachedMemAvailMb", mb);
        ReflectionHelpers.setStaticField(GuardPolicyEngine.class, "sLastMemReadMs", SystemClock.elapsedRealtime());
    }

    private static GuardConfig selected() {
        GuardConfig c = new GuardConfig();
        c.ironPackages.add(QQ);
        return c;
    }

    private boolean proceeded(String method, Object... args) throws Throwable {
        int[] calls = {0};
        hooks.get(method).intercept(proxy(XposedInterface.Chain.class, (self, call, ignored) -> switch (call.getName()) {
            case "getArgs" -> Arrays.asList(args);
            case "proceed" -> { calls[0]++; yield null; }
            default -> throw new AssertionError(call);
        }));
        assertTrue(calls[0] <= 1);
        return calls[0] == 1;
    }

    private boolean request(String caller, String pkg, String reason) throws Throwable {
        return proceeded("c0", new SpCallerRecord(caller), pkg, reason, 0, true, false, false, true);
    }

    @Test public void qqBlocksBothRealHookCallbacksAndLeavesOtherPackagesAlone() throws Throwable {
        GuardPolicyEngine.applyNewConfig(selected(), 1);
        assertTrue(SpsKillInterceptor.hasRmsForceStopHooks());
        SpsKillInterceptor.install(module, loader, true);
        assertTrue(SpsKillInterceptor.hasRmsForceStopHooks());
        assertFalse(request("com.vivo.pem", QQ, "power"));
        assertFalse(proceeded("l", QQ));
        assertTrue(proceeded("l", "other.app"));
        assertTrue(EventRingBuffer.snapshotEvents().stream().anyMatch(s -> s.contains("BLOCKED_IRON|" + QQ) && s.contains("com.vivo.pem")));
        assertEquals(3, g.a0.oom.getInt("act"));
        assertEquals(Integer.valueOf(445), g.a0.oom.getIntegerArrayList("adj").get(0));
    }

    @Test public void manualStopReachingRmsSurvivesAConcurrentPolicyRefresh() throws Throwable {
        GuardPolicyEngine.applyNewConfig(selected(), 1);
        assertFalse(request("com.vivo.pem", QQ, "single-cleaner"));
        assertTrue(request("com.bbk.launcher2", QQ, "single-cleaner"));
        GuardPolicyEngine.syncOomBridgeNow(true);
        assertTrue(proceeded("l", QQ));
        assertEquals(4, g.a0.oom.getInt("act"));
        assertFalse(g.d.k().skipped.contains(QQ));
        SystemClock.sleep(4600);
        memory(2048);
        GuardPolicyEngine.syncOomBridgeNow(true);
        assertFalse(proceeded("l", QQ));
        assertTrue(g.d.k().skipped.contains(QQ));
    }

    @Test public void freezeAtCriticalPressureReleasesBothBridgesAndRecovers() throws Throwable {
        GuardPolicyEngine.applyNewConfig(selected(), 1);
        memory(600);
        assertFalse(GuardPolicyEngine.evaluateKill(QQ, true).shouldBlock);
        assertEquals(4, g.a0.oom.getInt("act"));
        assertTrue(g.d.k().skipped.isEmpty());
        assertTrue(proceeded("l", QQ));
        memory(2048);
        assertTrue(GuardPolicyEngine.evaluateKill(QQ, true).shouldBlock);
        assertTrue(g.d.k().skipped.contains(QQ));
    }

    @Test public void lateWriteAndCorruptPayloadCannotUndoNewerSelection() {
        GuardPolicyEngine.applyNewConfig(selected(), 20);
        GuardPolicyEngine.applyNewConfig(new GuardConfig(), 10);
        GuardPolicyEngine.applyNewConfig(GuardConfig.parse("{broken"), 30);
        assertTrue(GuardPolicyEngine.getConfigCopy().ironPackages.contains(QQ));
        assertTrue(GuardPolicyEngine.isConfigPersisted());
        Settings.Global.putString(app.getContentResolver(), GuardConfig.SETTINGS_GLOBAL_KEY, null);
        assertFalse(GuardPolicyEngine.isConfigPersisted());
        GuardPolicyEngine.applyNewConfig(selected(), 31);
        assertTrue(GuardPolicyEngine.isConfigPersisted());
    }

    private static BroadcastReceiver deliver(String process, String sender, Intent intent, Bundle results, int code) {
        BroadcastReceiver receiver = ControlResponder.receiverFor(process);
        BroadcastReceiver.PendingResult pending = Shadow.newInstanceOf(BroadcastReceiver.PendingResult.class);
        ReflectionHelpers.setField(pending, "mSentFromPackage", sender);
        ReflectionHelpers.setField(pending, "mOrderedHint", true);
        ReflectionHelpers.setField(pending, "mResultExtras", results);
        ReflectionHelpers.setField(pending, "mResultCode", code);
        ReflectionHelpers.setField(receiver, "mPendingResult", pending);
        receiver.onReceive(RuntimeEnvironment.getApplication(), intent);
        return receiver;
    }

    @Test public void controlBroadcastChecksIdentityAndKeepsBothReceiptsInEitherDeliveryOrder() {
        Intent sync = new Intent(ControlResponder.ACTION_CONTROL)
                .putExtra(ControlResponder.EXTRA_CMD, ControlResponder.CMD_SYNC_CONFIG)
                .putExtra(ControlResponder.EXTRA_CONFIG_JSON, selected().toJsonString())
                .putExtra(ControlResponder.EXTRA_CONFIG_SEQUENCE, 1L);
        for (String sender : new String[]{null, "another.package"}) {
            Bundle rejected = new Bundle();
            deliver(LibXposedEntry.RMS_PROCESS, sender, sync, rejected, Activity.RESULT_CANCELED);
            assertTrue(rejected.isEmpty());
            assertFalse(GuardPolicyEngine.getConfigCopy().ironPackages.contains(QQ));
        }
        for (boolean mainFirst : new boolean[]{true, false}) {
            Bundle results = new Bundle();
            String main = LibXposedEntry.TARGET_PKG, rms = LibXposedEntry.RMS_PROCESS;
            BroadcastReceiver first = deliver(mainFirst ? main : rms, BuildConfig.APPLICATION_ID, sync, results, Activity.RESULT_CANCELED);
            assertEquals(mainFirst ? Activity.RESULT_CANCELED : Activity.RESULT_OK, first.getResultCode());
            BroadcastReceiver last = deliver(mainFirst ? rms : main, BuildConfig.APPLICATION_ID, sync, results, first.getResultCode());
            assertEquals(Activity.RESULT_OK, last.getResultCode());
            assertNotNull(results.getBundle(main));
            Bundle confirmed = results.getBundle(rms);
            assertTrue(confirmed.getBoolean("force_stop_ready"));
            assertTrue(confirmed.getBoolean("config_persisted"));
            assertTrue(GuardConfig.parse(confirmed.getString("config_json")).ironPackages.contains(QQ));
        }
    }

    @Test public void storageFailureDoesNotApplyAnUnsavedEditOrAllowAnEarlierEditToReturn() {
        GuardPolicyEngine.applyNewConfig(selected(), 1);
        ReflectionHelpers.setStaticField(GuardPolicyEngine.class, "sContext", null);
        GuardPolicyEngine.applyNewConfig(new GuardConfig(), 3);
        assertTrue(GuardPolicyEngine.getConfigCopy().ironPackages.contains(QQ));
        assertFalse(GuardPolicyEngine.isConfigPersisted());
        ReflectionHelpers.setStaticField(GuardPolicyEngine.class, "sContext", app);
        GuardPolicyEngine.applyNewConfig(new GuardConfig(), 2);
        assertTrue(GuardPolicyEngine.getConfigCopy().ironPackages.contains(QQ));
        GuardPolicyEngine.applyNewConfig(new GuardConfig(), 4);
        assertTrue(GuardPolicyEngine.getConfigCopy().ironPackages.isEmpty());
    }

    @Test public void pauseAndRegularReleaseLeaveOnlyTheIntendedPackagesProtected() throws Throwable {
        GuardConfig c = selected();
        c.standardManualPackages.add("other.app");
        GuardPolicyEngine.applyNewConfig(c, 1);
        GuardPolicyEngine.triggerTier1Release(30000);
        assertTrue(proceeded("l", "other.app"));
        assertFalse(proceeded("l", QQ));
        c.masterEnabled = false;
        GuardPolicyEngine.applyNewConfig(c, 2);
        assertTrue(proceeded("l", QQ));
        assertTrue(g.d.k().skipped.isEmpty());
    }
}
