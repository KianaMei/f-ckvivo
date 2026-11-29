package dev.ganvivo.smartshotclean;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Vibrator;
import android.provider.Settings;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

import io.github.libxposed.api.XposedModule;

/**
 * OriginOS 7 三指长按纯粹唤醒区域截屏核心 Hook（纯 com.vivo.smartshot，零混淆依赖）。
 *
 * 根因（经本机 com.vivo.smartshot V7.1.6.5 / V7.1.9.0 与 com.vivo.upslide 源码核实）：
 * 1. com.vivo.upslide 三指长按 600ms 后发送 action_intent="launch_area_shot_tip"，附带 600ms 前
 *    落屏瞬间的坐标 coordinate=[minY] 与手势通道 token；
 * 2. MainFloatWindowService 据此创建 3dp 高的引导条窗口 AreaRectShotTipView 并接管三指触摸；
 * 3. AreaRectShotTipView.onTouchEvent 对 ACTION_MOVE 无防抖死区、对 ACTION_POINTER_UP 不锁定选区，
 *    且 AreaRectShotTipViewManager.onLongPressUp 以 0 像素容差（top/bottom != 初始值）裁决，
 *    导致极轻微漂移或三指先后抬手即把 3dp 引导线作为 AREA_SHOT_RECT 传入 AreaShotService。
 *
 * 修复策略（零混淆，仅 Hook 两个 Android Service 公开生命周期方法）：
 * 1. MainFloatWindowService.onStartCommand：将 action_intent="launch_area_shot_tip" 改写为
 *    原生 "launch_area_shot"，并移除 coordinate 与 token，直接走干净无预设框的 AreaShotService
 *    （enterFlag=1，完整保留锁屏/息屏/禁截屏/存储空间等全部原版前置守卫，并由原逻辑自动 stopSelf）；
 * 2. AreaShotService.onStartCommand：在由三指长按改写拉起时补齐原版 9151 线性马达震动反馈。
 *
 * 运行期实时开关（免重启，下次三指长按立即生效）：
 *   settings put global ganvivo_smartshot_clean_wake 1   # 开启纯粹唤醒（默认）
 *   settings put global ganvivo_smartshot_clean_wake 0   # 临时恢复原厂 3dp 引导条行为
 */
final class SmartShotCleanHooks {

    static final String SETTING_ENABLED = "ganvivo_smartshot_clean_wake";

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
            Logx.i("Class missing: " + CLS_MAIN_FLOAT_SERVICE);
        }

        Class<?> areaSvcCls = Hooks.findClassOrNull(CLS_AREA_SHOT_SERVICE, cl);
        if (areaSvcCls != null) {
            installed += installAreaShotServiceHook(module, areaSvcCls);
        } else {
            Logx.i("Class missing: " + CLS_AREA_SHOT_SERVICE);
        }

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
                    if (intent != null && isEnabled(ctx)) {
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
                                Logx.i("Clean wake: launch_area_shot_tip(coords=" + coordLen
                                        + ") -> launch_area_shot");
                            }
                        }
                    }
                } catch (Throwable t) {
                    Logx.w("MainFloatWindowService rewrite failed (fallback to stock)", t);
                }
                return chain.proceed();
            });
            return 1;
        } catch (Throwable t) {
            Logx.w("hook MainFloatWindowService.onStartCommand failed", t);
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
                    Logx.w("AreaShotService haptic hook failed", t);
                }
                return chain.proceed();
            });
            return 1;
        } catch (Throwable t) {
            Logx.w("hook AreaShotService.onStartCommand failed", t);
            return 0;
        }
    }

    private static boolean isEnabled(Context ctx) {
        if (ctx == null) {
            return true;
        }
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), SETTING_ENABLED, 1) != 0;
        } catch (Throwable ignored) {
            return true;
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
            Logx.w("performVivoHaptic failed", t);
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
