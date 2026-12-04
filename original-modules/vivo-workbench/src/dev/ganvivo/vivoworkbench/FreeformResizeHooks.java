package dev.ganvivo.vivoworkbench;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.GestureDetector;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedModule;

/**
 * OriginOS 7 折叠屏/直板机小窗无极自由调比例核心 Hook（纯 com.android.systemui / WMShell）。
 * 由原 vivo-freeform-resize 0.1.0 原样整合，共用 SystemUI 进程注入，运行期开关：
 *   settings put global ganvivo_freeform_resize_enabled 1 / 0
 */
final class FreeformResizeHooks {

    private static final String CLS_DRAG_LISTENER =
            "com.android.wm.shell.vivofreeform.caption.drag.DragInputListener";
    private static final String CLS_SCALE_HANDLER =
            "com.android.wm.shell.vivofreeform.caption.drag.scale.ScaleGestureEventHandler";
    private static final String CLS_VEILED_HANDLER =
            "com.android.wm.shell.vivofreeform.caption.drag.scale.VeiledScaleGestureEventHandler";
    private static final String CLS_MINI_HANDLER =
            "com.android.wm.shell.vivofreeform.caption.drag.scale.minifreeform.MiniFreeFormGestureEventHandler";
    private static final String CLS_SCALE_HELPER =
            "com.android.wm.shell.vivofreeform.caption.drag.scale.ScaleHelper";
    private static final String CLS_STATE_CONFIG =
            "com.android.wm.shell.vivofreeform.caption.drag.scale.DragScaleStateConfig";
    private static final String CLS_DEFAULT_SIZE_MGR =
            "com.vivo.smartmultiwindow.utils.FreeformDefaultSizeManage";
    private static final String CLS_FREEFORM_UTIL =
            "android.util.VivoFreeformUtil";
    private static final String CLS_TOUCH_RECEIVER =
            "com.android.wm.shell.vivofreeform.caption.drag.DragInputListener$TaskDragInputEventReceiver";
    private static final String CLS_BASE_DRAG_CALLBACK =
            "com.android.wm.shell.vivofreeform.caption.drag.BaseDragCallback";
    private static final String CLS_TOUCH_AREA =
            "com.android.wm.shell.vivofreeform.caption.view.CaptionTouchRegionHelper$TouchArea";

    /** DragScaleStateConfig.getDragRegion() 编号，见 TouchRegionUtil.TouchAreaToDragRegion：1左 2左下 3底 4右下 5右 7上。 */
    private static final int REGION_BOTTOM = 3;

    /**
     * TaskDragInputEventReceiver.calculateTouchArea 的最近一次结果。
     * ACTION_DOWN 时它在 DragInputListener.isImeTarget 之前被同步调用（同一事件、同一线程），因此读到的一定是本次按下的命中区。
     */
    private static final ThreadLocal<Object> LAST_TOUCH_AREA = new ThreadLocal<Object>();

    private static final Set<Object> MANAGED_HELPERS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Object, Boolean>()));
    private static final Set<Object> MANAGED_HANDLERS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Object, Boolean>()));

    private static final class MiniCheckContext {
        final int dragRegion;
        final int minW;
        final int minH;
        final int rtW;
        final int rtH;

        MiniCheckContext(int dragRegion, int minW, int minH, int rtW, int rtH) {
            this.dragRegion = dragRegion;
            this.minW = minW;
            this.minH = minH;
            this.rtW = rtW;
            this.rtH = rtH;
        }
    }

    private static final ThreadLocal<MiniCheckContext> MINI_CHECK_CTX = new ThreadLocal<MiniCheckContext>();

    private FreeformResizeHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        Class<?> dragListenerCls = Hooks.findClassOrNull(CLS_DRAG_LISTENER, cl);
        Class<?> scaleHandlerCls = Hooks.findClassOrNull(CLS_SCALE_HANDLER, cl);
        Class<?> veiledHandlerCls = Hooks.findClassOrNull(CLS_VEILED_HANDLER, cl);
        Class<?> miniHandlerCls = Hooks.findClassOrNull(CLS_MINI_HANDLER, cl);
        Class<?> scaleHelperCls = Hooks.findClassOrNull(CLS_SCALE_HELPER, cl);
        Class<?> stateConfigCls = Hooks.findClassOrNull(CLS_STATE_CONFIG, cl);
        Class<?> sizeMgrCls = Hooks.findClassOrNull(CLS_DEFAULT_SIZE_MGR, cl);
        Class<?> utilCls = Hooks.findClassOrNull(CLS_FREEFORM_UTIL, cl);

        if (dragListenerCls == null || veiledHandlerCls == null || scaleHelperCls == null || stateConfigCls == null) {
            Logx.d("FreeformResize: WMShell classes missing in " + cl);
            return 0;
        }

        int installed = 0;
        installed += installDragListenerHook(module, dragListenerCls, scaleHandlerCls,
                veiledHandlerCls, miniHandlerCls, utilCls);
        installed += installBoundaryHook(module, scaleHelperCls);
        installed += installChangeBoundsHook(module, scaleHelperCls, stateConfigCls);
        installed += installCalculateFinalSizeHook(module, scaleHelperCls, stateConfigCls);
        installed += installResizeTaskHook(module, veiledHandlerCls);
        if (sizeMgrCls != null) {
            installed += installMiniCriticalHook(module, veiledHandlerCls, sizeMgrCls, stateConfigCls);
        }
        // 7. Hook DragInputListener.isImeTarget(+ 记录 calculateTouchArea 命中区)：
        //    严格手势语义 —— 下两角始终可调比例（键盘弹起亦可），底边始终交给原厂上滑关闭手势
        installed += installStrictEdgeHook(module, dragListenerCls, cl);
        Logx.i("FreeformResize: hooks=" + installed);
        return installed;
    }

    private static int installDragListenerHook(
            XposedModule module,
            Class<?> dragListenerCls,
            final Class<?> scaleHandlerCls,
            final Class<?> veiledHandlerCls,
            final Class<?> miniHandlerCls,
            final Class<?> utilCls) {
        try {
            Constructor<?> dragCtor = Hooks.findCtorByParamCount(dragListenerCls, 9);
            final Constructor<?> veiledCtor = Hooks.findCtorByParamCount(veiledHandlerCls, 7);
            final Constructor<?> miniCtor = miniHandlerCls != null ? Hooks.findCtorByParamCount(miniHandlerCls, 6) : null;
            final Method inDesktopMode = utilCls != null ? Hooks.findMethod(utilCls, "inDesktopMode", int.class) : null;

            Hooks.hook(module, dragCtor, chain -> {
                Object res = chain.proceed();
                try {
                    Object listener = chain.getThisObject();
                    Context ctx = (Context) chain.getArgs().get(0);
                    Object mainHandler = chain.getArgs().get(1);
                    Object bgHandler = chain.getArgs().get(2);
                    int displayId = ((Integer) chain.getArgs().get(4)).intValue();
                    Object syncQueue = chain.getArgs().get(7);
                    Object caption = chain.getArgs().get(8);

                    if (!FeatureSwitches.isEnabled(ctx, FeatureSwitches.KEY_FREEFORM_RESIZE)) {
                        return res;
                    }
                    if (inDesktopMode != null && Boolean.TRUE.equals(Hooks.invoke(inDesktopMode, null, displayId))) {
                        return res;
                    }
                    Object oldCallback = Hooks.getFieldOrNull(listener, "mScaleCallback");
                    if (oldCallback == null || (scaleHandlerCls != null && !scaleHandlerCls.isInstance(oldCallback))) {
                        return res;
                    }
                    Object dragDetector = Hooks.getField(listener, "mDragDetector");
                    Object scaleHelper = Hooks.getField(listener, "mScaleHelper");

                    Object veiled = veiledCtor.newInstance(
                            dragDetector, syncQueue, ctx, caption, scaleHelper, bgHandler, mainHandler);
                    Hooks.setField(listener, "mScaleCallback", veiled);

                    Object oldMini = Hooks.getFieldOrNull(listener, "mMiniScaleCallback");
                    if (miniCtor != null) {
                        Object animCtrl = Hooks.callNoArg(veiled, "getDragScaleAnimationController");
                        Object newMini = miniCtor.newInstance(
                                dragDetector, syncQueue, ctx, caption, scaleHelper, animCtrl);
                        Hooks.setField(listener, "mMiniScaleCallback", newMini);
                        Object gestureListener = Hooks.getFieldOrNull(newMini, "mGestureListener");
                        if (gestureListener instanceof GestureDetector.OnGestureListener) {
                            Hooks.setField(listener, "mGestureDetector",
                                    new GestureDetector(ctx, (GestureDetector.OnGestureListener) gestureListener));
                        }
                    }

                    try {
                        Hooks.callNoArg(oldCallback, "close");
                    } catch (Throwable ignored) {
                    }
                    if (oldMini != null) {
                        try {
                            Hooks.callNoArg(oldMini, "close");
                        } catch (Throwable ignored) {
                        }
                    }

                    MANAGED_HELPERS.add(scaleHelper);
                    MANAGED_HANDLERS.add(veiled);
                    Logx.iLimited("freeform_attach", 10,
                            "FreeformResize: attached handler on display=" + displayId);
                } catch (Throwable t) {
                    Logx.w("FreeformResize: DragInputListener swap failed", t);
                }
                return res;
            });
            return 1;
        } catch (Throwable t) {
            Logx.w("FreeformResize: hook DragInputListener failed", t);
            return 0;
        }
    }

    private static int installBoundaryHook(XposedModule module, Class<?> scaleHelperCls) {
        try {
            Method m = Hooks.findMethod(scaleHelperCls, "getBoundaryDimens",
                    int[].class, Rect.class, int.class, boolean.class);
            Hooks.hook(module, m, chain -> {
                Object helper = chain.getThisObject();
                if (!MANAGED_HELPERS.contains(helper)) {
                    return chain.proceed();
                }
                int[] out = (int[]) chain.getArgs().get(0);
                Rect startRect = (Rect) chain.getArgs().get(1);
                int dragRegion = ((Integer) chain.getArgs().get(2)).intValue();
                boolean miniLauncher = ((Boolean) chain.getArgs().get(3)).booleanValue();

                int[] limits = computeLimits(helper);
                int minW = limits[0];
                int minH = limits[1];
                int maxW = limits[2];
                int maxH = limits[3];
                int curW = startRect != null && startRect.width() > 0 ? startRect.width() : minW;
                int curH = startRect != null && startRect.height() > 0 ? startRect.height() : minH;

                if (miniLauncher) {
                    out[0] = minW;
                    out[1] = minH;
                    out[2] = maxW;
                    out[3] = maxH;
                } else if (dragRegion == 1 || dragRegion == 5) {
                    out[0] = minW;
                    out[1] = curH;
                    out[2] = maxW;
                    out[3] = curH;
                } else if (dragRegion == 3 || dragRegion == 7) {
                    out[0] = curW;
                    out[1] = minH;
                    out[2] = curW;
                    out[3] = maxH;
                } else {
                    out[0] = minW;
                    out[1] = minH;
                    out[2] = maxW;
                    out[3] = maxH;
                }
                return null;
            });
            return 1;
        } catch (Throwable t) {
            Logx.w("FreeformResize: hook getBoundaryDimens failed", t);
            return 0;
        }
    }

    private static int installChangeBoundsHook(
            XposedModule module, Class<?> scaleHelperCls, Class<?> stateConfigCls) {
        try {
            Method m = Hooks.findMethod(scaleHelperCls, "changeBounds",
                    float.class, float.class, stateConfigCls, float.class, float.class);
            Hooks.hook(module, m, chain -> {
                Object helper = chain.getThisObject();
                if (!MANAGED_HELPERS.contains(helper)) {
                    return chain.proceed();
                }
                float dx = ((Float) chain.getArgs().get(0)).floatValue();
                float dy = ((Float) chain.getArgs().get(1)).floatValue();
                Object cfg = chain.getArgs().get(2);

                Rect rt = (Rect) Hooks.callNoArg(cfg, "getDragRtDisplayBounds");
                int dragRegion = ((Integer) Hooks.callNoArg(cfg, "getDragRegion")).intValue();
                if (dragRegion == REGION_BOTTOM) {
                    // 底边不参与缩放（由 installStrictEdgeHook 交给原厂上滑关闭手势）；此处兜底，任何情况下都不改尺寸
                    return Boolean.FALSE;
                }
                int[] b = new int[4];
                Hooks.call(cfg, "getBoundaryDimens", new Class<?>[]{int[].class}, (Object) b);
                int minW = b[0] > 0 ? b[0] : 420;
                int minH = b[1] > 0 ? b[1] : 380;
                int maxW = b[2] > minW ? b[2] : minW + 600;
                int maxH = b[3] > minH ? b[3] : minH + 600;

                int oldL = rt.left, oldT = rt.top, oldR = rt.right, oldB = rt.bottom;
                RectF f = new RectF(rt);

                float hardMinW = Math.max(160f, minW * 0.55f);
                float hardMinH = Math.max(150f, minH * 0.55f);

                if (dragRegion == 1 || dragRegion == 2) {
                    float effDx = dampAxisDelta(f.width(), -dx, minW, maxW) * -1f;
                    f.left += effDx;
                    if (f.right - f.left < hardMinW) {
                        f.left = f.right - hardMinW;
                    }
                } else if (dragRegion == 4 || dragRegion == 5) {
                    float effDx = dampAxisDelta(f.width(), dx, minW, maxW);
                    f.right += effDx;
                    if (f.right - f.left < hardMinW) {
                        f.right = f.left + hardMinW;
                    }
                }

                if (dragRegion == 2 || dragRegion == 3 || dragRegion == 4) {
                    float effDy = dampAxisDelta(f.height(), dy, minH, maxH);
                    f.bottom += effDy;
                    if (f.bottom - f.top < hardMinH) {
                        f.bottom = f.top + hardMinH;
                    }
                } else if (dragRegion == 7) {
                    float effDy = dampAxisDelta(f.height(), -dy, minH, maxH) * -1f;
                    f.top += effDy;
                    if (f.bottom - f.top < hardMinH) {
                        f.top = f.bottom - hardMinH;
                    }
                }

                Rect rounded = new Rect();
                f.round(rounded);
                Hooks.call(cfg, "setDragRtDisplayBounds", new Class<?>[]{Rect.class}, rounded);
                applyFreeFinalSize(helper, cfg, new Rect(rounded), false);

                boolean changed = (oldL != rounded.left || oldT != rounded.top
                        || oldR != rounded.right || oldB != rounded.bottom);
                return Boolean.valueOf(changed);
            });
            return 1;
        } catch (Throwable t) {
            Logx.w("FreeformResize: hook changeBounds failed", t);
            return 0;
        }
    }

    private static int installCalculateFinalSizeHook(
            XposedModule module, Class<?> scaleHelperCls, Class<?> stateConfigCls) {
        try {
            Method m = Hooks.findMethod(scaleHelperCls, "calculateFinalSize",
                    stateConfigCls, Rect.class, boolean.class);
            Hooks.hook(module, m, chain -> {
                Object helper = chain.getThisObject();
                if (!MANAGED_HELPERS.contains(helper)) {
                    return chain.proceed();
                }
                Object cfg = chain.getArgs().get(0);
                Rect outRect = (Rect) chain.getArgs().get(1);
                boolean isEnd = ((Boolean) chain.getArgs().get(2)).booleanValue();
                int level = applyFreeFinalSize(helper, cfg, outRect, isEnd);
                return Integer.valueOf(level);
            });
            return 1;
        } catch (Throwable t) {
            Logx.w("FreeformResize: hook calculateFinalSize failed", t);
            return 0;
        }
    }

    private static int installResizeTaskHook(XposedModule module, Class<?> veiledHandlerCls) {
        try {
            Method m = Hooks.findMethod(veiledHandlerCls, "resizeTask",
                    ActivityManager.RunningTaskInfo.class, Rect.class, Bundle.class, int.class, boolean.class);
            Hooks.hook(module, m, chain -> {
                Object handler = chain.getThisObject();
                if (!MANAGED_HANDLERS.contains(handler)) {
                    return chain.proceed();
                }
                Rect newTaskBounds = (Rect) chain.getArgs().get(1);
                Object reqCfg = Hooks.getFieldOrNull(handler, "mRequestDragConfig");
                if (reqCfg != null && newTaskBounds != null && !newTaskBounds.isEmpty()) {
                    Rect startTask = (Rect) Hooks.callNoArg(reqCfg, "getStartTaskBounds");
                    boolean sizeChanged = startTask == null
                            || Math.abs(startTask.width() - newTaskBounds.width()) >= 2
                            || Math.abs(startTask.height() - newTaskBounds.height()) >= 2;
                    if (sizeChanged) {
                        Hooks.call(reqCfg, "setStartWindowLevel", new Class<?>[]{int.class}, Integer.valueOf(-99));
                        Logx.iLimited("freeform_commit", 20,
                                "FreeformResize: commit taskBounds=" + newTaskBounds);
                    }
                }
                return chain.proceed();
            });
            return 1;
        } catch (Throwable t) {
            Logx.w("FreeformResize: hook resizeTask failed", t);
            return 0;
        }
    }

    private static int installMiniCriticalHook(
            XposedModule module,
            Class<?> veiledHandlerCls,
            Class<?> sizeMgrCls,
            Class<?> stateConfigCls) {
        int count = 0;
        try {
            Method onStateChanged = Hooks.findMethod(veiledHandlerCls, "onDragScaleStateChanged",
                    stateConfigCls, int.class, int.class, float.class, float.class);
            Hooks.hook(module, onStateChanged, chain -> {
                Object handler = chain.getThisObject();
                if (!MANAGED_HANDLERS.contains(handler)) {
                    return chain.proceed();
                }
                Object cfg = chain.getArgs().get(0);
                int dragRegion = ((Integer) Hooks.callNoArg(cfg, "getDragRegion")).intValue();
                int[] b = new int[4];
                Hooks.call(cfg, "getBoundaryDimens", new Class<?>[]{int[].class}, (Object) b);
                Rect rt = (Rect) Hooks.callNoArg(cfg, "getDragRtDisplayBounds");
                MINI_CHECK_CTX.set(new MiniCheckContext(dragRegion, b[0], b[1], rt.width(), rt.height()));
                try {
                    return chain.proceed();
                } finally {
                    MINI_CHECK_CTX.remove();
                }
            });
            count++;

            Method isMini = Hooks.findMethod(sizeMgrCls, "isLessThanFreeformMiniWindowCritical",
                    int.class, int.class, int.class, boolean.class);
            Hooks.hook(module, isMini, chain -> {
                MiniCheckContext mc = MINI_CHECK_CTX.get();
                if (mc == null) {
                    return chain.proceed();
                }
                boolean isCorner = (mc.dragRegion == 2 || mc.dragRegion == 4);
                boolean hitMini = isCorner
                        && mc.minW > 0 && mc.minH > 0
                        && mc.rtW < Math.round(mc.minW * 0.80f)
                        && mc.rtH < Math.round(mc.minH * 0.80f);
                return Boolean.valueOf(hitMini);
            });
            count++;
        } catch (Throwable t) {
            Logx.w("FreeformResize: hook mini critical failed", t);
        }
        return count;
    }

    private static int applyFreeFinalSize(Object helper, Object cfg, Rect outDisplay, boolean isEnd) {
        Rect rt = (Rect) Hooks.callNoArg(cfg, "getDragRtDisplayBounds");
        int dragRegion = ((Integer) Hooks.callNoArg(cfg, "getDragRegion")).intValue();
        if (dragRegion == REGION_BOTTOM) {
            // 底边手势不改尺寸：displayBounds 维持拖拽起始值，并保留 fillInDragScaleStartConfig 写入的
            // dragRtScale / taskBounds，避免收尾时以“同尺寸不同密度”重新下发 setBounds 造成无意义重排。
            // 这里一律回传防御性拷贝，避免与 cfg 内部 Rect 共用同一个对象。
            Rect kept = new Rect(rt);
            if (outDisplay != null) {
                outDisplay.set(kept);
            }
            Hooks.call(cfg, "setResizedDisplayBounds", new Class<?>[]{Rect.class}, new Rect(kept));
            if (isEnd) {
                Logx.iLimited("freeform_bottom", 10, "FreeformResize: bottom edge bounds kept " + kept);
            }
            return windowLevel(kept.width(), kept.height());
        }
        int[] limits = computeLimits(helper);
        int minW = limits[0];
        int minH = limits[1];
        int maxW = limits[2];
        int maxH = limits[3];
        Rect screen = (Rect) Hooks.callNoArg(helper, "getScreenSize");
        int sw = screen != null && screen.width() > 0 ? screen.width() : 1080;
        int sh = screen != null && screen.height() > 0 ? screen.height() : 2400;
        float density = getDensity(helper);

        int w = clamp(rt.width(), minW, maxW);
        int h = clamp(rt.height(), minH, maxH);

        int left, top, right, bottom;
        top = Math.max(Math.round(28f * density), rt.top);
        if (dragRegion == 1 || dragRegion == 2) {
            right = rt.right;
            left = right - w;
        } else {
            left = rt.left;
            right = left + w;
        }
        bottom = top + h;

        int visibleMin = Math.round(72f * density);
        if (right < visibleMin) {
            int shift = visibleMin - right;
            left += shift;
            right += shift;
        } else if (left > sw - visibleMin) {
            int shift = left - (sw - visibleMin);
            left -= shift;
            right -= shift;
        }
        int safeBottom = sh - Math.round(16f * density);
        if (bottom > safeBottom) {
            int availH = safeBottom - top;
            if (availH >= minH) {
                bottom = safeBottom;
                h = bottom - top;
            } else {
                int shift = bottom - safeBottom;
                top = Math.max(Math.round(24f * density), top - shift);
                bottom = top + h;
            }
        }

        Rect finalDisplay = new Rect(left, top, right, bottom);
        if (outDisplay != null) {
            outDisplay.set(finalDisplay);
        }
        Hooks.call(cfg, "setResizedDisplayBounds", new Class<?>[]{Rect.class}, finalDisplay);

        int shortSide = Math.min(sw, sh);
        float baseScale = (shortSide >= 1600) ? 0.82f : 0.72f;
        float sizeRatio = Math.max((float) w / (float) sw, (float) h / (float) sh);
        if (sizeRatio > 0.75f) {
            baseScale = Math.min(0.90f, baseScale + (sizeRatio - 0.75f) * 0.4f);
        }
        float minDimScaleCap = Math.min(w, h) / 680.0f;
        float scale = Math.min(baseScale, Math.max(0.45f, minDimScaleCap));
        scale = Math.max(0.45f, Math.min(0.95f, scale));

        int taskW = Math.max(360, Math.round(w / scale));
        int taskH = Math.max(360, Math.round(h / scale));
        Rect taskBounds = new Rect(0, 0, taskW, taskH);

        Hooks.call(cfg, "setDragRtScale", new Class<?>[]{float.class}, Float.valueOf(scale));
        Hooks.call(cfg, "setTaskBounds", new Class<?>[]{Rect.class}, taskBounds);

        try {
            Object caption = Hooks.getFieldOrNull(helper, "mCaption");
            Object state = Hooks.getFieldOrNull(caption, "mState");
            if (state != null) {
                Hooks.setField(state, "inLandMode", Boolean.valueOf(w > h));
            }
        } catch (Throwable ignored) {
        }

        float aspect = (float) w / (float) Math.max(1, h);
        if (isEnd) {
            Logx.iLimited("freeform_final", 20,
                    "FreeformResize: finalDisplay=" + finalDisplay + " taskBounds=" + taskBounds
                            + " scale=" + String.format("%.3f", Float.valueOf(scale)));
        }
        return windowLevel(w, h);
    }

    private static int windowLevel(int w, int h) {
        float aspect = (float) w / (float) Math.max(1, h);
        return aspect < 0.72f ? 1 : (aspect < 1.15f ? 2 : 3);
    }

    /**
     * 严格手势语义（仅对本模块接管的普通小窗 handler 生效，迷你窗 / 桌面模式 / 原厂 handler 不受影响）：
     * <ul>
     *   <li>下两角 SCALE_LEFT_BOTTOM / SCALE_RIGHT_BOTTOM：isImeTarget 强制 false。
     *       原厂在键盘弹起且本任务为 IME 目标时会吞掉角落触摸，这里放行，使键盘弹起时也能自由调宽高。</li>
     *   <li>底边 SCALE_BOTTOM：isImeTarget 强制 true。TaskDragInputEventReceiver.handleMotionEvent 在 ACTION_DOWN 时
     *       因 !mShouldHandleEvents && isImeTarget && area==SCALE_BOTTOM 置 mCheckUpSlide=true，
     *       VeiledScaleGestureEventHandler.onDragMove 首行即 return（底边绝不缩放），
     *       onDragEnd 走原厂快甩关闭：isSlideFastAndRightDis(速度+位移) && 角度<60° && 终点高于起点 → exitFreeformAnimation；
     *       不满足则按起始尺寸收尾（无反应）。</li>
     *   <li>其余命中区（左右边等）保持原厂判定。</li>
     * </ul>
     */
    private static int installStrictEdgeHook(XposedModule module, Class<?> dragListenerCls, ClassLoader cl) {
        Class<?> receiverCls = Hooks.findClassOrNull(CLS_TOUCH_RECEIVER, cl);
        Class<?> callbackCls = Hooks.findClassOrNull(CLS_BASE_DRAG_CALLBACK, cl);
        Class<?> touchAreaCls = Hooks.findClassOrNull(CLS_TOUCH_AREA, cl);
        if (receiverCls == null || callbackCls == null || touchAreaCls == null) {
            Logx.d("FreeformResize: StrictEdge skipped, receiver=" + receiverCls
                    + " callback=" + callbackCls + " touchArea=" + touchAreaCls);
            return 0;
        }
        try {
            final Object areaBottom = touchAreaCls.getField("SCALE_BOTTOM").get(null);
            final Object areaLeftBottom = touchAreaCls.getField("SCALE_LEFT_BOTTOM").get(null);
            final Object areaRightBottom = touchAreaCls.getField("SCALE_RIGHT_BOTTOM").get(null);

            Method calculateTouchArea = Hooks.findMethod(receiverCls, "calculateTouchArea", float.class, float.class);
            Hooks.hook(module, calculateTouchArea, chain -> {
                Object area = chain.proceed();
                LAST_TOUCH_AREA.set(area);
                return area;
            });

            Method isImeTarget = Hooks.findMethod(dragListenerCls, "isImeTarget", callbackCls);
            Hooks.hook(module, isImeTarget, chain -> {
                Object callback = chain.getArgs().get(0);
                if (!MANAGED_HANDLERS.contains(callback)) {
                    return chain.proceed();
                }
                Object area = LAST_TOUCH_AREA.get();
                if (area == null) {
                    return chain.proceed();
                }
                if (area.equals(areaLeftBottom) || area.equals(areaRightBottom)) {
                    // 角：强制放行。不再调用原实现，避免其内部 DisplayController / IME 查询的副作用与异常。
                    Logx.iLimited("freeform_corner", 10, "FreeformResize: corner resize allowed area=" + area);
                    return Boolean.FALSE;
                }
                if (area.equals(areaBottom)) {
                    // 底边：强制武装原厂上滑关闭手势
                    Logx.iLimited("freeform_bottom_ime", 10, "FreeformResize: bottom up-slide close armed");
                    return Boolean.TRUE;
                }
                return chain.proceed();
            });
            return 2;
        } catch (Throwable t) {
            Logx.w("FreeformResize: hook strict edge (isImeTarget/calculateTouchArea) failed", t);
            return 0;
        }
    }

    private static float dampAxisDelta(float currentSize, float deltaSize, int minSize, int maxSize) {
        if (deltaSize < 0f && currentSize <= minSize) {
            return deltaSize * 0.25f;
        }
        if (deltaSize > 0f && currentSize >= maxSize) {
            return deltaSize * 0.25f;
        }
        return deltaSize;
    }

    private static int[] computeLimits(Object helper) {
        Rect screen = (Rect) Hooks.callNoArg(helper, "getScreenSize");
        int sw = screen != null && screen.width() > 0 ? screen.width() : 1080;
        int sh = screen != null && screen.height() > 0 ? screen.height() : 2400;
        int shortSide = Math.min(sw, sh);
        float density = getDensity(helper);

        int minW = Math.max(Math.round(170f * density), Math.round(shortSide * 0.22f));
        int minH = Math.max(Math.round(150f * density), Math.round(shortSide * 0.18f));
        int maxW = Math.max(minW + 120, Math.round(sw * 0.95f));
        int maxH = Math.max(minH + 120, Math.round(sh * 0.88f));
        return new int[]{minW, minH, maxW, maxH};
    }

    private static float getDensity(Object helper) {
        try {
            Context ctx = (Context) Hooks.getFieldOrNull(helper, "mContext");
            if (ctx != null && ctx.getResources() != null) {
                return ctx.getResources().getDisplayMetrics().density;
            }
        } catch (Throwable ignored) {
        }
        return 3.0f;
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
