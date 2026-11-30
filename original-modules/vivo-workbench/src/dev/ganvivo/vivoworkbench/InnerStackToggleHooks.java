package dev.ganvivo.vivoworkbench;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewPropertyAnimator;
import android.view.animation.Interpolator;
import android.widget.ImageView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;

import io.github.libxposed.api.XposedModule;

/**
 * 折叠屏内屏：用「堆叠（128）」彻底取代「平铺（0）」，支持左下角切换按钮与双指捏合在
 * 「堆叠（128） ↔ 宫格（4）」之间实时无缝切换且永不取消堆叠。
 *
 * 纯 QuickstepPlugin（com.vivo.recents / com.bbk.launcher2）进程内实现，零 system_server Hook，
 * 外屏（合盖）行为完全不受影响。
 */
final class InnerStackToggleHooks {

    static final int MODE_PAGE = 0;
    static final int MODE_GRID = 4;
    static final int MODE_STACK = 128;

    private static final String CLS_PREFS = "com.vivo.recents.recents.utils.RecentsPreferences";
    private static final String CLS_LAYOUT_STATE = "com.vivo.recents.recents.layoutalg.TaskLayoutState";
    private static final String CLS_RECENTS_VIEW = "com.vivo.recents.views.RecentsView";
    private static final String CLS_TASK_STACK_VIEW = "com.vivo.recents.views.TaskStackView";
    private static final String CLS_STACKED_TASK_VIEW = "com.vivo.recents.views.StackedTaskView";
    private static final String CLS_VIEW_POOL = "com.vivo.recents.views.ViewPool";
    private static final String CLS_TOUCH_HANDLER = "com.vivo.recents.views.TaskStackViewTouchHandler";
    private static final String CLS_SEPARATE_ACTIONS = "com.vivo.recents.actions.SeparateRecentsBottomActions";
    private static final String CLS_RECENTS_ANIM = "com.vivo.recents.views.RecentsAnimation";
    private static final String CLS_SWITCH_HANDLER = "com.vivo.recents.views.RecentsAnimation$SwitchLayoutModeHandler";
    private static final String CLS_TRANSFORM_MODIFY = "com.vivo.recents.views.RecentsAnimation$TaskTransformModify";
    private static final String CLS_TRANSFORM_OPTIONS = "com.vivo.recents.recents.layoutalg.TaskTransformOptions";
    private static final String CLS_TASK_STACK = "com.vivo.recents.recents.model.TaskStack";
    private static final String CLS_ANIM_PROPS = "com.vivo.recents.recents.utils.AnimationProps";
    private static final String CLS_FOLD_MONITOR = "com.vivo.recents.fold.FoldedStateMonitor";
    private static final String CLS_VERSION_UTILS = "com.vivo.recents.util.VersionUtils";
    private static final String CLS_INTERPOLATORS = "com.vivo.recents.views.Interpolators";
    private static final String CLS_TALKBACK_UTILS = "com.vivo.recents.talkback.TalkBackUtils";

    private static final ThreadLocal<Integer> INNER_CHANGE_DEPTH = new ThreadLocal<Integer>();

    private InnerStackToggleHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        final Class<?> prefsCls = Hooks.findClassOrNull(CLS_PREFS, cl);
        final Class<?> stateCls = Hooks.findClassOrNull(CLS_LAYOUT_STATE, cl);
        final Class<?> rvCls = Hooks.findClassOrNull(CLS_RECENTS_VIEW, cl);
        final Class<?> tsvCls = Hooks.findClassOrNull(CLS_TASK_STACK_VIEW, cl);
        final Class<?> foldCls = Hooks.findClassOrNull(CLS_FOLD_MONITOR, cl);
        final Class<?> versionCls = Hooks.findClassOrNull(CLS_VERSION_UTILS, cl);
        if (prefsCls == null || stateCls == null || rvCls == null || tsvCls == null || foldCls == null) {
            Logx.d("InnerStackToggle: core QuickstepPlugin classes missing, skip");
            return 0;
        }
        if (isPad(versionCls)) {
            Logx.d("InnerStackToggle: pad device detected, skip");
            return 0;
        }

        int installed = 0;

        // 1. RecentsPreferences.getPageOrGridLayoutMode(): 内屏展开态把 0（平铺）统一视为 128（堆叠）
        try {
            Method getPageOrGrid = Hooks.findMethod(prefsCls, "getPageOrGridLayoutMode");
            Hooks.hook(module, getPageOrGrid, chain -> {
                Object res = chain.proceed();
                if (!(res instanceof Integer) || ((Integer) res).intValue() != MODE_PAGE) {
                    return res;
                }
                Object self = chain.getThisObject();
                Context ctx = null;
                Object c = Hooks.getFieldOrNull(self, "mAppContext");
                if (c instanceof Context) {
                    ctx = (Context) c;
                }
                if (isActuallyUnfolded(foldCls, ctx)) {
                    Logx.iLimited("inner.stack.map0", 12,
                            "InnerStackToggle: getPageOrGridLayoutMode 0 -> 128 (inner unfolded)");
                    return Integer.valueOf(MODE_STACK);
                }
                return res;
            });
            installed++;
            Logx.d("InnerStackToggle: hooked RecentsPreferences.getPageOrGridLayoutMode");
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: hook getPageOrGridLayoutMode failed", t);
        }

        // 2. TaskLayoutState.setLayoutMode(int): 设为 128 时同步清掉残留 bit 4，避免 mLayoutFlags=132 键分裂
        try {
            Method setLayoutMode = Hooks.findMethod(stateCls, "setLayoutMode", int.class);
            Hooks.hook(module, setLayoutMode, chain -> {
                Object arg0 = chain.getArgs().isEmpty() ? null : chain.getArg(0);
                if (arg0 instanceof Integer && ((Integer) arg0).intValue() == MODE_STACK) {
                    Object self = chain.getThisObject();
                    if (self != null) {
                        int flags = Hooks.getIntField(self, "mLayoutFlags", 0);
                        int cleaned = clearGridBitForStack(flags);
                        if (cleaned != flags) {
                            Hooks.setField(self, "mLayoutFlags", Integer.valueOf(cleaned));
                        }
                    }
                }
                return chain.proceed();
            });
            installed++;
            Logx.d("InnerStackToggle: hooked TaskLayoutState.setLayoutMode");
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: hook TaskLayoutState.setLayoutMode failed", t);
        }

        // 3. RecentsView.doChangeLayoutMode(): 标记内屏切换作用域，驱动 getNextLayoutMode 返回 128 <-> 4
        try {
            Method doChange = Hooks.findMethod(rvCls, "doChangeLayoutMode");
            Hooks.hook(module, doChange, chain -> {
                Context ctx = extractViewContext(chain.getThisObject());
                if (!isActuallyUnfolded(foldCls, ctx)) {
                    return chain.proceed();
                }
                Integer prev = INNER_CHANGE_DEPTH.get();
                int next = (prev == null ? 0 : prev.intValue()) + 1;
                INNER_CHANGE_DEPTH.set(Integer.valueOf(next));
                try {
                    return chain.proceed();
                } finally {
                    if (next <= 1) {
                        INNER_CHANGE_DEPTH.remove();
                    } else {
                        INNER_CHANGE_DEPTH.set(Integer.valueOf(next - 1));
                    }
                }
            });
            installed++;
            Logx.d("InnerStackToggle: hooked RecentsView.doChangeLayoutMode");
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: hook RecentsView.doChangeLayoutMode failed", t);
        }

        // 4. RecentsView.getNextLayoutMode(int): 内屏作用域内 4 -> 128、128 -> 4
        try {
            Method getNext = Hooks.findMethod(rvCls, "getNextLayoutMode", int.class);
            Hooks.hook(module, getNext, chain -> {
                Integer depth = INNER_CHANGE_DEPTH.get();
                if (depth == null || depth.intValue() <= 0) {
                    return chain.proceed();
                }
                int cur = (chain.getArgs().size() >= 1 && chain.getArg(0) instanceof Integer)
                        ? ((Integer) chain.getArg(0)).intValue()
                        : MODE_STACK;
                int next = nextInnerLayoutMode(cur);
                Logx.iLimited("inner.stack.next", 16,
                        "InnerStackToggle: getNextLayoutMode " + cur + " -> " + next);
                return Integer.valueOf(next);
            });
            installed++;
            Logx.d("InnerStackToggle: hooked RecentsView.getNextLayoutMode");
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: hook RecentsView.getNextLayoutMode failed", t);
        }

        // 5. RecentsAnimation$SwitchLayoutModeHandler.handleSwitchLayout(int, int, ReferenceCountedTrigger):
        //    跨算法（128 <-> 4）平滑切换：切算法/ViewPool/光源 + 同步 ScaledTaskLayoutHelper + 坐标重映射 + 原生 400ms 弹簧形变
        try {
            Class<?> handlerCls = Hooks.findClassOrNull(CLS_SWITCH_HANDLER, cl);
            if (handlerCls != null) {
                Method handleSwitch = Hooks.findMethodByParamCount(handlerCls, "handleSwitchLayout", 3);
                Hooks.hook(module, handleSwitch, chain -> {
                    int oldMode = (chain.getArg(0) instanceof Integer)
                            ? ((Integer) chain.getArg(0)).intValue() : MODE_PAGE;
                    int newMode = (chain.getArg(1) instanceof Integer)
                            ? ((Integer) chain.getArg(1)).intValue() : MODE_PAGE;
                    if (!isCrossStackSwitch(oldMode, newMode)) {
                        return chain.proceed();
                    }
                    Object handler = chain.getThisObject();
                    Object trigger = chain.getArg(2);
                    handleCrossStackSwitch(handler, oldMode, newMode, trigger, cl);
                    return null;
                });
                installed++;
                Logx.d("InnerStackToggle: hooked SwitchLayoutModeHandler.handleSwitchLayout");
            }
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: hook SwitchLayoutModeHandler.handleSwitchLayout failed", t);
        }

        // 6. ViewPool.pickUpViewFromPool(Object, Object): 防止快速连点时异步 reInitPool() 往 mPreInitPool 塞入旧类型 View
        try {
            Class<?> poolCls = Hooks.findClassOrNull(CLS_VIEW_POOL, cl);
            final Class<?> stackedTvCls = Hooks.findClassOrNull(CLS_STACKED_TASK_VIEW, cl);
            if (poolCls != null && stackedTvCls != null) {
                Method pickUp = Hooks.findMethodByParamCount(poolCls, "pickUpViewFromPool", 2);
                Hooks.hook(module, pickUp, chain -> {
                    Object pool = chain.getThisObject();
                    Object creator = Hooks.getFieldOrNull(pool, "mViewCreator");
                    if (creator != null && tsvCls.isInstance(creator)) {
                        boolean wantStack = Hooks.getBoolField(creator, "mIsStackMode", false);
                        int purged = purgeMismatchedViews(Hooks.getFieldOrNull(pool, "mPool"), stackedTvCls, wantStack)
                                + purgeMismatchedViews(Hooks.getFieldOrNull(pool, "mPreInitPool"), stackedTvCls, wantStack);
                        if (purged > 0) {
                            Logx.iLimited("inner.stack.pool", 12,
                                    "InnerStackToggle: purged " + purged + " mismatched pooled views wantStack=" + wantStack);
                        }
                    }
                    return chain.proceed();
                });
                installed++;
                Logx.d("InnerStackToggle: hooked ViewPool.pickUpViewFromPool");
            }
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: hook ViewPool.pickUpViewFromPool failed", t);
        }

        // 7 & 8. SeparateRecentsBottomActions: 128（堆叠）与原 0（平铺）保持一致的左下角图标、切换动画与 TalkBack 文案
        try {
            final Class<?> separateCls = Hooks.findClassOrNull(CLS_SEPARATE_ACTIONS, cl);
            final Class<?> interpCls = Hooks.findClassOrNull(CLS_INTERPOLATORS, cl);
            final Class<?> talkBackCls = Hooks.findClassOrNull(CLS_TALKBACK_UTILS, cl);
            if (separateCls != null) {
                Method updateImg = Hooks.findMethod(separateCls, "updateLayoutModeImage");
                Hooks.hook(module, updateImg, chain -> {
                    Object res = chain.proceed();
                    fixSeparateBottomActionIcon(chain.getThisObject(), prefsCls, talkBackCls, interpCls, false);
                    return res;
                });
                installed++;

                Method onModeChanged = Hooks.findMethod(separateCls, "onLayoutModeChanged");
                Hooks.hook(module, onModeChanged, chain -> {
                    Object res = chain.proceed();
                    fixSeparateBottomActionIcon(chain.getThisObject(), prefsCls, talkBackCls, interpCls, true);
                    return res;
                });
                installed++;
                Logx.d("InnerStackToggle: hooked SeparateRecentsBottomActions icon & anim");
            }
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: hook SeparateRecentsBottomActions failed", t);
        }

        // 9. RecentsView.isGestureChangeLayoutModeSupport(): 内屏展开态允许堆叠模式下使用双指捏合切宫格
        try {
            Method isGestureSupport = Hooks.findMethod(rvCls, "isGestureChangeLayoutModeSupport");
            Hooks.hook(module, isGestureSupport, chain -> {
                Object res = chain.proceed();
                if (Boolean.TRUE.equals(res)) {
                    return res;
                }
                if (Hooks.getStaticBool(versionCls, "FEATURE_ONLY_PAGE_LAYOUT_MODE", false)) {
                    return res;
                }
                Object rv = chain.getThisObject();
                Context ctx = extractViewContext(rv);
                if (!isActuallyUnfolded(foldCls, ctx)) {
                    return res;
                }
                Object layoutState = Hooks.getFieldOrNull(rv, "mTaskLayoutState");
                if (layoutState == null || !Boolean.TRUE.equals(Hooks.callNoArg(layoutState, "isLayoutStack"))) {
                    return res;
                }
                if (isRecentsInMultiWindow(rv)) {
                    return res;
                }
                return Boolean.TRUE;
            });
            installed++;
            Logx.d("InnerStackToggle: hooked RecentsView.isGestureChangeLayoutModeSupport");
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: hook isGestureChangeLayoutModeSupport failed", t);
        }

        // 10. TaskStackViewTouchHandler.onScale(): 已处于堆叠（128）时忽略双指继续张开（factor >= 1），仅响应捏合（128 -> 4）
        try {
            Class<?> touchCls = Hooks.findClassOrNull(CLS_TOUCH_HANDLER, cl);
            if (touchCls != null) {
                Method onScale = Hooks.findMethod(touchCls, "onScale");
                Hooks.hook(module, onScale, chain -> {
                    Object self = chain.getThisObject();
                    Object tsv = Hooks.getFieldOrNull(self, "mTaskStackView");
                    if (tsv != null) {
                        Object state = Hooks.callNoArg(tsv, "getTaskLayoutState");
                        if (state != null) {
                            Object modeObj = Hooks.callNoArg(state, "getLayoutMode");
                            int mode = (modeObj instanceof Integer) ? ((Integer) modeObj).intValue() : MODE_PAGE;
                            float prevSpan = getFloatField(self, "mPrevSpan", 0f);
                            float currSpan = getFloatField(self, "mCurrSpan", 0f);
                            if (shouldBlockScaleInStack(mode, prevSpan, currSpan)) {
                                return null;
                            }
                        }
                    }
                    return chain.proceed();
                });
                installed++;
                Logx.d("InnerStackToggle: hooked TaskStackViewTouchHandler.onScale");
            }
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: hook TaskStackViewTouchHandler.onScale failed", t);
        }

        Logx.i("InnerStackToggle hooks installed count=" + installed);
        return installed;
    }

    // ==================== 纯逻辑辅助（可直接单测） ====================

    static int nextInnerLayoutMode(int currentMode) {
        return currentMode == MODE_GRID ? MODE_STACK : MODE_GRID;
    }

    static boolean isCrossStackSwitch(int oldMode, int newMode) {
        return (oldMode == MODE_STACK) != (newMode == MODE_STACK);
    }

    static int clearGridBitForStack(int layoutFlags) {
        return layoutFlags & ~MODE_GRID;
    }

    static boolean shouldBlockScaleInStack(int currentMode, float prevSpan, float currSpan) {
        if (currentMode != MODE_STACK) {
            return false;
        }
        float factor = prevSpan > 0f ? (currSpan / prevSpan) : 1.0f;
        return factor >= 1.0f;
    }

    /**
     * 把旧算法基准框（oldBounds）下的 TaskViewTransform 精确映射到新算法基准框（newBounds）坐标系：
     * Android View 以自身中心为缩放/旋转枢轴，故任意旋转角度下均满足：
     *   screenCenter = bounds.center + translation
     *   renderedWidth = bounds.width * scale
     */
    static void remapTransformBounds(
            float[] outTxTyScale,
            float oldTx, float oldTy, float oldScale,
            int oldLeft, int oldTop, int oldRight, int oldBottom,
            int newLeft, int newTop, int newRight, int newBottom) {
        int oldW = oldRight - oldLeft;
        int newW = newRight - newLeft;
        float oldCx = (oldLeft + oldRight) * 0.5f;
        float oldCy = (oldTop + oldBottom) * 0.5f;
        float newCx = (newLeft + newRight) * 0.5f;
        float newCy = (newTop + newBottom) * 0.5f;
        float scaleRatio = (oldW > 0 && newW > 0) ? ((float) oldW / (float) newW) : 1.0f;
        outTxTyScale[0] = oldTx + (oldCx - newCx);
        outTxTyScale[1] = oldTy + (oldCy - newCy);
        outTxTyScale[2] = oldScale * scaleRatio;
    }

    // ==================== 跨算法（128 <-> 4）无缝切换实现 ====================

    @SuppressWarnings("unchecked")
    private static void handleCrossStackSwitch(
            Object handler,
            int oldMode,
            int newMode,
            Object trigger,
            ClassLoader cl) {
        Class<?> animCls = Hooks.findClassOrNull(CLS_RECENTS_ANIM, cl);
        Object anim = findFieldValueByType(handler, animCls);
        if (anim == null) {
            anim = Hooks.getFieldOrNull(handler, "this$0");
        }
        if (anim == null) {
            Logx.w("InnerStackToggle: outer RecentsAnimation not found on " + handler);
            flushTriggerQuietly(trigger);
            return;
        }
        Object tsv = Hooks.getFieldOrNull(anim, "mTaskStackView");
        Object rv = Hooks.getFieldOrNull(anim, "mRecentsView");
        if (tsv == null || rv == null) {
            flushTriggerQuietly(trigger);
            return;
        }
        try {
            Object scroller = Hooks.callNoArg(tsv, "getScroller");
            Object oldAlg = Hooks.callNoArg(tsv, "getTaskStackLayoutAlgorithm");
            Object taskLayoutState = Hooks.callNoArg(tsv, "getTaskLayoutState");
            Object stack = Hooks.callNoArg(tsv, "getStack");
            Object oldState = Hooks.getField(anim, "mTmpOldTaskLayoutState");
            Object newState = Hooks.getField(anim, "mTmpNewTaskLayoutState");
            ArrayList<Object> currentTransforms = (ArrayList<Object>) Hooks.getField(anim, "mTmpCurrentTaskTransforms");
            ArrayList<Object> finalTransforms = (ArrayList<Object>) Hooks.getField(anim, "mTmpFinalTaskTransforms");

            Class<?> stateCls = Class.forName(CLS_LAYOUT_STATE, false, cl);
            Class<?> optCls = Class.forName(CLS_TRANSFORM_OPTIONS, false, cl);
            Class<?> stackCls = Class.forName(CLS_TASK_STACK, false, cl);
            Class<?> modifyCls = Class.forName(CLS_TRANSFORM_MODIFY, false, cl);

            Hooks.callNoArg(scroller, "abortAnimation");
            Hooks.call(oldState, "copy", new Class<?>[]{stateCls}, taskLayoutState);
            Hooks.call(newState, "copy", new Class<?>[]{stateCls}, taskLayoutState);
            setCanonicalMode(oldState, oldMode);
            setCanonicalMode(newState, newMode);
            setCanonicalMode(taskLayoutState, newMode);

            List<?> tasks = (List<?>) Hooks.callNoArg(stack, "getTasks");
            int taskCount = tasks != null ? tasks.size() : 0;
            float oldScroll = ((Integer) Hooks.callNoArg(scroller, "getScroll")).floatValue();

            int focusedIndex = ((Integer) Hooks.callNoArg(tsv, "getFocusedTaskId")).intValue();
            if (focusedIndex == -1) {
                Object focusOpts = optCls.getDeclaredConstructor().newInstance();
                Hooks.setField(focusOpts, "scroll", Float.valueOf(oldScroll));
                focusedIndex = ((Integer) Hooks.call(oldAlg, "getTaskIndexForScroll",
                        new Class<?>[]{stateCls, optCls}, oldState, focusOpts)).intValue();
                if (taskCount > 0) {
                    focusedIndex = Math.max(0, Math.min(focusedIndex, taskCount - 1));
                } else {
                    focusedIndex = 0;
                }
                Hooks.call(tsv, "setFocusedTaskId", new Class<?>[]{int.class}, Integer.valueOf(focusedIndex));
            } else if (taskCount > 0) {
                focusedIndex = Math.max(0, Math.min(focusedIndex, taskCount - 1));
            }

            Rect oldBounds = copyRect((Rect) Hooks.call(oldAlg, "getTaskLayoutBounds",
                    new Class<?>[]{stateCls}, oldState));

            resetTransformList(currentTransforms);
            resetTransformList(finalTransforms);

            Object oldOpts = optCls.getDeclaredConstructor().newInstance();
            Hooks.setField(oldOpts, "scroll", Float.valueOf(oldScroll));
            Hooks.setField(oldOpts, "cornerProgress", Float.valueOf(1.0f));
            Hooks.call(oldAlg, "getVisibleTaskTransforms",
                    new Class<?>[]{stateCls, optCls, ArrayList.class},
                    oldState, oldOpts, currentTransforms);

            // 1. 离开堆叠态前先重置光源（resetLightSourceForStackView 依赖 mIsStackMode == true）
            if (oldMode == MODE_STACK && newMode != MODE_STACK) {
                try {
                    Hooks.callNoArg(tsv, "resetLightSourceForStackView");
                } catch (Throwable ignored) {
                }
            }

            // 2. 触发原生算法、ViewPool、Scroller 切换（此时 RecentsPreferences 已写入 newMode）
            Hooks.callNoArg(tsv, "onLayoutModeChanged");

            Object newAlg = Hooks.callNoArg(tsv, "getTaskStackLayoutAlgorithm");
            // 清除 onLayoutModeChanged() 中尚未 initialize 时产生的空窗缓存，以及旧 currentTransforms 残留字段
            try {
                Hooks.callNoArg(newAlg, "clearCachedWindowSize");
            } catch (Throwable ignored) {
            }
            Object tsvCurTransforms = Hooks.callNoArg(tsv, "getCurrentTaskTransforms");
            if (tsvCurTransforms instanceof List<?>) {
                resetTransformList((List<?>) tsvCurTransforms);
            }

            // 3. 同步重测重排 TaskStackView（确保 FEATURE_RECENTS_OPT 的 ScaledTaskLayoutHelper 尺寸与偏移立刻对齐）
            syncTaskStackMeasureAndLayout(rv, tsv, newAlg, taskLayoutState, stack, stateCls, stackCls);

            // 4. 确保新算法已按 newState 与当前任务栈更新滚动范围
            Hooks.call(newAlg, "update",
                    new Class<?>[]{stateCls, stackCls, boolean.class},
                    newState, stack, Boolean.FALSE);

            // 5. 切入堆叠态后立即刷新光源
            if (newMode == MODE_STACK) {
                try {
                    Hooks.callNoArg(tsv, "updateLightSource");
                } catch (Throwable ignored) {
                }
            }

            Rect newBounds = copyRect((Rect) Hooks.call(newAlg, "getTaskLayoutBounds",
                    new Class<?>[]{stateCls}, newState));

            float newScroll = ((Float) Hooks.call(newAlg, "getScrollForTaskIndex",
                    new Class<?>[]{stateCls, int.class},
                    newState, Integer.valueOf(focusedIndex))).floatValue();

            resetTransformList(finalTransforms);
            Object newOpts = optCls.getDeclaredConstructor().newInstance();
            Hooks.setField(newOpts, "scroll", Float.valueOf(newScroll));
            Hooks.setField(newOpts, "cornerProgress", Float.valueOf(1.0f));
            Hooks.call(newAlg, "getVisibleTaskTransforms",
                    new Class<?>[]{stateCls, optCls, ArrayList.class},
                    newState, newOpts, finalTransforms);

            Hooks.call(scroller, "setScroll",
                    new Class<?>[]{int.class, boolean.class},
                    Integer.valueOf((int) newScroll), Boolean.FALSE);

            int count = Math.min(taskCount, Math.min(currentTransforms.size(), finalTransforms.size()));
            float[] remapped = new float[3];
            for (int i = 0; i < count; i++) {
                Object startT = currentTransforms.get(i);
                Object endT = finalTransforms.get(i);
                boolean wasVis = Hooks.getBoolField(startT, "visible", false);
                boolean willVis = Hooks.getBoolField(endT, "visible", false);

                float oldTx = getFloatField(startT, "translationX", 0f);
                float oldTy = getFloatField(startT, "translationY", 0f);
                float oldScale = getFloatField(startT, "scale", 1f);
                remapTransformBounds(
                        remapped,
                        oldTx, oldTy, oldScale,
                        oldBounds.left, oldBounds.top, oldBounds.right, oldBounds.bottom,
                        newBounds.left, newBounds.top, newBounds.right, newBounds.bottom);
                Hooks.setField(startT, "translationX", Float.valueOf(remapped[0]));
                Hooks.setField(startT, "translationY", Float.valueOf(remapped[1]));
                Hooks.setField(startT, "scale", Float.valueOf(remapped[2]));

                if (wasVis && willVis) {
                    Hooks.setField(startT, "visible", Boolean.TRUE);
                    Hooks.setField(endT, "visible", Boolean.TRUE);
                } else if (!wasVis && willVis) {
                    float s = getFloatField(startT, "scale", 0f);
                    if (s <= 0.05f || Float.isNaN(s) || Float.isInfinite(s)) {
                        Hooks.call(startT, "copyFrom", new Class<?>[]{startT.getClass()}, endT);
                        float endS = getFloatField(endT, "scale", 1f);
                        Hooks.setField(startT, "scale", Float.valueOf(endS * 0.90f));
                    }
                    Hooks.setField(startT, "visible", Boolean.TRUE);
                    Hooks.setField(startT, "alpha", Float.valueOf(0f));
                    Hooks.setField(startT, "headAlpha", Float.valueOf(0f));
                    Hooks.setField(startT, "dimAlpha", Float.valueOf(0f));
                    Hooks.setField(startT, "elevation", Float.valueOf(0f));
                    Hooks.setField(endT, "visible", Boolean.TRUE);
                } else if (wasVis) {
                    float es = getFloatField(endT, "scale", 0f);
                    if (es <= 0.05f || Float.isNaN(es) || Float.isInfinite(es)) {
                        Hooks.call(endT, "copyFrom", new Class<?>[]{endT.getClass()}, startT);
                        float startS = getFloatField(startT, "scale", 1f);
                        Hooks.setField(endT, "scale", Float.valueOf(startS * 0.90f));
                    }
                    Hooks.setField(startT, "visible", Boolean.TRUE);
                    Hooks.setField(endT, "visible", Boolean.TRUE);
                    Hooks.setField(endT, "alpha", Float.valueOf(0f));
                    Hooks.setField(endT, "headAlpha", Float.valueOf(0f));
                } else {
                    Hooks.setField(startT, "visible", Boolean.FALSE);
                    Hooks.setField(endT, "visible", Boolean.FALSE);
                }
            }

            // 6. 绑定新旧并集可见卡片（全部为新模式 View 类型，初始态已落在映射后的 startT）
            Hooks.call(tsv, "bindVisibleTaskViews", new Class<?>[]{ArrayList.class}, currentTransforms);

            List<?> boundViews = new ArrayList<Object>((List<?>) Hooks.callNoArg(tsv, "getTaskViews"));
            Constructor<?> modifyCtor = modifyCls.getDeclaredConstructor(boolean.class);
            modifyCtor.setAccessible(true);
            // 仅切往宫格时交替 translationZ，切回堆叠时保留原生 elevation 层级
            Object transformModify = modifyCtor.newInstance(Boolean.valueOf(newMode == MODE_GRID));
            Method transformMethod = Hooks.findMethodByParamCount(handler.getClass(), "transform", 7);

            boolean toGrid = (newMode == MODE_GRID);
            int animatedCount = 0;
            for (int i = 0; i < boundViews.size(); i++) {
                Object tv = boundViews.get(i);
                Object task = Hooks.callNoArg(tv, "getTask");
                int idx = tasks != null ? tasks.indexOf(task) : -1;
                if (idx >= 0 && idx < count) {
                    Object startT = currentTransforms.get(idx);
                    Object endT = finalTransforms.get(idx);
                    int dist = Math.abs(idx - focusedIndex);
                    Hooks.invoke(transformMethod, handler,
                            tv, startT, endT, transformModify, trigger,
                            Integer.valueOf(dist), Boolean.valueOf(toGrid));
                    animatedCount++;
                }
            }
            if (tsv instanceof View) {
                ((View) tsv).invalidate();
            }
            if (animatedCount == 0) {
                flushTriggerQuietly(trigger);
            }
            Logx.iLimited("inner.stack.switch", 16,
                    "InnerStackToggle: cross-switch " + oldMode + " -> " + newMode
                            + " animated=" + animatedCount + "/" + taskCount
                            + " focus=" + focusedIndex);
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: handleCrossStackSwitch failed " + oldMode + " -> " + newMode, t);
            try {
                Class<?> animPropsCls = Class.forName(CLS_ANIM_PROPS, false, cl);
                Object immediate = Hooks.getStaticFieldOrNull(animPropsCls, "IMMEDIATE");
                if (immediate != null) {
                    Hooks.call(tsv, "relayoutTaskViews", new Class<?>[]{animPropsCls}, immediate);
                }
            } catch (Throwable ignored) {
            }
            flushTriggerQuietly(trigger);
        }
    }

    private static void syncTaskStackMeasureAndLayout(
            Object rv,
            Object tsv,
            Object newAlg,
            Object taskLayoutState,
            Object stack,
            Class<?> stateCls,
            Class<?> stackCls) {
        if (rv instanceof View && tsv instanceof View) {
            View rvView = (View) rv;
            View tsvView = (View) tsv;
            int rvW = rvView.getMeasuredWidth();
            int rvH = rvView.getMeasuredHeight();
            if (rvW > 0 && rvH > 0) {
                boolean opt = Boolean.TRUE.equals(Hooks.callNoArg(rv, "isRecentsOptEnabled"));
                Object helper = opt ? Hooks.getFieldOrNull(rv, "mTaskLayoutHelper") : null;
                if (opt && helper != null) {
                    Hooks.call(helper, "measureTaskStackView",
                            new Class<?>[]{View.class, int.class, int.class},
                            tsvView, Integer.valueOf(rvW), Integer.valueOf(rvH));
                    Hooks.call(helper, "layoutTaskStackView",
                            new Class<?>[]{View.class, boolean.class, int.class, int.class, int.class, int.class},
                            tsvView, Boolean.TRUE,
                            Integer.valueOf(0), Integer.valueOf(0),
                            Integer.valueOf(rvW), Integer.valueOf(rvH));
                } else {
                    tsvView.measure(
                            View.MeasureSpec.makeMeasureSpec(rvW, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(rvH, View.MeasureSpec.EXACTLY));
                    tsvView.layout(0, 0, rvW, rvH);
                }
                return;
            }
        }
        Object dispRect = Hooks.getFieldOrNull(tsv, "mDisplayRect");
        Object winRect = Hooks.getFieldOrNull(tsv, "mWindowRect");
        if (dispRect instanceof Rect && winRect instanceof Rect) {
            Hooks.call(newAlg, "initialize",
                    new Class<?>[]{stateCls, Rect.class, Rect.class},
                    taskLayoutState, dispRect, winRect);
        }
        Hooks.call(newAlg, "update",
                new Class<?>[]{stateCls, stackCls, boolean.class},
                taskLayoutState, stack, Boolean.FALSE);
        Hooks.callNoArg(tsv, "measureAndLayoutAllTaskViews");
    }

    private static Object findFieldValueByType(Object target, Class<?> expectedType) {
        if (target == null || expectedType == null) {
            return null;
        }
        Class<?> c = target.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (expectedType.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(target);
                        if (v != null) {
                            return v;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    // ==================== 底栏按钮图标 / ViewPool / 折叠态工具 ====================

    private static void fixSeparateBottomActionIcon(
            Object separateActions,
            Class<?> prefsCls,
            Class<?> talkBackCls,
            Class<?> interpCls,
            boolean animate) {
        if (separateActions == null) {
            return;
        }
        try {
            Object rv = Hooks.getFieldOrNull(separateActions, "mRecentsView");
            Object ctxObj = Hooks.getFieldOrNull(separateActions, "mContext");
            Context ctx = (ctxObj instanceof Context) ? (Context) ctxObj : null;

            int mode = -1;
            if (animate && rv != null) {
                Object state = Hooks.callNoArg(rv, "getTaskLayoutState");
                if (state != null) {
                    Object m = Hooks.callNoArg(state, "getLayoutMode");
                    if (m instanceof Integer) {
                        mode = ((Integer) m).intValue();
                    }
                }
            }
            if (mode == -1 && ctx != null) {
                Object prefs = Hooks.callStatic(prefsCls, "getInstance", new Class<?>[]{Context.class}, ctx);
                if (prefs != null) {
                    Object m = Hooks.callNoArg(prefs, "getLayoutMode");
                    if (m instanceof Integer) {
                        mode = ((Integer) m).intValue();
                    }
                }
            }
            if (mode != MODE_STACK) {
                return;
            }

            Object pageObj = Hooks.getFieldOrNull(separateActions, "mPageModeImg");
            Object gridObj = Hooks.getFieldOrNull(separateActions, "mGridModeImg");
            Object containerObj = Hooks.getFieldOrNull(separateActions, "mLayoutModeContainer");
            if (!(pageObj instanceof ImageView) || !(gridObj instanceof ImageView)) {
                return;
            }
            ImageView pageImg = (ImageView) pageObj;
            ImageView gridImg = (ImageView) gridObj;
            pageImg.animate().cancel();
            gridImg.animate().cancel();

            if (animate) {
                Object interpObj = Hooks.getStaticFieldOrNull(interpCls, "ACTION_BTN_TOGGLE");
                Interpolator interp = (interpObj instanceof Interpolator) ? (Interpolator) interpObj : null;
                ViewPropertyAnimator a1 = pageImg.animate().alpha(0.0f).setDuration(150L).setStartDelay(0L);
                ViewPropertyAnimator a2 = gridImg.animate().alpha(1.0f).setDuration(150L).setStartDelay(100L);
                if (interp != null) {
                    a1.setInterpolator(interp);
                    a2.setInterpolator(interp);
                }
                a1.start();
                a2.start();
            } else {
                pageImg.setAlpha(0.0f);
                gridImg.setAlpha(1.0f);
            }

            if (ctx != null && containerObj instanceof View) {
                updateGridTalkBackDesc(ctx, (View) containerObj, talkBackCls);
            }
        } catch (Throwable t) {
            Logx.w("InnerStackToggle: fixSeparateBottomActionIcon failed", t);
        }
    }

    private static void updateGridTalkBackDesc(Context ctx, View container, Class<?> talkBackCls) {
        try {
            int resId = ctx.getResources().getIdentifier(
                    "speech_grid_layout_description", "string", "com.vivo.recents");
            if (resId == 0) {
                resId = ctx.getResources().getIdentifier(
                        "speech_grid_layout_description", "string", ctx.getPackageName());
            }
            if (resId == 0) {
                return;
            }
            String text = ctx.getString(resId);
            if (talkBackCls != null) {
                Object connected = Hooks.callStatic(talkBackCls, "changeConnection",
                        new Class<?>[]{String.class}, text);
                if (connected instanceof CharSequence) {
                    container.setContentDescription((CharSequence) connected);
                } else {
                    container.setContentDescription(text);
                }
                Hooks.callStatic(talkBackCls, "setTalkBackStringToSwitch",
                        new Class<?>[]{View.class}, container);
            } else {
                container.setContentDescription(text);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int purgeMismatchedViews(Object listObj, Class<?> stackedTvCls, boolean wantStack) {
        if (!(listObj instanceof LinkedList<?>)) {
            return 0;
        }
        LinkedList<?> list = (LinkedList<?>) listObj;
        int purged = 0;
        Iterator<?> it = list.iterator();
        while (it.hasNext()) {
            Object item = it.next();
            if (item == null || stackedTvCls.isInstance(item) != wantStack) {
                it.remove();
                purged++;
            }
        }
        return purged;
    }

    private static void setCanonicalMode(Object layoutState, int mode) {
        if (layoutState == null) {
            return;
        }
        if (mode == MODE_STACK) {
            int flags = Hooks.getIntField(layoutState, "mLayoutFlags", 0);
            int cleaned = clearGridBitForStack(flags);
            if (cleaned != flags) {
                Hooks.setField(layoutState, "mLayoutFlags", Integer.valueOf(cleaned));
            }
        }
        Hooks.call(layoutState, "setLayoutMode", new Class<?>[]{int.class}, Integer.valueOf(mode));
    }

    private static void resetTransformList(List<?> list) {
        if (list == null) {
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            Object item = list.get(i);
            if (item != null) {
                try {
                    Hooks.callNoArg(item, "reset");
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Rect copyRect(Rect src) {
        return src != null ? new Rect(src) : new Rect();
    }

    private static void flushTriggerQuietly(Object trigger) {
        if (trigger == null) {
            return;
        }
        try {
            Hooks.callNoArg(trigger, "flushLastDecrementRunnables");
        } catch (Throwable ignored) {
        }
    }

    private static boolean isRecentsInMultiWindow(Object rv) {
        try {
            Object bam = Hooks.getFieldOrNull(rv, "mBaseActivityManager");
            boolean isRecentsAct = bam != null && Boolean.TRUE.equals(Hooks.callNoArg(bam, "isRecentsActivity"));
            if (!isRecentsAct) {
                return false;
            }
            return Boolean.TRUE.equals(Hooks.callNoArg(rv, "isInMultiWindowMode"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isPad(Class<?> versionCls) {
        if (versionCls == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(Hooks.callStatic(versionCls, "isPad", new Class<?>[0]));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isActuallyUnfolded(Class<?> foldCls, Context ctx) {
        Context c = ctx != null ? ctx : OuterScreenGuard.currentApplication();
        try {
            if (c != null && foldCls != null) {
                Object monitor = Hooks.callStatic(foldCls, "getInstance",
                        new Class<?>[]{Context.class}, c);
                if (monitor != null) {
                    return Hooks.getBoolField(monitor, "isMonitorFoldOpen", false);
                }
            }
        } catch (Throwable ignored) {
        }
        return c != null && !OuterScreenGuard.isCurrentDefaultDisplayOuter(c);
    }

    private static Context extractViewContext(Object obj) {
        if (obj instanceof View) {
            return ((View) obj).getContext();
        }
        Object c = Hooks.getFieldOrNull(obj, "mContext");
        return (c instanceof Context) ? (Context) c : OuterScreenGuard.currentApplication();
    }

    private static float getFloatField(Object target, String name, float def) {
        Object v = Hooks.getFieldOrNull(target, name);
        return (v instanceof Float) ? ((Float) v).floatValue() : def;
    }
}
