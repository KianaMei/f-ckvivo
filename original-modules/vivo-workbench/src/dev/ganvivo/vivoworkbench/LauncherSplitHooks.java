package dev.ganvivo.vivoworkbench;

import android.content.Context;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * com.bbk.launcher2 侧外屏四分屏解锁（桌面多分屏选应用 2 槽 → 4 槽）。
 *
 * 目标源码（本机 com.bbk.launcher2 实证）：
 * - com.bbk.launcher2.launcherBasic.splitwindow.a（DesktopSplitSelectManager）：
 *   在 B() / V() / W() / c() / d() 五处调用 LauncherEnvironmentManagerMain.G() 判断是否内屏：
 *     - c()：final int maxSlots = G() ? 4 : 2;
 *     - B()：SplitSelectControlView.O(G())（true 时展示 4 槽 +「启动」按钮）；
 *     - W() / V()：控制选满 2 个激活「启动」按钮、选满 4 个自动启动；
 *     - d()：放行 reasonCode == 34（blend 多分屏）在外屏进入选应用态。
 *
 * 采用同步 ThreadLocal 深度作用域替代栈帧遍历，只在桌面多分屏选应用方法调用期间
 * 让 LauncherEnvironmentManagerMain.G() 返回 true，绝不影响桌面正常外屏布局。
 */
final class LauncherSplitHooks {

    private static final String CLS_SPLIT_SELECT_MGR =
            "com.bbk.launcher2.launcherBasic.splitwindow.a";
    private static final String CLS_ENV_MAIN =
            "com.bbk.launcher2.environment.LauncherEnvironmentManagerMain";

    private static final ThreadLocal<Integer> SPLIT_SELECT_DEPTH = new ThreadLocal<Integer>();

    private LauncherSplitHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        Class<?> mgrCls = Hooks.findClassOrNull(CLS_SPLIT_SELECT_MGR, cl);
        Class<?> envCls = Hooks.findClassOrNull(CLS_ENV_MAIN, cl);
        if (mgrCls == null || envCls == null) {
            Logx.d("SplitLauncher: target classes not visible in " + cl);
            return 0;
        }
        if (!OuterScreenGuard.isFoldableDevice(cl)) {
            Logx.i("SplitLauncher: not a foldable device, skip");
            return 0;
        }

        int scopeHooked = 0;
        scopeHooked += hookScopeMethod(module, mgrCls, "B", 2);
        scopeHooked += hookScopeMethod(module, mgrCls, "V", 0);
        scopeHooked += hookScopeMethod(module, mgrCls, "W", 5);
        scopeHooked += hookScopeMethod(module, mgrCls, "c", 10);
        scopeHooked += hookScopeMethod(module, mgrCls, "d", 1);

        if (scopeHooked == 0) {
            Logx.w("SplitLauncher: no DesktopSplitSelectManager scope methods matched, skip G()");
            return 0;
        }

        int installed = scopeHooked;
        try {
            Method g = Hooks.findMethod(envCls, "G");
            if (g.getReturnType() != boolean.class) {
                Logx.w("SplitLauncher: LauncherEnvironmentManagerMain.G() return type mismatch: "
                        + g.getReturnType());
                return installed;
            }
            Hooks.hook(module, g, chain -> {
                Object result = chain.proceed();
                if (!Boolean.FALSE.equals(result)) {
                    return result;
                }
                Integer depth = SPLIT_SELECT_DEPTH.get();
                if (depth == null || depth.intValue() <= 0) {
                    return result;
                }
                Context ctx = OuterScreenGuard.currentApplication();
                if (OuterScreenGuard.isSystemModeBlocked(ctx)) {
                    return result;
                }
                Logx.iLimited("split.launcher.slots", 10,
                        "SplitLauncher: outer split-select treated as inner (4 slots unlocked)");
                return Boolean.TRUE;
            });
            installed++;
            Logx.i("Launcher split-4 hooks installed count=" + installed + " (scopes=" + scopeHooked + ")");
        } catch (Throwable t) {
            Logx.w("SplitLauncher: hook LauncherEnvironmentManagerMain.G() failed", t);
        }
        return installed;
    }

    private static int hookScopeMethod(
            XposedModule module, Class<?> clazz, String name, int paramCount) {
        try {
            Method m = Hooks.findMethodByParamCount(clazz, name, paramCount);
            Hooks.hook(module, m, chain -> {
                Integer prev = SPLIT_SELECT_DEPTH.get();
                int next = (prev == null ? 0 : prev.intValue()) + 1;
                SPLIT_SELECT_DEPTH.set(Integer.valueOf(next));
                try {
                    return chain.proceed();
                } finally {
                    if (next <= 1) {
                        SPLIT_SELECT_DEPTH.remove();
                    } else {
                        SPLIT_SELECT_DEPTH.set(Integer.valueOf(next - 1));
                    }
                }
            });
            Logx.d("SplitLauncher: hooked scope " + name + "/" + paramCount);
            return 1;
        } catch (Throwable t) {
            Logx.w("SplitLauncher: hook scope " + name + "/" + paramCount + " failed", t);
            return 0;
        }
    }
}
