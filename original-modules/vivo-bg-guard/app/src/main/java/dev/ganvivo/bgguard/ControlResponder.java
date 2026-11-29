package dev.ganvivo.bgguard;

import android.app.Activity;
import android.app.Application;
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

    public static final String ACTION_CONTROL = "dev.ganvivo.bgguard.ACTION_CONTROL";
    public static final String EXTRA_CMD = "cmd";
    public static final String EXTRA_CONFIG_JSON = "config_json";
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

    static int install(XposedModule module, final ClassLoader cl) {
        sLoadedAtMs = System.currentTimeMillis();
        int count = 0;
        try {
            count += Hooks.hookAllByName(module, Application.class, "onCreate", new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object res = chain.proceed();
                    if (chain.getThisObject() instanceof Application) {
                        Application app = (Application) chain.getThisObject();
                        GuardPolicyEngine.attach(app, cl);
                        registerOnce(app);
                    }
                    return res;
                }
            });
        } catch (Throwable t) {
            Logx.w("ControlResponder hook Application.onCreate failed", t);
        }

        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Method curApp = atCls.getDeclaredMethod("currentApplication");
            curApp.setAccessible(true);
            Object appObj = curApp.invoke(null);
            if (appObj instanceof Application) {
                Application app = (Application) appObj;
                GuardPolicyEngine.attach(app, cl);
                registerOnce(app);
            }
        } catch (Throwable ignored) {
        }
        return count;
    }

    private static void registerOnce(final Application app) {
        if (sRegistered || app == null) {
            return;
        }
        synchronized (ControlResponder.class) {
            if (sRegistered) {
                return;
            }
            try {
                IntentFilter filter = new IntentFilter(ACTION_CONTROL);
                BroadcastReceiver rx = new BroadcastReceiver() {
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
                            if (json != null && !json.trim().isEmpty()) {
                                GuardConfig cfg = GuardConfig.fromJsonString(json);
                                GuardPolicyEngine.applyNewConfig(cfg, true);
                            }
                        } else if (CMD_RELEASE_TIER1.equals(cmd)) {
                            GuardPolicyEngine.triggerTier1Release(30_000L);
                        } else if (CMD_CLEAR_LOGS.equals(cmd)) {
                            EventRingBuffer.clear();
                        } else if (CMD_REFRESH_SYS.equals(cmd)) {
                            GuardPolicyEngine.refreshSystemListsSync();
                        }

                        if (isOrderedBroadcast()) {
                            boolean includeMem = intent.getBooleanExtra(EXTRA_INCLUDE_MEM, false);
                            Bundle snap = buildSnapshotBundle(includeMem);
                            setResultCode(Activity.RESULT_OK);
                            setResultExtras(snap);
                        }
                    }
                };
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
                } else {
                    app.registerReceiver(rx, filter);
                }
                sRegistered = true;
                Logx.i("ControlResponder registered in " + app.getPackageName());
            } catch (Throwable t) {
                Logx.w("ControlResponder register failed", t);
            }
        }
    }

    private static Bundle buildSnapshotBundle(boolean includeMem) {
        Bundle b = new Bundle();
        b.putInt("pid", Process.myPid());
        b.putString("version", LibXposedEntry.VERSION);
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
        b.putIntArray("counters", EventRingBuffer.snapshotCounters());
        b.putStringArrayList("events", EventRingBuffer.snapshotEvents());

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
        return b;
    }
}
