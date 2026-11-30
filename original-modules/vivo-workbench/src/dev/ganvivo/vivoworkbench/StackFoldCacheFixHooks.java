package dev.ganvivo.vivoworkbench;

import android.graphics.Rect;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedModule;

/**
 * 修复「内屏开启堆叠最近任务（layout_mode_inner=128）」后，内外屏切换导致卡片严重右偏的原生缓存缺陷。
 *
 * 根因（QuickstepPlugin 17.0.0.214 反编译实证）：
 * 1. 内外屏同为堆叠态（128）后，折合/展开触发 RecentsView.onFoldedStateChanged() 时，
 *    TaskStackView.onLayoutModeChanged() 因 mIsStackMode == zIsStackMode（true == true）直接 return，
 *    不再重建 StackingTaskStackLayoutAlgorithm 实例；
 * 2. RecentsView 紧接着调用 mLayoutAlgorithm.clearCachedWindowSize()，但父类
 *    TaskStackLayoutAlgorithm.clearCachedWindowSize() 只清空了 mLayoutWindowRects /
 *    mTaskLayoutParamsMap / mCachedCalculators，子类 StackingTaskStackLayoutAlgorithm 未覆写该方法，
 *    其私有缓存 mStackedTaskMetaDataMap（键为不含屏宽与折叠态的 TaskLayoutState）永远不会清空；
 * 3. 结果在内屏（2312px）算出的 peekWidth≈1239px / screenEdgeDistance≈567px 被直接带到外屏（1120px）使用，
 *    使当前应用在进入后台时被弹到 1800px+ 远超外屏右边界（外屏先初始化展开到内屏时也会反向偏挤）。
 *
 * 修复策略（纯 QuickstepPlugin 进程内双保险，零 system_server Hook）：
 * - Hook TaskStackLayoutAlgorithm.clearCachedWindowSize()：若 this 为 StackingTaskStackLayoutAlgorithm，
 *   同步清空 mStackedTaskMetaDataMap；
 * - Hook TaskStackLayoutAlgorithm.initialize(TaskLayoutState, Rect, Rect)：若 windowRect 宽高相对上次发生变化，
 *   提前清空 mStackedTaskMetaDataMap，覆盖旋转/分屏/未走 clearCachedWindowSize 的尺寸变化路径。
 */
final class StackFoldCacheFixHooks {

    private static final String CLS_BASE_ALG =
            "com.vivo.recents.recents.layoutalg.TaskStackLayoutAlgorithm";
    private static final String CLS_STACK_ALG =
            "com.vivo.recents.recents.layoutalg.StackingTaskStackLayoutAlgorithm";
    private static final String FIELD_STACK_META_MAP = "mStackedTaskMetaDataMap";

    private static final WeakHashMap<Object, Long> LAST_WINDOW_DIM = new WeakHashMap<Object, Long>();

    private StackFoldCacheFixHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        Class<?> baseAlgCls = Hooks.findClassOrNull(CLS_BASE_ALG, cl);
        final Class<?> stackAlgCls = Hooks.findClassOrNull(CLS_STACK_ALG, cl);
        if (baseAlgCls == null || stackAlgCls == null) {
            Logx.d("StackCacheFix: layout algorithm classes not visible in this ClassLoader, skip");
            return 0;
        }

        int installed = 0;

        // 1. Hook TaskStackLayoutAlgorithm.clearCachedWindowSize()
        try {
            Method clearMethod = Hooks.findMethod(baseAlgCls, "clearCachedWindowSize");
            Hooks.hook(module, clearMethod, chain -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self != null && stackAlgCls.isInstance(self)) {
                    int cleared = clearStackedMetaCache(self);
                    synchronized (LAST_WINDOW_DIM) {
                        LAST_WINDOW_DIM.remove(self);
                    }
                    if (cleared > 0) {
                        Logx.iLimited("recents.stack.clear", 16,
                                "StackCacheFix: cleared mStackedTaskMetaDataMap entries=" + cleared
                                        + " on clearCachedWindowSize");
                    }
                }
                return result;
            });
            Logx.d("StackCacheFix: hooked TaskStackLayoutAlgorithm.clearCachedWindowSize()");
            installed++;
        } catch (Throwable t) {
            Logx.w("StackCacheFix: hook clearCachedWindowSize failed", t);
        }

        // 2. Hook TaskStackLayoutAlgorithm.initialize(TaskLayoutState, Rect, Rect)
        try {
            Method initMethod = Hooks.findMethodByParamCount(baseAlgCls, "initialize", 3);
            Hooks.hook(module, initMethod, chain -> {
                Object self = chain.getThisObject();
                if (self != null && stackAlgCls.isInstance(self) && chain.getArgs().size() >= 3) {
                    Object rectObj = chain.getArg(2);
                    if (rectObj instanceof Rect) {
                        Rect winRect = (Rect) rectObj;
                        int w = winRect.width();
                        int h = winRect.height();
                        if (w > 0 && h > 0) {
                            long packed = packDim(w, h);
                            boolean changed;
                            synchronized (LAST_WINDOW_DIM) {
                                Long prev = LAST_WINDOW_DIM.get(self);
                                changed = (prev != null && prev.longValue() != packed);
                                LAST_WINDOW_DIM.put(self, Long.valueOf(packed));
                            }
                            if (changed) {
                                int cleared = clearStackedMetaCache(self);
                                if (cleared > 0) {
                                    Logx.iLimited("recents.stack.resize", 16,
                                            "StackCacheFix: cleared mStackedTaskMetaDataMap entries=" + cleared
                                                    + " on window resize -> " + w + "x" + h);
                                }
                            }
                        }
                    }
                }
                return chain.proceed();
            });
            Logx.d("StackCacheFix: hooked TaskStackLayoutAlgorithm.initialize(3)");
            installed++;
        } catch (Throwable t) {
            Logx.w("StackCacheFix: hook initialize failed", t);
        }

        Logx.i("StackCacheFix hooks installed count=" + installed);
        return installed;
    }

    static long packDim(int width, int height) {
        return (((long) width) << 32) | (height & 0xffffffffL);
    }

    private static int clearStackedMetaCache(Object stackAlg) {
        try {
            Object raw = Hooks.getFieldOrNull(stackAlg, FIELD_STACK_META_MAP);
            if (raw instanceof Map<?, ?>) {
                Map<?, ?> map = (Map<?, ?>) raw;
                int size = map.size();
                if (size > 0) {
                    map.clear();
                }
                return size;
            }
        } catch (Throwable t) {
            Logx.w("StackCacheFix: clear mStackedTaskMetaDataMap failed", t);
        }
        return 0;
    }
}
