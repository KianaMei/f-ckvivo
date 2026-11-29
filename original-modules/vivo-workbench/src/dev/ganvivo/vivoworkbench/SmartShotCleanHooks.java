package dev.ganvivo.vivoworkbench;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Vibrator;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

import io.github.libxposed.api.XposedModule;

/**
 * OriginOS 7 三指长按纯粹唤醒区域截屏（纯 com.vivo.smartshot，零混淆依赖）。
 * 跳过 3dp 引导条窗口，直接唤起无预设框区域截屏并保留原厂 9151 线性马达震动。
 * 运行期开关：settings put global ganvivo_smartshot_clean_wake 1 / 0
 */
final class SmartShotCleanHooks {

    private static final String CLS_MAIN_FLOAT_SERVICE =
            "com.vivo.smartshot.ui.service.MainFloatWindowService";
    private static final String CLS_AREA_SHOT_SERVICE =
            "com.vivo.smartshot.areashot.AreaShotService";

    private static final String EXTRA_ACTION_INTENT = "action_intent";
    private static final String EXTRA_COORDINATE = "coordinate";
    private static final String EXTRA_TOKEN = "token";

    private static final String ACTION_LAUNCH_AREA_SHOT_TIP = "launch_area_shot_tip";
    private static final String ACTION_LAUNCH_AREA_SHOT = "launch_area_shot";

    private static final long HAPTIC_WINDOW_MS = 1500L;
    private static final int VIVO_HAPTIC_EFFECT_ID = 9151;

    private static final AtomicLong PENDING_HAPTIC_AT_MS = new AtomicLong(0L);
    private static volatile boolean sVibratorLookedUp = false;
    private static volatile Method sVibratorProMethod = null;

    private SmartShotCleanHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        int installed = 0;

        Class<?> mainSvcCls = Hooks.findClassOrNull(CLS_MAIN_FLOAT_SERVICE, cl);
        if (mainSvcCls != null) {
            installed += installMainFloatServiceHook(module, mainSvcCls);
        } else {
            Logx.d("SmartShotClean: class missing " + CLS_MAIN_FLOAT_SERVICE);
        }

        Class<?> areaSvcCls = Hooks.findClassOrNull(CLS_AREA_SHOT_SERVICE, cl);
        if (areaSvcCls != null) {
            installed += installAreaShotServiceHook(module, areaSvcCls);
        } else {
            Logx.d("SmartShotClean: class missing " + CLS_AREA_SHOT_SERVICE);
        }

        Logx.i("SmartShotClean: hooks=" + installed);
        return installed;
    }

    private static int installMainFloatServiceHook(XposedModule module, Class<?> mainSvcCls) {
        try {
            Method m = Hooks.findMethod(mainSvcCls, "onStartCommand",
                    Intent.class, int.class, int.class);
            Hooks.hook(module, m, chain -> {
                try {
                    Object self = chain.getThisObject();
                    Context ctx = self instanceof Service ? (Service) self : null;
                    Intent intent = (Intent) chain.getArgs().get(0);
                    if (intent != null && FeatureSwitches.isEnabled(ctx, FeatureSwitches.KEY_SMARTSHOT_CLEAN)) {
                        Bundle extras = intent.getExtras();
                        if (extras != null) {
                            String actionIntent = extras.getString(EXTRA_ACTION_INTENT);
                            if (ACTION_LAUNCH_AREA_SHOT_TIP.equals(actionIntent)) {
                                float[] coords = extras.getFloatArray(EXTRA_COORDINATE);
                                int coordLen = coords == null ? 0 : coords.length;
                                intent.putExtra(EXTRA_ACTION_INTENT, ACTION_LAUNCH_AREA_SHOT);
                                intent.removeExtra(EXTRA_COORDINATE);
                                intent.removeExtra(EXTRA_TOKEN);
                                PENDING_HAPTIC_AT_MS.set(SystemClock.uptimeMillis());
                                Logx.i("SmartShotClean: launch_area_shot_tip(coords=" + coordLen
                                        + ") -> launch_area_shot");
                            }
                        }
                    }
                } catch (Throwable t) {
                    Logx.w("SmartShotClean: MainFloatWindowService rewrite failed", t);
                }
                return chain.proceed();
            });
            return 1;
        } catch (Throwable t) {
            Logx.w("SmartShotClean: hook MainFloatWindowService failed", t);
            return 0;
        }
    }

    private static int installAreaShotServiceHook(XposedModule module, Class<?> areaSvcCls) {
        try {
            Method m = Hooks.findMethod(areaSvcCls, "onStartCommand",
                    Intent.class, int.class, int.class);
            Hooks.hook(module, m, chain -> {
                try {
                    long pendingAt = PENDING_HAPTIC_AT_MS.getAndSet(0L);
                    if (pendingAt > 0L) {
                        long elapsed = SystemClock.uptimeMillis() - pendingAt;
                        if (elapsed >= 0L && elapsed <= HAPTIC_WINDOW_MS) {
                            Object self = chain.getThisObject();
                            Context ctx = self instanceof Service ? (Service) self : null;
                            performVivoHaptic(ctx);
                        }
                    }
                } catch (Throwable t) {
                    Logx.w("SmartShotClean: AreaShotService haptic hook failed", t);
                }
                return chain.proceed();
            });
            return 1;
        } catch (Throwable t) {
            Logx.w("SmartShotClean: hook AreaShotService failed", t);
            return 0;
        }
    }

    private static void performVivoHaptic(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            if (!isVivoLraSupported()) {
                return;
            }
            Vibrator vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator == null) {
                return;
            }
            if (!sVibratorLookedUp) {
                try {
                    Method m = vibrator.getClass().getDeclaredMethod("vibratorPro", int.class);
                    m.setAccessible(true);
                    sVibratorProMethod = m;
                } catch (Throwable ignored) {
                    sVibratorProMethod = null;
                } finally {
                    sVibratorLookedUp = true;
                }
            }
            Method m = sVibratorProMethod;
            if (m != null) {
                m.invoke(vibrator, Integer.valueOf(VIVO_HAPTIC_EFFECT_ID));
            }
        } catch (Throwable t) {
            Logx.w("SmartShotClean: performVivoHaptic failed", t);
        }
    }

    private static boolean isVivoLraSupported() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method getInt = sp.getDeclaredMethod("getInt", String.class, int.class);
            Object val = getInt.invoke(null, "persist.vivo.support.lra", Integer.valueOf(0));
            return (val instanceof Integer) && ((Integer) val).intValue() == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
