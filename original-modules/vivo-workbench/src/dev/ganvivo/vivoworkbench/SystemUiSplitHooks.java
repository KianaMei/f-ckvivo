package dev.ganvivo.vivoworkbench;

import android.content.Context;
import android.os.Bundle;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * com.android.systemui（WMShell: com.android.wm.shell.vivomultiwindow.*）侧外屏四分屏解锁。
 *
 * 全程零 system_server Hook，精准放行外屏 3~4 窗多分屏拦截与顶栏/折叠切换链路：
 * 1. MultiWindowController.isScenesNotAllowEnterMultiwindow(displayId, windowNum, way)：
 *    外屏 windowNum ∈ [3, 4] 时局部放行 RootManager.isUnFolded()，保留 PC 模式与 >4 窗保护；
 * 2. MultiWindowController.enterMultiWindowFromFreeform(...)：
 *    外屏将小窗拖入已有双/三分屏追加第 3~4 窗时局部放行 isUnFolded()；
 * 3. MultiWindowRoot.isSupportEnterMinimized()：
 *    外屏分屏顶栏点击「添加分屏」时允许进入最小化选应用态；
 * 4. MultiWindowRoot.onChildTaskStatusChanged(...)：
 *    外屏 3~4 窗分屏时局部放行 RootLayout.isUnfold()，保证最近任务组合快照正常更新；
 * 5. MultiWindowRoot.onFoldStateChange(...)：
 *    内屏 3~4 窗标准分屏合盖切外屏时，不再强退多窗，改为按外屏尺寸重新排布；
 * 6. MultiStandardLayout.isSupportedSceneWhenConfigChanged()：
 *    外屏 2~4 窗在旋转/配置变化时保持受支持，正常触发 relayout()；
 * 7. ListPopMenuView.updateAdapter(Scene, Bundle)：
 *    外屏顶栏弹窗同步补开「原子工作台」入口，并在多窗激活态补开「添加分屏」（最多 4 窗）与双窗横竖切换。
 *
 * 注：原厂 MultiStandardLayout 采用 GroupA + GroupB 双组二层树（每组最多 2 Room，共 2×2=4 窗），
 * 且 VivoMwUtils.IS_FEATURE_MULTIWINDOW_6O 硬校验 ADVANCED_MULTI_WINDOW_MAX_NUM == 4，
 * 因此 4 窗为原厂布局引擎结构硬上限。
 */
final class SystemUiSplitHooks {

    private static final String CLS_ROOT_MANAGER =
            "com.android.wm.shell.vivomultiwindow.RootManager";
    private static final String CLS_ROOT_LAYOUT =
            "com.android.wm.shell.vivomultiwindow.RootLayout";
    private static final String CLS_MW_CONTROLLER =
            "com.android.wm.shell.vivomultiwindow.smartmode.MultiWindowController";
    private static final String CLS_MW_ROOT =
            "com.android.wm.shell.vivomultiwindow.smartmode.MultiWindowRoot";
    private static final String CLS_STD_LAYOUT =
            "com.android.wm.shell.vivomultiwindow.smartmode.layout.MultiStandardLayout";
    private static final String CLS_LIST_POP_MENU =
            "com.android.wm.shell.common.split.vivo.ListPopMenuView";
    private static final String CLS_POP_SCENE =
            "com.android.wm.shell.common.split.vivo.ListPopMenuView$Scene";
    private static final String CLS_POP_HANDLER =
            "com.android.wm.shell.vivomultiwindow.smartmode.ui.popwindow.VivoPopItemClickHandler";
    private static final String CLS_MT_CONSTANTS =
            "com.vivo.multitask.VivoMultiTaskConstants";

    private static final int MAX_OUTER_SPLIT_WINDOWS = 4;

    /** 仅在明确的多分屏外屏门禁调用栈内让 RootManager.isUnFolded() 返回 true。 */
    private static final ThreadLocal<Integer> ROOT_MANAGER_UNFOLD_DEPTH = new ThreadLocal<Integer>();

    /** 仅在 MultiWindowRoot.onChildTaskStatusChanged() 内让 RootLayout.isUnfold() 返回 true。 */
    private static final ThreadLocal<Integer> ROOT_LAYOUT_UNFOLD_DEPTH = new ThreadLocal<Integer>();

    private SystemUiSplitHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        Class<?> rootMgrCls = Hooks.findClassOrNull(CLS_ROOT_MANAGER, cl);
        if (rootMgrCls == null) {
            Logx.w("SplitSysUI: RootManager not found in " + cl);
            return 0;
        }
        if (!OuterScreenGuard.isFoldableDevice(cl)) {
            Logx.i("SplitSysUI: not a foldable device, skip");
            return 0;
        }

        int installed = 0;
        installed += installRootManagerUnfoldGate(module, cl, rootMgrCls);
        installed += installControllerGates(module, cl);
        installed += installRootGates(module, cl);
        installed += installStandardLayoutHook(module, cl);
        installed += installPopMenuHook(module, cl, rootMgrCls);

        Logx.i("SystemUI split-4 hooks installed count=" + installed);
        return installed;
    }

    private static int installRootManagerUnfoldGate(
            XposedModule module, ClassLoader cl, Class<?> rootMgrCls) {
        int count = 0;
        try {
            Method isUnFolded = Hooks.findMethod(rootMgrCls, "isUnFolded");
            Hooks.hook(module, isUnFolded, chain -> {
                Object result = chain.proceed();
                if (!Boolean.FALSE.equals(result)) {
                    return result;
                }
                Integer depth = ROOT_MANAGER_UNFOLD_DEPTH.get();
                if (depth == null || depth.intValue() <= 0) {
                    return result;
                }
                Context ctx = extractContext(chain.getThisObject());
                if (OuterScreenGuard.isSystemModeBlocked(ctx)) {
                    return result;
                }
                Logx.iLimited("split.rm.unfold", 10,
                        "SplitSysUI: RootManager.isUnFolded -> true (outer 4-split gate)");
                return Boolean.TRUE;
            });
            Logx.d("SplitSysUI: hooked RootManager.isUnFolded");
            count++;
        } catch (Throwable t) {
            Logx.w("SplitSysUI: hook RootManager.isUnFolded failed", t);
        }

        try {
            Class<?> rootLayoutCls = Class.forName(CLS_ROOT_LAYOUT, false, cl);
            Method isUnfold = Hooks.findMethod(rootLayoutCls, "isUnfold");
            Hooks.hook(module, isUnfold, chain -> {
                Object result = chain.proceed();
                if (!Boolean.FALSE.equals(result)) {
                    return result;
                }
                Integer depth = ROOT_LAYOUT_UNFOLD_DEPTH.get();
                if (depth == null || depth.intValue() <= 0) {
                    return result;
                }
                Logx.iLimited("split.rl.unfold", 6,
                        "SplitSysUI: RootLayout.isUnfold -> true (outer grouped task sync)");
                return Boolean.TRUE;
            });
            Logx.d("SplitSysUI: hooked RootLayout.isUnfold");
            count++;
        } catch (Throwable t) {
            Logx.w("SplitSysUI: hook RootLayout.isUnfold failed", t);
        }
        return count;
    }

    private static int installControllerGates(XposedModule module, ClassLoader cl) {
        int count = 0;
        Class<?> ctrlCls = Hooks.findClassOrNull(CLS_MW_CONTROLLER, cl);
        if (ctrlCls == null) {
            Logx.w("SplitSysUI: MultiWindowController not found");
            return 0;
        }

        // 1. MultiWindowController.isScenesNotAllowEnterMultiwindow(int displayId, int windowNum, int way)
        try {
            Method m = Hooks.findMethod(ctrlCls, "isScenesNotAllowEnterMultiwindow",
                    int.class, int.class, int.class);
            Hooks.hook(module, m, chain -> {
                int windowNum = (chain.getArgs().size() >= 2 && chain.getArg(1) instanceof Integer)
                        ? ((Integer) chain.getArg(1)).intValue() : 0;
                if (windowNum > 2 && windowNum <= MAX_OUTER_SPLIT_WINDOWS) {
                    pushDepth(ROOT_MANAGER_UNFOLD_DEPTH);
                    try {
                        return chain.proceed();
                    } finally {
                        popDepth(ROOT_MANAGER_UNFOLD_DEPTH);
                    }
                }
                return chain.proceed();
            });
            Logx.d("SplitSysUI: hooked MultiWindowController.isScenesNotAllowEnterMultiwindow");
            count++;
        } catch (Throwable t) {
            Logx.w("SplitSysUI: hook isScenesNotAllowEnterMultiwindow failed", t);
        }

        // 2. MultiWindowController.enterMultiWindowFromFreeform(RunningTaskInfo, WCT, int, int)
        try {
            Method m = Hooks.findMethodByParamCount(ctrlCls, "enterMultiWindowFromFreeform", 4);
            Hooks.hook(module, m, chain -> {
                pushDepth(ROOT_MANAGER_UNFOLD_DEPTH);
                try {
                    return chain.proceed();
                } finally {
                    popDepth(ROOT_MANAGER_UNFOLD_DEPTH);
                }
            });
            Logx.d("SplitSysUI: hooked MultiWindowController.enterMultiWindowFromFreeform");
            count++;
        } catch (Throwable t) {
            Logx.w("SplitSysUI: hook enterMultiWindowFromFreeform failed", t);
        }
        return count;
    }

    private static int installRootGates(XposedModule module, ClassLoader cl) {
        int count = 0;
        Class<?> rootCls = Hooks.findClassOrNull(CLS_MW_ROOT, cl);
        if (rootCls == null) {
            Logx.w("SplitSysUI: MultiWindowRoot not found");
            return 0;
        }

        // 3. MultiWindowRoot.isSupportEnterMinimized()：放行外屏顶栏「添加分屏」进入选应用态
        try {
            Method m = Hooks.findMethod(rootCls, "isSupportEnterMinimized");
            Hooks.hook(module, m, chain -> {
                pushDepth(ROOT_MANAGER_UNFOLD_DEPTH);
                try {
                    return chain.proceed();
                } finally {
                    popDepth(ROOT_MANAGER_UNFOLD_DEPTH);
                }
            });
            Logx.d("SplitSysUI: hooked MultiWindowRoot.isSupportEnterMinimized");
            count++;
        } catch (Throwable t) {
            Logx.w("SplitSysUI: hook isSupportEnterMinimized failed", t);
        }

        // 4. MultiWindowRoot.onChildTaskStatusChanged(Stage, int, boolean, boolean)
        try {
            Method m = Hooks.findMethodByParamCount(rootCls, "onChildTaskStatusChanged", 4);
            Hooks.hook(module, m, chain -> {
                Object root = chain.getThisObject();
                int stages = getStagesCount(root);
                if (stages > 2 && stages <= MAX_OUTER_SPLIT_WINDOWS) {
                    pushDepth(ROOT_LAYOUT_UNFOLD_DEPTH);
                    try {
                        return chain.proceed();
                    } finally {
                        popDepth(ROOT_LAYOUT_UNFOLD_DEPTH);
                    }
                }
                return chain.proceed();
            });
            Logx.d("SplitSysUI: hooked MultiWindowRoot.onChildTaskStatusChanged");
            count++;
        } catch (Throwable t) {
            Logx.w("SplitSysUI: hook onChildTaskStatusChanged failed", t);
        }

        // 5. MultiWindowRoot.onFoldStateChange(DisplayAreaInfo, WindowContainerTransaction)
        // 内屏 3~4 窗标准分屏合盖到外屏时，避免被原厂 prepareMoveBackRoot 强制解散，改由外屏 relayout 接管
        try {
            Method m = Hooks.findMethodByParamCount(rootCls, "onFoldStateChange", 2);
            Hooks.hook(module, m, chain -> {
                Object root = chain.getThisObject();
                if (shouldPreserveMultiSplitOnFold(root)) {
                    try {
                        Hooks.call(root, "finishResizingAnimations",
                                new Class<?>[]{Class.forName("android.window.WindowContainerTransaction", false, cl)},
                                new Object[]{null});
                    } catch (Throwable ignored) {
                    }
                    Logx.iLimited("split.fold.keep", 6,
                            "SplitSysUI: preserved outer 3/4-split on fold");
                    return null;
                }
                return chain.proceed();
            });
            Logx.d("SplitSysUI: hooked MultiWindowRoot.onFoldStateChange");
            count++;
        } catch (Throwable t) {
            Logx.w("SplitSysUI: hook onFoldStateChange failed", t);
        }
        return count;
    }

    // 6. MultiStandardLayout.isSupportedSceneWhenConfigChanged()：外屏 2~4 窗配置变更（旋转/折叠）全部放行
    private static int installStandardLayoutHook(XposedModule module, ClassLoader cl) {
        try {
            Class<?> layoutCls = Class.forName(CLS_STD_LAYOUT, false, cl);
            Method m = Hooks.findMethod(layoutCls, "isSupportedSceneWhenConfigChanged");
            Hooks.hook(module, m, chain -> {
                Object result = chain.proceed();
                if (!Boolean.FALSE.equals(result)) {
                    return result;
                }
                int rooms = getRoomsCount(chain.getThisObject());
                if (rooms >= 2 && rooms <= MAX_OUTER_SPLIT_WINDOWS) {
                    Logx.iLimited("split.layout.cfg", 8,
                            "SplitSysUI: MultiStandardLayout config change allowed rooms=" + rooms);
                    return Boolean.TRUE;
                }
                return result;
            });
            Logx.d("SplitSysUI: hooked MultiStandardLayout.isSupportedSceneWhenConfigChanged");
            return 1;
        } catch (Throwable t) {
            Logx.w("SplitSysUI: hook MultiStandardLayout failed", t);
            return 0;
        }
    }

    // 7. ListPopMenuView.updateAdapter(Scene, Bundle)：
    //    外屏补开顶栏「原子工作台」按钮，并在分屏活跃态补开「添加分屏」（最多 4 窗）与 2 窗横竖切换
    private static int installPopMenuHook(
            XposedModule module, ClassLoader cl, Class<?> rootMgrCls) {
        try {
            Class<?> popCls = Class.forName(CLS_LIST_POP_MENU, false, cl);
            Class<?> sceneCls = Class.forName(CLS_POP_SCENE, false, cl);
            Class<?> handlerCls = Hooks.findClassOrNull(CLS_POP_HANDLER, cl);
            Class<?> mtConstCls = Hooks.findClassOrNull(CLS_MT_CONSTANTS, cl);

            final String keyIsUnfold = readStringConst(handlerCls, "BUNDLE_KEY_IS_UNFOLD", "isUnfold");
            final String keyShowMultiTask = readStringConst(handlerCls,
                    "BUNDLE_KEY_IS_SHOW_MULTITASK_ENTRANCE", "isShowMultiTaskEntrance");
            final String keySupportMultiTask = readStringConst(handlerCls,
                    "BUNDLE_KEY_IS_SUPPORT_MULTITASK", "isSupportMultiTask");

            Method updateAdapter = Hooks.findMethod(popCls, "updateAdapter", sceneCls, Bundle.class);
            Hooks.hook(module, updateAdapter, chain -> {
                try {
                    Bundle bundle = (chain.getArgs().size() >= 2 && chain.getArg(1) instanceof Bundle)
                            ? (Bundle) chain.getArg(1) : null;
                    if (bundle != null && !bundle.getBoolean(keyIsUnfold, true)) {
                        Context ctx = extractContext(chain.getThisObject());
                        if (!OuterScreenGuard.isSystemModeBlocked(ctx)) {
                            // 外屏补开顶栏「原子工作台」入口可见性
                            boolean supportMt = mtConstCls == null
                                    || Hooks.getStaticBool(mtConstCls, "SUPPORT_VIVO_MULTI_TASK", true);
                            if (supportMt && !bundle.getBoolean(keyShowMultiTask, false)) {
                                bundle.putBoolean(keyShowMultiTask, true);
                                // 若未因包黑名单禁止，确保按钮可点
                                if (!bundle.containsKey(keySupportMultiTask)) {
                                    bundle.putBoolean(keySupportMultiTask, true);
                                }
                                Logx.iLimited("split.pop.mt", 6,
                                        "SplitSysUI: ListPopMenuView outer multitask entrance enabled");
                            }
                            // 仅在多窗分屏已激活时放开 isUnfold，显示「添加分屏」(<4窗) 及 2 窗横竖切换
                            if (isMultiWindowActive(rootMgrCls)) {
                                bundle.putBoolean(keyIsUnfold, true);
                                Logx.iLimited("split.pop.add", 8,
                                        "SplitSysUI: ListPopMenuView outer add-split (<4) enabled");
                            }
                        }
                    }
                } catch (Throwable t) {
                    Logx.w("SplitSysUI: patch ListPopMenuView bundle failed", t);
                }
                return chain.proceed();
            });
            Logx.d("SplitSysUI: hooked ListPopMenuView.updateAdapter");
            return 1;
        } catch (Throwable t) {
            Logx.w("SplitSysUI: hook ListPopMenuView failed", t);
            return 0;
        }
    }

    private static boolean shouldPreserveMultiSplitOnFold(Object root) {
        if (root == null) {
            return false;
        }
        try {
            Object rm = Hooks.getFieldOrNull(root, "mRootManager");
            if (rm == null) {
                return false;
            }
            Object unfolded = Hooks.call(rm, "isUnFolded", new Class<?>[0]);
            if (Boolean.TRUE.equals(unfolded)) {
                return false;
            }
            Object hasChild = Hooks.call(root, "hasChildInStages", new Class<?>[0]);
            if (!Boolean.TRUE.equals(hasChild)) {
                return false;
            }
            Object isStd = Hooks.call(root, "isStandard", new Class<?>[0]);
            if (!Boolean.TRUE.equals(isStd)) {
                return false;
            }
            Object validObj = Hooks.call(root, "getValidStagesCount", new Class<?>[0]);
            int valid = (validObj instanceof Integer) ? ((Integer) validObj).intValue() : 0;
            return valid > 2 && valid <= MAX_OUTER_SPLIT_WINDOWS;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isMultiWindowActive(Class<?> rootMgrCls) {
        try {
            Object rm = Hooks.callStatic(rootMgrCls, "getInstance", new Class<?>[0]);
            if (rm == null) {
                return false;
            }
            Object active = Hooks.call(rm, "isMultiWindowActive", new Class<?>[0]);
            return Boolean.TRUE.equals(active);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int getStagesCount(Object root) {
        if (root == null) {
            return 0;
        }
        try {
            Object v = Hooks.call(root, "getStagesCount", new Class<?>[0]);
            return (v instanceof Integer) ? ((Integer) v).intValue() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int getRoomsCount(Object layout) {
        if (layout == null) {
            return 0;
        }
        try {
            Object v = Hooks.call(layout, "getRoomsCount", new Class<?>[0]);
            return (v instanceof Integer) ? ((Integer) v).intValue() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String readStringConst(Class<?> clazz, String fieldName, String fallback) {
        Object v = Hooks.getStaticFieldOrNull(clazz, fieldName);
        return (v instanceof String) ? (String) v : fallback;
    }

    private static Context extractContext(Object target) {
        Object c = Hooks.getFieldOrNull(target, "mContext");
        if (c instanceof Context) {
            return (Context) c;
        }
        return OuterScreenGuard.currentApplication();
    }

    private static void pushDepth(ThreadLocal<Integer> tl) {
        Integer prev = tl.get();
        tl.set(Integer.valueOf((prev == null ? 0 : prev.intValue()) + 1));
    }

    private static void popDepth(ThreadLocal<Integer> tl) {
        Integer prev = tl.get();
        int cur = prev == null ? 0 : prev.intValue();
        if (cur <= 1) {
            tl.remove();
        } else {
            tl.set(Integer.valueOf(cur - 1));
        }
    }
}
