package dev.ganvivo.vivoworkbench;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Matrix;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedModule;

/**
 * 折叠屏内屏底栏「扇形最近任务」（com.vivo.FanWindow / QuickstepPlugin）增强：
 *
 * 1. 过滤已死/非运行中僵尸任务（Hook FanTaskAdapter.g(List)）：
 *    结合 ActivityManager.getRunningAppProcesses()（匹配活动进程名 mTopActivityProcessName / 包名与 userId）
 *    与 getRunningTasks()（排除 numActivities==0 已关闭任务），冻结进程仍存活故正常保留，已死进程直接过滤；
 * 2. 左右双向横向滑动删除 + 丝滑半圆弧补位动画（Hook FanCardTouchHelper + FanTasksView.dispatchTouchEvent）：
 *    - 逆矩阵命中旋转卡片（含左侧标题气泡），不冲突原厂纵向弧形滚动与长按拖小窗；
 *    - 沿卡片自身半圆法向轴跟手拖拽 + 轻度纸牌倾角、缩放与标签渐隐 + 越阈震动反馈；
 *    - 松手未达阈弹簧回弹；达阈（距离或速度）后平滑飞出，同时异步调官方 KillAppManagerHelper.removeTask
 *      真删任务并失效 RecentsModel 缓存；
 *    - 删除后临时屏蔽 ItemAnimator + notifyItemRemoved（零缩略图闪烁重载），配合 OnPreDrawListener
 *      在绘制前无缝接管全部剩余卡片，沿半圆弧同步滑入新位。
 */
final class FanRecentsHooks {

    private static final String CLS_FAN_TASKS_VIEW = "com.vivo.FanWindow.FanTasksView";
    private static final String CLS_FAN_ADAPTER = "com.vivo.FanWindow.FanTaskAdapter";
    private static final String CLS_FAN_ITEM_VIEW = "com.vivo.FanWindow.FanTaskItemView";
    private static final String CLS_FAN_TOUCH_HELPER = "com.vivo.FanWindow.FanCardTouchHelper";
    private static final String CLS_FAN_OVERLAY_MGR = "x4.u";
    private static final String CLS_KILL_APP_HELPER = "com.vivo.recents.recents.utils.KillAppManagerHelper";
    private static final String CLS_RECENTS_MODEL = "com.vivo.recents.recents.model.RecentsModel";
    private static final String CLS_AM_WRAPPER = "com.vivo.recents.system.ActivityManagerWrapper";
    private static final String CLS_RECENTS_PLUGIN_IMPL = "com.vivo.recents.shared.RecentsPluginImpl";
    private static final String CLS_LAUNCH_ANIM_CTRL = "com.android.quickstep.recents.views.RecentsAppLaunchAnimController";

    /**
     * 桌面侧 RecentsAppLaunchAnimController.onAppLaunch 同步作用域深度（仅 mIsFromFan==true 时 > 0）。
     * 用于在「内屏堆叠最近任务（layout_mode_inner=128）」下，避免原厂把扇形卡片点击启动误判成堆叠态
     * （z14=true 导致 applyTransform 被跳过至 f10>0.9，卡片 0.3 淡出后至 0.9 断层闪烁）。
     */
    private static final ThreadLocal<Integer> FAN_APP_LAUNCH_DEPTH = new ThreadLocal<Integer>();

    private static final WeakHashMap<Object, SwipeState> HELPER_STATES =
            new WeakHashMap<Object, SwipeState>();
    private static final WeakHashMap<Object, SwipeState> FAN_VIEW_STATES =
            new WeakHashMap<Object, SwipeState>();

    private static final PathInterpolator FLY_OUT_INTERP = new PathInterpolator(0.18f, 0.0f, 0.2f, 1.0f);
    private static final PathInterpolator REFLOW_INTERP = new PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f);

    private FanRecentsHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        Class<?> fanViewCls = Hooks.findClassOrNull(CLS_FAN_TASKS_VIEW, cl);
        Class<?> adapterCls = Hooks.findClassOrNull(CLS_FAN_ADAPTER, cl);
        Class<?> touchCls = Hooks.findClassOrNull(CLS_FAN_TOUCH_HELPER, cl);
        if (fanViewCls == null || adapterCls == null || touchCls == null) {
            Logx.d("FanRecents: FanWindow classes not found in this ClassLoader, skip");
            return 0;
        }

        int installed = 0;

        // 1. 过滤已死/非运行中任务（FanTaskAdapter.g(List)）
        try {
            Method addTasks = Hooks.findMethod(adapterCls, "g", List.class);
            Hooks.hook(module, addTasks, chain -> {
                Object adapter = chain.getThisObject();
                Object listObj = chain.getArgs().isEmpty() ? null : chain.getArg(0);
                if (listObj instanceof List<?>) {
                    filterDeadTasksInPlace(adapter, (List<?>) listObj, cl);
                }
                return chain.proceed();
            });
            installed++;
            Logx.d("FanRecents: hooked FanTaskAdapter.g(List) for dead-task filter");
        } catch (Throwable t) {
            Logx.w("FanRecents: hook FanTaskAdapter.g failed", t);
        }

        // 2. 防止右缘卡片横向滑删触发 FanTasksView.dispatchTouchEvent 的边缘横滑收起（U）
        try {
            Method dispatchTouch = Hooks.findMethod(fanViewCls, "dispatchTouchEvent", MotionEvent.class);
            Hooks.hook(module, dispatchTouch, chain -> {
                Object fanView = chain.getThisObject();
                SwipeState state = FAN_VIEW_STATES.get(fanView);
                if (state != null && (state.swiping || state.busy)) {
                    try {
                        Hooks.setField(fanView, "U", Boolean.FALSE);
                        Hooks.setField(fanView, "Q", Boolean.TRUE);
                        Hooks.setField(fanView, "R", Boolean.FALSE);
                    } catch (Throwable ignored) {
                    }
                }
                return chain.proceed();
            });
            installed++;
            Logx.d("FanRecents: hooked FanTasksView.dispatchTouchEvent");
        } catch (Throwable t) {
            Logx.w("FanRecents: hook FanTasksView.dispatchTouchEvent failed", t);
        }

        // 3. FanCardTouchHelper.onInterceptTouchEvent(RecyclerView, MotionEvent)
        try {
            Method onIntercept = Hooks.findMethodByParamCount(touchCls, "onInterceptTouchEvent", 2);
            Hooks.hook(module, onIntercept, chain -> {
                Object helper = chain.getThisObject();
                Object rvObj = chain.getArg(0);
                Object evObj = chain.getArg(1);
                if (!(rvObj instanceof ViewGroup) || !(evObj instanceof MotionEvent)) {
                    return chain.proceed();
                }
                Boolean handled = handleIntercept(helper, (ViewGroup) rvObj, (MotionEvent) evObj, cl);
                if (handled != null) {
                    return handled;
                }
                return chain.proceed();
            });
            installed++;
            Logx.d("FanRecents: hooked FanCardTouchHelper.onInterceptTouchEvent");
        } catch (Throwable t) {
            Logx.w("FanRecents: hook FanCardTouchHelper.onInterceptTouchEvent failed", t);
        }

        // 4. FanCardTouchHelper.onTouchEvent(RecyclerView, MotionEvent)
        try {
            Method onTouch = Hooks.findMethodByParamCount(touchCls, "onTouchEvent", 2);
            Hooks.hook(module, onTouch, chain -> {
                Object helper = chain.getThisObject();
                Object rvObj = chain.getArg(0);
                Object evObj = chain.getArg(1);
                if (rvObj instanceof ViewGroup && evObj instanceof MotionEvent) {
                    if (handleTouch(helper, (ViewGroup) rvObj, (MotionEvent) evObj, cl)) {
                        return null;
                    }
                }
                return chain.proceed();
            });
            installed++;
            Logx.d("FanRecents: hooked FanCardTouchHelper.onTouchEvent");
        } catch (Throwable t) {
            Logx.w("FanRecents: hook FanCardTouchHelper.onTouchEvent failed", t);
        }

        // 5. 修复内屏堆叠最近任务（128）下扇形卡片点击启动闪烁：
        //    仅在 mIsFromFan==true 的 RecentsAppLaunchAnimController.onAppLaunch 同步作用域内，
        //    让 isPageLayout() 返回 true，使原厂按非堆叠态在 f10>0.2 正常接管小窗放大过渡动画。
        try {
            Class<?> pluginImplCls = Hooks.findClassOrNull(CLS_RECENTS_PLUGIN_IMPL, cl);
            if (pluginImplCls != null) {
                Method isPageLayout = Hooks.findMethod(pluginImplCls, "isPageLayout");
                Hooks.hook(module, isPageLayout, chain -> {
                    Integer depth = FAN_APP_LAUNCH_DEPTH.get();
                    if (depth == null || depth.intValue() <= 0) {
                        return chain.proceed();
                    }
                    Object res = chain.proceed();
                    if (Boolean.FALSE.equals(res)) {
                        Logx.iLimited("fan.launch.anim.fix", 12,
                                "FanRecents: isPageLayout -> true during fan app launch (fix stack-mode flicker)");
                        return Boolean.TRUE;
                    }
                    return res;
                });
                installed++;
                Logx.d("FanRecents: hooked RecentsPluginImpl.isPageLayout for fan launch anim");
            }
        } catch (Throwable t) {
            Logx.w("FanRecents: hook RecentsPluginImpl.isPageLayout failed", t);
        }

        Logx.i("FanRecents hooks installed count=" + installed);
        return installed;
    }

    /**
     * 桌面侧（com.bbk.launcher2 自身 ClassLoader）配套 Hook：
     * 仅标记 RecentsAppLaunchAnimController.onAppLaunch 中 mIsFromFan==true 的同步调用栈，
     * 配合插件侧 RecentsPluginImpl.isPageLayout() 修复内屏堆叠态（128）下扇形点击启动闪烁。
     */
    static int installLauncherSide(XposedModule module, ClassLoader cl) {
        Class<?> ctrlCls = Hooks.findClassOrNull(CLS_LAUNCH_ANIM_CTRL, cl);
        if (ctrlCls == null) {
            Logx.d("FanRecents: RecentsAppLaunchAnimController not found in this ClassLoader, skip");
            return 0;
        }
        try {
            Method onAppLaunch = Hooks.findMethodByParamCount(ctrlCls, "onAppLaunch", 6);
            Hooks.hook(module, onAppLaunch, chain -> {
                if (!Hooks.getBoolField(chain.getThisObject(), "mIsFromFan", false)) {
                    return chain.proceed();
                }
                Integer prev = FAN_APP_LAUNCH_DEPTH.get();
                int next = (prev == null ? 0 : prev.intValue()) + 1;
                FAN_APP_LAUNCH_DEPTH.set(Integer.valueOf(next));
                try {
                    return chain.proceed();
                } finally {
                    if (next <= 1) {
                        FAN_APP_LAUNCH_DEPTH.remove();
                    } else {
                        FAN_APP_LAUNCH_DEPTH.set(Integer.valueOf(next - 1));
                    }
                }
            });
            Logx.i("FanRecents launcher-side launch anim hook installed count=1");
            return 1;
        } catch (Throwable t) {
            Logx.w("FanRecents: hook RecentsAppLaunchAnimController.onAppLaunch failed", t);
            return 0;
        }
    }

    // ==================== 1. 死进程 / 已关闭任务过滤 ====================

    private static void filterDeadTasksInPlace(Object adapter, List<?> tasks, ClassLoader cl) {
        if (tasks == null || tasks.isEmpty()) {
            return;
        }
        Context ctx = findAdapterContext(adapter);
        if (ctx == null) {
            ctx = OuterScreenGuard.currentApplication();
        }
        if (ctx == null) {
            return;
        }
        LiveSnapshot live = captureLiveSnapshot(ctx);
        if (!live.usable) {
            return;
        }

        int before = tasks.size();
        ArrayList<String> removedNames = new ArrayList<String>();
        Iterator<?> it = tasks.iterator();
        while (it.hasNext()) {
            Object task = it.next();
            if (!isTaskAlive(task, live)) {
                String pkg = extractTaskPkg(task);
                if (removedNames.size() < 8) {
                    removedNames.add(pkg != null ? pkg : "?");
                }
                it.remove();
            }
        }
        int after = tasks.size();
        if (before != after) {
            Logx.i("FanRecents: filtered dead tasks " + before + " -> " + after
                    + " removed=" + removedNames);
        }
        if (before > 0 && after == 0) {
            // 全部是已死任务时避免空扇形残留在屏幕，自动优雅收起并短提示
            final Context toastCtx = ctx;
            final ClassLoader pluginCl = cl;
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Class<?> mgrCls = Hooks.findClassOrNull(CLS_FAN_OVERLAY_MGR, pluginCl);
                        if (mgrCls != null) {
                            Object mgr = Hooks.callStatic(mgrCls, "g", new Class<?>[]{Context.class}, toastCtx);
                            if (mgr != null) {
                                Hooks.call(mgr, "l", new Class<?>[0]);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        Context appCtx = toastCtx.getApplicationContext() != null
                                ? toastCtx.getApplicationContext() : toastCtx;
                        Toast.makeText(appCtx, "暂无运行中的后台应用", Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
    }

    private static final class LiveSnapshot {
        final Set<String> liveUserProcs = new HashSet<String>();
        final Set<String> liveUserPkgs = new HashSet<String>();
        final Set<Integer> seenUsers = new HashSet<Integer>();
        final Set<Integer> activeTaskIds = new HashSet<Integer>();
        boolean hasActiveTaskIds;
        boolean usable;
    }

    @SuppressWarnings("deprecation")
    private static LiveSnapshot captureLiveSnapshot(Context ctx) {
        LiveSnapshot snap = new LiveSnapshot();
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                return snap;
            }
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs != null && !procs.isEmpty()) {
                for (int i = 0; i < procs.size(); i++) {
                    ActivityManager.RunningAppProcessInfo p = procs.get(i);
                    if (p == null || p.pid <= 0) {
                        continue;
                    }
                    int userId = p.uid / 100000;
                    snap.seenUsers.add(Integer.valueOf(userId));
                    if (p.processName != null && !p.processName.isEmpty()) {
                        snap.liveUserProcs.add(userId + ":" + p.processName);
                    }
                    if (p.pkgList != null) {
                        for (int j = 0; j < p.pkgList.length; j++) {
                            String pkg = p.pkgList[j];
                            if (pkg != null && !pkg.isEmpty()) {
                                snap.liveUserPkgs.add(userId + ":" + pkg);
                            }
                        }
                    }
                }
                snap.usable = !snap.liveUserProcs.isEmpty() || !snap.liveUserPkgs.isEmpty();
            }
            List<ActivityManager.RunningTaskInfo> rTasks = am.getRunningTasks(120);
            if (rTasks != null && !rTasks.isEmpty()) {
                snap.hasActiveTaskIds = true;
                for (int i = 0; i < rTasks.size(); i++) {
                    ActivityManager.RunningTaskInfo rti = rTasks.get(i);
                    if (rti == null) {
                        continue;
                    }
                    // numActivities == 0 表示任务已关闭（sz=0），不属于活跃任务
                    if (rti.numActivities > 0) {
                        snap.activeTaskIds.add(Integer.valueOf(rti.taskId));
                    }
                }
            }
        } catch (Throwable t) {
            Logx.w("FanRecents: captureLiveSnapshot failed", t);
        }
        return snap;
    }

    private static boolean isTaskAlive(Object task, LiveSnapshot live) {
        if (task == null) {
            return false;
        }
        Object key = Hooks.getFieldOrNull(task, "key");
        if (key == null) {
            return true;
        }
        // 组合任务（双分屏 / 原子工作台 / 3~4 分屏）：任一子任务存活即保留
        for (String childField : new String[]{"pairTasks", "tasks", "vivoAdvancedMultiTasks"}) {
            Object sub = Hooks.getFieldOrNull(key, childField);
            if (sub instanceof List<?> && !((List<?>) sub).isEmpty()) {
                List<?> children = (List<?>) sub;
                for (int i = 0; i < children.size(); i++) {
                    if (isSingleTaskAlive(children.get(i), live)) {
                        return true;
                    }
                }
                return false;
            }
        }
        return isSingleTaskAlive(task, live);
    }

    private static boolean isSingleTaskAlive(Object task, LiveSnapshot live) {
        if (task == null) {
            return false;
        }
        Object key = Hooks.getFieldOrNull(task, "key");
        if (key == null) {
            return true;
        }
        int taskId = Hooks.getIntField(key, "id", -1);
        int userId = Hooks.getIntField(key, "userId", 0);

        // 1. 先查任务栈是否已彻底关闭（sz=0）
        if (live.hasActiveTaskIds && taskId > 0 && !live.activeTaskIds.contains(Integer.valueOf(taskId))) {
            return false;
        }

        // 若该 userId（例如分身 999）未出现在 getRunningAppProcesses 中，仅按活跃任务栈兜底，避免误伤分身
        if (userId != 0 && !live.seenUsers.contains(Integer.valueOf(userId))) {
            return !live.hasActiveTaskIds || taskId <= 0 || live.activeTaskIds.contains(Integer.valueOf(taskId));
        }

        // 2. 优先按顶层 Activity 进程名判断（排除仅剩 widget/push 后台服务但主界面进程已死的僵尸任务）
        Object topProcObj = Hooks.getFieldOrNull(task, "mTopActivityProcessName");
        if (topProcObj instanceof String) {
            String procName = (String) topProcObj;
            if (!procName.isEmpty()) {
                return live.liveUserProcs.contains(userId + ":" + procName);
            }
        }

        // 3. 兜底按包名判断
        String pkg = extractTaskPkg(task);
        if (pkg == null || pkg.isEmpty()) {
            return true;
        }
        return live.liveUserPkgs.contains(userId + ":" + pkg);
    }

    private static String extractTaskPkg(Object task) {
        if (task == null) {
            return null;
        }
        Object key = Hooks.getFieldOrNull(task, "key");
        if (key != null) {
            try {
                Object pkg = Hooks.call(key, "getPackageName", new Class<?>[0]);
                if (pkg instanceof String && !((String) pkg).isEmpty()) {
                    return (String) pkg;
                }
            } catch (Throwable ignored) {
            }
        }
        Object top = Hooks.getFieldOrNull(task, "topActivity");
        if (top instanceof ComponentName) {
            return ((ComponentName) top).getPackageName();
        }
        return null;
    }

    // ==================== 2. 双向横向滑删 + 半圆弧平滑重排 ====================

    private static final class CardPose {
        final float tx;
        final float ty;
        final float rot;
        final float scaleX;
        final float scaleY;
        final float snapAlpha;
        final float labelAlpha;
        final float elevation;

        CardPose(float tx, float ty, float rot, float scaleX, float scaleY,
                 float snapAlpha, float labelAlpha, float elevation) {
            this.tx = tx;
            this.ty = ty;
            this.rot = rot;
            this.scaleX = scaleX;
            this.scaleY = scaleY;
            this.snapAlpha = snapAlpha;
            this.labelAlpha = labelAlpha;
            this.elevation = elevation;
        }
    }

    private static final class SwipeState {
        View targetView;
        View labelView;
        Object targetTask;
        Object fanTasksView;
        Object layoutManager;
        float downRawX;
        float downRawY;
        float baseTx;
        float baseTy;
        float baseRot;
        float baseScaleX;
        float baseScaleY;
        float baseLabelAlpha;
        float baseElevation;
        float cardWidth;
        float lastRawDx;
        boolean swiping;
        boolean thresholdCrossed;
        boolean busy;
        VelocityTracker velocityTracker;
        ValueAnimator activeAnim;
        ValueAnimator reflowAnim;

        void recycleVelocity() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }

        void clearDrag() {
            recycleVelocity();
            swiping = false;
            thresholdCrossed = false;
            targetView = null;
            labelView = null;
            targetTask = null;
            lastRawDx = 0f;
        }
    }

    private static SwipeState getOrCreateState(Object helper, ViewGroup rv) {
        SwipeState state = HELPER_STATES.get(helper);
        if (state == null) {
            state = new SwipeState();
            HELPER_STATES.put(helper, state);
        }
        if (state.fanTasksView == null) {
            state.fanTasksView = findAncestorFanTasksView(rv);
        }
        if (state.fanTasksView != null) {
            FAN_VIEW_STATES.put(state.fanTasksView, state);
        }
        if (state.layoutManager == null) {
            state.layoutManager = findLayoutManager(helper, rv);
        }
        return state;
    }

    private static Boolean handleIntercept(Object helper, ViewGroup rv, MotionEvent ev, ClassLoader cl) {
        SwipeState state = getOrCreateState(helper, rv);
        int action = ev.getActionMasked();

        // 若正在飞出动画中，避免冲突直接吞掉新触摸；若在重排动画中按下，立即落地到目标位让用户无缝继续滑
        if (state.busy) {
            return Boolean.TRUE;
        }
        if (isLayoutExpandCollapseAnimating(state.layoutManager)) {
            state.clearDrag();
            return null;
        }

        if (action == MotionEvent.ACTION_DOWN) {
            if (state.reflowAnim != null && state.reflowAnim.isRunning()) {
                state.reflowAnim.end();
            }
            if (state.activeAnim != null && state.activeAnim.isRunning()) {
                state.activeAnim.cancel();
                state.activeAnim = null;
            }
            state.clearDrag();

            View hit = findHitFanItem(rv, ev.getX(), ev.getY(), cl);
            if (hit != null) {
                Object task = Hooks.getFieldOrNull(hit, "B");
                if (task != null) {
                    state.targetView = hit;
                    state.targetTask = task;
                    state.labelView = findLabelView(hit);
                    state.downRawX = ev.getRawX();
                    state.downRawY = ev.getRawY();
                    state.baseTx = hit.getTranslationX();
                    state.baseTy = hit.getTranslationY();
                    state.baseRot = hit.getRotation();
                    state.baseScaleX = hit.getScaleX();
                    state.baseScaleY = hit.getScaleY();
                    state.baseElevation = hit.getElevation();
                    state.baseLabelAlpha = state.labelView != null ? state.labelView.getAlpha() : 1.0f;
                    state.cardWidth = hit.getWidth() > 0 ? hit.getWidth() : dp(rv.getContext(), 110f);
                }
            }
            // DOWN 仍交原厂初始化纵向滚动/点击状态
            return null;
        }

        if (action == MotionEvent.ACTION_MOVE) {
            if (state.swiping) {
                return Boolean.TRUE;
            }
            // 原厂已经锁定纵向滚动，则不再介入（FanCardTouchHelper 真实 DEX 字段名为 f）
            if (Hooks.getBoolField(helper, "f", false)) {
                state.clearDrag();
                return null;
            }
            if (state.targetView == null) {
                return null;
            }
            float rawDx = ev.getRawX() - state.downRawX;
            float rawDy = ev.getRawY() - state.downRawY;
            int slop = ViewConfiguration.get(rv.getContext()).getScaledTouchSlop();
            if (Math.abs(rawDx) > slop && Math.abs(rawDx) > Math.abs(rawDy) * 1.15f) {
                // 锁定双向横向滑删！
                state.swiping = true;
                state.thresholdCrossed = false;
                state.velocityTracker = VelocityTracker.obtain();
                addRawMovement(state.velocityTracker, ev);

                // 屏蔽 FanTasksView 边缘横滑收起与点击收起
                if (state.fanTasksView != null) {
                    try {
                        Hooks.setField(state.fanTasksView, "U", Boolean.FALSE);
                        Hooks.setField(state.fanTasksView, "Q", Boolean.TRUE);
                        Hooks.setField(state.fanTasksView, "R", Boolean.FALSE);
                    } catch (Throwable ignored) {
                    }
                }
                // 停止原厂可能残留的滚动惯性与速度追踪
                try {
                    Hooks.call(helper, "b", new Class<?>[0]);
                    Hooks.call(helper, "e", new Class<?>[0]);
                } catch (Throwable ignored) {
                }

                // 抬高拖拽卡片层级，确保在相邻半圆卡片之上滑动
                state.targetView.setElevation(state.baseElevation + dp(rv.getContext(), 12f));
                applyDragTransform(rv.getContext(), state, rawDx);
                // 返回 true，RecyclerView 自动向子项派发 ACTION_CANCEL（终止点击与长按定时）
                return Boolean.TRUE;
            }
            return null;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (!state.swiping) {
                state.clearDrag();
            }
        }
        return null;
    }

    private static boolean handleTouch(Object helper, ViewGroup rv, MotionEvent ev, ClassLoader cl) {
        SwipeState state = HELPER_STATES.get(helper);
        if (state == null || (!state.swiping && !state.busy)) {
            return false;
        }
        if (state.busy) {
            return true;
        }
        if (state.targetView == null) {
            state.clearDrag();
            return true;
        }

        if (state.velocityTracker != null) {
            addRawMovement(state.velocityTracker, ev);
        }
        int action = ev.getActionMasked();
        float rawDx = ev.getRawX() - state.downRawX;

        if (action == MotionEvent.ACTION_MOVE) {
            applyDragTransform(rv.getContext(), state, rawDx);
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            float vx = 0f;
            if (state.velocityTracker != null) {
                state.velocityTracker.computeCurrentVelocity(1000, dp(rv.getContext(), 3200f));
                vx = state.velocityTracker.getXVelocity();
            }
            Context ctx = rv.getContext();
            float dismissDist = computeDismissDistance(ctx, state.cardWidth);
            boolean fastFlick = Math.abs(vx) >= dp(ctx, 750f)
                    && Math.abs(rawDx) >= dp(ctx, 22f)
                    && ((vx > 0f) == (rawDx > 0f));
            boolean shouldDismiss = (action == MotionEvent.ACTION_UP)
                    && (Math.abs(rawDx) >= dismissDist || fastFlick);

            // 确保 FanTasksView 标志复位，不误触发外部点击收起
            if (state.fanTasksView != null) {
                try {
                    Hooks.setField(state.fanTasksView, "U", Boolean.FALSE);
                    Hooks.setField(state.fanTasksView, "Q", Boolean.FALSE);
                    Hooks.setField(state.fanTasksView, "S", Boolean.FALSE);
                    Hooks.setField(state.fanTasksView, "R", Boolean.FALSE);
                } catch (Throwable ignored) {
                }
            }

            if (shouldDismiss) {
                float dir = rawDx != 0f ? (rawDx > 0f ? 1f : -1f) : (vx >= 0f ? 1f : -1f);
                startFlyOutAndDismiss(rv, state, rawDx, vx, dir, cl);
            } else {
                startSnapBack(state);
            }
            return true;
        }
        return true;
    }

    /** 沿半圆卡片自身法向轴跟手拖拽 + 自然纸牌倾角与标签渐隐。 */
    private static void applyDragTransform(Context ctx, SwipeState state, float rawDx) {
        View view = state.targetView;
        if (view == null) {
            return;
        }
        state.lastRawDx = rawDx;
        double rad = Math.toRadians(state.baseRot);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);

        float dismissDist = computeDismissDistance(ctx, state.cardWidth);
        float progress = Math.min(1.0f, Math.abs(rawDx) / dismissDist);

        // 越过删除阈值时给一次轻触觉反馈，拉回则重置
        boolean nowCrossed = Math.abs(rawDx) >= dismissDist;
        if (nowCrossed && !state.thresholdCrossed) {
            state.thresholdCrossed = true;
            try {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            } catch (Throwable ignored) {
            }
        } else if (!nowCrossed && state.thresholdCrossed) {
            state.thresholdCrossed = false;
        }

        float norm = clamp(rawDx / Math.max(state.cardWidth, 1f), -1.6f, 1.6f);
        float extraRot = norm * 8.5f;
        float scaleMul = 1.0f - 0.07f * progress;

        view.setTranslationX(state.baseTx + rawDx * cos);
        view.setTranslationY(state.baseTy + rawDx * sin);
        view.setRotation(state.baseRot + extraRot);
        view.setScaleX(state.baseScaleX * scaleMul);
        view.setScaleY(state.baseScaleY * scaleMul);
        view.setAlpha(1.0f - 0.55f * progress);

        if (state.labelView != null) {
            float labelFade = Math.max(0f, 1.0f - 1.55f * progress);
            state.labelView.setAlpha(state.baseLabelAlpha * labelFade);
        }
    }

    /** 未达删除阈值：轻弹性顺滑回弹到原半圆位置。 */
    private static void startSnapBack(final SwipeState state) {
        final View view = state.targetView;
        final View label = state.labelView;
        if (view == null) {
            state.clearDrag();
            return;
        }
        final float startTx = view.getTranslationX();
        final float startTy = view.getTranslationY();
        final float startRot = view.getRotation();
        final float startSx = view.getScaleX();
        final float startSy = view.getScaleY();
        final float startAlpha = view.getAlpha();
        final float startLabelAlpha = label != null ? label.getAlpha() : 1f;

        final float endTx = state.baseTx;
        final float endTy = state.baseTy;
        final float endRot = state.baseRot;
        final float endSx = state.baseScaleX;
        final float endSy = state.baseScaleY;
        final float endLabelAlpha = state.baseLabelAlpha;
        final float endElev = state.baseElevation;

        state.swiping = false;
        state.recycleVelocity();

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(220L);
        anim.setInterpolator(new OvershootInterpolator(0.85f));
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                if (isLayoutExpandCollapseAnimating(state.layoutManager)) {
                    a.cancel();
                    return;
                }
                float f = ((Float) a.getAnimatedValue()).floatValue();
                view.setTranslationX(lerp(startTx, endTx, f));
                view.setTranslationY(lerp(startTy, endTy, f));
                view.setRotation(lerp(startRot, endRot, f));
                view.setScaleX(lerp(startSx, endSx, f));
                view.setScaleY(lerp(startSy, endSy, f));
                view.setAlpha(clamp(lerp(startAlpha, 1.0f, f), 0f, 1f));
                if (label != null) {
                    label.setAlpha(clamp(lerp(startLabelAlpha, endLabelAlpha, f), 0f, 1f));
                }
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                view.setElevation(endElev);
                if (state.activeAnim == animation) {
                    state.activeAnim = null;
                }
                state.clearDrag();
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                view.setElevation(endElev);
                if (state.activeAnim == animation) {
                    state.activeAnim = null;
                }
                state.clearDrag();
            }
        });
        state.activeAnim = anim;
        anim.start();
    }

    /** 达到删除阈值：卡片沿半圆法向顺滑飞出 → 异步真删任务 → 剩余卡片沿半圆弧无缝补位。 */
    private static void startFlyOutAndDismiss(
            final ViewGroup rv,
            final SwipeState state,
            float curRawDx,
            float vx,
            final float dir,
            final ClassLoader cl) {
        final View view = state.targetView;
        final View label = state.labelView;
        final Object task = state.targetTask;
        final Object fanView = state.fanTasksView;
        if (view == null || task == null) {
            state.clearDrag();
            return;
        }

        if (!state.thresholdCrossed) {
            try {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            } catch (Throwable ignored) {
            }
        }

        state.swiping = false;
        state.busy = true;
        state.recycleVelocity();

        // 立即后台发起系统级删除（杀进程 + 移出最近任务 + 失效缓存），不等动画结束
        final Context ctx = rv.getContext();
        removeTaskFromSystem(ctx, fanView, task, cl);

        double rad = Math.toRadians(state.baseRot);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        // 左滑（向屏幕内）紧凑飞出溶解，避免横穿半个屏幕；右滑（向屏幕右缘）顺势滑出屏外
        float baseFly = dir < 0f
                ? Math.max(state.cardWidth * 1.35f, dp(ctx, 165f))
                : Math.max(state.cardWidth * 1.65f, dp(ctx, 200f));
        float flyDist = Math.max(baseFly, Math.abs(curRawDx) + dp(ctx, 48f)) * dir;

        final float startTx = view.getTranslationX();
        final float startTy = view.getTranslationY();
        final float endTx = state.baseTx + flyDist * cos;
        final float endTy = state.baseTy + flyDist * sin;
        final float startRot = view.getRotation();
        final float endRot = state.baseRot + dir * 13f;
        final float startSx = view.getScaleX();
        final float startSy = view.getScaleY();
        final float endSx = state.baseScaleX * 0.82f;
        final float endSy = state.baseScaleY * 0.82f;
        final float startAlpha = view.getAlpha();
        final float startLabelAlpha = label != null ? label.getAlpha() : 0f;
        final float restoreElev = state.baseElevation;
        final float baseTx = state.baseTx;
        final float baseTy = state.baseTy;
        final float baseRot = state.baseRot;
        final float baseSx = state.baseScaleX;
        final float baseSy = state.baseScaleY;
        final float baseLabelAlpha = state.baseLabelAlpha;

        // 按出手速度微调飞出时长（110ms ~ 175ms），手感跟手利落
        float remaining = Math.max(0f, Math.abs(flyDist - curRawDx));
        long dur = 150L;
        if (Math.abs(vx) > dp(ctx, 600f)) {
            long est = (long) ((remaining / Math.abs(vx)) * 1000f * 1.1f);
            dur = Math.max(110L, Math.min(175L, est));
        }

        ValueAnimator flyAnim = ValueAnimator.ofFloat(0f, 1f);
        flyAnim.setDuration(dur);
        flyAnim.setInterpolator(FLY_OUT_INTERP);
        flyAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                float f = ((Float) a.getAnimatedValue()).floatValue();
                view.setTranslationX(lerp(startTx, endTx, f));
                view.setTranslationY(lerp(startTy, endTy, f));
                view.setRotation(lerp(startRot, endRot, f));
                view.setScaleX(lerp(startSx, endSx, f));
                view.setScaleY(lerp(startSy, endSy, f));
                float alphaF = Math.min(1.0f, f / 0.85f);
                view.setAlpha(Math.max(0f, lerp(startAlpha, 0f, alphaF)));
                if (label != null) {
                    float lblF = Math.min(1.0f, f / 0.55f);
                    label.setAlpha(Math.max(0f, lerp(startLabelAlpha, 0f, lblF)));
                }
            }
        });
        flyAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (state.activeAnim == animation) {
                    state.activeAnim = null;
                }
                // 保持 view alpha=0，切勿在 notifyItemRemoved 剥离视图前恢复不透明（否则会闪现/悬停）
                view.setAlpha(0f);
                if (label != null) {
                    label.setAlpha(0f);
                }
                commitRemovalWithArcReflow(rv, fanView, state, task, view, label,
                        restoreElev, baseTx, baseTy, baseRot, baseSx, baseSy, baseLabelAlpha);
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (state.activeAnim == animation) {
                    state.activeAnim = null;
                }
                view.setAlpha(1.0f);
                view.setElevation(restoreElev);
                if (label != null) {
                    label.setAlpha(baseLabelAlpha);
                }
                state.busy = false;
                state.clearDrag();
            }
        });
        state.activeAnim = flyAnim;
        flyAnim.start();
    }

    /**
     * 核心：提交列表删除并驱动全部剩余卡片沿半圆弧平滑补位（零 1 帧闪烁、零缩略图重载）。
     */
    private static void commitRemovalWithArcReflow(
            final ViewGroup rv,
            final Object fanView,
            final SwipeState state,
            Object removedTask,
            final View removedView,
            final View removedLabel,
            final float restoreElev,
            float baseTx,
            float baseTy,
            float baseRot,
            float baseSx,
            float baseSy,
            float baseLabelAlpha) {
        try {
            Object adapter = Hooks.call(rv, "getAdapter", new Class<?>[0]);
            if (adapter == null) {
                Logx.w("FanRecents: commitRemoval abort adapter=null");
                restoreViewToBase(removedView, removedLabel, baseTx, baseTy, baseRot, baseSx, baseSy, restoreElev, baseLabelAlpha);
                state.busy = false;
                state.clearDrag();
                return;
            }
            List<Object> adapterList = findAdapterTaskList(adapter);
            if (adapterList == null) {
                Logx.w("FanRecents: commitRemoval abort adapterList=null class=" + adapter.getClass().getName());
                restoreViewToBase(removedView, removedLabel, baseTx, baseTy, baseRot, baseSx, baseSy, restoreElev, baseLabelAlpha);
                state.busy = false;
                state.clearDrag();
                return;
            }

            int removeIdx = findTaskIndex(adapterList, removedTask);
            if (removeIdx < 0) {
                Logx.w("FanRecents: commitRemoval abort task not found in adapter size=" + adapterList.size());
                restoreViewToBase(removedView, removedLabel, baseTx, baseTy, baseRot, baseSx, baseSy, restoreElev, baseLabelAlpha);
                state.busy = false;
                state.clearDrag();
                return;
            }

            // 1. 删除前快照所有剩余可见卡片的当前半圆位置/旋转/缩放/透明度
            final IdentityHashMap<Object, CardPose> oldPoses = new IdentityHashMap<Object, CardPose>();
            for (int i = 0; i < rv.getChildCount(); i++) {
                View child = rv.getChildAt(i);
                if (child == removedView) {
                    continue;
                }
                Object childTask = Hooks.getFieldOrNull(child, "B");
                if (childTask == null || childTask == removedTask) {
                    continue;
                }
                View snap = findSnapshotView(child);
                View lbl = findLabelView(child);
                oldPoses.put(childTask, new CardPose(
                        child.getTranslationX(),
                        child.getTranslationY(),
                        child.getRotation(),
                        child.getScaleX(),
                        child.getScaleY(),
                        snap != null ? snap.getAlpha() : 1f,
                        lbl != null ? lbl.getAlpha() : 1f,
                        child.getElevation()));
            }

            // 2. 同步移除 adapter 列表与 FanTasksView 内部列表（真实 DEX 字段名：D、c0）
            adapterList.remove(removeIdx);
            final int remainingCount = adapterList.size();
            if (fanView != null) {
                Object dObj = Hooks.getFieldOrNull(fanView, "D");
                if (dObj instanceof List<?>) {
                    int di = findTaskIndex((List<?>) dObj, removedTask);
                    if (di >= 0) {
                        ((List<?>) dObj).remove(di);
                    }
                }
                Object c0Obj = Hooks.getFieldOrNull(fanView, "c0");
                if (c0Obj instanceof List<?>) {
                    int ci = findTaskIndex((List<?>) c0Obj, removedTask);
                    if (ci >= 0) {
                        ((List<?>) c0Obj).remove(ci);
                    }
                }
            }
            Logx.i("FanRecents: removed idx=" + removeIdx + " remaining=" + remainingCount);

            // 仅在 removedView 已被 RecyclerView 真正剥离（getParent()==null）后才恢复其外层属性，
            // 既杜绝 1 帧闪回，又确保复用回 RecycledViewPool 的 ViewHolder 不隐身
            final Runnable resetDetachedRemovedView = new Runnable() {
                @Override
                public void run() {
                    if (removedView != null && removedView.getParent() == null) {
                        removedView.setAlpha(1.0f);
                        removedView.setElevation(restoreElev);
                        if (removedLabel != null) {
                            removedLabel.setAlpha(1.0f);
                        }
                    }
                }
            };

            // 3. 若删完最后一张：平滑收起扇形
            if (remainingCount == 0) {
                final Object savedAnimEmpty = Hooks.call(rv, "getItemAnimator", new Class<?>[0]);
                final Method setAnimEmpty = findMethodByParamCountInHierarchy(rv.getClass(), "setItemAnimator", 1);
                try {
                    if (setAnimEmpty != null) {
                        Hooks.invoke(setAnimEmpty, rv, new Object[]{null});
                    }
                    Hooks.call(adapter, "notifyItemRemoved", new Class<?>[]{int.class}, Integer.valueOf(removeIdx));
                } catch (Throwable ignored) {
                }
                rv.post(new Runnable() {
                    @Override
                    public void run() {
                        resetDetachedRemovedView.run();
                        if (setAnimEmpty != null) {
                            try {
                                Hooks.invoke(setAnimEmpty, rv, new Object[]{savedAnimEmpty});
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });
                state.busy = false;
                state.clearDrag();
                if (fanView != null) {
                    try {
                        Hooks.call(fanView, "H", new Class<?>[0]);
                    } catch (Throwable ignored) {
                    }
                }
                return;
            }

            // 4. 在下一帧绘制前拦截：FanLayoutManager 刚算完新半圆位置，未上屏前接管为平滑插值
            final ViewTreeObserver vto = rv.getViewTreeObserver();
            final int[] waitFrames = new int[]{0};
            vto.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    if (removedView != null && removedView.getParent() == rv && waitFrames[0] < 3) {
                        waitFrames[0]++;
                        return true;
                    }
                    if (vto.isAlive()) {
                        vto.removeOnPreDrawListener(this);
                    } else {
                        rv.getViewTreeObserver().removeOnPreDrawListener(this);
                    }
                    resetDetachedRemovedView.run();
                    state.busy = false;
                    state.clearDrag();
                    startArcReflowAnimator(rv, fanView, state, oldPoses, remainingCount);
                    return true;
                }
            });

            // 5. 临时清空 ItemAnimator 再 notifyItemRemoved：
            //    ① 其余卡片 ViewHolder 不触发重绑（零缩略图闪烁）；
            //    ② FanLayoutManager.onLayoutChildren 重新计算准确圆弧与滚动边界；
            //    ③ 不与 DefaultItemAnimator 抢属性。
            final Object savedAnimator = Hooks.call(rv, "getItemAnimator", new Class<?>[0]);
            try {
                final Method setItemAnim = findMethodByParamCountInHierarchy(rv.getClass(), "setItemAnimator", 1);
                if (setItemAnim != null) {
                    Hooks.invoke(setItemAnim, rv, new Object[]{null});
                }
                Hooks.call(adapter, "notifyItemRemoved", new Class<?>[]{int.class}, Integer.valueOf(removeIdx));
                rv.post(new Runnable() {
                    @Override
                    public void run() {
                        resetDetachedRemovedView.run();
                        if (setItemAnim != null) {
                            try {
                                Hooks.invoke(setItemAnim, rv, new Object[]{savedAnimator});
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });
            } catch (Throwable t) {
                Logx.w("FanRecents: notifyItemRemoved fallback", t);
                Hooks.call(adapter, "notifyDataSetChanged", new Class<?>[0]);
                rv.post(resetDetachedRemovedView);
            }
        } catch (Throwable t) {
            Logx.w("FanRecents: commitRemovalWithArcReflow failed", t);
            restoreViewToBase(removedView, removedLabel, baseTx, baseTy, baseRot, baseSx, baseSy, restoreElev, baseLabelAlpha);
            state.busy = false;
            state.clearDrag();
        }
    }

    private static void restoreViewToBase(
            View view, View label,
            float baseTx, float baseTy, float baseRot,
            float baseSx, float baseSy, float baseElev, float baseLabelAlpha) {
        if (view == null) {
            return;
        }
        view.setTranslationX(baseTx);
        view.setTranslationY(baseTy);
        view.setRotation(baseRot);
        view.setScaleX(baseSx);
        view.setScaleY(baseSy);
        view.setAlpha(1.0f);
        view.setElevation(baseElev);
        if (label != null) {
            label.setAlpha(baseLabelAlpha);
        }
    }

    private static final class ReflowItem {
        final View view;
        final View snap;
        final View label;
        final CardPose from;
        final CardPose to;
        final boolean isNewlyRevealed;

        ReflowItem(View view, View snap, View label, CardPose from, CardPose to, boolean isNewlyRevealed) {
            this.view = view;
            this.snap = snap;
            this.label = label;
            this.from = from;
            this.to = to;
            this.isNewlyRevealed = isNewlyRevealed;
        }
    }

    private static void startArcReflowAnimator(
            final ViewGroup rv,
            final Object fanView,
            final SwipeState state,
            IdentityHashMap<Object, CardPose> oldPoses,
            int totalCount) {
        if (isLayoutExpandCollapseAnimating(state.layoutManager)) {
            return;
        }
        final ArrayList<ReflowItem> items = new ArrayList<ReflowItem>();
        int childCount = rv.getChildCount();
        float revealOffsetY = dp(rv.getContext(), 22f);
        for (int i = 0; i < childCount; i++) {
            View child = rv.getChildAt(i);
            // FanLayoutManager.v 只改 snapshot/mLabelView 的 alpha，不重置 itemView 自身 alpha，这里兜底确保可见
            if (child.getAlpha() < 0.99f) {
                child.setAlpha(1.0f);
            }
            // 同步无障碍序号元数据（FanTaskItemView.z(pos, total)）
            try {
                Object posObj = Hooks.call(rv, "getChildAdapterPosition", new Class<?>[]{View.class}, child);
                if (posObj instanceof Integer && ((Integer) posObj).intValue() >= 0) {
                    Hooks.call(child, "z", new Class<?>[]{int.class, int.class}, posObj, Integer.valueOf(totalCount));
                }
            } catch (Throwable ignored) {
            }

            Object childTask = Hooks.getFieldOrNull(child, "B");
            if (childTask == null) {
                continue;
            }
            View snap = findSnapshotView(child);
            View lbl = findLabelView(child);
            CardPose to = new CardPose(
                    child.getTranslationX(),
                    child.getTranslationY(),
                    child.getRotation(),
                    child.getScaleX(),
                    child.getScaleY(),
                    snap != null ? snap.getAlpha() : 1f,
                    lbl != null ? lbl.getAlpha() : 1f,
                    child.getElevation());
            CardPose from = oldPoses.get(childTask);
            boolean newlyRevealed = (from == null);
            if (newlyRevealed) {
                // 从顶部/底部堆叠中新露出的卡片：顺着弧线方向轻滑 + 淡入显现
                from = new CardPose(
                        to.tx, to.ty - revealOffsetY, to.rot,
                        to.scaleX * 0.90f, to.scaleY * 0.90f,
                        0f, 0f, to.elevation);
            }
            boolean moved = newlyRevealed
                    || Math.abs(from.tx - to.tx) > 0.5f
                    || Math.abs(from.ty - to.ty) > 0.5f
                    || Math.abs(from.rot - to.rot) > 0.1f
                    || Math.abs(from.scaleX - to.scaleX) > 0.005f
                    || Math.abs(from.snapAlpha - to.snapAlpha) > 0.01f
                    || Math.abs(from.labelAlpha - to.labelAlpha) > 0.01f;
            if (!moved) {
                continue;
            }
            // 在 onPreDraw 返回前立刻放回起点姿态，杜绝 1 帧跳变
            applyCardPose(child, snap, lbl, from);
            items.add(new ReflowItem(child, snap, lbl, from, to, newlyRevealed));
        }

        Logx.i("FanRecents: arc reflow items=" + items.size() + " attached=" + childCount);
        if (items.isEmpty()) {
            return;
        }

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(260L);
        anim.setInterpolator(REFLOW_INTERP);
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                if (isLayoutExpandCollapseAnimating(state.layoutManager)) {
                    a.cancel();
                    return;
                }
                float f = ((Float) a.getAnimatedValue()).floatValue();
                for (int i = 0; i < items.size(); i++) {
                    ReflowItem it = items.get(i);
                    it.view.setTranslationX(lerp(it.from.tx, it.to.tx, f));
                    it.view.setTranslationY(lerp(it.from.ty, it.to.ty, f));
                    it.view.setRotation(lerp(it.from.rot, it.to.rot, f));
                    it.view.setScaleX(lerp(it.from.scaleX, it.to.scaleX, f));
                    it.view.setScaleY(lerp(it.from.scaleY, it.to.scaleY, f));
                    float curSnapAlpha = clamp(lerp(it.from.snapAlpha, it.to.snapAlpha, f), 0f, 1f);
                    if (it.snap != null) {
                        it.snap.setAlpha(curSnapAlpha);
                    }
                    setStrokeAlphaQuiet(it.view, curSnapAlpha);
                    if (it.label != null) {
                        it.label.setAlpha(clamp(lerp(it.from.labelAlpha, it.to.labelAlpha, f), 0f, 1f));
                    }
                }
                // 同步右上角「进入后台」按钮跟随最顶部卡片平滑滑移
                if (fanView != null) {
                    try {
                        Hooks.call(fanView, "v0", new Class<?>[0]);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (state.reflowAnim == animation) {
                    state.reflowAnim = null;
                }
                if (!isLayoutExpandCollapseAnimating(state.layoutManager)) {
                    for (int i = 0; i < items.size(); i++) {
                        ReflowItem it = items.get(i);
                        applyCardPose(it.view, it.snap, it.label, it.to);
                    }
                }
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (state.reflowAnim == animation) {
                    state.reflowAnim = null;
                }
            }
        });
        state.reflowAnim = anim;
        anim.start();
    }

    private static void applyCardPose(View view, View snap, View label, CardPose pose) {
        view.setTranslationX(pose.tx);
        view.setTranslationY(pose.ty);
        view.setRotation(pose.rot);
        view.setScaleX(pose.scaleX);
        view.setScaleY(pose.scaleY);
        if (snap != null) {
            snap.setAlpha(pose.snapAlpha);
        }
        setStrokeAlphaQuiet(view, pose.snapAlpha);
        if (label != null) {
            label.setAlpha(pose.labelAlpha);
        }
    }

    private static void setStrokeAlphaQuiet(View itemView, float alpha) {
        try {
            Hooks.call(itemView, "setStrokeAlpha", new Class<?>[]{int.class},
                    Integer.valueOf(Math.round(clamp(alpha, 0f, 1f) * 255f)));
        } catch (Throwable ignored) {
        }
    }

    // ==================== 3. 调用系统真删任务 ====================

    private static void removeTaskFromSystem(Context ctx, Object fanView, Object task, ClassLoader cl) {
        String pkg = extractTaskPkg(task);
        int taskId = -1;
        Object key = Hooks.getFieldOrNull(task, "key");
        if (key != null) {
            taskId = Hooks.getIntField(key, "id", -1);
        }
        Logx.i("FanRecents: swipe dismiss task id=" + taskId + " pkg=" + pkg);

        boolean invokedOfficial = false;
        try {
            Class<?> killHelperCls = Hooks.findClassOrNull(CLS_KILL_APP_HELPER, cl);
            if (killHelperCls != null) {
                Object instanceHolder = Hooks.getStaticFieldOrNull(killHelperCls, "INSTANCE");
                Object killHelper = instanceHolder != null
                        ? Hooks.call(instanceHolder, "get", new Class<?>[]{Context.class}, ctx)
                        : null;
                if (killHelper != null) {
                    List<?> allTasks = Collections.emptyList();
                    if (fanView != null) {
                        Object raw = Hooks.getFieldOrNull(fanView, "c0");
                        if (raw instanceof List<?>) {
                            allTasks = new ArrayList<Object>((List<?>) raw);
                        }
                    }
                    Method removeM = Hooks.findMethodByParamCount(killHelperCls, "removeTask", 5);
                    Hooks.invoke(removeM, killHelper,
                            ctx, task, allTasks, Boolean.TRUE, new ArrayList<Object>());
                    invokedOfficial = true;
                }
            }
        } catch (Throwable t) {
            Logx.w("FanRecents: KillAppManagerHelper.removeTask failed, using fallback", t);
        }

        if (!invokedOfficial && taskId > 0) {
            try {
                Class<?> amwCls = Hooks.findClassOrNull(CLS_AM_WRAPPER, cl);
                if (amwCls != null) {
                    Object amw = Hooks.callStatic(amwCls, "getInstance", new Class<?>[0]);
                    if (amw != null) {
                        Hooks.call(amw, "removeTaskIfKillNeededAsync",
                                new Class<?>[]{int.class, boolean.class},
                                Integer.valueOf(taskId), Boolean.TRUE);
                    }
                }
            } catch (Throwable t) {
                Logx.w("FanRecents: fallback removeTaskIfKillNeededAsync failed", t);
            }
        }

        // 失效 RecentsModel 缓存，确保再次打开扇形或正常最近任务不会读到旧缓存
        try {
            Class<?> modelCls = Hooks.findClassOrNull(CLS_RECENTS_MODEL, cl);
            if (modelCls != null) {
                Object holder = Hooks.getStaticFieldOrNull(modelCls, "INSTANCE");
                Object model = holder != null
                        ? Hooks.call(holder, "get", new Class<?>[]{Context.class}, ctx)
                        : null;
                if (model != null) {
                    Hooks.call(model, "invalidateTasks", new Class<?>[0]);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Method findMethodByParamCountInHierarchy(Class<?> clazz, String name, int paramCount) {
        Class<?> c = clazz;
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == paramCount) {
                    m.setAccessible(true);
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    // ==================== 4. 命中检测与工具方法 ====================

    /**
     * 按最高 elevation 优先，使用 View 逆矩阵精准命中带旋转/缩放的 FanTaskItemView（含左侧 mLabelView 气泡）。
     */
    private static View findHitFanItem(ViewGroup rv, float x, float y, ClassLoader cl) {
        Class<?> itemCls = Hooks.findClassOrNull(CLS_FAN_ITEM_VIEW, cl);
        float pad = dp(rv.getContext(), 6f);
        View best = null;
        float bestElev = -Float.MAX_VALUE;
        Matrix inv = new Matrix();
        float[] pt = new float[2];

        for (int i = rv.getChildCount() - 1; i >= 0; i--) {
            View child = rv.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) {
                continue;
            }
            if (itemCls != null && !itemCls.isInstance(child)) {
                continue;
            }
            if (child.getAlpha() < 0.1f) {
                continue;
            }
            View snap = findSnapshotView(child);
            if (snap != null && snap.getAlpha() < 0.15f) {
                continue;
            }
            Matrix m = child.getMatrix();
            pt[0] = x - child.getLeft();
            pt[1] = y - child.getTop();
            if (!m.isIdentity()) {
                if (!m.invert(inv)) {
                    continue;
                }
                inv.mapPoints(pt);
            }
            float lx = pt[0];
            float ly = pt[1];
            boolean hitCard = (lx >= -pad && lx <= child.getWidth() + pad
                    && ly >= -pad && ly <= child.getHeight() + pad);
            boolean hitLabel = false;
            if (!hitCard) {
                View lbl = findLabelView(child);
                if (lbl != null && lbl.getVisibility() == View.VISIBLE && lbl.getAlpha() > 0.15f) {
                    float ll = lbl.getLeft() + lbl.getTranslationX() - pad;
                    float lr = lbl.getRight() + lbl.getTranslationX() + pad;
                    float lt = lbl.getTop() + lbl.getTranslationY() - pad;
                    float lb = lbl.getBottom() + lbl.getTranslationY() + pad;
                    hitLabel = (lx >= ll && lx <= lr && ly >= lt && ly <= lb);
                }
            }
            if (hitCard || hitLabel) {
                float elev = child.getElevation();
                if (best == null || elev > bestElev) {
                    best = child;
                    bestElev = elev;
                }
            }
        }
        return best;
    }

    private static Object findAncestorFanTasksView(View v) {
        ViewParent p = v.getParent();
        while (p != null) {
            if (CLS_FAN_TASKS_VIEW.equals(p.getClass().getName())) {
                return p;
            }
            p = p.getParent();
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> findAdapterTaskList(Object adapter) {
        if (adapter == null) {
            return null;
        }
        // FanTaskAdapter 真实 DEX 字段名为 a（jadx 曾自动重命名为 f5487a）
        Object v = Hooks.getFieldOrNull(adapter, "a");
        if (v instanceof List<?>) {
            return (List<Object>) v;
        }
        for (Field f : adapter.getClass().getDeclaredFields()) {
            if (List.class.isAssignableFrom(f.getType())) {
                try {
                    f.setAccessible(true);
                    Object fv = f.get(adapter);
                    if (fv instanceof List<?>) {
                        return (List<Object>) fv;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Context findAdapterContext(Object adapter) {
        if (adapter == null) {
            return null;
        }
        // FanTaskAdapter 真实 DEX 字段名为 b（jadx 曾自动重命名为 f5488b）
        Object v = Hooks.getFieldOrNull(adapter, "b");
        if (v instanceof Context) {
            return (Context) v;
        }
        for (Field f : adapter.getClass().getDeclaredFields()) {
            if (Context.class.isAssignableFrom(f.getType())) {
                try {
                    f.setAccessible(true);
                    Object fv = f.get(adapter);
                    if (fv instanceof Context) {
                        return (Context) fv;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Object findLayoutManager(Object helper, ViewGroup rv) {
        // FanCardTouchHelper 真实 DEX 字段名为 a（jadx 曾自动重命名为 f5346a）
        Object lm = Hooks.getFieldOrNull(helper, "a");
        if (lm != null) {
            return lm;
        }
        try {
            return Hooks.call(rv, "getLayoutManager", new Class<?>[0]);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static View findSnapshotView(View itemView) {
        if (itemView == null) {
            return null;
        }
        try {
            Object v = Hooks.call(itemView, "getSnapshotView", new Class<?>[0]);
            if (v instanceof View) {
                return (View) v;
            }
        } catch (Throwable ignored) {
        }
        // FanTaskItemView 真实 DEX 字段名为 b（jadx 曾自动重命名为 f5501b）
        Object v = Hooks.getFieldOrNull(itemView, "b");
        return v instanceof View ? (View) v : null;
    }

    private static View findLabelView(View itemView) {
        if (itemView == null) {
            return null;
        }
        // FanTaskItemView 真实 DEX 字段名为 a（jadx 曾自动重命名为 f5500a）
        Object v = Hooks.getFieldOrNull(itemView, "a");
        if (v instanceof View) {
            return (View) v;
        }
        if (itemView instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) itemView;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c instanceof TextView) {
                    return c;
                }
            }
        }
        return null;
    }

    private static boolean isLayoutExpandCollapseAnimating(Object lm) {
        if (lm == null) {
            return false;
        }
        try {
            Object r = Hooks.call(lm, "j", new Class<?>[0]);
            if (Boolean.TRUE.equals(r)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return Hooks.getBoolField(lm, "D", false);
    }

    private static int findTaskIndex(List<?> list, Object targetTask) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == targetTask) {
                return i;
            }
        }
        for (int i = 0; i < list.size(); i++) {
            Object item = list.get(i);
            if (item != null && item.equals(targetTask)) {
                return i;
            }
        }
        return -1;
    }

    private static void addRawMovement(VelocityTracker vt, MotionEvent ev) {
        MotionEvent copy = MotionEvent.obtain(ev);
        copy.setLocation(ev.getRawX(), ev.getRawY());
        vt.addMovement(copy);
        copy.recycle();
    }

    private static float computeDismissDistance(Context ctx, float cardWidth) {
        return Math.max(cardWidth * 0.45f, dp(ctx, 72f));
    }

    private static float dp(Context ctx, float dpVal) {
        return dpVal * ctx.getResources().getDisplayMetrics().density;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
