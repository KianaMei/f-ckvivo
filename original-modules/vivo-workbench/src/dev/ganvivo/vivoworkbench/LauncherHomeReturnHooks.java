package dev.ganvivo.vivoworkbench;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.LongSparseArray;
import android.util.Pair;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;

/**
 * OriginOS 7 桌面（com.bbk.launcher2 17.0.0.405）鸿蒙式「跨页自动回图标 + 深层文件夹自动打开定位」引擎。
 *
 * 设计要点（纯 libxposed API 102，零 system_server Hook，零设备落盘）：
 * 1. 双独立实时开关（Settings.Global，免重启生效）：
 *    - {@link FeatureSwitches#KEY_HOME_AUTO_PAGE}：跨页自动静默翻页回图标；
 *    - {@link FeatureSwitches#KEY_HOME_OPEN_FOLDER}：深层文件夹 / 1×1 小文件夹自动静默展开并定位目标页具体图标
 *      （大文件夹表面可直接点击的前排小图标 P4==true 保持原生直回，不强制展开；展开后落地保持打开态）。
 * 2. 原生优先策略：
 *    先调用原生 {@code d1.a.p().s(...)} 检查当前可见页（含折叠屏内屏双页 {@code Cd()}）、Hotseat 固定底栏、
 *    内屏 Taskbar 推荐位与桌面小组件；仅当命中当前页/Hotseat 闭合文件夹（{@code w3.h}）时原地展开，
 *    或当前完全未命中时才跨页扫描其余 Workspace 页面并静默翻页。
 * 3. 全入口覆盖 + 第 1 帧完成切换：
 *    - 底部上滑手势：{@code VivoOtherActivityGestureProcessor#prepareLauncherUI} →
 *      {@code VivoLauncherHelper$3#recoverToNormalState} 之后、{@code setLauncherScale} 之前；
 *    - 底栏横滑快切再上滑：{@code j.k#q0(..., "switchTaskToHandle")}；
 *    - 侧滑返回桌面 / 三键 Home：{@code apptransition.b#p(..., isOpenApp=false, ...)}。
 * 4. 静默展开完整补齐与动画防打断：
 *    在同步 {@code SILENT_OP_DEPTH} 作用域内将 {@code OriginFolderMain#X6}/{@code FolderMain#p7} 强制 {@code animated=false}，
 *    拦截 {@code SwipeSharedState#isGoingToLauncher}、{@code apptransition.b3#C0/H0} 与 {@code apptransition.i/f#f} 避免打断正在进行的回桌面动画，
 *    补挂 {@code NewVivoDynamicBlurView} 动态模糊与文件夹可见性/透明度，同步 {@code measure+layout} 后翻至目标子页，
 *    并在 {@code j.k#F} 中安全放行由本模块同步排布引起的第 0 帧 {@code isLayoutRequested}。
 * 5. 非回桌面手势静默回滚：
 *    取消回当前 App、悬停进多任务、拖入小窗或分屏时，静默关闭本手势打开的文件夹并恢复原桌面页码。
 * 6. 内屏横屏快甩防回中心：
 *    当 {@code mIsFolderScreenOpenState && !mForceReturnToCenter && getForceReturnHomeCenter()} 时，
 *    通过 {@code DragLayer} 的 {@code OnDrawListener}（160ms 硬超时兜底）等待旋转重绘完成，
 *    在 {@code onGestureEndToHome} 前同步重排已展开文件夹并调用 {@code aVarY.N()} 刷新旋转后图标坐标。
 */
final class LauncherHomeReturnHooks {

    private static final String CLS_GESTURE_PROCESSOR =
            "com.android.quickstep.gesture.otheractivity.VivoOtherActivityGestureProcessor";
    private static final String CLS_LAUNCHER_HELPER =
            "com.android.quickstep.VivoLauncherHelper";
    private static final String CLS_LAUNCHER_HELPER_3 =
            "com.android.quickstep.VivoLauncherHelper$3";
    private static final String CLS_SWIPE_SHARED_STATE =
            "com.android.quickstep.SwipeSharedState";
    private static final String CLS_LAUNCHER_MAIN =
            "com.bbk.launcher2.LauncherMain";
    private static final String CLS_WORKSPACE =
            "com.bbk.launcher2.ui.Workspace";
    private static final String CLS_PAGED_VIEW =
            "com.bbk.launcher2.ui.PagedView";
    private static final String CLS_ORIGIN_FOLDER_MAIN =
            "com.bbk.launcher2.folder.OriginFolderMain";
    private static final String CLS_ORIGIN_FOLDER_PAGED_VIEW =
            "com.bbk.launcher2.folder.OriginFolderPagedView";
    private static final String CLS_ORIGIN_FOLDER_ICON =
            "com.bbk.launcher2.folder.OriginFolderIcon";
    private static final String CLS_FOLDER_MAIN =
            "com.bbk.launcher2.folder.FolderMain";
    private static final String CLS_FOLDER_INFO = "w3.h";
    private static final String CLS_ICON_CONTROLLER = "j.k";
    private static final String CLS_FIND_ICON_HELPER = "d1.a";
    private static final String CLS_ICON_CTRL_UTILS = "d1.d";
    private static final String CLS_APP_TRANSITION_B = "apptransition.b";
    private static final String CLS_APP_TRANSITION_B3 = "apptransition.b3";
    private static final String CLS_APP_TRANSITION_I = "apptransition.i";
    private static final String CLS_APP_TRANSITION_F = "apptransition.f";
    private static final String CLS_ENV_MAIN =
            "com.bbk.launcher2.environment.LauncherEnvironmentManagerMain";
    private static final String CLS_ORIGIN_FOLDER_ANIM = "b3.t2";
    private static final String CLS_CLASSIC_FOLDER_ANIM = "b3.l0";
    private static final String CLS_REMOTE_UTILS = "x.c";
    private static final String CLS_CLONE_UTILS = "q4.c";
    private static final String CLS_LAUNCHER_STATE = "m8.o$d";
    private static final String CLS_ISLAND_CTRL =
            "com.android.quickstep.sysytemui.VivoIslandController";

    private static final String PKG_UPSLIDE = "com.vivo.upslide";
    private static final String EXCL_CAMERA_PACKET = "com.android.camera.packet.CameraPacketActivity";
    private static final long INNER_ROTATION_WAIT_TIMEOUT_MS = 160L;

    /** 仅在本模块执行静默展开/静默关闭文件夹期间 > 0。 */
    private static final ThreadLocal<Integer> SILENT_OP_DEPTH = new ThreadLocal<Integer>();

    /** 仅在 prepareLauncherUI 执行期间持有当前待准备的目标上下文。 */
    private static final ThreadLocal<PrepareCtx> PREPARE_CTX = new ThreadLocal<PrepareCtx>();

    /** 仅在 handleNormalGestureEnd 延迟重入时置 true，防止二次拦截。 */
    private static final ThreadLocal<Boolean> REENTERING_NORMAL_END = new ThreadLocal<Boolean>();

    /** 主线程当前手势会话状态（Launcher UI 均在主线程串行运行）。 */
    private static final SessionState sSession = new SessionState();

    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());

    private static volatile Anchors sAnchors;

    private LauncherHomeReturnHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        Class<?> gpCls = Hooks.findClassOrNull(CLS_GESTURE_PROCESSOR, cl);
        Class<?> launcherMainCls = Hooks.findClassOrNull(CLS_LAUNCHER_MAIN, cl);
        Class<?> iconCtrlCls = Hooks.findClassOrNull(CLS_ICON_CONTROLLER, cl);
        Class<?> findIconCls = Hooks.findClassOrNull(CLS_FIND_ICON_HELPER, cl);
        if (gpCls == null || launcherMainCls == null || iconCtrlCls == null || findIconCls == null) {
            Logx.d("HomeReturn: core launcher classes not visible in " + cl);
            return 0;
        }

        Anchors a = Anchors.resolve(cl);
        if (a == null || !a.isUsable()) {
            Logx.w("HomeReturn: anchor resolution incomplete, abort install", null);
            return 0;
        }
        sAnchors = a;

        int installed = 0;

        // 1. GestureProcessor#prepareLauncherUI(boolean)
        installed += safeHook(module, a.mPrepareLauncherUi, "prepareLauncherUI", chain -> {
            if (!isAnyFeatureEnabled()) {
                return chain.proceed();
            }
            Object processor = chain.getThisObject();
            PrepareCtx ctx = buildGesturePrepareCtx(processor, a);
            if (ctx != null) {
                PREPARE_CTX.set(ctx);
            }
            try {
                Object ret = chain.proceed();
                // 兜底：若某场景未走到 recoverToNormalState，仍确保在 prepareLauncherUI 收尾前执行
                if (ctx != null && !ctx.ran) {
                    ctx.ran = true;
                    runPrepareTarget(ctx, a);
                }
                return ret;
            } finally {
                PREPARE_CTX.remove();
            }
        });

        // 2. VivoLauncherHelper$3#recoverToNormalState(boolean, boolean)
        installed += safeHook(module, a.mRecoverToNormalState, "recoverToNormalState", chain -> {
            PrepareCtx ctx = PREPARE_CTX.get();
            Object[] args = chain.getArgs().toArray();
            if (ctx != null && ctx.preserveOpenFolder != null && args.length >= 2) {
                // 跳过原生关闭已打开的目标文件夹，其余抽屉/弹层/菜单照常清理
                args[1] = Boolean.TRUE;
            }
            Object ret = chain.proceed(args);
            if (ctx != null && !ctx.ran) {
                ctx.ran = true;
                runPrepareTarget(ctx, a);
            }
            return ret;
        });

        // 3. j.k#q0(String, String, int, boolean, long, String) — 底栏横滑快切后再上滑
        installed += safeHook(module, a.mIconCtrlQ0, "j.k#q0", chain -> {
            java.util.List<Object> args = chain.getArgs();
            if (args.size() >= 6
                    && Boolean.FALSE.equals(args.get(3))
                    && "switchTaskToHandle".equals(args.get(5))
                    && isAnyFeatureEnabled()
                    && isMainThread()) {
                try {
                    String pkg = (String) args.get(0);
                    String cls = (String) args.get(1);
                    int userId = args.get(2) instanceof Integer ? ((Integer) args.get(2)).intValue() : 0;
                    long itemId = args.get(4) instanceof Long ? ((Long) args.get(4)).longValue() : getInvalidItemId(a);
                    handleQuickSwitchPrepare(pkg, cls, userId, itemId, a);
                } catch (Throwable t) {
                    Logx.w("HomeReturn: quickSwitch prepare failed", t);
                }
            }
            return chain.proceed();
        });

        // 4. apptransition.b#p(...) — 侧滑返回桌面 / 三键 Home
        installed += safeHook(module, a.mAppTransitionBP, "apptransition.b#p", chain -> {
            java.util.List<Object> args = chain.getArgs();
            if (args.size() >= 9
                    && Boolean.FALSE.equals(args.get(1)) // !isOpenApp
                    && Boolean.FALSE.equals(args.get(6)) // !z15
                    && isAnyFeatureEnabled()
                    && isMainThread()) {
                try {
                    Object[] targets = (Object[]) args.get(0);
                    String shortcutId = args.get(7) instanceof String ? (String) args.get(7) : null;
                    handleNonGestureHomePrepare(targets, shortcutId, a);
                } catch (Throwable t) {
                    Logx.w("HomeReturn: nonGesture home prepare failed", t);
                }
            }
            return chain.proceed();
        });

        // 5. j.k#F(boolean, j.a) — 放行本模块同步排布展开文件夹引起的第 0 帧 isLayoutRequested
        installed += safeHook(module, a.mIconCtrlF, "j.k#F", chain -> {
            Object ret = chain.proceed();
            if (ret != null) {
                return ret;
            }
            if (!sSession.folderLayoutSynced || !isMainThread()) {
                return null;
            }
            try {
                return computeSyncedIconBounds(chain.getThisObject(), chain.getArgs().toArray(), a);
            } catch (Throwable t) {
                Logx.w("HomeReturn: j.k#F fallback failed", t);
                return null;
            }
        });

        // 6. OriginFolderMain#X6(boolean) & b3.t2#n1(boolean) — 静默展开强制 animated=false
        installed += safeHook(module, a.mOriginFolderOpenX6, "OriginFolderMain#X6", chain -> {
            if (isInSilentOp()) {
                Object[] args = chain.getArgs().toArray();
                if (args.length >= 1) {
                    args[0] = Boolean.FALSE;
                    return chain.proceed(args);
                }
            }
            return chain.proceed();
        });
        installed += safeHook(module, a.mOriginFolderAnimOpenN1, "b3.t2#n1", chain -> {
            if (isInSilentOp()) {
                Object[] args = chain.getArgs().toArray();
                if (args.length >= 1) {
                    args[0] = Boolean.FALSE;
                    return chain.proceed(args);
                }
            }
            return chain.proceed();
        });

        // 7. FolderMain#p7(boolean) & b3.l0#Z0(boolean) — 经典文件夹静默展开强制 animated=false
        installed += safeHook(module, a.mClassicFolderOpenP7, "FolderMain#p7", chain -> {
            if (isInSilentOp()) {
                Object[] args = chain.getArgs().toArray();
                if (args.length >= 1) {
                    args[0] = Boolean.FALSE;
                    return chain.proceed(args);
                }
            }
            return chain.proceed();
        });
        installed += safeHook(module, a.mClassicFolderAnimOpenZ0, "b3.l0#Z0", chain -> {
            if (isInSilentOp()) {
                Object[] args = chain.getArgs().toArray();
                if (args.length >= 1) {
                    args[0] = Boolean.FALSE;
                    return chain.proceed(args);
                }
            }
            return chain.proceed();
        });

        // 8. OriginFolderMain#close(boolean)、b3.t2#P0(boolean, Runnable) & b3.t2#x1(DragLayer, String)
        installed += safeHook(module, a.mOriginFolderClose, "OriginFolderMain#close", chain -> {
            if (isInSilentOp()) {
                Object[] args = chain.getArgs().toArray();
                if (args.length >= 1) {
                    args[0] = Boolean.FALSE;
                    return chain.proceed(args);
                }
            }
            return chain.proceed();
        });
        installed += safeHook(module, a.mOriginFolderAnimCloseP0, "b3.t2#P0", chain -> {
            if (isInSilentOp()) {
                Object[] args = chain.getArgs().toArray();
                if (args.length >= 1) {
                    args[0] = Boolean.FALSE;
                    return chain.proceed(args);
                }
            }
            return chain.proceed();
        });
        installed += safeHook(module, a.mOriginFolderAnimRemoveX1, "b3.t2#x1", chain -> {
            // 防止 P0(false) 延迟投递的 K->x1(dragLayer, "close") 在下一手势重开同一文件夹后误剥离视图
            java.util.List<Object> args = chain.getArgs();
            if (args.size() >= 2 && "close".equals(args.get(1))) {
                Object t2 = chain.getThisObject();
                Object folder = t2 != null ? Hooks.getFieldOrNull(t2, "i") : null;
                if (folder != null && Boolean.TRUE.equals(invokeOrNull(a.mFolderIsOpen, folder))) {
                    return null;
                }
            }
            return chain.proceed();
        });

        // 9. 静默开关文件夹期间防打断正在进行的回桌面动画
        installed += safeHook(module, a.mSwipeIsGoingToLauncher, "SwipeSharedState#isGoingToLauncher", chain -> {
            if (isInSilentOp()) {
                return Boolean.FALSE;
            }
            return chain.proceed();
        });
        installed += safeHook(module, a.mAppTransitionB3A0, "apptransition.b3#A0", chain -> {
            if (isInSilentOp()) {
                return null;
            }
            return chain.proceed();
        });
        installed += safeHook(module, a.mAppTransitionB3C0, "apptransition.b3#C0", chain -> {
            if (isInSilentOp()) {
                return null;
            }
            return chain.proceed();
        });
        installed += safeHook(module, a.mAppTransitionB3H0, "apptransition.b3#H0", chain -> {
            if (isInSilentOp()) {
                return null;
            }
            return chain.proceed();
        });
        installed += safeHook(module, a.mAppTransitionB3Z1, "apptransition.b3#z1", chain -> {
            if (isInSilentOp()) {
                return Boolean.FALSE;
            }
            return chain.proceed();
        });
        installed += safeHook(module, a.mAppTransitionIF, "apptransition.i#f", chain -> {
            if (isInSilentOp()) {
                return null;
            }
            return chain.proceed();
        });
        installed += safeHook(module, a.mAppTransitionFF, "apptransition.f#f", chain -> {
            if (isInSilentOp()) {
                return null;
            }
            return chain.proceed();
        });

        // 10. handleNormalGestureEnd — 内屏横屏快甩等待 DragLayer 重绘完成（160ms 硬上限）
        installed += safeHook(module, a.mHandleNormalGestureEnd, "handleNormalGestureEnd", chain -> {
            if (!Boolean.TRUE.equals(REENTERING_NORMAL_END.get())
                    && isAnyFeatureEnabled()
                    && isMainThread()
                    && tryDeferForInnerRotationRedraw(chain.getThisObject(), chain.getArgs().toArray(), a)) {
                return null;
            }
            return chain.proceed();
        });

        // 11. onGestureEndToHome — 提交会话 + 旋转后重排文件夹与刷新目标图标坐标
        installed += safeHook(module, a.mOnGestureEndToHome, "onGestureEndToHome", chain -> {
            if (isMainThread()) {
                try {
                    handleCommitToHome(chain.getThisObject(), a);
                } catch (Throwable t) {
                    Logx.w("HomeReturn: onGestureEndToHome pre-hook failed", t);
                }
            }
            return chain.proceed();
        });

        // 12. 非回桌面落点静默回滚（取消回 App / 悬停多任务 / 小窗 / 分屏）
        installed += safeHook(module, a.mRecoverLauncherUi, "recoverLauncherUI", chain -> {
            Object ret = chain.proceed();
            if (isMainThread()) {
                try {
                    handleNonHomeOrFinish(false, a);
                } catch (Throwable t) {
                    Logx.w("HomeReturn: recoverLauncherUI rollback failed", t);
                }
            }
            return ret;
        });
        installed += safeHook(module, a.mOnGestureEndToRecents, "onGestureEndToRecents", chain -> {
            Object ret = chain.proceed();
            if (isMainThread()) {
                try {
                    handleNonHomeOrFinish(true, a);
                } catch (Throwable t) {
                    Logx.w("HomeReturn: onGestureEndToRecents rollback failed", t);
                }
            }
            return ret;
        });
        installed += safeHook(module, a.mOnGestureEndToSmallWindow, "onGestureEndToSmallWindowReal", chain -> {
            Object ret = chain.proceed();
            if (isMainThread()) {
                try {
                    handleNonHomeOrFinish(true, a);
                } catch (Throwable t) {
                    Logx.w("HomeReturn: onGestureEndToSmallWindowReal rollback failed", t);
                }
            }
            return ret;
        });
        installed += safeHook(module, a.mOnGestureEndToSplitScreen, "onGestureEndToSplitScreen", chain -> {
            Object ret = chain.proceed();
            if (isMainThread()) {
                try {
                    handleNonHomeOrFinish(true, a);
                } catch (Throwable t) {
                    Logx.w("HomeReturn: onGestureEndToSplitScreen rollback failed", t);
                }
            }
            return ret;
        });

        Logx.i("HomeReturn hooks installed count=" + installed);
        return installed;
    }

    // -------------------------------------------------------------------------
    // Core target resolution & preparation
    // -------------------------------------------------------------------------

    private static PrepareCtx buildGesturePrepareCtx(Object processor, Anchors a) {
        if (processor == null || !isMainThread()) {
            return null;
        }
        try {
            if (Hooks.getBoolField(processor, "mIsReturnToIsland", false)) {
                return null;
            }
            if (Hooks.getBoolField(processor, "mForceReturnToCenter", false)) {
                return null;
            }
            String pkg = (String) Hooks.getFieldOrNull(processor, "mHandledTaskPackageName");
            String cls = (String) Hooks.getFieldOrNull(processor, "mHandledTaskActivityName");
            if (pkg == null || pkg.isEmpty() || PKG_UPSLIDE.equals(pkg)) {
                return null;
            }

            Object launcher = getLauncher(a);
            if (!isLauncherEligible(launcher, processor, a)) {
                return null;
            }

            Context ctx = (Context) Hooks.getFieldOrNull(processor, "mContext");
            int userId = Hooks.getIntField(processor, "mHandledTaskUserId", 0);
            boolean isClone = isCloneUser(ctx, userId, a);

            long itemId = getInvalidItemId(a);
            String shortcutId = null;
            boolean canBreak = Hooks.getBoolField(processor, "mCanBreakAppLaunchAnim", false);
            Object launcherInterface = Hooks.getFieldOrNull(processor, "mLauncherInterface");
            if (canBreak && launcherInterface != null && a.mGetAppLaunchInfo != null) {
                Object launchInfo = invokeOrNull(a.mGetAppLaunchInfo, launcherInterface);
                if (launchInfo != null && a.mAppTransitionFK != null) {
                    Object[] arr = (Object[]) invokeOrNull(a.mAppTransitionFK, launchInfo);
                    if (arr != null) {
                        for (Object t : arr) {
                            if (t != null && Hooks.getIntField(t, "activityType", 0) != 2) {
                                itemId = readLaunchCookieItemId(t, a, itemId);
                            }
                        }
                    }
                }
            } else {
                Object lastTarget = Hooks.getFieldOrNull(processor, "mLastAppearedTaskTarget");
                if (lastTarget != null) {
                    itemId = readLaunchCookieItemId(lastTarget, a, itemId);
                    shortcutId = readShortcutId(lastTarget, a);
                }
            }

            TargetSpec spec = new TargetSpec(pkg, cls, isClone, itemId, shortcutId);

            // 若当前已处于用户文件夹打开态，检查该文件夹是否已包含目标应用（且开启了深层文件夹展开开关）
            Object preserveFolder = null;
            Object preserveItem = null;
            if (isOpenFolderEnabled() && isInUserFolder(launcher, a)) {
                Object curFolder = invokeOrNull(a.mLauncherGetCurFolder, launcher);
                if (curFolder != null && Boolean.TRUE.equals(invokeOrNull(a.mFolderIsOpen, curFolder))) {
                    Object folderInfo = invokeOrNull(a.mFolderGetInfo, curFolder);
                    Object matched = findMatchingItemInFolder(folderInfo, spec, a);
                    if (matched != null) {
                        preserveFolder = curFolder;
                        preserveItem = matched;
                    }
                }
            }

            return new PrepareCtx(processor, launcher, spec, preserveFolder, preserveItem);
        } catch (Throwable t) {
            Logx.w("HomeReturn: buildGesturePrepareCtx failed", t);
            return null;
        }
    }

    private static void runPrepareTarget(PrepareCtx ctx, Anchors a) {
        if (ctx == null || ctx.launcher == null || ctx.spec == null) {
            return;
        }
        try {
            Object workspace = invokeOrNull(a.mLauncherGetWorkspace, ctx.launcher);
            if (workspace == null) {
                return;
            }
            int origPage = getCurrentPage(workspace, a);
            sSession.begin(origPage, ctx.spec);

            // 分支 0：用户原本就在该目标文件夹内打开了应用，已跳过 recoverToNormalState 关文件夹，直接确保子页对准
            if (ctx.preserveOpenFolder != null && ctx.preserveItem != null) {
                ensureOpenFolderOnItemPage(ctx.launcher, ctx.preserveOpenFolder, ctx.preserveItem, a);
                sSession.openedFolder = new WeakReference<Object>(ctx.preserveOpenFolder);
                sSession.reusedExistingOpenFolder = true;
                sSession.didOpenFolder = false;
                Logx.iLimited("homereturn.reuse." + ctx.spec.pkg, 5,
                        "HomeReturn: preserved already-open folder for " + ctx.spec.pkg
                                + " folderPage=" + sSession.targetFolderPage);
                return;
            }

            preparePageAndFolderCore(ctx.launcher, workspace, ctx.spec, false, a);
        } catch (Throwable t) {
            Logx.w("HomeReturn: runPrepareTarget failed", t);
        }
    }

    private static void handleQuickSwitchPrepare(
            String pkg, String cls, int userId, long itemId, Anchors a) {
        if (pkg == null || pkg.isEmpty() || PKG_UPSLIDE.equals(pkg)) {
            return;
        }
        Object launcher = getLauncher(a);
        if (!isLauncherEligible(launcher, null, a)) {
            return;
        }
        Object workspace = invokeOrNull(a.mLauncherGetWorkspace, launcher);
        if (workspace == null) {
            return;
        }

        // 先还原上一快切任务可能静默打开的文件夹与翻页，但保留本轮手势最初的 origPage
        int preservedOrigPage = sSession.active ? sSession.origPage : getCurrentPage(workspace, a);
        if (sSession.active && !sSession.committedToHome) {
            undoTransientActionsOnly(launcher, workspace, a);
        }

        boolean isClone = isCloneUser(OuterScreenGuard.currentApplication(), userId, a);
        TargetSpec spec = new TargetSpec(pkg, cls, isClone, itemId, null);
        sSession.begin(preservedOrigPage, spec);
        preparePageAndFolderCore(launcher, workspace, spec, false, a);
    }

    private static void handleNonGestureHomePrepare(
            Object[] targets, String shortcutId, Anchors a) {
        if (targets == null || targets.length == 0 || a.mRemoteTargetPick == null || a.mRemoteTargetPair == null) {
            return;
        }
        Object target = invokeOrNull(a.mRemoteTargetPick, null, (Object) targets);
        if (target == null) {
            return;
        }
        Object iconCtrl = invokeOrNull(a.mIconCtrlGetInstance, null);
        Object lastItem = iconCtrl != null ? invokeOrNull(a.mIconCtrlGetLastItem, iconCtrl) : null;
        Pair<?, ?> pair = (Pair<?, ?>) invokeOrNull(a.mRemoteTargetPair, null, target, lastItem);
        ComponentName cn = (pair != null && pair.first instanceof ComponentName)
                ? (ComponentName) pair.first : null;
        if (cn == null) {
            return;
        }
        String pkg = cn.getPackageName();
        String cls = cn.getClassName();
        if (pkg == null || pkg.isEmpty() || PKG_UPSLIDE.equals(pkg)) {
            return;
        }

        Object launcher = getLauncher(a);
        if (!isLauncherEligible(launcher, null, a)) {
            return;
        }
        Object workspace = invokeOrNull(a.mLauncherGetWorkspace, launcher);
        if (workspace == null) {
            return;
        }

        boolean isClone = Hooks.getBoolField(target, "isCloneApp", false);
        long itemId = getInvalidItemId(a);
        Object cookieVal = Hooks.getFieldOrNull(target, "launchCookieItemId");
        if (cookieVal instanceof Long) {
            itemId = ((Long) cookieVal).longValue();
        }
        TargetSpec spec = new TargetSpec(pkg, cls, isClone, itemId, shortcutId);

        int origPage = getCurrentPage(workspace, a);
        sSession.begin(origPage, spec);
        // 返回键 / 三键 Home 直接落地，不存在取消回滚
        sSession.committedToHome = true;

        // 若当前已有打开的文件夹：包含目标则直接留用并翻子页，不含则静默关闭后再查
        if (isInUserFolder(launcher, a)) {
            Object curFolder = invokeOrNull(a.mLauncherGetCurFolder, launcher);
            if (curFolder != null && Boolean.TRUE.equals(invokeOrNull(a.mFolderIsOpen, curFolder))) {
                Object folderInfo = invokeOrNull(a.mFolderGetInfo, curFolder);
                Object matched = isOpenFolderEnabled() ? findMatchingItemInFolder(folderInfo, spec, a) : null;
                if (matched != null) {
                    ensureOpenFolderOnItemPage(launcher, curFolder, matched, a);
                    sSession.openedFolder = new WeakReference<Object>(curFolder);
                    sSession.reusedExistingOpenFolder = true;
                    return;
                }
                closeFolderSilently(launcher, curFolder, a);
            }
        }

        preparePageAndFolderCore(launcher, workspace, spec, true, a);
    }

    /**
     * 核心查找与准备逻辑（严格原生优先）：
     * 1. 先调用原生 {@code d1.a.p().s(...)} 检查当前可见页（含内屏双页）+ Hotseat + Taskbar + 小组件；
     *    - 若命中直接可见图标 / 大文件夹前排直点图标 / Hotseat / Taskbar / 小组件（非 w3.h）→ 不翻页不展开；
     *    - 若命中当前页或 Hotseat 闭合文件夹（w3.h）→ 若开启深层文件夹开关则原地静默展开并翻到目标子页；
     * 2. 若当前页完全未命中且开启跨页开关 → 扫描其余 Workspace 页面：
     *    - 优先 launchCookieItemId 精确匹配；其次按包名+分身匹配（同优先级下直接图标优于深层文件夹）；
     *    - 静默翻到目标页；若目标在深层文件夹/小文件夹内且开启深层文件夹开关，再静默展开并定位目标子页。
     */
    private static void preparePageAndFolderCore(
            Object launcher, Object workspace, TargetSpec spec, boolean isNonGesture, Anchors a) {
        boolean autoPage = isAutoPageEnabled();
        boolean openFolder = isOpenFolderEnabled();
        if (!autoPage && !openFolder) {
            return;
        }

        // Step A: 原生当前可见区优先查询（当前单页/内屏双页 + Hotseat + Taskbar + 小组件）
        Object nativeHit = queryNativeCurrentVisible(spec, a);
        if (nativeHit != null) {
            if (!isFolderInfo(nativeHit, a)) {
                // 直接图标 / 大文件夹前排可点图标 / Hotseat 直显 / Taskbar / 小组件，交给原生处理
                return;
            }
            // 命中当前页或 Hotseat 的闭合文件夹（深层槽位或 1×1 小文件夹）
            if (openFolder) {
                Object targetItem = findMatchingItemInFolder(nativeHit, spec, a);
                if (targetItem != null && openFolderSilently(launcher, nativeHit, targetItem, a)) {
                    Logx.iLimited("homereturn.curfolder." + spec.pkg, 5,
                            "HomeReturn: opened current-page folder for " + spec.pkg
                                    + " folderPage=" + sSession.targetFolderPage
                                    + (isNonGesture ? " (key)" : " (gesture)"));
                }
            }
            return;
        }

        // Step B: 当前页无命中，若未开跨页开关则直接结束
        if (!autoPage) {
            return;
        }

        PageMatch match = scanOtherWorkspacePages(launcher, workspace, spec, a);
        if (match == null) {
            return;
        }

        int curPage = getCurrentPage(workspace, a);
        if (match.pageIndex != curPage) {
            flipWorkspaceSilently(workspace, match.pageIndex, a);
            sSession.didFlipPage = true;
        }

        boolean opened = false;
        if (match.isFolder && openFolder) {
            Object targetItem = findMatchingItemInFolder(match.hitInfo, spec, a);
            if (targetItem != null) {
                opened = openFolderSilently(launcher, match.hitInfo, targetItem, a);
            }
        }

        Logx.iLimited("homereturn.flip." + spec.pkg, 5,
                "HomeReturn: flipped page " + curPage + "->" + match.pageIndex
                        + " for " + spec.pkg
                        + (opened ? (" + opened folderPage=" + sSession.targetFolderPage)
                                : (match.isFolder ? " (folder closed)" : " (direct icon)"))
                        + (isNonGesture ? " [key]" : " [gesture]"));
    }

    private static Object queryNativeCurrentVisible(TargetSpec spec, Anchors a) {
        Object helper = invokeOrNull(a.mFindIconGetInstance, null);
        if (helper == null || a.mFindIconS == null) {
            return null;
        }
        Object hit = invokeOrNull(a.mFindIconS, helper,
                spec.pkg, spec.cls, Boolean.valueOf(spec.isClone),
                Long.valueOf(spec.itemId), spec.shortcutId);
        if (hit == null && isValidItemId(spec.itemId, a)) {
            hit = invokeOrNull(a.mFindIconS, helper,
                    spec.pkg, spec.cls, Boolean.valueOf(spec.isClone),
                    Long.valueOf(getInvalidItemId(a)), spec.shortcutId);
        }
        return hit;
    }

    private static PageMatch scanOtherWorkspacePages(
            Object launcher, Object workspace, TargetSpec spec, Anchors a) {
        if (!(workspace instanceof ViewGroup) || a.mFindIconScanCell == null) {
            return null;
        }
        ViewGroup wsGroup = (ViewGroup) workspace;
        int pageCount = wsGroup.getChildCount();
        if (pageCount <= 1) {
            return null;
        }

        // 记录当前可见页（单页或内屏双页）以便跳过
        View curScreen1 = (View) invokeOrNull(a.mWorkspaceGetCurrentScreen, workspace);
        View curScreen2 = null;
        if (isInnerDualPage(a) && a.mWorkspaceGetFoldableScreens != null) {
            Object[] dual = (Object[]) invokeOrNull(a.mWorkspaceGetFoldableScreens, workspace);
            if (dual != null) {
                for (Object s : dual) {
                    if (s instanceof View && s != curScreen1) {
                        curScreen2 = (View) s;
                        break;
                    }
                }
            }
        }

        // Pass 1: 若 launchCookieItemId 有效，优先按精确 itemId 扫一遍
        if (isValidItemId(spec.itemId, a)) {
            PageMatch exact = scanWorkspacePagesPass(
                    launcher, wsGroup, curScreen1, curScreen2, spec, true, a);
            if (exact != null) {
                return exact;
            }
        }

        // Pass 2: 按包名 + 分身标记扫描（直接图标优先于深层文件夹）
        return scanWorkspacePagesPass(
                launcher, wsGroup, curScreen1, curScreen2, spec, false, a);
    }

    private static PageMatch scanWorkspacePagesPass(
            Object launcher,
            ViewGroup wsGroup,
            View skip1,
            View skip2,
            TargetSpec spec,
            boolean useItemId,
            Anchors a) {
        int pageCount = wsGroup.getChildCount();
        PageMatch firstFolderMatch = null;
        for (int p = 0; p < pageCount; p++) {
            View pageView = wsGroup.getChildAt(p);
            if (pageView == null || pageView == skip1 || pageView == skip2) {
                continue;
            }
            if (a.clsBaseCellLayout != null && !a.clsBaseCellLayout.isInstance(pageView)) {
                continue;
            }
            LongSparseArray<Object> outNormal = new LongSparseArray<Object>();
            LongSparseArray<Object> outOpen = new LongSparseArray<Object>();
            invokeOrNull(a.mFindIconScanCell, null,
                    Boolean.valueOf(spec.isClone),
                    launcher,
                    spec.pkg,
                    EXCL_CAMERA_PACKET,
                    pageView,
                    outNormal,
                    outOpen,
                    Long.valueOf(useItemId ? spec.itemId : getInvalidItemId(a)),
                    Boolean.valueOf(useItemId),
                    spec.shortcutId);
            if (outNormal.size() > 0) {
                Object hit = outNormal.valueAt(0);
                if (hit != null) {
                    boolean folder = isFolderInfo(hit, a);
                    if (!folder) {
                        // 直接可见图标或大文件夹前排直点图标，立即胜出
                        return new PageMatch(p, hit, false);
                    }
                    if (firstFolderMatch == null) {
                        firstFolderMatch = new PageMatch(p, hit, true);
                    }
                }
            }
        }
        return firstFolderMatch;
    }

    // -------------------------------------------------------------------------
    // Silent workspace page flip & silent folder open / close
    // -------------------------------------------------------------------------

    private static void flipWorkspaceSilently(Object workspace, int targetPage, Anchors a) {
        if (!(workspace instanceof ViewGroup)) {
            return;
        }
        int count = ((ViewGroup) workspace).getChildCount();
        if (count <= 0) {
            return;
        }
        int clamped = Math.max(0, Math.min(targetPage, count - 1));
        if (a.mPagedViewSetNextPage != null) {
            invokeOrNull(a.mPagedViewSetNextPage, workspace, Integer.valueOf(-1));
        }
        if (a.mPagedViewSnapImmediateW9 != null) {
            invokeOrNull(a.mPagedViewSnapImmediateW9, workspace, Integer.valueOf(clamped), Boolean.FALSE);
        } else if (a.mPagedViewSetCurrentPage != null) {
            invokeOrNull(a.mPagedViewSetCurrentPage, workspace, Integer.valueOf(clamped));
        }
        // 确保 CellLayout#setIsCurrentPaged 同步刷新
        if (a.mWorkspaceC8 != null) {
            invokeOrNull(a.mWorkspaceC8, workspace);
        }
    }

    private static boolean openFolderSilently(
            Object launcher, Object folderInfo, Object targetItem, Anchors a) {
        if (launcher == null || folderInfo == null
                || (a.mLauncherStateE9 == null && a.mLauncherOpenStateU0 == null)) {
            return false;
        }
        Object folderObj = resolveFolderViewObj(folderInfo, a);
        if (!(folderObj instanceof View)) {
            return false;
        }
        View folderView = (View) folderObj;
        ViewGroup dragLayer = getDragLayer(launcher, a);
        if (dragLayer == null) {
            return false;
        }

        // 若 Launcher 仍处于 USER_FOLDER 状态，先确认是否就是目标文件夹或先静默复位到 WORKSPACE，
        // 避免 LauncherMain#e9 因 dVar3 == dVar2 直接 return。
        if (isInUserFolder(launcher, a)) {
            Object curFolder = invokeOrNull(a.mLauncherGetCurFolder, launcher);
            if (curFolder == folderObj
                    && Boolean.TRUE.equals(invokeOrNull(a.mFolderIsOpen, curFolder))) {
                ensureOpenFolderOnItemPage(launcher, folderObj, targetItem, a);
                sSession.openedFolder = new WeakReference<Object>(folderObj);
                sSession.didOpenFolder = false;
                sSession.reusedExistingOpenFolder = true;
                return true;
            }
            if (curFolder != null && Boolean.TRUE.equals(invokeOrNull(a.mFolderIsOpen, curFolder))) {
                closeFolderSilently(launcher, curFolder, a);
            } else if (a.mLauncherStateE9 != null && a.enumWorkspace != null) {
                enterSilentOp();
                try {
                    invokeOrNull(a.mLauncherStateE9, launcher,
                            a.enumWorkspace, null,
                            Boolean.FALSE, Boolean.FALSE,
                            Integer.valueOf(0), Integer.valueOf(-1),
                            Boolean.FALSE, Boolean.TRUE,
                            Integer.valueOf(0), Boolean.TRUE, Boolean.TRUE);
                } finally {
                    exitSilentOp();
                }
            }
        }

        enterSilentOp();
        try {
            // 1. 清除可能残留的异步 close 未剥离父节点，防止 addView 抛 IllegalStateException
            detachFromParent(folderView);

            // 2. 预先挂载动态模糊层（位于 folderView 下方 Z 序）
            View blurView = prepareDynamicBlurForOpen(launcher, dragLayer, a);

            // 3. 同步切状态到 USER_FOLDER：必须传 z13=true（immediately=true）走 g2.a#m 同步分发，
            //    否则 LauncherMain#u0 硬编码 z13=false 会把 vc.h1#U1->OriginFolder#X6 post 到下一帧，
            //    导致本帧 isOpen()=false、图标查找失败且下一帧在 SILENT_OP_DEPTH 外播放展开动画。
            if (a.mLauncherStateE9 != null) {
                invokeOrNull(a.mLauncherStateE9, launcher,
                        a.enumUserFolder, folderObj,
                        Boolean.FALSE, Boolean.FALSE,
                        Integer.valueOf(0), Integer.valueOf(-1),
                        Boolean.FALSE, Boolean.TRUE,
                        Integer.valueOf(0), Boolean.FALSE, Boolean.FALSE);
            } else {
                invokeOrNull(a.mLauncherOpenStateU0, launcher,
                        a.enumUserFolder, folderObj,
                        Boolean.FALSE, Boolean.FALSE, Integer.valueOf(0), Boolean.FALSE);
            }

            if (!Boolean.TRUE.equals(invokeOrNull(a.mFolderIsOpen, folderObj))) {
                // 若因 Launcher 处于加载/折叠动画等状态拒绝打开，及时收起模糊层并回退状态
                Logx.iLimited("homereturn.open.fail", 5,
                        "HomeReturn: openFolderSilently isOpen=false after sync e9, reverting blur/state");
                hideDynamicBlur(blurView, a);
                if (isInUserFolder(launcher, a)
                        && a.mLauncherStateE9 != null && a.enumWorkspace != null) {
                    invokeOrNull(a.mLauncherStateE9, launcher,
                            a.enumWorkspace, null,
                            Boolean.FALSE, Boolean.FALSE,
                            Integer.valueOf(0), Integer.valueOf(-1),
                            Boolean.FALSE, Boolean.TRUE,
                            Integer.valueOf(0), Boolean.TRUE, Boolean.TRUE);
                }
                return false;
            }

            // 4. 补齐 b3.t2#n1(false) / b3.l0#Z0(false) 跳过的 R6 状态、可见性、透明度、子图标重置与标题/指示器
            restoreOpenedFolderVisuals(folderObj, folderView, a);

            // 5. 确保模糊层严格在 folderView 下方且已显示满半径
            ensureBlurBelowFolder(dragLayer, blurView, folderView, a);

            // 6. 同步测量排布 + 清除 X6#S(0) 残留 mNextPage 并精准定位目标图标所在子页
            int targetFolderPage = layoutAndSelectFolderPage(
                    dragLayer, blurView, folderObj, folderView, targetItem, a);

            sSession.openedFolder = new WeakReference<Object>(folderObj);
            sSession.didOpenFolder = true;
            sSession.targetFolderPage = targetFolderPage;

            logOpenedFolderDiag(folderObj, targetItem, targetFolderPage, a);
            return true;
        } catch (Throwable t) {
            Logx.w("HomeReturn: openFolderSilently failed", t);
            return false;
        } finally {
            exitSilentOp();
        }
    }

    private static void logOpenedFolderDiag(
            Object folderObj, Object targetItem, int targetPage, Anchors a) {
        try {
            View pv = (View) invokeOrNull(a.mFolderGetPagedView, folderObj);
            int scrollX = pv != null ? pv.getScrollX() : -1;
            int pvW = pv != null ? pv.getWidth() : -1;
            Object iconObj = (targetItem != null && a.mItemGetIcon != null)
                    ? invokeOrNull(a.mItemGetIcon, targetItem) : null;
            String iconDiag = "icon=null";
            if (iconObj instanceof View) {
                View iv = (View) iconObj;
                iconDiag = "attached=" + iv.isAttachedToWindow()
                        + " rect=[" + iv.getLeft() + "," + iv.getTop()
                        + "," + iv.getRight() + "," + iv.getBottom() + "]";
            }
            String pkg = (targetItem != null && a.mItemGetPkg != null)
                    ? String.valueOf(invokeOrNull(a.mItemGetPkg, targetItem)) : "?";
            Logx.iLimited("homereturn.open.diag." + pkg, 5,
                    "HomeReturn: openDiag pkg=" + pkg + " page=" + targetPage
                            + " pvScrollX=" + scrollX + " pvW=" + pvW + " " + iconDiag);
        } catch (Throwable ignored) {
        }
    }

    private static void ensureOpenFolderOnItemPage(
            Object launcher, Object folderObj, Object targetItem, Anchors a) {
        if (!(folderObj instanceof View)) {
            return;
        }
        View folderView = (View) folderObj;
        ViewGroup dragLayer = getDragLayer(launcher, a);
        if (dragLayer == null) {
            return;
        }
        View blurView = getDynamicBlurView(launcher, a);
        int targetPage = layoutAndSelectFolderPage(
                dragLayer, blurView, folderObj, folderView, targetItem, a);
        sSession.targetFolderPage = targetPage;
    }

    private static void selectFolderPagedViewPage(ViewGroup pvGroup, int targetPage, Anchors a) {
        if (pvGroup == null || pvGroup.getChildCount() <= 0) {
            return;
        }
        int clamped = Math.max(0, Math.min(targetPage, pvGroup.getChildCount() - 1));
        // 先清空 mNextPage（防止 OriginFolderMain#X6 调用 S(0) 后遗留 mNextPage=0 导致下帧 computeScroll/onLayout 弹回第 0 页）
        if (a.mPagedViewSetNextPage != null) {
            invokeOrNull(a.mPagedViewSetNextPage, pvGroup, Integer.valueOf(-1));
        }
        if (a.mPagedViewSetCurrentPage != null) {
            invokeOrNull(a.mPagedViewSetCurrentPage, pvGroup, Integer.valueOf(clamped));
        }
    }

    private static int layoutAndSelectFolderPage(
            ViewGroup dragLayer,
            View blurView,
            Object folderObj,
            View folderView,
            Object targetItem,
            Anchors a) {
        int dlW = dragLayer.getWidth();
        int dlH = dragLayer.getHeight();
        syncMeasureAndLayout(blurView, dragLayer, dlW, dlH);
        syncMeasureAndLayout(folderView, dragLayer, dlW, dlH);

        View pagedView = (View) invokeOrNull(a.mFolderGetPagedView, folderObj);
        int targetPage = 0;
        if (pagedView instanceof ViewGroup) {
            ViewGroup pvGroup = (ViewGroup) pagedView;
            targetPage = resolveItemFolderPage(pvGroup, targetItem, a);
            if (targetPage < 0 || targetPage >= pvGroup.getChildCount()) {
                targetPage = 0;
            }
            selectFolderPagedViewPage(pvGroup, targetPage, a);
            // 首次排布若 scroll 偏移表刚生成，补一次排布+翻页确保 scrollX 与子坐标绝对精准
            if (targetPage > 0 && pvGroup.getScrollX() == 0 && dlW > 0 && dlH > 0) {
                syncMeasureAndLayout(folderView, dragLayer, dlW, dlH);
                selectFolderPagedViewPage(pvGroup, targetPage, a);
            }
        }

        if (dlW > 0 && dlH > 0) {
            sSession.folderLayoutSynced = true;
            sSession.syncedDlW = dlW;
            sSession.syncedDlH = dlH;
            final int gen = ++sSession.syncGeneration;
            // 仅覆盖第 0 帧尚未 VSync 排布的窗口，200ms 后自动解除兜底避免长期生效
            sMainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (sSession.syncGeneration == gen) {
                        sSession.folderLayoutSynced = false;
                    }
                }
            }, 200L);
        }
        return targetPage;
    }

    private static void syncMeasureAndLayout(View view, ViewGroup dragLayer, int dlW, int dlH) {
        if (view == null || dragLayer == null || view.getParent() != dragLayer) {
            return;
        }
        if (dlW <= 0 || dlH <= 0) {
            return;
        }
        int wSpec = View.MeasureSpec.makeMeasureSpec(dlW, View.MeasureSpec.EXACTLY);
        int hSpec = View.MeasureSpec.makeMeasureSpec(dlH, View.MeasureSpec.EXACTLY);
        view.measure(wSpec, hSpec);
        view.layout(0, 0, dlW, dlH);
    }

    private static View prepareDynamicBlurForOpen(Object launcher, ViewGroup dragLayer, Anchors a) {
        if (!isDynamicBlurEnabled(a)) {
            return null;
        }
        View blur = getDynamicBlurView(launcher, a);
        if (blur == null) {
            return null;
        }
        detachFromParent(blur);
        dragLayer.setAlpha(1.0f);
        dragLayer.addView(blur);
        if (a.mBlurSetSceneType != null) {
            invokeOrNull(a.mBlurSetSceneType, blur, Integer.valueOf(0));
        }
        if (a.mBlurShowI != null) {
            invokeOrNull(a.mBlurShowI, blur, Boolean.FALSE);
        }
        if (a.mBlurSetRadius != null) {
            invokeOrNull(a.mBlurSetRadius, blur, Float.valueOf(1.0f));
        }
        return blur;
    }

    private static void ensureBlurBelowFolder(
            ViewGroup dragLayer, View blur, View folderView, Anchors a) {
        if (blur == null || folderView == null) {
            return;
        }
        if (blur.getParent() != dragLayer) {
            detachFromParent(blur);
            int idx = dragLayer.indexOfChild(folderView);
            if (idx >= 0) {
                dragLayer.addView(blur, idx);
            } else {
                dragLayer.addView(blur);
            }
        } else {
            int blurIdx = dragLayer.indexOfChild(blur);
            int folderIdx = dragLayer.indexOfChild(folderView);
            if (blurIdx > folderIdx && folderIdx >= 0) {
                dragLayer.removeView(blur);
                dragLayer.addView(blur, folderIdx);
            }
        }
        if (a.mBlurShowI != null) {
            invokeOrNull(a.mBlurShowI, blur, Boolean.FALSE);
        }
        if (a.mBlurSetRadius != null) {
            invokeOrNull(a.mBlurSetRadius, blur, Float.valueOf(1.0f));
        }
    }

    private static void hideDynamicBlur(View blur, Anchors a) {
        if (blur == null) {
            return;
        }
        if (a.mBlurHideC != null) {
            invokeOrNull(a.mBlurHideC, blur, Boolean.FALSE, null);
        }
    }

    private static void restoreOpenedFolderVisuals(Object folderObj, View folderView, Anchors a) {
        if (a.clsOriginFolderMain != null && a.clsOriginFolderMain.isInstance(folderObj)) {
            // 补齐 b3.t2#n1(false) 跳过的 OriginFolderMain#R6()（设置 H=true、VISIBLE、p8/u8/mFolderRect 等）
            if (a.mOriginFolderR6 != null) {
                invokeOrNull(a.mOriginFolderR6, folderObj);
            }
        }
        folderView.setVisibility(View.VISIBLE);
        folderView.setAlpha(1.0f);
        folderView.setScaleX(1.0f);
        folderView.setScaleY(1.0f);
        folderView.setTranslationX(0.0f);
        folderView.setTranslationY(0.0f);

        View pagedView = (View) invokeOrNull(a.mFolderGetPagedView, folderObj);
        if (pagedView != null) {
            pagedView.setVisibility(View.VISIBLE);
            pagedView.setAlpha(1.0f);
            pagedView.setScaleX(1.0f);
            pagedView.setScaleY(1.0f);
            pagedView.setTranslationX(0.0f);
            pagedView.setTranslationY(0.0f);
            if (a.mOriginFolderPagedViewP9 != null
                    && a.mOriginFolderPagedViewP9.getDeclaringClass().isInstance(pagedView)) {
                invokeOrNull(a.mOriginFolderPagedViewP9, pagedView);
            }
            if (pagedView instanceof ViewGroup) {
                resetFolderPagedViewChildren((ViewGroup) pagedView, a);
            }
        }

        if (a.clsOriginFolderMain != null && a.clsOriginFolderMain.isInstance(folderObj)) {
            View title = (View) invokeOrNull(a.mOriginFolderGetTitle, folderObj);
            if (title != null) {
                title.setAlpha(1.0f);
                title.setEnabled(true);
            }
            View indicator = (View) invokeOrNull(a.mOriginFolderGetIndicator, folderObj);
            if (indicator != null) {
                indicator.setAlpha(1.0f);
                indicator.setEnabled(true);
            }
            View liveSwitch = (View) invokeOrNull(a.mOriginFolderGetLiveSwitch, folderObj);
            if (liveSwitch != null) {
                liveSwitch.setAlpha(1.0f);
                liveSwitch.setEnabled(true);
            }
            // 对齐 b3.t2 / b3.h2#Q0 动画展开后的图标隐藏与壁纸状态（b3.t2#P0 与 OriginFolderMain#P6 关闭时对称恢复）
            Object animHelper = Hooks.getFieldOrNull(folderObj, "B");
            if (animHelper != null) {
                if (a.mOriginFolderAnimG1 != null) {
                    invokeOrNull(a.mOriginFolderAnimG1, animHelper, Boolean.TRUE);
                }
                Object folderIcon = invokeOrNull(a.mOriginFolderGetIcon, folderObj);
                if (folderIcon != null) {
                    if (a.mOriginFolderAnimH1 != null) {
                        invokeOrNull(a.mOriginFolderAnimH1, animHelper,
                                Boolean.TRUE, folderIcon, Float.valueOf(0.0f));
                    }
                    if (a.mOriginFolderIconSetDrawableAlpha != null) {
                        invokeOrNull(a.mOriginFolderIconSetDrawableAlpha, folderIcon, Integer.valueOf(0));
                    }
                    if (a.mOriginFolderIconS3 != null) {
                        invokeOrNull(a.mOriginFolderIconS3, folderIcon, Boolean.FALSE);
                    }
                    if (a.mOriginFolderIconZ3 != null) {
                        invokeOrNull(a.mOriginFolderIconZ3, folderIcon, Boolean.FALSE);
                    }
                }
            }
        } else if (a.clsFolderMain != null && a.clsFolderMain.isInstance(folderObj)) {
            View title = (View) invokeOrNull(a.mClassicFolderGetTitle, folderObj);
            if (title != null) {
                title.setAlpha(1.0f);
                title.setEnabled(true);
            }
        }
    }

    private static void resetFolderPagedViewChildren(ViewGroup pvGroup, Anchors a) {
        int pageCount = pvGroup.getChildCount();
        for (int p = 0; p < pageCount; p++) {
            View page = pvGroup.getChildAt(p);
            if (page == null) {
                continue;
            }
            page.setAlpha(1.0f);
            page.setScaleX(1.0f);
            page.setScaleY(1.0f);
            page.setTranslationX(0.0f);
            page.setTranslationY(0.0f);
            ViewGroup container = getCellContainer(page, a);
            if (container == null) {
                continue;
            }
            int childCount = container.getChildCount();
            for (int c = 0; c < childCount; c++) {
                View child = container.getChildAt(c);
                if (child == null) {
                    continue;
                }
                child.setAlpha(1.0f);
                child.setScaleX(1.0f);
                child.setScaleY(1.0f);
                child.setTranslationX(0.0f);
                child.setTranslationY(0.0f);
            }
        }
    }

    private static void closeFolderSilently(Object launcher, Object folderObj, Anchors a) {
        if (launcher == null || folderObj == null) {
            return;
        }
        enterSilentOp();
        try {
            if (a.mFolderClose != null) {
                invokeOrNull(a.mFolderClose, folderObj, Boolean.FALSE);
            }
            if (a.mLauncherStateE9 != null && a.enumWorkspace != null) {
                invokeOrNull(a.mLauncherStateE9, launcher,
                        a.enumWorkspace, null,
                        Boolean.FALSE, Boolean.FALSE,
                        Integer.valueOf(0), Integer.valueOf(-1),
                        Boolean.FALSE, Boolean.TRUE,
                        Integer.valueOf(0), Boolean.TRUE, Boolean.TRUE);
            }
            // 同步剥离，防止 P0(false) 异步 post removeView 与下一手势竞态
            if (folderObj instanceof View) {
                detachFromParent((View) folderObj);
            }
            View blur = getDynamicBlurView(launcher, a);
            hideDynamicBlur(blur, a);
        } catch (Throwable t) {
            Logx.w("HomeReturn: closeFolderSilently failed", t);
        } finally {
            exitSilentOp();
        }
    }

    // -------------------------------------------------------------------------
    // Commit, rotation redraw wait, and rollback
    // -------------------------------------------------------------------------

    private static boolean tryDeferForInnerRotationRedraw(
            final Object processor, final Object[] origArgs, final Anchors a) {
        if (processor == null || origArgs == null || origArgs.length < 8) {
            return false;
        }
        Object endTarget = origArgs[1];
        if (endTarget == null || !"HOME".equals(endTarget.toString())) {
            return false;
        }
        if (!Hooks.getBoolField(processor, "mIsFolderScreenOpenState", false)) {
            return false;
        }
        if (Hooks.getBoolField(processor, "mForceReturnToCenter", false)) {
            return false;
        }
        Object launcherInterface = Hooks.getFieldOrNull(processor, "mLauncherInterface");
        if (launcherInterface == null || a.mGetForceReturnHomeCenter == null) {
            return false;
        }
        if (!Boolean.TRUE.equals(invokeOrNull(a.mGetForceReturnHomeCenter, launcherInterface))) {
            return false;
        }

        Object launcher = getLauncher(a);
        final ViewGroup dragLayer = getDragLayer(launcher, a);
        if (dragLayer == null) {
            return false;
        }
        final Handler handler = resolveMainHandler(processor);
        final Object[] argsCopy = origArgs.clone();
        final AtomicBoolean fired = new AtomicBoolean(false);
        final ViewTreeObserver vto = dragLayer.getViewTreeObserver();

        final Runnable[] timeoutRef = new Runnable[1];
        final ViewTreeObserver.OnDrawListener[] listenerRef = new ViewTreeObserver.OnDrawListener[1];

        final Runnable resume = new Runnable() {
            @Override
            public void run() {
                ViewTreeObserver curVto = dragLayer.getViewTreeObserver();
                if (listenerRef[0] != null && curVto != null && curVto.isAlive()) {
                    try {
                        curVto.removeOnDrawListener(listenerRef[0]);
                    } catch (Throwable ignored) {
                    }
                }
                if (timeoutRef[0] != null) {
                    handler.removeCallbacks(timeoutRef[0]);
                }
                REENTERING_NORMAL_END.set(Boolean.TRUE);
                try {
                    Hooks.invoke(a.mHandleNormalGestureEnd, processor, argsCopy);
                } catch (Throwable t) {
                    Logx.w("HomeReturn: deferred handleNormalGestureEnd failed", t);
                } finally {
                    REENTERING_NORMAL_END.remove();
                }
            }
        };

        ViewTreeObserver.OnDrawListener onDraw = new ViewTreeObserver.OnDrawListener() {
            @Override
            public void onDraw() {
                if (fired.compareAndSet(false, true)) {
                    // Android 禁止在 onDraw 内直接 removeOnDrawListener 或修改视图层级，post 到下一帧立即执行
                    handler.post(resume);
                }
            }
        };
        listenerRef[0] = onDraw;

        Runnable timeout = new Runnable() {
            @Override
            public void run() {
                if (fired.compareAndSet(false, true)) {
                    Logx.iLimited("homereturn.rot.timeout", 5,
                            "HomeReturn: inner rotation redraw wait hit " + INNER_ROTATION_WAIT_TIMEOUT_MS + "ms cap");
                    resume.run();
                }
            }
        };
        timeoutRef[0] = timeout;

        if (vto != null && vto.isAlive()) {
            vto.addOnDrawListener(onDraw);
            dragLayer.invalidate();
            handler.postDelayed(timeout, INNER_ROTATION_WAIT_TIMEOUT_MS);
            Logx.iLimited("homereturn.rot.wait", 5,
                    "HomeReturn: waiting DragLayer onDraw for inner-screen rotation");
            return true;
        }
        return false;
    }

    private static void handleCommitToHome(Object processor, Anchors a) {
        if (!sSession.active) {
            return;
        }
        sSession.committedToHome = true;

        Object launcher = getLauncher(a);
        ViewGroup dragLayer = getDragLayer(launcher, a);
        boolean rotationDiff = isLauncherRotationDiff(processor, a);
        boolean sizeChanged = dragLayer != null
                && sSession.syncedDlW > 0 && sSession.syncedDlH > 0
                && (dragLayer.getWidth() != sSession.syncedDlW
                || dragLayer.getHeight() != sSession.syncedDlH);

        Object openedFolder = sSession.openedFolder != null ? sSession.openedFolder.get() : null;
        if (openedFolder instanceof View && (rotationDiff || sizeChanged) && dragLayer != null) {
            if (Boolean.TRUE.equals(invokeOrNull(a.mFolderIsOpen, openedFolder))) {
                View blurView = getDynamicBlurView(launcher, a);
                int dlW = dragLayer.getWidth();
                int dlH = dragLayer.getHeight();
                syncMeasureAndLayout(blurView, dragLayer, dlW, dlH);
                syncMeasureAndLayout((View) openedFolder, dragLayer, dlW, dlH);
                View pv = (View) invokeOrNull(a.mFolderGetPagedView, openedFolder);
                if (pv instanceof ViewGroup) {
                    selectFolderPagedViewPage((ViewGroup) pv, sSession.targetFolderPage, a);
                }
                sSession.syncedDlW = dlW;
                sSession.syncedDlH = dlH;
                sSession.folderLayoutSynced = true;
            }
        }

        if (rotationDiff || sizeChanged) {
            refreshIconBounds(processor, a);
        }

        if (sSession.didOpenFolder || sSession.reusedExistingOpenFolder) {
            logCommitFolderIconDiag(processor, openedFolder, a);
        }
    }

    private static void logCommitFolderIconDiag(Object processor, Object openedFolder, Anchors a) {
        try {
            Object iconCtrl = processor != null ? Hooks.getFieldOrNull(processor, "mIconController") : null;
            Object helper = (iconCtrl != null && a.mIconCtrlGetY != null)
                    ? invokeOrNull(a.mIconCtrlGetY, iconCtrl) : null;
            Object iconInfo = (helper != null && a.mIconHelperGetInfoX != null)
                    ? invokeOrNull(a.mIconHelperGetInfoX, helper) : null;
            Object rectObj = iconInfo != null ? Hooks.getFieldOrNull(iconInfo, "c") : null;
            boolean hasBmp = iconInfo != null && Hooks.getFieldOrNull(iconInfo, "b") != null;
            boolean isOpen = openedFolder != null
                    && Boolean.TRUE.equals(invokeOrNull(a.mFolderIsOpen, openedFolder));
            String pkg = sSession.spec != null ? sSession.spec.pkg : "?";
            Logx.iLimited("homereturn.commit." + pkg, 5,
                    "HomeReturn: commitHome pkg=" + pkg + " folderOpen=" + isOpen
                            + " helper=" + (helper != null ? helper.getClass().getSimpleName() : "null")
                            + " bounds=" + rectObj + " hasBmp=" + hasBmp);
        } catch (Throwable ignored) {
        }
    }

    private static void handleNonHomeOrFinish(boolean forceCloseReusedFolder, Anchors a) {
        if (!sSession.active) {
            return;
        }
        if (sSession.committedToHome) {
            // 已确认回到桌面，不再回滚，只释放会话态
            sSession.reset();
            return;
        }
        Object launcher = getLauncher(a);
        Object workspace = launcher != null ? invokeOrNull(a.mLauncherGetWorkspace, launcher) : null;
        if (launcher != null) {
            Object folderObj = sSession.openedFolder != null ? sSession.openedFolder.get() : null;
            boolean shouldClose = folderObj != null
                    && (sSession.didOpenFolder || (forceCloseReusedFolder && sSession.reusedExistingOpenFolder));
            if (shouldClose && Boolean.TRUE.equals(invokeOrNull(a.mFolderIsOpen, folderObj))) {
                closeFolderSilently(launcher, folderObj, a);
            }
            if (sSession.didFlipPage && workspace != null) {
                flipWorkspaceSilently(workspace, sSession.origPage, a);
            }
            Logx.iLimited("homereturn.rollback", 5,
                    "HomeReturn: rolled back non-home gesture (closeFolder=" + shouldClose
                            + ", restorePage=" + (sSession.didFlipPage ? sSession.origPage : -1) + ")");
        }
        sSession.reset();
    }

    private static void undoTransientActionsOnly(Object launcher, Object workspace, Anchors a) {
        Object folderObj = sSession.openedFolder != null ? sSession.openedFolder.get() : null;
        if (folderObj != null && sSession.didOpenFolder
                && Boolean.TRUE.equals(invokeOrNull(a.mFolderIsOpen, folderObj))) {
            closeFolderSilently(launcher, folderObj, a);
        }
        if (sSession.didFlipPage && workspace != null) {
            flipWorkspaceSilently(workspace, sSession.origPage, a);
        }
    }

    // -------------------------------------------------------------------------
    // j.k#F frame-0 bounds fallback
    // -------------------------------------------------------------------------

    private static RectF computeSyncedIconBounds(Object iconCtrl, Object[] args, Anchors a) {
        Object launcher = getLauncher(a);
        ViewGroup dragLayer = getDragLayer(launcher, a);
        if (dragLayer == null
                || dragLayer.getWidth() != sSession.syncedDlW
                || dragLayer.getHeight() != sSession.syncedDlH) {
            return null;
        }
        boolean z10 = args != null && args.length >= 1 && Boolean.TRUE.equals(args[0]);
        Object helper = (args != null && args.length >= 2) ? args[1] : null;
        if (helper == null) {
            helper = Hooks.getFieldOrNull(iconCtrl, "i");
        }
        if (helper == null || a.mIconHelperGetInfoX == null) {
            return null;
        }
        Object iconInfo = invokeOrNull(a.mIconHelperGetInfoX, helper);
        if (iconInfo == null) {
            return null;
        }
        Object rectObj = Hooks.getFieldOrNull(iconInfo, "c");
        if (!(rectObj instanceof RectF)) {
            return null;
        }
        RectF bounds = (RectF) rectObj;
        if (bounds.isEmpty()) {
            return null;
        }
        Object bmpObj = Hooks.getFieldOrNull(iconInfo, "b");
        if (z10 && bmpObj instanceof Bitmap && a.isFeatureHAF31226D()) {
            Bitmap bmp = (Bitmap) bmpObj;
            return new RectF(bounds.left, bounds.top,
                    bounds.left + bmp.getWidth(), bounds.top + bmp.getHeight());
        }
        String ns = (String) Hooks.getFieldOrNull(iconCtrl, "k");
        if (a.islandNamespace != null && a.islandNamespace.equals(ns) && bmpObj == null) {
            return null;
        }
        return new RectF(bounds);
    }

    private static void refreshIconBounds(Object processor, Anchors a) {
        if (processor == null || a.mIconCtrlGetY == null) {
            return;
        }
        Object iconCtrl = Hooks.getFieldOrNull(processor, "mIconController");
        if (iconCtrl == null) {
            return;
        }
        Object helper = invokeOrNull(a.mIconCtrlGetY, iconCtrl);
        if (helper != null && a.mIconHelperForceUpdateN != null
                && a.mIconHelperForceUpdateN.getDeclaringClass().isInstance(helper)) {
            invokeOrNull(a.mIconHelperForceUpdateN, helper);
        }
    }

    // -------------------------------------------------------------------------
    // Item matching & folder page helpers
    // -------------------------------------------------------------------------

    private static Object findMatchingItemInFolder(Object folderInfo, TargetSpec spec, Anchors a) {
        if (folderInfo == null || spec == null) {
            return null;
        }
        Object list = Hooks.getFieldOrNull(folderInfo, "s1");
        if (list == null || a.mFolderListSize == null || a.mFolderListGet == null) {
            return null;
        }
        Object szObj = invokeOrNull(a.mFolderListSize, list);
        int size = szObj instanceof Integer ? ((Integer) szObj).intValue() : 0;
        if (size <= 0) {
            return null;
        }

        boolean validId = isValidItemId(spec.itemId, a);
        Object pkgFallback = null;
        for (int i = 0; i < size; i++) {
            Object item = invokeOrNull(a.mFolderListGet, list, Integer.valueOf(i));
            if (item == null) {
                continue;
            }
            if (validId && a.mItemGetId != null) {
                Object idObj = invokeOrNull(a.mItemGetId, item);
                if (idObj instanceof Long && ((Long) idObj).longValue() == spec.itemId) {
                    return item;
                }
            }
            if (pkgFallback == null && matchesItemByPkgAndClone(item, spec, a)) {
                pkgFallback = item;
            }
        }
        return pkgFallback;
    }

    private static boolean matchesItemByPkgAndClone(Object item, TargetSpec spec, Anchors a) {
        if (item == null || a.mItemGetPkg == null) {
            return false;
        }
        // shortcutId 精确匹配优先放行
        if (spec.shortcutId != null && !spec.shortcutId.isEmpty() && a.mFindIconMatchShortcutF != null) {
            if (Boolean.TRUE.equals(invokeOrNull(a.mFindIconMatchShortcutF, null, item, spec.shortcutId))) {
                return true;
            }
        }
        String pkg = (String) invokeOrNull(a.mItemGetPkg, item);
        if (pkg == null || !pkg.equals(spec.pkg)) {
            return false;
        }
        int itemType = 0;
        if (a.mItemGetType != null) {
            Object tObj = invokeOrNull(a.mItemGetType, item);
            if (tObj instanceof Integer) {
                itemType = ((Integer) tObj).intValue();
            }
        }
        if (itemType == 41) {
            return false;
        }
        boolean itemIsClone = (itemType == 31);
        return itemIsClone == spec.isClone;
    }

    private static int resolveItemFolderPage(ViewGroup pagedView, Object targetItem, Anchors a) {
        if (pagedView == null || targetItem == null) {
            return 0;
        }
        int pageCount = pagedView.getChildCount();
        if (pageCount <= 1) {
            return 0;
        }

        // 方式 1：从 targetItem.getItemIcon() 沿 parent 链上溯到 pagedView 直接定位子页（O(1)）
        Object iconObj = a.mItemGetIcon != null ? invokeOrNull(a.mItemGetIcon, targetItem) : null;
        if (iconObj instanceof View) {
            View cur = (View) iconObj;
            for (int depth = 0; depth < 6 && cur != null; depth++) {
                ViewParent p = cur.getParent();
                if (p == pagedView) {
                    int idx = pagedView.indexOfChild(cur);
                    if (idx >= 0) {
                        return idx;
                    }
                    break;
                }
                cur = (p instanceof View) ? (View) p : null;
            }
        }

        // 方式 2：遍历每个文件夹页的 ShortcutAndWidgetContainer 比对 tag/引用
        for (int p = 0; p < pageCount; p++) {
            View page = pagedView.getChildAt(p);
            if (page == null) {
                continue;
            }
            ViewGroup container = getCellContainer(page, a);
            if (container == null) {
                continue;
            }
            int childCount = container.getChildCount();
            for (int c = 0; c < childCount; c++) {
                View child = container.getChildAt(c);
                if (child == null) {
                    continue;
                }
                if (child == iconObj || child.getTag() == targetItem) {
                    return p;
                }
            }
        }
        return 0;
    }

    private static ViewGroup getCellContainer(View cellLayout, Anchors a) {
        if (cellLayout == null || a.mCellGetContainer == null) {
            return null;
        }
        Object res = invokeOrNull(a.mCellGetContainer, cellLayout);
        return res instanceof ViewGroup ? (ViewGroup) res : null;
    }

    // -------------------------------------------------------------------------
    // Eligibility & launcher reflection utilities
    // -------------------------------------------------------------------------

    private static boolean isLauncherEligible(Object launcher, Object processor, Anchors a) {
        if (launcher == null) {
            return false;
        }
        if (isInHiboard(processor, a)) {
            return false;
        }
        // 抽屉态 / 编辑态 / 菜单设置态不介入
        if (a.mLauncherIsDrawer != null
                && Boolean.TRUE.equals(invokeOrNull(a.mLauncherIsDrawer, launcher))) {
            return false;
        }
        if (a.mLauncherIsEdit != null
                && Boolean.TRUE.equals(invokeOrNull(a.mLauncherIsEdit, launcher))) {
            return false;
        }
        if (a.mLauncherIsMenuSetting != null
                && Boolean.TRUE.equals(invokeOrNull(a.mLauncherIsMenuSetting, launcher))) {
            return false;
        }
        return true;
    }

    private static boolean isInHiboard(Object processor, Anchors a) {
        if (a.mLauncherHelperIsInHiboard == null) {
            return false;
        }
        Object helper = processor != null ? Hooks.getFieldOrNull(processor, "mVivoLauncherHelper") : null;
        if (helper == null && a.launcherHelperSingleton != null && a.mSingletonGetB != null) {
            Context ctx = OuterScreenGuard.currentApplication();
            if (ctx != null) {
                helper = invokeOrNull(a.mSingletonGetB, a.launcherHelperSingleton, ctx);
            }
        }
        return helper != null && Boolean.TRUE.equals(invokeOrNull(a.mLauncherHelperIsInHiboard, helper));
    }

    private static boolean isInUserFolder(Object launcher, Anchors a) {
        return launcher != null && a.mLauncherIsUserFolder != null
                && Boolean.TRUE.equals(invokeOrNull(a.mLauncherIsUserFolder, launcher));
    }

    private static boolean isLauncherRotationDiff(Object processor, Anchors a) {
        if (processor == null) {
            return false;
        }
        if (!Hooks.getBoolField(processor, "mIsAppAndLauncherSameRotation", true)) {
            return true;
        }
        Object helper = Hooks.getFieldOrNull(processor, "mVivoLauncherHelper");
        if (helper != null) {
            return !Hooks.getBoolField(helper, "mRotationIsSame", true);
        }
        return false;
    }

    private static boolean isInnerDualPage(Anchors a) {
        if (a.mEnvGetInstance == null || a.mEnvIsDualPageCd == null) {
            return false;
        }
        Object env = invokeOrNull(a.mEnvGetInstance, null);
        return env != null && Boolean.TRUE.equals(invokeOrNull(a.mEnvIsDualPageCd, env));
    }

    private static boolean isDynamicBlurEnabled(Anchors a) {
        if (a.mEnvGetInstance == null || a.mEnvGetEd == null || a.mBlurConfigC0 == null) {
            return true;
        }
        Object env = invokeOrNull(a.mEnvGetInstance, null);
        Object ed = env != null ? invokeOrNull(a.mEnvGetEd, env) : null;
        return ed == null || Boolean.TRUE.equals(invokeOrNull(a.mBlurConfigC0, ed));
    }

    private static Object resolveFolderViewObj(Object folderInfo, Anchors a) {
        if (folderInfo == null) {
            return null;
        }
        Object f = a.mFolderInfoGetOriginFolder != null
                ? invokeOrNull(a.mFolderInfoGetOriginFolder, folderInfo) : null;
        if (f != null) {
            return f;
        }
        return a.mFolderInfoGetFolder != null
                ? invokeOrNull(a.mFolderInfoGetFolder, folderInfo) : null;
    }

    private static boolean isFolderInfo(Object obj, Anchors a) {
        return obj != null && a.clsFolderInfo != null && a.clsFolderInfo.isInstance(obj);
    }

    private static Object getLauncher(Anchors a) {
        return a.mLauncherGetInstance != null ? invokeOrNull(a.mLauncherGetInstance, null) : null;
    }

    private static ViewGroup getDragLayer(Object launcher, Anchors a) {
        if (launcher == null || a.mLauncherGetDragLayer == null) {
            return null;
        }
        Object dl = invokeOrNull(a.mLauncherGetDragLayer, launcher);
        return dl instanceof ViewGroup ? (ViewGroup) dl : null;
    }

    private static View getDynamicBlurView(Object launcher, Anchors a) {
        if (launcher == null || a.mLauncherGetBlurView == null) {
            return null;
        }
        Object v = invokeOrNull(a.mLauncherGetBlurView, launcher);
        return v instanceof View ? (View) v : null;
    }

    private static int getCurrentPage(Object pagedView, Anchors a) {
        if (pagedView == null || a.mPagedViewGetCurrentPage == null) {
            return 0;
        }
        Object res = invokeOrNull(a.mPagedViewGetCurrentPage, pagedView);
        return res instanceof Integer ? ((Integer) res).intValue() : 0;
    }

    private static long getInvalidItemId(Anchors a) {
        if (a.mIconUtilsInvalidIdK != null) {
            Object v = invokeOrNull(a.mIconUtilsInvalidIdK, null);
            if (v instanceof Long) {
                return ((Long) v).longValue();
            }
        }
        return -1L;
    }

    private static boolean isValidItemId(long itemId, Anchors a) {
        if (a.mIconUtilsIsValidIdH != null) {
            return Boolean.TRUE.equals(invokeOrNull(a.mIconUtilsIsValidIdH, null, Long.valueOf(itemId)));
        }
        return itemId > 0L;
    }

    private static long readLaunchCookieItemId(Object remoteTarget, Anchors a, long fallback) {
        if (remoteTarget != null && a.mRemoteReadCookieA != null) {
            Object v = invokeOrNull(a.mRemoteReadCookieA, null, remoteTarget);
            if (v instanceof Long) {
                return ((Long) v).longValue();
            }
        }
        return fallback;
    }

    private static String readShortcutId(Object remoteTarget, Anchors a) {
        if (remoteTarget != null && a.mRemoteReadShortcutQ != null) {
            Object v = invokeOrNull(a.mRemoteReadShortcutQ, null, remoteTarget);
            if (v instanceof String) {
                return (String) v;
            }
        }
        return null;
    }

    private static boolean isCloneUser(Context ctx, int userId, Anchors a) {
        if (userId == 999) {
            return true;
        }
        if (ctx != null && a.mCloneMgrGetJ != null && a.mCloneMgrHasCloneP != null && a.mCloneMgrGetUidK != null) {
            Object mgr = invokeOrNull(a.mCloneMgrGetJ, null);
            if (mgr != null && Boolean.TRUE.equals(invokeOrNull(a.mCloneMgrHasCloneP, mgr, ctx))) {
                Object uid = invokeOrNull(a.mCloneMgrGetUidK, mgr, ctx);
                if (uid instanceof Integer) {
                    return ((Integer) uid).intValue() == userId;
                }
            }
        }
        return false;
    }

    private static Handler resolveMainHandler(Object processor) {
        Object h = Hooks.getFieldOrNull(processor, "mMainThreadHandler");
        return h instanceof Handler ? (Handler) h : sMainHandler;
    }

    private static void detachFromParent(View v) {
        if (v == null) {
            return;
        }
        ViewParent p = v.getParent();
        if (p instanceof ViewGroup) {
            ((ViewGroup) p).removeView(v);
        }
    }

    private static boolean isAnyFeatureEnabled() {
        return isAutoPageEnabled() || isOpenFolderEnabled();
    }

    private static boolean isAutoPageEnabled() {
        return FeatureSwitches.isEnabled(FeatureSwitches.KEY_HOME_AUTO_PAGE);
    }

    private static boolean isOpenFolderEnabled() {
        return FeatureSwitches.isEnabled(FeatureSwitches.KEY_HOME_OPEN_FOLDER);
    }

    private static boolean isMainThread() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    private static boolean isInSilentOp() {
        Integer d = SILENT_OP_DEPTH.get();
        return d != null && d.intValue() > 0;
    }

    private static void enterSilentOp() {
        Integer prev = SILENT_OP_DEPTH.get();
        SILENT_OP_DEPTH.set(Integer.valueOf((prev == null ? 0 : prev.intValue()) + 1));
    }

    private static void exitSilentOp() {
        Integer cur = SILENT_OP_DEPTH.get();
        int next = (cur == null ? 0 : cur.intValue()) - 1;
        if (next <= 0) {
            SILENT_OP_DEPTH.remove();
        } else {
            SILENT_OP_DEPTH.set(Integer.valueOf(next));
        }
    }

    private static int safeHook(
            XposedModule module,
            Method method,
            String label,
            io.github.libxposed.api.XposedInterface.Hooker hooker) {
        if (method == null) {
            Logx.w("HomeReturn: skip missing anchor " + label, null);
            return 0;
        }
        try {
            Hooks.hook(module, method, hooker);
            return 1;
        } catch (Throwable t) {
            Logx.w("HomeReturn: hook " + label + " failed", t);
            return 0;
        }
    }

    private static Object invokeOrNull(Method m, Object target, Object... args) {
        if (m == null) {
            return null;
        }
        try {
            return m.invoke(target, args);
        } catch (Throwable t) {
            Logx.d("HomeReturn: invoke " + m.getName() + " failed: " + t.getClass().getSimpleName());
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // State containers
    // -------------------------------------------------------------------------

    private static final class TargetSpec {
        final String pkg;
        final String cls;
        final boolean isClone;
        final long itemId;
        final String shortcutId;

        TargetSpec(String pkg, String cls, boolean isClone, long itemId, String shortcutId) {
            this.pkg = pkg;
            this.cls = cls;
            this.isClone = isClone;
            this.itemId = itemId;
            this.shortcutId = shortcutId;
        }
    }

    private static final class PrepareCtx {
        final Object processor;
        final Object launcher;
        final TargetSpec spec;
        final Object preserveOpenFolder;
        final Object preserveItem;
        boolean ran;

        PrepareCtx(Object processor, Object launcher, TargetSpec spec,
                Object preserveOpenFolder, Object preserveItem) {
            this.processor = processor;
            this.launcher = launcher;
            this.spec = spec;
            this.preserveOpenFolder = preserveOpenFolder;
            this.preserveItem = preserveItem;
        }
    }

    private static final class PageMatch {
        final int pageIndex;
        final Object hitInfo;
        final boolean isFolder;

        PageMatch(int pageIndex, Object hitInfo, boolean isFolder) {
            this.pageIndex = pageIndex;
            this.hitInfo = hitInfo;
            this.isFolder = isFolder;
        }
    }

    private static final class SessionState {
        boolean active;
        boolean committedToHome;
        int origPage;
        boolean didFlipPage;
        boolean didOpenFolder;
        boolean reusedExistingOpenFolder;
        WeakReference<Object> openedFolder;
        int targetFolderPage;
        boolean folderLayoutSynced;
        int syncedDlW;
        int syncedDlH;
        int syncGeneration;
        TargetSpec spec;

        void begin(int origPage, TargetSpec spec) {
            reset();
            this.active = true;
            this.origPage = origPage;
            this.spec = spec;
        }

        void reset() {
            this.active = false;
            this.committedToHome = false;
            this.origPage = 0;
            this.didFlipPage = false;
            this.didOpenFolder = false;
            this.reusedExistingOpenFolder = false;
            this.openedFolder = null;
            this.targetFolderPage = 0;
            this.folderLayoutSynced = false;
            this.syncedDlW = 0;
            this.syncedDlH = 0;
            this.spec = null;
        }
    }

    // -------------------------------------------------------------------------
    // Cached reflection anchors
    // -------------------------------------------------------------------------

    private static final class Anchors {
        // Hook targets
        Method mPrepareLauncherUi;
        Method mRecoverToNormalState;
        Method mIconCtrlQ0;
        Method mIconCtrlF;
        Method mAppTransitionBP;
        Method mOriginFolderOpenX6;
        Method mOriginFolderAnimOpenN1;
        Method mClassicFolderOpenP7;
        Method mClassicFolderAnimOpenZ0;
        Method mOriginFolderClose;
        Method mOriginFolderAnimCloseP0;
        Method mOriginFolderAnimRemoveX1;
        Method mSwipeIsGoingToLauncher;
        Method mAppTransitionB3A0;
        Method mAppTransitionB3C0;
        Method mAppTransitionB3H0;
        Method mAppTransitionB3Z1;
        Method mAppTransitionIF;
        Method mAppTransitionFF;
        Method mHandleNormalGestureEnd;
        Method mOnGestureEndToHome;
        Method mRecoverLauncherUi;
        Method mOnGestureEndToRecents;
        Method mOnGestureEndToSmallWindow;
        Method mOnGestureEndToSplitScreen;

        // Runtime helper classes / enums
        Class<?> clsFolderInfo;
        Class<?> clsBaseCellLayout;
        Class<?> clsOriginFolderMain;
        Class<?> clsFolderMain;
        Object enumUserFolder;
        Object enumWorkspace;
        Object launcherHelperSingleton;
        Method mSingletonGetB;
        String islandNamespace;
        Field fFeatureHAF31226D;

        // Runtime helper methods
        Method mLauncherGetInstance;
        Method mLauncherGetWorkspace;
        Method mLauncherGetDragLayer;
        Method mLauncherGetBlurView;
        Method mLauncherGetCurFolder;
        Method mLauncherIsUserFolder;
        Method mLauncherIsDrawer;
        Method mLauncherIsEdit;
        Method mLauncherIsMenuSetting;
        Method mLauncherOpenStateU0;
        Method mLauncherStateE9;
        Method mLauncherHelperIsInHiboard;
        Method mGetAppLaunchInfo;
        Method mGetForceReturnHomeCenter;
        Method mAppTransitionFK;

        Method mWorkspaceGetCurrentScreen;
        Method mWorkspaceGetFoldableScreens;
        Method mWorkspaceC8;
        Method mPagedViewGetCurrentPage;
        Method mPagedViewSetCurrentPage;
        Method mPagedViewSetNextPage;
        Method mPagedViewSnapImmediateW9;
        Method mCellGetContainer;

        Method mFindIconGetInstance;
        Method mFindIconS;
        Method mFindIconScanCell;
        Method mFindIconMatchShortcutF;
        Method mIconUtilsInvalidIdK;
        Method mIconUtilsIsValidIdH;
        Method mIconCtrlGetInstance;
        Method mIconCtrlGetLastItem;
        Method mIconCtrlGetY;
        Method mIconHelperGetInfoX;
        Method mIconHelperForceUpdateN;

        Method mFolderInfoGetOriginFolder;
        Method mFolderInfoGetFolder;
        Method mFolderIsOpen;
        Method mFolderGetInfo;
        Method mFolderGetPagedView;
        Method mFolderClose;
        Method mOriginFolderR6;
        Method mOriginFolderGetTitle;
        Method mOriginFolderGetIndicator;
        Method mOriginFolderGetLiveSwitch;
        Method mOriginFolderGetIcon;
        Method mOriginFolderPagedViewP9;
        Method mOriginFolderIconSetDrawableAlpha;
        Method mOriginFolderIconS3;
        Method mOriginFolderIconZ3;
        Method mOriginFolderAnimG1;
        Method mOriginFolderAnimH1;
        Method mClassicFolderGetTitle;
        Method mFolderListSize;
        Method mFolderListGet;
        Method mItemGetId;
        Method mItemGetPkg;
        Method mItemGetType;
        Method mItemGetIcon;

        Method mBlurSetSceneType;
        Method mBlurShowI;
        Method mBlurHideC;
        Method mBlurSetRadius;

        Method mEnvGetInstance;
        Method mEnvIsDualPageCd;
        Method mEnvGetEd;
        Method mBlurConfigC0;

        Method mRemoteReadCookieA;
        Method mRemoteReadShortcutQ;
        Method mRemoteTargetPick;
        Method mRemoteTargetPair;
        Method mCloneMgrGetJ;
        Method mCloneMgrHasCloneP;
        Method mCloneMgrGetUidK;

        boolean isUsable() {
            return mPrepareLauncherUi != null
                    && mRecoverToNormalState != null
                    && mLauncherGetInstance != null
                    && mLauncherGetWorkspace != null
                    && mFindIconGetInstance != null
                    && mFindIconS != null
                    && mFindIconScanCell != null;
        }

        boolean isFeatureHAF31226D() {
            if (fFeatureHAF31226D == null) {
                return false;
            }
            try {
                return fFeatureHAF31226D.getBoolean(null);
            } catch (Throwable ignored) {
                return false;
            }
        }

        static Anchors resolve(ClassLoader cl) {
            Anchors a = new Anchors();
            try {
                Class<?> gpCls = Hooks.findClassOrNull(CLS_GESTURE_PROCESSOR, cl);
                Class<?> lhCls = Hooks.findClassOrNull(CLS_LAUNCHER_HELPER, cl);
                Class<?> lh3Cls = Hooks.findClassOrNull(CLS_LAUNCHER_HELPER_3, cl);
                Class<?> swipeCls = Hooks.findClassOrNull(CLS_SWIPE_SHARED_STATE, cl);
                Class<?> lmCls = Hooks.findClassOrNull(CLS_LAUNCHER_MAIN, cl);
                Class<?> wsCls = Hooks.findClassOrNull(CLS_WORKSPACE, cl);
                Class<?> pvCls = Hooks.findClassOrNull(CLS_PAGED_VIEW, cl);
                Class<?> ofCls = Hooks.findClassOrNull(CLS_ORIGIN_FOLDER_MAIN, cl);
                Class<?> ofPvCls = Hooks.findClassOrNull(CLS_ORIGIN_FOLDER_PAGED_VIEW, cl);
                Class<?> ofIconCls = Hooks.findClassOrNull(CLS_ORIGIN_FOLDER_ICON, cl);
                Class<?> cfCls = Hooks.findClassOrNull(CLS_FOLDER_MAIN, cl);
                Class<?> fInfoCls = Hooks.findClassOrNull(CLS_FOLDER_INFO, cl);
                Class<?> ikCls = Hooks.findClassOrNull(CLS_ICON_CONTROLLER, cl);
                Class<?> faCls = Hooks.findClassOrNull(CLS_FIND_ICON_HELPER, cl);
                Class<?> iuCls = Hooks.findClassOrNull(CLS_ICON_CTRL_UTILS, cl);
                Class<?> atBCls = Hooks.findClassOrNull(CLS_APP_TRANSITION_B, cl);
                Class<?> atB3Cls = Hooks.findClassOrNull(CLS_APP_TRANSITION_B3, cl);
                Class<?> atICls = Hooks.findClassOrNull(CLS_APP_TRANSITION_I, cl);
                Class<?> atFCls = Hooks.findClassOrNull(CLS_APP_TRANSITION_F, cl);
                Class<?> envCls = Hooks.findClassOrNull(CLS_ENV_MAIN, cl);
                Class<?> t2Cls = Hooks.findClassOrNull(CLS_ORIGIN_FOLDER_ANIM, cl);
                Class<?> l0Cls = Hooks.findClassOrNull(CLS_CLASSIC_FOLDER_ANIM, cl);
                Class<?> xcCls = Hooks.findClassOrNull(CLS_REMOTE_UTILS, cl);
                Class<?> q4Cls = Hooks.findClassOrNull(CLS_CLONE_UTILS, cl);
                Class<?> stateCls = Hooks.findClassOrNull(CLS_LAUNCHER_STATE, cl);
                Class<?> blurCls = Hooks.findClassOrNull(
                        "com.bbk.launcher2.ui.blur.NewVivoDynamicBlurView", cl);
                Class<?> baseCellCls = Hooks.findClassOrNull(
                        "com.bbk.launcher2.launcherCommon.ui.BaseCellLayout", cl);
                Class<?> modeECls = Hooks.findClassOrNull(
                        "com.bbk.launcher2.launcherCommon.mode.e", cl);
                Class<?> q8jCls = Hooks.findClassOrNull("q8.j", cl);
                Class<?> k6bCls = Hooks.findClassOrNull("k6.b", cl);
                Class<?> jaCls = Hooks.findClassOrNull("j.a", cl);
                Class<?> c1eCls = Hooks.findClassOrNull("c1.e", cl);
                Class<?> haCls = Hooks.findClassOrNull("h.a", cl);
                Class<?> islandCls = Hooks.findClassOrNull(CLS_ISLAND_CTRL, cl);
                Class<?> iLauncherIfCls = Hooks.findClassOrNull(
                        "com.android.quickstep.gesture.ILauncherInterface", cl);

                a.clsFolderInfo = fInfoCls;
                a.clsBaseCellLayout = baseCellCls;
                a.clsOriginFolderMain = ofCls;
                a.clsFolderMain = cfCls;

                if (stateCls != null && stateCls.isEnum()) {
                    for (Object c : stateCls.getEnumConstants()) {
                        String n = c.toString();
                        if ("USER_FOLDER".equals(n)) {
                            a.enumUserFolder = c;
                        } else if ("WORKSPACE".equals(n)) {
                            a.enumWorkspace = c;
                        }
                    }
                }
                if (islandCls != null) {
                    Object ns = Hooks.getStaticFieldOrNull(islandCls, "namespace");
                    if (ns instanceof String) {
                        a.islandNamespace = (String) ns;
                    }
                }
                if (haCls != null) {
                    try {
                        a.fFeatureHAF31226D = Hooks.findField(haCls, "d");
                    } catch (Throwable ignored) {
                    }
                }

                // Hook target methods
                a.mPrepareLauncherUi = optMethod(gpCls, "prepareLauncherUI", boolean.class);
                a.mRecoverToNormalState = optMethod(lh3Cls, "recoverToNormalState", boolean.class, boolean.class);
                a.mIconCtrlQ0 = optMethodByCount(ikCls, "q0", 6);
                a.mIconCtrlF = optMethodByCount(ikCls, "F", 2);
                a.mAppTransitionBP = optMethodByCount(atBCls, "p", 9);
                a.mOriginFolderOpenX6 = optMethod(ofCls, "X6", boolean.class);
                a.mOriginFolderAnimOpenN1 = optMethod(t2Cls, "n1", boolean.class);
                a.mClassicFolderOpenP7 = optMethod(cfCls, "p7", boolean.class);
                a.mClassicFolderAnimOpenZ0 = optMethod(l0Cls, "Z0", boolean.class);
                a.mOriginFolderClose = optMethod(ofCls, "close", boolean.class);
                a.mOriginFolderAnimCloseP0 = optMethod(t2Cls, "P0", boolean.class, Runnable.class);
                a.mOriginFolderAnimRemoveX1 = optMethodByCount(t2Cls, "x1", 2);
                a.mSwipeIsGoingToLauncher = optMethod(swipeCls, "isGoingToLauncher");
                a.mAppTransitionB3A0 = optMethod(atB3Cls, "A0");
                a.mAppTransitionB3C0 = optMethod(atB3Cls, "C0");
                a.mAppTransitionB3H0 = optMethod(atB3Cls, "H0", String.class);
                a.mAppTransitionB3Z1 = optMethod(atB3Cls, "z1");
                a.mAppTransitionIF = optMethod(atICls, "f");
                a.mAppTransitionFF = optMethod(atFCls, "f");
                a.mHandleNormalGestureEnd = optMethodByCount(gpCls, "handleNormalGestureEnd", 8);
                a.mOnGestureEndToHome = optMethodByCount(gpCls, "onGestureEndToHome", 7);
                a.mRecoverLauncherUi = optMethod(gpCls, "recoverLauncherUI", boolean.class);
                a.mOnGestureEndToRecents = optMethod(gpCls, "onGestureEndToRecents", RectF.class, boolean.class);
                a.mOnGestureEndToSmallWindow = optMethodByCount(gpCls, "onGestureEndToSmallWindowReal", 9);
                a.mOnGestureEndToSplitScreen = optMethodByCount(gpCls, "onGestureEndToSplitScreen", 7);

                // LauncherMain helpers
                a.mLauncherGetInstance = optMethod(lmCls, "B6");
                a.mLauncherGetWorkspace = optMethod(lmCls, "Z0");
                a.mLauncherGetDragLayer = optMethod(lmCls, "U0");
                a.mLauncherGetBlurView = optMethod(lmCls, "R3");
                a.mLauncherGetCurFolder = optMethod(lmCls, "P");
                a.mLauncherIsUserFolder = optMethod(lmCls, "m3");
                a.mLauncherIsDrawer = optMethod(lmCls, "d3");
                a.mLauncherIsEdit = optMethod(lmCls, "I1");
                a.mLauncherIsMenuSetting = optMethod(lmCls, "X2");
                a.mLauncherOpenStateU0 = optMethodByCount(lmCls, "u0", 6);
                a.mLauncherStateE9 = optMethodByCount(lmCls, "e9", 11);
                a.mLauncherHelperIsInHiboard = optMethod(lhCls, "isInHiboard");
                a.launcherHelperSingleton = Hooks.getStaticFieldOrNull(lhCls, "INSTANCE");
                if (a.launcherHelperSingleton != null) {
                    a.mSingletonGetB = optMethod(a.launcherHelperSingleton.getClass(), "b", Context.class);
                }
                a.mGetAppLaunchInfo = optMethod(iLauncherIfCls, "getAppLaunchInfo");
                a.mGetForceReturnHomeCenter = optMethod(iLauncherIfCls, "getForceReturnHomeCenter");
                a.mAppTransitionFK = optMethod(atFCls, "k");

                // Workspace / PagedView / CellLayout
                a.mWorkspaceGetCurrentScreen = optMethod(wsCls, "getCurrentScreen");
                a.mWorkspaceGetFoldableScreens = optMethod(wsCls, "getFoldableCurrentScreen");
                a.mWorkspaceC8 = optMethod(wsCls, "C8");
                a.mPagedViewGetCurrentPage = optMethod(pvCls, "getCurrentPage");
                a.mPagedViewSetCurrentPage = optMethod(pvCls, "setCurrentPage", int.class);
                a.mPagedViewSetNextPage = optMethod(pvCls, "setNextPage", int.class);
                a.mPagedViewSnapImmediateW9 = optMethod(pvCls, "w9", int.class, boolean.class);
                a.mCellGetContainer = optMethod(baseCellCls, "getShortcutAndWidgetContainer");

                // FindIconHelper / IconController
                a.mFindIconGetInstance = optMethod(faCls, "p");
                a.mFindIconS = optMethod(faCls, "s",
                        String.class, String.class, boolean.class, long.class, String.class);
                a.mFindIconScanCell = optMethodByCount(faCls, "i", 10);
                a.mFindIconMatchShortcutF = optMethodByCount(faCls, "f", 2);
                a.mIconUtilsInvalidIdK = optMethod(iuCls, "k");
                a.mIconUtilsIsValidIdH = optMethod(iuCls, "H", long.class);
                a.mIconCtrlGetInstance = optMethod(ikCls, "z");
                a.mIconCtrlGetLastItem = optMethod(ikCls, "t");
                a.mIconCtrlGetY = optMethod(ikCls, "y");
                a.mIconHelperGetInfoX = optMethod(jaCls, "x");
                a.mIconHelperForceUpdateN = optMethod(c1eCls, "N");

                // Folder / Item helpers
                a.mFolderInfoGetOriginFolder = optMethod(fInfoCls, "getOriginFolder");
                a.mFolderInfoGetFolder = optMethod(fInfoCls, "getFolder");
                a.mFolderIsOpen = optMethod(q8jCls, "isOpen");
                a.mFolderGetInfo = optMethod(q8jCls, "getFolderInfo");
                a.mFolderGetPagedView = optMethod(q8jCls, "getPagedView");
                a.mFolderClose = optMethod(q8jCls, "close", boolean.class);
                a.mOriginFolderR6 = optMethod(ofCls, "R6");
                a.mOriginFolderGetTitle = optMethod(ofCls, "getFolderTitleView");
                a.mOriginFolderGetIndicator = optMethod(ofCls, "getOriginFolderIndicator");
                a.mOriginFolderGetLiveSwitch = optMethod(ofCls, "getSwitchInLiveFolder");
                a.mOriginFolderGetIcon = optMethod(ofCls, "getOriginFolderIcon");
                a.mOriginFolderPagedViewP9 = optMethod(ofPvCls, "P9");
                a.mOriginFolderIconSetDrawableAlpha = optMethod(ofIconCls, "setItemIconDrawableAlpha", int.class);
                a.mOriginFolderIconS3 = optMethod(ofIconCls, "s3", boolean.class);
                a.mOriginFolderIconZ3 = optMethod(ofIconCls, "z3", boolean.class);
                a.mOriginFolderAnimG1 = optMethod(t2Cls, "G1", boolean.class);
                a.mOriginFolderAnimH1 = optMethodByCount(t2Cls, "H1", 3);
                a.mClassicFolderGetTitle = optMethod(cfCls, "getTitleTextView");
                a.mFolderListSize = optMethod(k6bCls, "q");
                a.mFolderListGet = optMethod(k6bCls, "i", int.class);
                a.mItemGetId = optMethod(modeECls, "getId");
                a.mItemGetPkg = optMethod(modeECls, "getPackageName");
                a.mItemGetType = optMethod(modeECls, "getItemType");
                a.mItemGetIcon = optMethod(modeECls, "getItemIcon");

                // Dynamic blur
                a.mBlurSetSceneType = optMethod(blurCls, "setBlurSceneType", int.class);
                a.mBlurShowI = optMethod(blurCls, "i", boolean.class);
                a.mBlurHideC = optMethod(blurCls, "c", boolean.class, Runnable.class);
                a.mBlurSetRadius = optMethod(blurCls, "setVivoBlurRadius", float.class);

                // Environment / dual page / dynamic blur config
                a.mEnvGetInstance = optMethod(envCls, "f5");
                a.mEnvIsDualPageCd = optMethod(envCls, "Cd");
                a.mEnvGetEd = optMethod(envCls, "ed");
                if (a.mEnvGetEd != null) {
                    a.mBlurConfigC0 = optMethod(a.mEnvGetEd.getReturnType(), "C0");
                }

                // Remote target & clone helpers
                Class<?> remoteTargetCls = Hooks.findClassOrNull(
                        "com.android.systemui.shared.system.RemoteAnimationTargetCompat", cl);
                if (remoteTargetCls != null) {
                    Class<?> remoteTargetArrCls = java.lang.reflect.Array.newInstance(remoteTargetCls, 0).getClass();
                    a.mRemoteReadCookieA = optMethod(xcCls, "A", remoteTargetCls);
                    a.mRemoteReadShortcutQ = optMethod(xcCls, "q", remoteTargetCls);
                    a.mRemoteTargetPick = optMethod(xcCls, "k", remoteTargetArrCls);
                    if (modeECls != null) {
                        a.mRemoteTargetPair = optMethod(xcCls, "l", remoteTargetCls, modeECls);
                    }
                } else {
                    a.mRemoteReadCookieA = optMethodByCount(xcCls, "A", 1);
                    a.mRemoteReadShortcutQ = optMethodByCount(xcCls, "q", 1);
                    a.mRemoteTargetPick = optMethodByCount(xcCls, "k", 1);
                    a.mRemoteTargetPair = optMethodByCount(xcCls, "l", 2);
                }
                a.mCloneMgrGetJ = optMethod(q4Cls, "J");
                a.mCloneMgrHasCloneP = optMethod(q4Cls, "p", Context.class);
                a.mCloneMgrGetUidK = optMethod(q4Cls, "k", Context.class);

                return a;
            } catch (Throwable t) {
                Logx.w("HomeReturn: Anchors.resolve failed", t);
                return null;
            }
        }

        private static Method optMethod(Class<?> clazz, String name, Class<?>... types) {
            if (clazz == null) {
                return null;
            }
            // 先查 getMethod 以完整覆盖接口继承链（如 q8.j#isOpen、mode.e#getId/getPackageName/getItemIcon）
            try {
                Method pub = clazz.getMethod(name, types);
                pub.setAccessible(true);
                return pub;
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {
            }
            try {
                return Hooks.findMethod(clazz, name, types);
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static Method optMethodByCount(Class<?> clazz, String name, int count) {
            if (clazz == null) {
                return null;
            }
            Class<?> c = clazz;
            while (c != null) {
                try {
                    return Hooks.findMethodByParamCount(c, name, count);
                } catch (NoSuchMethodError e) {
                    c = c.getSuperclass();
                } catch (Throwable ignored) {
                    return null;
                }
            }
            return null;
        }
    }
}
