package dev.ganvivo.bgguard;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 驻留 com.vivo.sps 的按需通信接收器（纯内存交互，毫秒级实时同步，免 Root）。
 */
public final class ControlResponder {

    // Use a separate action so an already running 0.2.0 receiver cannot overwrite a reply.
    public static final String ACTION_CONTROL = "dev.ganvivo.bgguard.CONTROL_V2";
    private static final String CONTROL_PERMISSION = "dev.ganvivo.bgguard.permission.CONTROL";
    public static final String EXTRA_CMD = "cmd";
    public static final String EXTRA_CONFIG_JSON = "config_json";
    public static final String EXTRA_CONFIG_SEQUENCE = "config_sequence";
    public static final String EXTRA_INCLUDE_MEM = "include_mem";

    public static final String CMD_QUERY = "query";
    public static final String CMD_SYNC_CONFIG = "sync_config";
    public static final String CMD_RELEASE_TIER1 = "release_tier1";
    public static final String CMD_CLEAR_LOGS = "clear_logs";
    public static final String CMD_REFRESH_SYS = "refresh_sys";

    private static final String ALLOWED_SENDER_PKG = "dev.ganvivo.bgguard";
    private static volatile boolean sRegistered = false;
    private static volatile long sLoadedAtMs = System.currentTimeMillis();

    private ControlResponder() {
    }

    static int install(XposedModule module, final ClassLoader cl, final String process) {
        sLoadedAtMs = System.currentTimeMillis();
        int count = 0;
        try {
            count += Hooks.hookAllByName(module, Instrumentation.class, "callApplicationOnCreate", new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object res = chain.proceed();
                    if (chain.getArgs().size() == 1 && chain.getArgs().get(0) instanceof Application) {
                        attach((Application) chain.getArgs().get(0), cl, process);
                    }
                    return res;
                }
            });
        } catch (Throwable t) {
            Logx.w("ControlResponder hook callApplicationOnCreate failed", t);
        }

        attachCurrentApplication(cl, process);
        return count;
    }

    // PackageReady may also run after Application.onCreate in a shared host process.
    @SuppressLint("PrivateApi")
    private static void attachCurrentApplication(ClassLoader cl, String process) {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Method curApp = atCls.getDeclaredMethod("currentApplication");
            curApp.setAccessible(true);
            Object appObj = curApp.invoke(null);
            if (appObj instanceof Application) {
                attach((Application) appObj, cl, process);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void attach(final Application app, ClassLoader cl, final String process) {
        if (sRegistered || !LibXposedEntry.TARGET_PKG.equals(app.getPackageName())) {
            return;
        }
        synchronized (ControlResponder.class) {
            if (sRegistered) {
                return;
            }
            try {
                boolean rms = LibXposedEntry.RMS_PROCESS.equals(process);
                GuardPolicyEngine.attach(app, cl, rms);
                IntentFilter filter = new IntentFilter(ACTION_CONTROL);
                BroadcastReceiver rx = receiverFor(process);
                int flags = Build.VERSION.SDK_INT >= 33 ? Context.RECEIVER_EXPORTED : 0;
                app.registerReceiver(rx, filter, CONTROL_PERMISSION, null, flags);
                sRegistered = true;
                Logx.i("ControlResponder registered in " + process);
            } catch (Throwable t) {
                Logx.w("ControlResponder register failed", t);
            }
        }
    }

    static BroadcastReceiver receiverFor(String process) {
        boolean rms = LibXposedEntry.RMS_PROCESS.equals(process);
        return new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || !ACTION_CONTROL.equals(intent.getAction())) {
                    return;
                }
                if (Build.VERSION.SDK_INT >= 34) {
                    String fromPkg = getSentFromPackage();
                    if (!ALLOWED_SENDER_PKG.equals(fromPkg)) {
                        return;
                    }
                }

                String cmd = intent.getStringExtra(EXTRA_CMD);
                if (CMD_SYNC_CONFIG.equals(cmd)) {
                    String json = intent.getStringExtra(EXTRA_CONFIG_JSON);
                    if (rms) {
                        GuardPolicyEngine.applyNewConfig(GuardConfig.parse(json),
                                intent.getLongExtra(EXTRA_CONFIG_SEQUENCE, 0L));
                    }
                } else if (CMD_RELEASE_TIER1.equals(cmd)) {
                    GuardPolicyEngine.triggerTier1Release(30_000L);
                } else if (CMD_CLEAR_LOGS.equals(cmd)) {
                    EventRingBuffer.clear();
                } else if (CMD_REFRESH_SYS.equals(cmd)) {
                    GuardPolicyEngine.refreshSystemListsSync();
                } else if (rms && CMD_QUERY.equals(cmd)) {
                    // Reassert the RMS policy after an older main process has been replaced.
                    GuardPolicyEngine.syncOomBridgeNow(true);
                }

                if (isOrderedBroadcast()) {
                    boolean includeMem = intent.getBooleanExtra(EXTRA_INCLUDE_MEM, false);
                    Bundle reply = getResultExtras(true);
                    Bundle snap = new Bundle();
                    snap.putInt("pid", Process.myPid());
                    snap.putString("version", LibXposedEntry.VERSION);
                    snap.putIntArray("counters", EventRingBuffer.snapshotCounters());
                    snap.putStringArrayList("events", EventRingBuffer.snapshotEvents());
                    if (rms) {
                        addRmsSnapshot(snap, includeMem);
                        setResultCode(Activity.RESULT_OK);
                    }
                    reply.putBundle(process, snap);
                }
            }
        };
    }

    private static void addRmsSnapshot(Bundle b, boolean includeMem) {
        b.putBoolean("force_stop_ready", SpsKillInterceptor.hasRmsForceStopHooks());
        b.putBoolean("config_persisted", GuardPolicyEngine.isConfigPersisted());
        b.putLong("loaded_at", sLoadedAtMs);
        b.putInt("hook_count", SpsKillInterceptor.getHookCount());
        b.putInt("oom_count", OomBridge.getActiveOomCount());
        b.putInt("skipper_count", OomBridge.getActiveSkipperCount());
        b.putBoolean("oom_available", OomBridge.isOomAvailable());
        b.putInt("mem_avail_mb", GuardPolicyEngine.getMemAvailMb());
        b.putInt("mem_total_mb", GuardPolicyEngine.getMemTotalMb());
        b.putInt("valve_state", GuardPolicyEngine.currentValveState());
        b.putLong("release_rem_sec", GuardPolicyEngine.getTier1ReleaseRemainingSec());
        b.putString("active_game", GuardPolicyEngine.getActiveForegroundGame());
        b.putString("config_json", GuardPolicyEngine.getConfigCopy().toJsonString());
        b.putStringArrayList("sys_high_power", GuardPolicyEngine.snapshotSystemHighPower());
        b.putStringArrayList("sys_locked", GuardPolicyEngine.snapshotSystemLocked());

        if (includeMem) {
            HashMap<String, Integer> memMap = GuardPolicyEngine.sampleRunningAppMemoryMb();
            ArrayList<String> memPkgs = new ArrayList<String>(memMap.size());
            int[] memMbs = new int[memMap.size()];
            int idx = 0;
            for (Map.Entry<String, Integer> e : memMap.entrySet()) {
                memPkgs.add(e.getKey());
                memMbs[idx++] = e.getValue().intValue();
            }
            b.putStringArrayList("mem_pkgs", memPkgs);
            b.putIntArray("mem_mbs", memMbs);
        }
    }
}
