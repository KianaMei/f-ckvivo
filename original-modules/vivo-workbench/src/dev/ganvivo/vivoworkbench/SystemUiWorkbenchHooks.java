package dev.ganvivo.vivoworkbench;

import android.app.ActivityManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.github.libxposed.api.XposedModule;

/**
 * com.android.systemui（WMShell: /system/framework/com.android.wm.shell.jar）侧外屏原子工作台解锁。
 *
 * 核心原则：
 * 1. 绝不伪造 sIsFold=false —— 保持 sIsFold=true 让 VivoMultiTaskHelper.isPhoneState() 返回 true，
 *    自动启用 OriginOS 7 原生直板机竖屏工作台排版；
 * 2. 在切到外屏时补刷 LocationManager.initResource()、外屏物理宽高、UiUtil bounds 与 UiModel.onDisplayChange()；
 * 3. 在 SystemUI 侧放行顶栏/小窗/分屏菜单（VivoMultiTaskProxy + MinimizeThumbnailContainerView）
 *    及桌面快捷组合（VivoMultiTaskController.moveTasksToVivoMultiTask）；
 * 4. 不动合盖强退逻辑（保留工作台活跃时动态合盖的保护），不动右下角手势（不碰 system_server）。
 */
final class SystemUiWorkbenchHooks {

    private static final String CLS_HELPER =
            "com.android.wm.shell.vivomultitask.utils.VivoMultiTaskHelper";
    private static final String CLS_PROXY =
            "com.android.wm.shell.vivomultitask.VivoMultiTaskProxy";
    private static final String CLS_CONTROLLER =
            "com.android.wm.shell.vivomultitask.VivoMultiTaskController";
    private static final String CLS_COORDINATOR =
            "com.android.wm.shell.vivomultitask.VivoMultiTaskCoordinator";
    private static final String CLS_DEVICE_STATE_LISTENER =
            "com.android.wm.shell.vivomultitask.VivoMultiTaskCoordinator$DeviceStateListener";
    private static final String CLS_LOCATION_MANAGER =
            "com.android.wm.shell.vivomultitask.vivomultitaskui.VivoMultiTaskLocationManager";
    private static final String CLS_UI_UTIL =
            "com.android.wm.shell.vivomultitask.vivomultitaskui.VivoMultiTaskUiUtil";
    private static final String CLS_MINIMIZE_THUMB =
            "com.android.wm.shell.vivofreeform.minimize.view.thumbnail.MinimizeThumbnailContainerView";
    private static final String CLS_CAP_SUB_WINDOW_MGR =
            "com.android.wm.shell.vivofreeform.caption.popmenu.CapSubWindowManager";
    private static final String CLS_RESIDENT_MULTI_WINDOW =
            "com.android.wm.shell.vivofreeform.caption.popmenu.ResidentMultiWindow";

    /** 仅在 VivoMultiTaskController.moveTasksToVivoMultiTask(Bundle, ArrayList) 内部放行快捷组合外屏检查。 */
    private static final ThreadLocal<Integer> SHORTCUT_ENTER_DEPTH = new ThreadLocal<Integer>();

    /** 仅在 ResidentMultiWindow.loadDimensions() 内部放行小窗顶栏弹出菜单的 CapSubWindowManager.isFoldState()。 */
    private static final ThreadLocal<Integer> FREEFORM_POPMENU_DEPTH = new ThreadLocal<Integer>();

    /** 运行期捕获的 VivoMultiTaskController 实例，供控制中心「打开工作台」磁贴直接调用。 */
    private static final AtomicReference<WeakReference<Object>> CONTROLLER_REF =
            new AtomicReference<WeakReference<Object>>();
    private static final AtomicBoolean TILE_RECEIVER_REGISTERED = new AtomicBoolean(false);
    private static volatile ClassLoader sShellClassLoader;
    private static volatile Class<?> sHelperClass;
    private static volatile Class<?> sUiUtilClass;

    private static final long TILE_COLLAPSE_DELAY_MS = 280L;

    private SystemUiWorkbenchHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        Class<?> helperCls = Hooks.findClassOrNull(CLS_HELPER, cl);
        if (helperCls == null) {
            Logx.w("SystemUI: VivoMultiTaskHelper not found in " + cl);
            return 0;
        }
        if (!OuterScreenGuard.isFoldableDevice(cl) || !OuterScreenGuard.isFeatureSupported(cl)) {
            Logx.i("SystemUI: not a foldable device with vivo.software.multitask, skip");
            return 0;
        }

        sShellClassLoader = cl;
        sHelperClass = helperCls;
        sUiUtilClass = Hooks.findClassOrNull(CLS_UI_UTIL, cl);

        int installed = 0;
        installed += installProxySupportHook(module, cl, helperCls);
        installed += installMinimizeThumbSupportHook(module, cl, helperCls);
        installed += installFreeformPopMenuHook(module, cl, helperCls);
        installed += installShortcutEnterHook(module, cl);
        installed += installLocationManagerHook(module, cl, helperCls);
        installed += installCoordinatorHooks(module, cl, helperCls);
        installed += installCornerRadiusHook(module, cl, helperCls);
        installed += installTileBridgeHooks(module, cl);

        Logx.i("SystemUI workbench hooks installed count=" + installed);
        return installed;
    }

    /** 1. 放行小窗/分屏/顶栏小白条菜单的 isSupportVivoMultiTask() 外屏检查。 */
    private static int installProxySupportHook(XposedModule module, ClassLoader cl, Class<?> helperCls) {
        try {
            Class<?> proxyCls = Class.forName(CLS_PROXY, false, cl);
            Method m = Hooks.findMethod(proxyCls, "isSupportVivoMultiTask");
            Hooks.hook(module, m, chain -> {
                Object result = chain.proceed();
                if (!Boolean.FALSE.equals(result)) {
                    return result;
                }
                Context ctx = extractContext(chain.getThisObject());
                if (!shouldUnlockOuterSupport(cl, helperCls, ctx)) {
                    return result;
                }
                Logx.iLimited("sysui.proxy.support", 8, "SystemUI: VivoMultiTaskProxy.isSupportVivoMultiTask -> true (outer)");
                return Boolean.TRUE;
            });
            Logx.d("SystemUI: hooked VivoMultiTaskProxy.isSupportVivoMultiTask");
            return 1;
        } catch (Throwable t) {
            Logx.w("SystemUI: hook VivoMultiTaskProxy failed", t);
            return 0;
        }
    }

    /** 2. 放行小窗最小化缩略图入口的 isSupportVivoMultiTask()。 */
    private static int installMinimizeThumbSupportHook(XposedModule module, ClassLoader cl, Class<?> helperCls) {
        try {
            Class<?> thumbCls = Class.forName(CLS_MINIMIZE_THUMB, false, cl);
            Method m = Hooks.findMethod(thumbCls, "isSupportVivoMultiTask");
            Hooks.hook(module, m, chain -> {
                Object result = chain.proceed();
                if (!Boolean.FALSE.equals(result)) {
                    return result;
                }
                Context ctx = extractContext(chain.getThisObject());
                if (!shouldUnlockOuterSupport(cl, helperCls, ctx)) {
                    return result;
                }
                Logx.iLimited("sysui.thumb.support", 5, "SystemUI: MinimizeThumbnailContainerView.isSupportVivoMultiTask -> true (outer)");
                return Boolean.TRUE;
            });
            Logx.d("SystemUI: hooked MinimizeThumbnailContainerView.isSupportVivoMultiTask");
            return 1;
        } catch (Throwable t) {
            Logx.w("SystemUI: hook MinimizeThumbnailContainerView failed", t);
            return 0;
        }
    }

    /**
     * 2b. 放行外屏小窗顶部小白条点击弹出菜单（ResidentMultiWindow）里的「原子工作台」按钮：
     * OriginOS 7 在 ResidentMultiWindow.loadDimensions(Context, int, int) 中写死
     * `mIsSupportVivoMultiTask = SUPPORT_VIVO_MULTI_TASK && !mWindowManager.isFoldState()`，
     * 仅在该同步调用栈内将 CapSubWindowManager.isFoldState() 放行为 false，
     * 保留原厂黑名单检查（isSupportMultiTask）且不干扰小窗其他折叠态逻辑。
     */
    private static int installFreeformPopMenuHook(XposedModule module, ClassLoader cl, Class<?> helperCls) {
        int count = 0;
        try {
            Class<?> popCls = Class.forName(CLS_RESIDENT_MULTI_WINDOW, false, cl);
            Class<?> mgrCls = Class.forName(CLS_CAP_SUB_WINDOW_MGR, false, cl);
            Method loadDims = Hooks.findMethod(popCls, "loadDimensions", Context.class, int.class, int.class);
            Method isFoldState = Hooks.findMethod(mgrCls, "isFoldState");

            Hooks.hook(module, loadDims, chain -> {
                Integer prev = FREEFORM_POPMENU_DEPTH.get();
                int next = (prev == null ? 0 : prev.intValue()) + 1;
                FREEFORM_POPMENU_DEPTH.set(Integer.valueOf(next));
                try {
                    return chain.proceed();
                } finally {
                    if (next <= 1) {
                        FREEFORM_POPMENU_DEPTH.remove();
                    } else {
                        FREEFORM_POPMENU_DEPTH.set(Integer.valueOf(next - 1));
                    }
                }
            });
            count++;

            Hooks.hook(module, isFoldState, chain -> {
                Integer depth = FREEFORM_POPMENU_DEPTH.get();
                if (depth != null && depth.intValue() > 0) {
                    Object res = chain.proceed();
                    if (Boolean.TRUE.equals(res)) {
                        Context ctx = extractContext(chain.getThisObject());
                        if (shouldUnlockOuterSupport(cl, helperCls, ctx)) {
                            Logx.iLimited("sysui.ffpop.mt", 8,
                                    "SystemUI: ResidentMultiWindow outer multitask entrance enabled");
                            return Boolean.FALSE;
                        }
                    }
                    return res;
                }
                return chain.proceed();
            });
            count++;
            Logx.d("SystemUI: hooked ResidentMultiWindow outer multitask gate");
        } catch (Throwable t) {
            Logx.w("SystemUI: hook ResidentMultiWindow outer multitask gate failed", t);
        }
        return count;
    }

    /**
     * 3. 放行桌面快捷方式组合在外屏进入（VivoMultiTaskController L282）：
     * 仅在 moveTasksToVivoMultiTask(Bundle, ArrayList) 同步调用栈内让 getFoldState() 返回 false，
     * 绝不影响 sIsFold 或其他路径。
     */
    private static int installShortcutEnterHook(XposedModule module, ClassLoader cl) {
        int count = 0;
        try {
            Class<?> ctrlCls = Class.forName(CLS_CONTROLLER, false, cl);
            Class<?> coordCls = Class.forName(CLS_COORDINATOR, false, cl);
            Method moveTasks = Hooks.findMethod(ctrlCls, "moveTasksToVivoMultiTask",
                    Bundle.class, ArrayList.class);
            Method getFoldState = Hooks.findMethod(coordCls, "getFoldState");

            Hooks.hook(module, moveTasks, chain -> {
                Integer prev = SHORTCUT_ENTER_DEPTH.get();
                int next = (prev == null ? 0 : prev.intValue()) + 1;
                SHORTCUT_ENTER_DEPTH.set(Integer.valueOf(next));
                try {
                    return chain.proceed();
                } finally {
                    if (next <= 1) {
                        SHORTCUT_ENTER_DEPTH.remove();
                    } else {
                        SHORTCUT_ENTER_DEPTH.set(Integer.valueOf(next - 1));
                    }
                }
            });
            count++;

            Hooks.hook(module, getFoldState, chain -> {
                Integer depth = SHORTCUT_ENTER_DEPTH.get();
                if (depth != null && depth.intValue() > 0) {
                    Object res = chain.proceed();
                    if (Boolean.TRUE.equals(res)) {
                        Logx.iLimited("sysui.shortcut.enter", 5,
                                "SystemUI: shortcut outer-screen gate lifted");
                        return Boolean.FALSE;
                    }
                    return res;
                }
                return chain.proceed();
            });
            count++;
            Logx.d("SystemUI: hooked shortcut outer-screen gate");
        } catch (Throwable t) {
            Logx.w("SystemUI: hook shortcut enter failed", t);
        }
        return count;
    }

    /**
     * 4. 修复 LocationManager.initResource()：
     * 原厂在 IS_FOLD 下强制过滤 physicalHeight/physicalWidth < 2.0（只取内屏）写入 mDisplayWidth/Height。
     * 外屏态（isPhoneState() == true）执行 initResource() 后，立刻将 mDisplayWidth/Height 纠偏为外屏物理宽高。
     */
    private static int installLocationManagerHook(XposedModule module, ClassLoader cl, Class<?> helperCls) {
        try {
            Class<?> lmCls = Class.forName(CLS_LOCATION_MANAGER, false, cl);
            Method initResource = Hooks.findMethod(lmCls, "initResource");
            Hooks.hook(module, initResource, chain -> {
                Object result = chain.proceed();
                if (!Hooks.getStaticBool(helperCls, "IS_FOLD", false)) {
                    return result;
                }
                if (!Hooks.getStaticBool(helperCls, "sIsFold", false)) {
                    return result;
                }
                Object lm = chain.getThisObject();
                Context ctx = extractContext(lm);
                applyOuterDisplaySizeToLocationManager(lm, ctx, null);
                return result;
            });
            Logx.d("SystemUI: hooked VivoMultiTaskLocationManager.initResource");
            return 1;
        } catch (Throwable t) {
            Logx.w("SystemUI: hook LocationManager.initResource failed", t);
            return 0;
        }
    }

    /**
     * 5. 修复 Coordinator 在折叠切换、配置变更及进入工作台前的外屏状态同步：
     * - DeviceStateListener.onDeviceStateChanged：切换屏幕后补刷 initResource()、外屏 bounds、mIsSupportTopBottomUI；
     * - onDisplayConfigurationChanged：外屏不再跳过 uiModel.onDisplayChange()；
     * - moveTasksToVivoMultiTask（7 参主入口）：进入前幂等校验外屏 Phone* 参数与 bounds 已初始化。
     */
    private static int installCoordinatorHooks(XposedModule module, ClassLoader cl, Class<?> helperCls) {
        int count = 0;
        Class<?> coordCls = Hooks.findClassOrNull(CLS_COORDINATOR, cl);
        Class<?> uiUtilCls = Hooks.findClassOrNull(CLS_UI_UTIL, cl);
        if (coordCls == null) {
            return 0;
        }

        // 5a. DeviceStateListener.onDeviceStateChanged(DeviceState)
        try {
            Class<?> listenerCls = Class.forName(CLS_DEVICE_STATE_LISTENER, false, cl);
            Class<?> deviceStateCls = Class.forName("android.hardware.devicestate.DeviceState", false, cl);
            Method onChanged = Hooks.findMethod(listenerCls, "onDeviceStateChanged", deviceStateCls);
            Hooks.hook(module, onChanged, chain -> {
                boolean prevFold = Hooks.getStaticBool(helperCls, "sIsFold", false);
                Object result = chain.proceed();
                boolean nowFold = Hooks.getStaticBool(helperCls, "sIsFold", false);
                Object coordinator = Hooks.getFieldOrNull(chain.getThisObject(), "this$0");
                captureControllerFromCoordinator(coordinator);
                if (coordinator != null && (prevFold != nowFold || nowFold)) {
                    syncCoordinatorForCurrentScreen(coordinator, helperCls, uiUtilCls, nowFold, null, "deviceState");
                }
                return result;
            });
            Logx.d("SystemUI: hooked DeviceStateListener.onDeviceStateChanged");
            count++;
        } catch (Throwable t) {
            Logx.w("SystemUI: hook DeviceStateListener failed", t);
        }

        // 5b. Coordinator.onDisplayConfigurationChanged(int, Configuration)
        try {
            Method onConfig = Hooks.findMethod(coordCls, "onDisplayConfigurationChanged",
                    int.class, Configuration.class);
            Hooks.hook(module, onConfig, chain -> {
                Object coordinator = chain.getThisObject();
                captureControllerFromCoordinator(coordinator);
                int displayId = ((Integer) chain.getArg(0)).intValue();
                Configuration config = (Configuration) chain.getArg(1);
                int prevRotation = Hooks.getIntField(coordinator, "mCurrentRotation", -1);

                Object result = chain.proceed();

                if (displayId != 0 || config == null) {
                    return result;
                }
                boolean isFolded = Hooks.getBoolField(coordinator, "mIsFolded", false);
                boolean isTablet = Hooks.getStaticBool(helperCls, "IS_TABLET", false);
                if (isFolded && !isTablet) {
                    Rect bounds = OuterScreenGuard.getBoundsFromConfig(config);
                    syncCoordinatorForCurrentScreen(coordinator, helperCls, uiUtilCls, true, bounds, "displayConfig");
                    Object uiModel = Hooks.getFieldOrNull(coordinator, "mVivoMultiTaskUiModel");
                    if (uiModel != null) {
                        try {
                            Hooks.call(uiModel, "onDisplayChange",
                                    new Class<?>[]{Configuration.class, int.class},
                                    config, Integer.valueOf(prevRotation));
                            Logx.iLimited("sysui.uimodel.display", 6,
                                    "SystemUI: synced UiModel.onDisplayChange on outer bounds=" + bounds);
                        } catch (Throwable t) {
                            Logx.w("SystemUI: UiModel.onDisplayChange failed on outer", t);
                        }
                    }
                }
                return result;
            });
            Logx.d("SystemUI: hooked Coordinator.onDisplayConfigurationChanged");
            count++;
        } catch (Throwable t) {
            Logx.w("SystemUI: hook Coordinator.onDisplayConfigurationChanged failed", t);
        }

        // 5c. Coordinator.moveTasksToVivoMultiTask（7 参主入口）：
        //   ① 进入前幂等兜底确保外屏资源就绪；
        //   ② 当前带入前台应用时，默认只打开当前应用而不拼接上次历史（无应用桌面进入/最近任务组合卡/桌面快捷组合除外）。
        try {
            Method moveMain = Hooks.findMethodByParamCount(coordCls, "moveTasksToVivoMultiTask", 7);
            Hooks.hook(module, moveMain, chain -> {
                Object coordinator = chain.getThisObject();
                captureControllerFromCoordinator(coordinator);
                Context ctx = extractContext(coordinator);
                Object foldField = Hooks.getFieldOrNull(coordinator, "mIsFolded");
                boolean isFolded = (foldField instanceof Boolean)
                        ? ((Boolean) foldField).booleanValue()
                        : OuterScreenGuard.isCurrentDefaultDisplayOuter(ctx);
                if (isFolded) {
                    Rect bounds = (Rect) Hooks.getFieldOrNull(coordinator, "mDisplayBounds");
                    if ((bounds == null || bounds.isEmpty()) && ctx != null) {
                        bounds = OuterScreenGuard.getBoundsFromConfig(ctx.getResources().getConfiguration());
                    }
                    ensureOuterReadyBeforeEnter(coordinator, helperCls, uiUtilCls, bounds);
                }

                boolean ignoreHistory = shouldIgnoreHistoryOnCurrentEnter(
                        coordinator,
                        chain.getArgs().size() > 0 ? chain.getArg(0) : null,
                        chain.getArgs().size() > 2 ? chain.getArg(2) : null,
                        chain.getArgs().size() > 6 ? chain.getArg(6) : null);
                boolean toggledIgnore = false;
                if (ignoreHistory && !Hooks.getBoolField(coordinator, "IGNORE_ALL_HISTORY", false)) {
                    try {
                        Hooks.setField(coordinator, "IGNORE_ALL_HISTORY", Boolean.TRUE);
                        toggledIgnore = true;
                        int way = Hooks.getIntField(coordinator, "mEnterMultiTaskWay", 0);
                        int taskCount = (chain.getArg(2) instanceof List<?>) ? ((List<?>) chain.getArg(2)).size() : 0;
                        Logx.iLimited("sysui.ignore.history", 12,
                                "SystemUI: current-app-only enter (skip history) way=" + way + " tasks=" + taskCount);
                    } catch (Throwable t) {
                        Logx.w("SystemUI: toggle IGNORE_ALL_HISTORY failed", t);
                    }
                }
                try {
                    return chain.proceed();
                } finally {
                    if (toggledIgnore) {
                        try {
                            Hooks.setField(coordinator, "IGNORE_ALL_HISTORY", Boolean.FALSE);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });
            Logx.d("SystemUI: hooked Coordinator.moveTasksToVivoMultiTask(7) pre-check & history guard");
            count++;
        } catch (Throwable t) {
            Logx.w("SystemUI: hook Coordinator.moveTasksToVivoMultiTask(7) failed", t);
        }

        return count;
    }

    /**
     * 判断本次进入工作台是否应跳过历史拼接（仅打开当前带入的应用）：
     * - 仅当 taskInfos 非空（存在当前应用/分屏应用）时生效；
     * - 放行最近任务「原子工作台组合卡片」（enterWay=6/7）与桌面「快捷组合图标」（enterWay=9 / enterReason=5）；
     * - 桌面无应用进入走 mayNeedColdStartInHistory，不经过本方法，天然保留上次历史恢复。
     */
    private static boolean shouldIgnoreHistoryOnCurrentEnter(
            Object coordinator, Object bundleObj, Object taskInfosObj, Object enterReasonObj) {
        if (!(taskInfosObj instanceof List<?>) || ((List<?>) taskInfosObj).isEmpty()) {
            return false;
        }
        int enterReason = (enterReasonObj instanceof Integer) ? ((Integer) enterReasonObj).intValue() : 0;
        if (enterReason == 5) {
            return false;
        }
        int enterWay = Hooks.getIntField(coordinator, "mEnterMultiTaskWay", 0);
        if (enterWay == 6 || enterWay == 7 || enterWay == 9) {
            return false;
        }
        if (bundleObj instanceof Bundle) {
            Bundle b = (Bundle) bundleObj;
            if (b.getBoolean("multi_task_shortcut_from_icon", false)) {
                return false;
            }
        }
        return true;
    }

    /** 6. 动态修正主卡片圆角（内屏启动时静态字段锁定 74px，外屏直板机应为 18dp）。 */
    private static int installCornerRadiusHook(XposedModule module, ClassLoader cl, Class<?> helperCls) {
        try {
            Class<?> uiUtilCls = Class.forName(CLS_UI_UTIL, false, cl);
            Method getCorner = Hooks.findMethod(uiUtilCls, "getCornerRadiusMainTask");
            Method dp2px = Hooks.findMethod(uiUtilCls, "dp2px", float.class);
            Hooks.hook(module, getCorner, chain -> {
                if (Hooks.getStaticBool(helperCls, "IS_FOLD", false)
                        && Hooks.getStaticBool(helperCls, "sIsFold", false)) {
                    Object px = Hooks.invoke(dp2px, null, Float.valueOf(18.0f));
                    if (px instanceof Integer) {
                        return px;
                    }
                }
                return chain.proceed();
            });
            Logx.d("SystemUI: hooked VivoMultiTaskUiUtil.getCornerRadiusMainTask");
            return 1;
        } catch (Throwable t) {
            Logx.w("SystemUI: hook getCornerRadiusMainTask failed", t);
            return 0;
        }
    }

    private static boolean shouldUnlockOuterSupport(ClassLoader cl, Class<?> helperCls, Context ctx) {
        if (!Hooks.getStaticBool(helperCls, "IS_FOLD", false)) {
            return false;
        }
        Context c = ctx != null ? ctx : OuterScreenGuard.currentApplication();
        boolean isFolded = Hooks.getStaticBool(helperCls, "sIsFold", false);
        if (!isFolded && OuterScreenGuard.isCurrentDefaultDisplayOuter(c)) {
            isFolded = true;
            try {
                Hooks.setStaticField(helperCls, "sIsFold", Boolean.TRUE);
            } catch (Throwable ignored) {
            }
        }
        if (!isFolded) {
            return false;
        }
        return !OuterScreenGuard.isSystemModeBlocked(c);
    }

    private static void syncCoordinatorForCurrentScreen(
            Object coordinator,
            Class<?> helperCls,
            Class<?> uiUtilCls,
            boolean isFolded,
            Rect configBounds,
            String source) {
        try {
            if (Hooks.getStaticBool(helperCls, "sIsFold", false) != isFolded) {
                Hooks.setStaticField(helperCls, "sIsFold", Boolean.valueOf(isFolded));
            }
            Context ctx = extractContext(coordinator);
            boolean isTablet = Hooks.getStaticBool(helperCls, "IS_TABLET", false);

            // 重算 mIsSupportTopBottomUI（原厂仅在构造时算一次）
            boolean supportTopBottom = isFolded;
            if (!supportTopBottom && !isTablet && ctx != null) {
                supportTopBottom = readAutoTopBottom(ctx.getContentResolver());
            }
            try {
                Hooks.setField(coordinator, "mIsSupportTopBottomUI", Boolean.valueOf(supportTopBottom));
            } catch (Throwable ignored) {
            }

            // 同步当前屏幕 bounds 到 UiUtil（仅在 bounds 比例与目标屏幕一致时写入，避免展开瞬间写入旧外屏尺寸）
            Rect bounds = configBounds;
            if ((bounds == null || bounds.isEmpty()) && ctx != null) {
                bounds = OuterScreenGuard.getBoundsFromConfig(ctx.getResources().getConfiguration());
            }
            if ((bounds == null || bounds.isEmpty())) {
                Object cur = Hooks.getFieldOrNull(coordinator, "mDisplayBounds");
                if (cur instanceof Rect && !((Rect) cur).isEmpty()) {
                    bounds = new Rect((Rect) cur);
                }
            }
            if (bounds != null && !bounds.isEmpty() && uiUtilCls != null
                    && isBoundsRatioMatchingScreen(bounds, isFolded)) {
                try {
                    Hooks.callStatic(uiUtilCls, "setVivoMultiTaskBound",
                            new Class<?>[]{Rect.class}, new Rect(bounds));
                } catch (Throwable ignored) {
                }
            }

            // 刷新 LocationManager：重新按最新 isPhoneState() 加载 Phone* 或 Fold* 参数，并纠偏屏幕宽高
            Object lm = Hooks.getFieldOrNull(coordinator, "mLocationManager");
            if (lm != null) {
                Hooks.call(lm, "initResource", new Class<?>[0]);
                if (isFolded) {
                    applyOuterDisplaySizeToLocationManager(lm, ctx, bounds);
                }
                // 仅在 mLocationManager 已就绪时同步可用区域（避开 Coordinator 构造早期 registerCallback 的空指针）
                try {
                    Hooks.call(coordinator, "updateMaxAvailableIfNeeded",
                            new Class<?>[]{boolean.class}, Boolean.TRUE);
                } catch (Throwable t) {
                    Logx.w("SystemUI: updateMaxAvailableIfNeeded failed (" + source + ")", t);
                }
            }

            Logx.iLimited("sysui.sync." + source + "." + isFolded, 8,
                    "SystemUI: synced screen source=" + source
                            + " isFolded=" + isFolded
                            + " supportTopBottom=" + supportTopBottom
                            + " lmReady=" + (lm != null)
                            + " bounds=" + bounds);
        } catch (Throwable t) {
            Logx.w("SystemUI: syncCoordinatorForCurrentScreen failed (" + source + ")", t);
        }
    }

    private static boolean isBoundsRatioMatchingScreen(Rect bounds, boolean isFolded) {
        if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0) {
            return false;
        }
        double ratio = (double) Math.max(bounds.width(), bounds.height())
                / (double) Math.min(bounds.width(), bounds.height());
        boolean boundsLookOuter = ratio >= 1.95d;
        return boundsLookOuter == isFolded;
    }

    private static void ensureOuterReadyBeforeEnter(
            Object coordinator,
            Class<?> helperCls,
            Class<?> uiUtilCls,
            Rect bounds) {
        try {
            Hooks.setStaticField(helperCls, "sIsFold", Boolean.TRUE);
            try {
                Hooks.setField(coordinator, "mIsSupportTopBottomUI", Boolean.TRUE);
            } catch (Throwable ignored) {
            }
            Object lm = Hooks.getFieldOrNull(coordinator, "mLocationManager");
            boolean needReinit = false;
            if (lm != null) {
                int phoneBasis = Hooks.getIntField(lm, "mVerticalPhoneItemWidthBasisPort", 0);
                int curW = Hooks.getIntField(lm, "mDisplayWidth", 0);
                int curH = Hooks.getIntField(lm, "mDisplayHeight", 0);
                boolean sizeLooksInner = (curW > 0 && curH > 0)
                        && ((double) Math.max(curW, curH) / (double) Math.min(curW, curH) < 1.95d);
                if (phoneBasis <= 0 || sizeLooksInner) {
                    needReinit = true;
                }
            }
            if (needReinit) {
                syncCoordinatorForCurrentScreen(coordinator, helperCls, uiUtilCls, true, bounds, "preEnter");
            } else if (bounds != null && !bounds.isEmpty() && uiUtilCls != null
                    && isBoundsRatioMatchingScreen(bounds, true)) {
                Hooks.callStatic(uiUtilCls, "setVivoMultiTaskBound",
                        new Class<?>[]{Rect.class}, new Rect(bounds));
            }
            Logx.iLimited("sysui.preenter", 10,
                    "SystemUI: preEnter outer ready needReinit=" + needReinit + " bounds=" + bounds);
        } catch (Throwable t) {
            Logx.w("SystemUI: ensureOuterReadyBeforeEnter failed", t);
        }
    }

    private static void applyOuterDisplaySizeToLocationManager(Object lm, Context ctx, Rect bounds) {
        try {
            int w = 0;
            int h = 0;
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                double ratio = (double) Math.max(bounds.width(), bounds.height())
                        / (double) Math.min(bounds.width(), bounds.height());
                if (ratio >= 1.95d) {
                    w = Math.min(bounds.width(), bounds.height());
                    h = Math.max(bounds.width(), bounds.height());
                }
            }
            if (w <= 0 || h <= 0) {
                int[] phys = OuterScreenGuard.findOuterPhysicalSize(ctx);
                if (phys != null && phys[0] > 0 && phys[1] > 0) {
                    w = Math.min(phys[0], phys[1]);
                    h = Math.max(phys[0], phys[1]);
                }
            }
            if (w > 0 && h > 0) {
                Hooks.setField(lm, "mDisplayWidth", Integer.valueOf(w));
                Hooks.setField(lm, "mDisplayHeight", Integer.valueOf(h));
                Logx.iLimited("sysui.lm.size", 6,
                        "SystemUI: LocationManager outer display size -> " + w + "x" + h);
            }
        } catch (Throwable t) {
            Logx.w("SystemUI: applyOuterDisplaySizeToLocationManager failed", t);
        }
    }

    private static Context extractContext(Object target) {
        Object c = Hooks.getFieldOrNull(target, "mContext");
        if (c instanceof Context) {
            return (Context) c;
        }
        return OuterScreenGuard.currentApplication();
    }

    private static boolean readAutoTopBottom(ContentResolver cr) {
        try {
            Object v = Hooks.callStatic(Settings.Secure.class, "getIntForUser",
                    new Class<?>[]{ContentResolver.class, String.class, int.class, int.class},
                    cr, "vivo_multi_task_auto_top_bottom", Integer.valueOf(1), Integer.valueOf(-2));
            if (v instanceof Integer) {
                return ((Integer) v).intValue() == 1;
            }
        } catch (Throwable ignored) {
        }
        return Settings.Secure.getInt(cr, "vivo_multi_task_auto_top_bottom", 1) == 1;
    }

    /**
     * 7. 控制中心「打开工作台」磁贴桥接：
     * 捕获运行中的 VivoMultiTaskController 并在 SystemUI 内注册带 PendingIntent 校验的内部广播接收器。
     */
    private static int installTileBridgeHooks(XposedModule module, ClassLoader cl) {
        int count = 0;
        try {
            Class<?> ctrlCls = Class.forName(CLS_CONTROLLER, false, cl);
            Method onInit = Hooks.findMethod(ctrlCls, "onInit");
            Hooks.hook(module, onInit, chain -> {
                Object result = chain.proceed();
                captureController(chain.getThisObject());
                return result;
            });
            Logx.d("SystemUI: hooked VivoMultiTaskController.onInit for tile bridge");
            count++;
        } catch (Throwable t) {
            Logx.w("SystemUI: hook VivoMultiTaskController.onInit failed", t);
        }

        try {
            Class<?> coordCls = Class.forName(CLS_COORDINATOR, false, cl);
            Class<?> ctrlCls = Class.forName(CLS_CONTROLLER, false, cl);
            Method setCtrl = Hooks.findMethod(coordCls, "setVivoMultiTaskController", ctrlCls);
            Hooks.hook(module, setCtrl, chain -> {
                Object result = chain.proceed();
                if (!chain.getArgs().isEmpty()) {
                    captureController(chain.getArg(0));
                }
                return result;
            });
            Logx.d("SystemUI: hooked Coordinator.setVivoMultiTaskController for tile bridge");
            count++;
        } catch (Throwable t) {
            Logx.w("SystemUI: hook setVivoMultiTaskController failed", t);
        }

        // 若进程启动早于回调，也先尝试注册接收器，控制器对象由后续懒捕获补齐
        ensureTileReceiverRegistered(OuterScreenGuard.currentApplication());
        return count;
    }

    private static void captureControllerFromCoordinator(Object coordinator) {
        if (coordinator == null) {
            return;
        }
        WeakReference<Object> ref = CONTROLLER_REF.get();
        if (ref != null && ref.get() != null) {
            return;
        }
        Object ctrl = Hooks.getFieldOrNull(coordinator, "mVivoMultiTaskController");
        if (ctrl != null) {
            captureController(ctrl);
        }
    }

    private static void captureController(Object controller) {
        if (controller == null) {
            return;
        }
        WeakReference<Object> prev = CONTROLLER_REF.get();
        boolean changed = (prev == null || prev.get() != controller);
        CONTROLLER_REF.set(new WeakReference<Object>(controller));
        if (changed) {
            Logx.i("SystemUI: captured VivoMultiTaskController for QS tile");
        }
        ensureTileReceiverRegistered(extractContext(controller));
    }

    private static void ensureTileReceiverRegistered(Context ctx) {
        if (ctx == null) {
            return;
        }
        if (!TILE_RECEIVER_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        try {
            Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            IntentFilter filter = new IntentFilter(WorkbenchTileContract.ACTION_TOGGLE_WORKBENCH);
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    onTileBroadcastReceived(context, intent);
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                appCtx.registerReceiver(receiver, filter);
            }
            Logx.i("SystemUI: registered QS tile receiver");
        } catch (Throwable t) {
            TILE_RECEIVER_REGISTERED.set(false);
            Logx.w("SystemUI: register QS tile receiver failed", t);
        }
    }

    private static void onTileBroadcastReceived(Context ctx, Intent intent) {
        if (intent == null || !WorkbenchTileContract.ACTION_TOGGLE_WORKBENCH.equals(intent.getAction())) {
            return;
        }
        if (!isAuthorizedTileCaller(intent)) {
            Logx.w("SystemUI: rejected unauthorized tile broadcast");
            return;
        }

        // 兜底收起控制中心（与 TileService.startActivityAndCollapse 双保险）
        tryCollapseStatusBarPanels(ctx);

        WeakReference<Object> ref = CONTROLLER_REF.get();
        final Object controller = ref == null ? null : ref.get();
        if (controller == null) {
            Logx.w("SystemUI: tile clicked but VivoMultiTaskController not captured yet");
            showToastOnMain(ctx, "工作台服务未就绪，请稍后重试");
            return;
        }

        final Context safeCtx = extractContext(controller) != null ? extractContext(controller) : ctx;
        Runnable task = new Runnable() {
            @Override
            public void run() {
                executeTileToggleOnShellThread(controller, safeCtx);
            }
        };

        // 优先投递到 WMShell 主执行器，延迟 280ms 待控制中心收起与目标 App 回到前台
        Object executor = Hooks.getFieldOrNull(controller, "mMainExecutor");
        if (executor != null) {
            try {
                Hooks.call(executor, "executeDelayed",
                        new Class<?>[]{Runnable.class, long.class},
                        task, Long.valueOf(TILE_COLLAPSE_DELAY_MS));
                return;
            } catch (Throwable t) {
                Logx.w("SystemUI: mMainExecutor.executeDelayed failed, fallback to main Handler", t);
            }
        }
        new Handler(Looper.getMainLooper()).postDelayed(task, TILE_COLLAPSE_DELAY_MS);
    }

    private static boolean isAuthorizedTileCaller(Intent intent) {
        try {
            PendingIntent token = intent.getParcelableExtra(WorkbenchTileContract.EXTRA_CALLER_TOKEN);
            if (token == null) {
                return false;
            }
            return WorkbenchTileContract.PKG_SELF.equals(token.getCreatorPackage());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void tryCollapseStatusBarPanels(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            Object sbm = ctx.getSystemService("statusbar");
            if (sbm != null) {
                Hooks.call(sbm, "collapsePanels", new Class<?>[0]);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void executeTileToggleOnShellThread(Object controller, Context ctx) {
        try {
            if (OuterScreenGuard.isSystemModeBlocked(ctx)) {
                showToastOnMain(ctx, "当前系统受限模式不支持原子工作台");
                return;
            }
            Object coordinator = Hooks.getFieldOrNull(controller, "mVivoMultiTaskCoordiator");
            if (coordinator == null) {
                coordinator = Hooks.call(controller, "getVivoMultiTaskHandler", new Class<?>[0]);
            }
            if (coordinator == null) {
                Logx.w("SystemUI: tile toggle aborted, coordinator is null");
                return;
            }

            // 1. 若当前已在工作台内：最小化态点磁贴先还原展开；前台展示态再点直接退出
            Object activeObj = Hooks.call(coordinator, "isVivoMultiTaskActive", new Class<?>[0]);
            if (Boolean.TRUE.equals(activeObj)) {
                Object minimizedObj = null;
                try {
                    minimizedObj = Hooks.call(coordinator, "isInMinimizeState", new Class<?>[0]);
                } catch (Throwable ignored) {
                }
                if (Boolean.TRUE.equals(minimizedObj)) {
                    Logx.i("SystemUI: tile toggle -> startMultiTaskUnMinimizeTransition");
                    Hooks.call(coordinator, "startMultiTaskUnMinimizeTransition", new Class<?>[0]);
                } else {
                    Logx.i("SystemUI: tile toggle -> exitFromVivoMultiTask");
                    Hooks.call(controller, "exitFromVivoMultiTask", new Class<?>[]{int.class}, Integer.valueOf(1));
                }
                return;
            }

            // 2. 自动识别当前屏幕：优先读硬件折叠态 coordinator.mIsFolded，外屏补刷外屏参数，内屏确保复位内屏参数
            ClassLoader cl = sShellClassLoader != null ? sShellClassLoader : controller.getClass().getClassLoader();
            Class<?> helperCls = sHelperClass != null ? sHelperClass : Hooks.findClassOrNull(CLS_HELPER, cl);
            Class<?> uiUtilCls = sUiUtilClass != null ? sUiUtilClass : Hooks.findClassOrNull(CLS_UI_UTIL, cl);
            Object foldField = Hooks.getFieldOrNull(coordinator, "mIsFolded");
            boolean isOuter = (foldField instanceof Boolean)
                    ? ((Boolean) foldField).booleanValue()
                    : OuterScreenGuard.isCurrentDefaultDisplayOuter(ctx);
            Rect bounds = (Rect) Hooks.getFieldOrNull(coordinator, "mDisplayBounds");
            if ((bounds == null || bounds.isEmpty()) && ctx != null) {
                bounds = OuterScreenGuard.getBoundsFromConfig(ctx.getResources().getConfiguration());
            }
            if (isOuter && helperCls != null) {
                ensureOuterReadyBeforeEnter(coordinator, helperCls, uiUtilCls, bounds);
            } else if (!isOuter && helperCls != null && Hooks.getStaticBool(helperCls, "sIsFold", false)) {
                syncCoordinatorForCurrentScreen(coordinator, helperCls, uiUtilCls, false, bounds, "preEnterInner");
            }

            // 3. 收集当前前台任务；若停留在桌面则优先冷启动上次工作台历史，否则回退到最近后台任务
            Object taskOrganizer = Hooks.getFieldOrNull(controller, "mTaskOrganizer");
            TaskPickResult picked = pickTargetTasksForTile(taskOrganizer, cl);
            Logx.i("SystemUI: tile pick screen=" + (isOuter ? "outer" : "inner")
                    + " onHome=" + picked.onHomeScreen
                    + " topPkg=" + picked.topVisiblePkg
                    + " taskIds=" + picked.taskIds
                    + " bgIds=" + picked.backgroundFallbackIds);

            if (!picked.taskIds.isEmpty()) {
                Logx.i("SystemUI: tile toggle -> enter (" + (isOuter ? "outer" : "inner")
                        + ") taskIds=" + picked.taskIds + " fromHomeFallback=" + picked.fromBackground);
                try {
                    Hooks.call(controller, "setEnterMultiTaskWay", new Class<?>[]{int.class}, Integer.valueOf(11));
                } catch (Throwable ignored) {
                }
                Object ok = Hooks.call(controller, "moveTasksToVivoMultiTask",
                        new Class<?>[]{ArrayList.class}, picked.taskIds);
                if (!Boolean.TRUE.equals(ok) && picked.taskIds.size() == 1) {
                    Hooks.call(controller, "moveTaskToVivoMultiTask",
                            new Class<?>[]{int.class}, picked.taskIds.get(0));
                }
                return;
            }

            // 桌面态：先尝试恢复上次工作台历史组合
            if (picked.onHomeScreen) {
                if (tryResumeHistoryOnHome(controller, coordinator, cl, isOuter)) {
                    return;
                }
                if (!picked.backgroundFallbackIds.isEmpty()) {
                    Logx.i("SystemUI: tile toggle on Home -> fallback recent taskIds="
                            + picked.backgroundFallbackIds);
                    try {
                        Hooks.call(controller, "setEnterMultiTaskWay",
                                new Class<?>[]{int.class}, Integer.valueOf(11));
                    } catch (Throwable ignored) {
                    }
                    Hooks.call(controller, "moveTasksToVivoMultiTask",
                            new Class<?>[]{ArrayList.class}, picked.backgroundFallbackIds);
                    return;
                }
            }

            showToastOnMain(ctx, "请先打开一个支持的应用再进入工作台");
        } catch (Throwable t) {
            Logx.w("SystemUI: executeTileToggleOnShellThread failed", t);
            showToastOnMain(ctx, "打开工作台失败，请查看日志");
        }
    }

    private static boolean tryResumeHistoryOnHome(
            Object controller, Object coordinator, ClassLoader cl, boolean isOuter) {
        try {
            Class<?> remoteTransCls = Class.forName("android.window.RemoteTransition", false, cl);
            Class<?> instanceIdCls = Class.forName("com.android.internal.logging.InstanceId", false, cl);
            Method coldStart = Hooks.findMethod(coordinator.getClass(), "mayNeedColdStartInHistory",
                    Bundle.class, ArrayList.class, remoteTransCls, instanceIdCls, int.class);
            // 严禁使用 enterWay=5/8（手势进入）：VivoMultiTaskUiModel.initAppWindowUi 对 5/8 会跳过
            // VivoMultiTaskUiManager.init() 导致 mLeash==null，随后 applyFinishTransition.setLayer 触发 NPE 崩 SystemUI。
            // 改为 enterWay=6 + enterReason=1（与 VivoMultiTaskController.moveTasksToVivoMultiTask L359 一致）：
            // 既保证正常初始化 UiManager，又强制校验 hasVaildHistroyTask，无有效历史时安全返回 false 走回退分支。
            try {
                Hooks.call(controller, "setEnterMultiTaskWay", new Class<?>[]{int.class}, Integer.valueOf(6));
            } catch (Throwable ignored) {
            }
            Object ok = Hooks.invoke(coldStart, coordinator,
                    null, new ArrayList<Integer>(), null, null, Integer.valueOf(1));
            if (Boolean.TRUE.equals(ok)) {
                Logx.i("SystemUI: tile toggle on Home -> resumed history ("
                        + (isOuter ? "outer" : "inner") + ")");
                return true;
            }
        } catch (Throwable t) {
            Logx.w("SystemUI: mayNeedColdStartInHistory failed", t);
        }
        return false;
    }

    private static final class TaskPickResult {
        final ArrayList<Integer> taskIds = new ArrayList<Integer>();
        final ArrayList<Integer> backgroundFallbackIds = new ArrayList<Integer>();
        boolean onHomeScreen;
        boolean fromBackground;
        String topVisiblePkg;
    }

    private static TaskPickResult pickTargetTasksForTile(Object taskOrganizer, ClassLoader cl) {
        TaskPickResult res = new TaskPickResult();
        if (taskOrganizer == null) {
            return res;
        }
        List<?> rootTasks = getRootTasksSafe(taskOrganizer);
        List<?> runningTasks = getRunningTasksSafe(taskOrganizer);

        // 先按从顶到下的 Z 序查根任务，判断当前前台是 App、分屏/小窗还是桌面
        if (rootTasks != null) {
            for (int i = 0; i < rootTasks.size(); i++) {
                Object item = rootTasks.get(i);
                if (!(item instanceof ActivityManager.RunningTaskInfo)) {
                    continue;
                }
                ActivityManager.RunningTaskInfo info = (ActivityManager.RunningTaskInfo) item;
                if (!isTaskVisible(info)) {
                    continue;
                }
                String pkg = extractTaskPackage(info);
                if (isIgnoredOverlayPkg(pkg)) {
                    continue;
                }
                if (res.topVisiblePkg == null && pkg != null) {
                    res.topVisiblePkg = pkg;
                }
                int actType = getTaskActivityType(info);
                int winMode = getTaskWindowingMode(info);
                if (actType == 2 || isLauncherPkg(pkg)) {
                    // 顶层可见根任务是桌面（前面若存在可见小窗会先被命中）
                    res.onHomeScreen = true;
                    break;
                }
                if (actType == 3) {
                    // 最近任务壳，跳过
                    continue;
                }
                // 分屏/多窗根任务（windowingMode == 6 且自身无 topActivity 或作为容器）
                if (winMode == 6 || info.topActivity == null) {
                    collectVisibleEligibleLeafTasks(runningTasks, cl, res.taskIds, 4);
                    if (!res.taskIds.isEmpty()) {
                        return res;
                    }
                    continue;
                }
                // 普通全屏 / 小窗应用
                if (isEligibleWorkbenchTask(info, cl)) {
                    res.taskIds.add(Integer.valueOf(info.taskId));
                    return res;
                }
            }
        }

        // 若未命中根任务且不在桌面，再扫可见叶子任务兜底
        if (!res.onHomeScreen) {
            collectVisibleEligibleLeafTasks(runningTasks, cl, res.taskIds, 4);
            if (!res.taskIds.isEmpty()) {
                return res;
            }
        }

        // 桌面态兜底候选：优先按 rootTasks（顶到底 Z 序）取最近一个后台支持应用；若回退 runningTasks 则逆序取最新 taskId
        boolean useRoot = (rootTasks != null && !rootTasks.isEmpty());
        List<?> source = useRoot ? rootTasks : runningTasks;
        if (source != null) {
            int n = source.size();
            for (int step = 0; step < n; step++) {
                int idx = useRoot ? step : (n - 1 - step);
                Object item = source.get(idx);
                if (!(item instanceof ActivityManager.RunningTaskInfo)) {
                    continue;
                }
                ActivityManager.RunningTaskInfo info = (ActivityManager.RunningTaskInfo) item;
                if (isEligibleWorkbenchTask(info, cl)) {
                    res.backgroundFallbackIds.add(Integer.valueOf(info.taskId));
                    res.fromBackground = true;
                    break;
                }
            }
        }
        return res;
    }

    private static void collectVisibleEligibleLeafTasks(
            List<?> runningTasks, ClassLoader cl, ArrayList<Integer> out, int limit) {
        if (runningTasks == null) {
            return;
        }
        for (int i = 0; i < runningTasks.size() && out.size() < limit; i++) {
            Object item = runningTasks.get(i);
            if (!(item instanceof ActivityManager.RunningTaskInfo)) {
                continue;
            }
            ActivityManager.RunningTaskInfo info = (ActivityManager.RunningTaskInfo) item;
            if (!isTaskVisible(info)) {
                continue;
            }
            if (isEligibleWorkbenchTask(info, cl)) {
                Integer id = Integer.valueOf(info.taskId);
                if (!out.contains(id)) {
                    out.add(id);
                }
            }
        }
    }

    private static boolean isEligibleWorkbenchTask(ActivityManager.RunningTaskInfo info, ClassLoader cl) {
        if (info == null || info.taskId <= 0) {
            return false;
        }
        int actType = getTaskActivityType(info);
        if (actType != 1) {
            return false;
        }
        int winMode = getTaskWindowingMode(info);
        if (winMode == 2) {
            // PIP 画中画跳过
            return false;
        }
        String pkg = extractTaskPackage(info);
        if (pkg == null || pkg.isEmpty() || isIgnoredOverlayPkg(pkg) || isLauncherPkg(pkg)) {
            return false;
        }
        String act = info.topActivity != null ? info.topActivity.getClassName() : null;
        return OuterScreenGuard.isPkgAllowedByConstants(cl, pkg, act);
    }

    private static List<?> getRootTasksSafe(Object taskOrganizer) {
        try {
            Object r = Hooks.call(taskOrganizer, "getRootTasks",
                    new Class<?>[]{int.class, int[].class},
                    Integer.valueOf(0), null);
            if (r instanceof List<?>) {
                return (List<?>) r;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static List<?> getRunningTasksSafe(Object taskOrganizer) {
        try {
            Object r = Hooks.call(taskOrganizer, "getRunningTasks",
                    new Class<?>[]{int.class}, Integer.valueOf(0));
            if (r instanceof List<?>) {
                return (List<?>) r;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isTaskVisible(ActivityManager.RunningTaskInfo info) {
        Object v = Hooks.getFieldOrNull(info, "isVisible");
        if (v instanceof Boolean) {
            return ((Boolean) v).booleanValue();
        }
        try {
            Object m = Hooks.call(info, "isVisible", new Class<?>[0]);
            if (m instanceof Boolean) {
                return ((Boolean) m).booleanValue();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int getTaskActivityType(ActivityManager.RunningTaskInfo info) {
        try {
            Object v = Hooks.call(info, "getActivityType", new Class<?>[0]);
            if (v instanceof Integer) {
                return ((Integer) v).intValue();
            }
        } catch (Throwable ignored) {
        }
        return 1;
    }

    private static int getTaskWindowingMode(ActivityManager.RunningTaskInfo info) {
        try {
            Object v = Hooks.call(info, "getWindowingMode", new Class<?>[0]);
            if (v instanceof Integer) {
                return ((Integer) v).intValue();
            }
        } catch (Throwable ignored) {
        }
        return 1;
    }

    private static String extractTaskPackage(ActivityManager.RunningTaskInfo info) {
        if (info == null) {
            return null;
        }
        ComponentName top = info.topActivity;
        if (top != null && top.getPackageName() != null) {
            return top.getPackageName();
        }
        ComponentName base = info.baseActivity;
        if (base != null && base.getPackageName() != null) {
            return base.getPackageName();
        }
        Object real = Hooks.getFieldOrNull(info, "realActivity");
        if (real instanceof ComponentName) {
            return ((ComponentName) real).getPackageName();
        }
        return null;
    }

    private static boolean isIgnoredOverlayPkg(String pkg) {
        return WorkbenchTileContract.PKG_SELF.equals(pkg)
                || WorkbenchTileContract.PKG_SYSTEMUI.equals(pkg)
                || "com.vivo.upslide".equals(pkg);
    }

    private static boolean isLauncherPkg(String pkg) {
        return "com.bbk.launcher2".equals(pkg) || "com.android.launcher3".equals(pkg);
    }

    private static void showToastOnMain(final Context ctx, final String msg) {
        if (ctx == null || msg == null) {
            return;
        }
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx,
                            msg, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                }
            }
        });
    }
}
