package dev.ganvivo.vivoworkbench;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Parcel;

import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;

/**
 * 全应用多窗口解锁（小窗 + 分屏门禁放行，零 system_server）。
 *
 * OriginOS 7 的门禁全在客户端进程里读 server 算好的字段 / 问 server 一次，本类只改「读的那头」：
 *   1. bootclasspath TaskInfo.readTaskFromParcel 之后置四个 supports 字段 + topActivityInfo.resizeMode
 *      → 分屏（WMShell 7 处 + Recents isDockable）；
 *   2. SystemUI WMShell FreeFromUtils.isTaskSupportFreeform（它本是 binder 去 server 问
 *      isVivoFreeFormSupportsTask）→ 已运行任务切小窗（过渡 1510 服务端不复查）；
 *   3. com.bbk.launcher2 WhiteListManager.C(String) → 最近任务长按菜单「小窗」按钮。
 * 已知缺口（server 侧，不 hook）：名单外 App 冷启动不算小窗 bounds，须先跑起来再切小窗。
 * 运行期开关：ganvivo_mw_unlock_enabled；系统应用放行：ganvivo_mw_unlock_system_apps（默认关）。
 * 安全底线：复用 {@link OuterScreenGuard#isPkgAllowedByConstants}（原厂多任务黑名单/密码/指纹页）。
 */
final class MultiWindowUnlockHooks {

    static final String PKG_SYSTEMUI = "com.android.systemui";
    static final String PKG_RECENTS = "com.vivo.recents";
    static final String PKG_LAUNCHER = "com.bbk.launcher2";

    private static final String CLS_TASK_INFO = "android.app.TaskInfo";
    private static final String CLS_FREEFROM_UTILS =
            "com.android.wm.shell.vivomultiwindow.utils.FreeFromUtils";
    private static final String CLS_WHITE_LIST_MANAGER =
            "com.bbk.launcher2.environment.whitelist.WhiteListManager";
    private static final String CLS_CONSTANTS = "com.vivo.multitask.VivoMultiTaskConstants";

    /** 自身与宿主壳进程永不解锁，避免递归/自杀。 */
    private static final String[] ALWAYS_DENY = {
            "dev.ganvivo.vivoworkbench", "android",
            PKG_SYSTEMUI, PKG_LAUNCHER, PKG_RECENTS,
            "com.android.launcher", "com.vivo.upslide", "com.vivo.card",
            "com.vivo.smartmultiwindow", "com.vivo.vtouch",
    };

    private static final ConcurrentHashMap<String, Boolean> SYSTEM_APP_CACHE =
            new ConcurrentHashMap<String, Boolean>();
    private static final AtomicBoolean TASK_INFO_HOOKED = new AtomicBoolean(false);

    private MultiWindowUnlockHooks() {
    }

    /** 分屏门禁：每进程只装一次（TaskInfo 为 boot 类，与具体包无关）。 */
    static int installTaskInfo(XposedModule module) {
        if (!TASK_INFO_HOOKED.compareAndSet(false, true)) {
            return 0;
        }
        try {
            Class<?> cls = Class.forName(CLS_TASK_INFO, false, MultiWindowUnlockHooks.class.getClassLoader());
            Method read = Hooks.findMethod(cls, "readTaskFromParcel", Parcel.class);
            Hooks.hook(module, read, chain -> {
                Object res = chain.proceed();
                try {
                    if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_MW_UNLOCK)) {
                        forceMultiWindowCapable(chain.getThisObject(), null);
                    }
                } catch (Throwable t) {
                    Logx.w("MwUnlock: TaskInfo patch failed", t);
                }
                return res;
            });
            Logx.i("MwUnlock: hooked TaskInfo.readTaskFromParcel");
            return 1;
        } catch (Throwable t) {
            TASK_INFO_HOOKED.set(false);
            Logx.w("MwUnlock: hook TaskInfo.readTaskFromParcel failed", t);
            return 0;
        }
    }

    /** 小窗门禁：SystemUI 侧替代 binder 查询。 */
    static int installSystemUi(XposedModule module, ClassLoader cl) {
        try {
            Class<?> cls = Hooks.findClassOrNull(CLS_FREEFROM_UTILS, cl);
            if (cls == null) {
                Logx.w("MwUnlock: FreeFromUtils not visible from " + cl);
                return 0;
            }
            Method m = Hooks.findMethod(cls, "isTaskSupportFreeform",
                    ActivityManager.RunningTaskInfo.class);
            final ClassLoader loader = cl;
            Hooks.hook(module, m, chain -> {
                Object res = chain.proceed();
                try {
                    if (Boolean.TRUE.equals(res)
                            || !FeatureSwitches.isEnabled(FeatureSwitches.KEY_MW_UNLOCK)) {
                        return res;
                    }
                    Object info = chain.getArg(0);
                    if (info != null && forceMultiWindowCapable(info, loader)) {
                        Logx.iLimited("mw_freeform", 30,
                                "MwUnlock: isTaskSupportFreeform -> true " + describe(info));
                        return Boolean.TRUE;
                    }
                } catch (Throwable t) {
                    Logx.w("MwUnlock: isTaskSupportFreeform patch failed", t);
                }
                return res;
            });
            Logx.i("MwUnlock: hooked FreeFromUtils.isTaskSupportFreeform");
            return 1;
        } catch (Throwable t) {
            Logx.w("MwUnlock: hook FreeFromUtils.isTaskSupportFreeform failed", t);
            return 0;
        }
    }

    /** 最近任务「小窗」按钮：桌面进程 WhiteListManager.C(String)（数据源 freeform_appinfo 白名单）。 */
    static int installLauncher(XposedModule module, ClassLoader cl) {
        try {
            Class<?> cls = Hooks.findClassOrNull(CLS_WHITE_LIST_MANAGER, cl);
            if (cls == null) {
                Logx.w("MwUnlock: WhiteListManager not visible from " + cl);
                return 0;
            }
            Method m = Hooks.findMethod(cls, "C", String.class);
            final ClassLoader loader = cl;
            Hooks.hook(module, m, chain -> {
                Object res = chain.proceed();
                try {
                    if (Boolean.TRUE.equals(res)
                            || !FeatureSwitches.isEnabled(FeatureSwitches.KEY_MW_UNLOCK)) {
                        return res;
                    }
                    Object pkg = chain.getArg(0);
                    if (pkg instanceof String && isAllowed(loader, (String) pkg, null)) {
                        Logx.iLimited("mw_whitelist", 30,
                                "MwUnlock: WhiteListManager.C -> true " + pkg);
                        return Boolean.TRUE;
                    }
                } catch (Throwable t) {
                    Logx.w("MwUnlock: WhiteListManager.C patch failed", t);
                }
                return res;
            });
            Logx.i("MwUnlock: hooked WhiteListManager.C");
            return 1;
        } catch (Throwable t) {
            Logx.w("MwUnlock: hook WhiteListManager.C failed", t);
            return 0;
        }
    }

    /**
     * 把 TaskInfo 标记为「支持多窗口 / 分屏 / 可缩放」。返回 false 表示该任务在安全底线内（不动）。
     */
    private static boolean forceMultiWindowCapable(Object taskInfo, ClassLoader cl) {
        if (taskInfo == null) {
            return false;
        }
        Object top = Hooks.getFieldOrNull(taskInfo, "topActivity");
        Object topInfo = Hooks.getFieldOrNull(taskInfo, "topActivityInfo");
        String pkg = null;
        String activity = null;
        if (top instanceof ComponentName) {
            pkg = ((ComponentName) top).getPackageName();
            activity = ((ComponentName) top).getClassName();
        }
        if (topInfo instanceof ActivityInfo) {
            ActivityInfo info = (ActivityInfo) topInfo;
            if (pkg == null) {
                pkg = info.packageName;
            }
            if (activity == null) {
                activity = info.name;
            }
        }
        if (!isAllowed(cl, pkg, activity)) {
            return false;
        }
        setBooleanField(taskInfo, "isResizeable", true);
        setBooleanField(taskInfo, "supportsMultiWindow", true);
        setBooleanField(taskInfo, "supportsMultiWindowWithoutConstraints", true);
        setBooleanField(taskInfo, "supportsSplitScreenMultiWindow", true);
        if (topInfo instanceof ActivityInfo) {
            try {
                Hooks.findField(topInfo.getClass(), "resizeMode").setInt(topInfo, 2);
            } catch (Throwable t) {
                Logx.w("MwUnlock: set resizeMode failed", t);
            }
        }
        return true;
    }

    static boolean isAllowed(ClassLoader cl, String pkg, String activity) {
        if (pkg == null || pkg.isEmpty()) {
            return false;
        }
        for (String deny : ALWAYS_DENY) {
            if (deny.equals(pkg)) {
                return false;
            }
        }
        Boolean system = SYSTEM_APP_CACHE.get(pkg);
        if (system == null) {
            system = Boolean.valueOf(isSystemApp(pkg));
            SYSTEM_APP_CACHE.put(pkg, system);
        }
        if (system.booleanValue()
                && !FeatureSwitches.isEnabled(FeatureSwitches.KEY_MW_UNLOCK_SYSTEM)) {
            return false;
        }
        ClassLoader loader = cl != null ? cl : MultiWindowUnlockHooks.class.getClassLoader();
        if (Hooks.findClassOrNull(CLS_CONSTANTS, loader) == null) {
            return true;
        }
        return OuterScreenGuard.isPkgAllowedByConstants(loader, pkg, activity);
    }

    private static boolean isSystemApp(String pkg) {
        try {
            Context ctx = OuterScreenGuard.currentApplication();
            if (ctx == null) {
                return false;
            }
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setBooleanField(Object target, String name, boolean value) {
        try {
            Hooks.findField(target.getClass(), name).setBoolean(target, value);
        } catch (Throwable t) {
            Logx.w("MwUnlock: set " + name + " failed on " + target.getClass().getName(), t);
        }
    }

    private static String describe(Object taskInfo) {
        try {
            Object top = Hooks.getFieldOrNull(taskInfo, "topActivity");
            Object taskId = Hooks.getFieldOrNull(taskInfo, "taskId");
            return top + " taskId=" + taskId;
        } catch (Throwable ignored) {
            return String.valueOf(taskInfo);
        }
    }
}
