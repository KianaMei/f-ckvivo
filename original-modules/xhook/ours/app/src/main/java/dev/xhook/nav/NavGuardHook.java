package dev.xhook.nav;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.xhook.Config;
import dev.xhook.Runtime;
import dev.xhook.filter.TargetCache;

/**
 * 导航守卫、内屏全宽布局与内屏私信/设置分栏：
 * <ol>
 *   <li><b>禁止 5 分钟后台自动弹回首页</b>：Hook {@code tx0#a(List)Z} 恒返回 {@code false}，
 *       同时阻断热返回（{@code WARM_FOREGROUND}）与冷恢复（{@code COLD_RESTORE}）的 {@code JUMP_HOME}，
 *       并对调用方（{@code ba#a} 与 {@code ea.<init>}）做 {@code deoptimize} 防止 ART 内联绕过。</li>
 *   <li><b>内屏右半边嵌套渲染放行</b>：在 {@code android_x_lite_persistent_bottom_nav_enabled}
 *       开启后，将未原生标 {@code k()==true} 的安全侧栏目标页（未订阅 Premium 页 {@code PremiumSignUpArgs}、
 *       {@code SportsLeagueIndexArgs}、{@code PaymentRootArgs}、{@code ScheduledCallsArgs}）
 *       同样放行到右半边 Tab 容器中渲染，保持左侧 72dp 导航栏常驻可见（不触碰任何付费或权限校验，
 *       且显式避开 Grok Tab 与弹窗/浮层页）。</li>
 *   <li><b>内屏内容区全宽铺满 + 解除子页面 600dp 限宽</b>：Hook {@code com.x.main.largescreen.d0#l}，
 *       将内屏布局参数 {@code WithSideColumn(e)} 统一替换为原厂 {@code FullWidth(d.a)}，同时旁路
 *       {@code com.x.compose.core.e1#g/h(Modifier, boolean)} 在个人主页、搜索、探索与媒体页内部的
 *       600dp 二次限宽，使右侧内容区 100% 铺满剩余 728.2dp 宽度。</li>
 *   <li><b>内屏私信（聊天）与设置双栏</b>：X 12.46.1 对私信和设置双栏设了两道高于折叠屏内屏（800.7dp 整窗 /
 *       728.2dp 右区）的平板门槛——{@code e1#f(Composer)} 硬编码 {@code windowWidthDp >= 840}，且私信
 *       {@code j0#invoke} 再次检查 {@code maxWidth >= 760dp}。将 {@code e1#f} 桥接至原厂 600x480
 *       {@code e1#e}（内屏为 true、外屏为 false），并在私信面板测量时将 `[550dp, 760dp)` 的右区可用宽度提升至
 *       {@code DUAL} 阈值、将左会话列表宽度从 360dp 收窄至 310dp（右聊天区 418.2dp）。</li>
 * </ol>
 */
public final class NavGuardHook {
    private static volatile boolean installed;
    private static final ThreadLocal<Boolean> IN_DM_PANELS_BOX = new ThreadLocal<>();

    private NavGuardHook() {
    }

    public static void install(ClassLoader classLoader, TargetCache.Bundle bundle) {
        if (installed) {
            return;
        }
        installed = true;
        if (bundle == null) {
            return;
        }
        boolean jumpHomeHooked = installJumpHomeGuard(classLoader, bundle);
        boolean embedHooked = installExtraRightPaneEmbed(bundle);
        boolean fullWidthHooked = installLargeScreenFullWidth(classLoader, bundle);
        boolean insetBypassHooked = installHorizontalInsetBypass(bundle);
        boolean dmSplitHooked = installLargeScreenDmSplit(classLoader, bundle);
        Runtime.log("NavGuardHook installed: jumpHome=" + jumpHomeHooked
                + " extraEmbed=" + embedHooked
                + " extraClasses=" + bundle.extraEmbedArgsClasses.size()
                + " fullWidth=" + fullWidthHooked
                + " insetBypass=" + insetBypassHooked
                + " dmSplit=" + dmSplitHooked);
    }

    private static boolean installJumpHomeGuard(ClassLoader classLoader, TargetCache.Bundle bundle) {
        Method guard = bundle.jumpHomeGuardMethod;
        if (guard == null) {
            return false;
        }
        guard.setAccessible(true);
        Runtime.deoptimize(guard);
        for (Method caller : bundle.jumpHomeCallers) {
            Runtime.deoptimize(caller);
        }
        if (bundle.rootStackClass != null && classLoader != null) {
            try {
                Class<?> rootCls = Class.forName(bundle.rootStackClass, false, classLoader);
                for (Constructor<?> ctor : rootCls.getDeclaredConstructors()) {
                    Runtime.deoptimize(ctor);
                }
            } catch (Throwable ignored) {
            }
        }
        return Runtime.hook(guard, chain -> {
            if (Runtime.bool(Config.KEY_PREVENT_JUMP_HOME, true)) {
                return Boolean.FALSE;
            }
            return chain.proceed();
        }) != null;
    }

    private static boolean installExtraRightPaneEmbed(TargetCache.Bundle bundle) {
        Method decider = bundle.tabEmbedDeciderMethod;
        if (decider == null || bundle.extraEmbedArgsClasses.isEmpty()) {
            return false;
        }
        final Set<String> allowClasses = Collections.unmodifiableSet(
                new HashSet<>(bundle.extraEmbedArgsClasses));
        decider.setAccessible(true);
        Runtime.deoptimize(decider);
        return Runtime.hook(decider, chain -> {
            Object original = chain.proceed();
            if (Boolean.TRUE.equals(original)) {
                return Boolean.TRUE;
            }
            if (!Runtime.bool(Config.KEY_PERSISTENT_NAV, true)) {
                return original;
            }
            try {
                Object screenArgs = chain.getArg(0);
                Object tabType = chain.getArg(2);
                if (shouldEmbedExtraScreen(screenArgs, tabType, allowClasses)) {
                    return Boolean.TRUE;
                }
            } catch (Throwable ignored) {
            }
            return original;
        }) != null;
    }

    /** 纯函数判定（供单测直接覆盖）：仅放行白名单侧栏整页，排除 Grok Tab。 */
    public static boolean shouldEmbedExtraScreen(Object screenArgs,
                                                 Object tabType,
                                                 Set<String> allowClasses) {
        if (screenArgs == null || allowClasses == null || allowClasses.isEmpty()) {
            return false;
        }
        if (tabType != null && "GROK".equals(String.valueOf(tabType))) {
            return false;
        }
        return allowClasses.contains(screenArgs.getClass().getName());
    }

    private static boolean installLargeScreenFullWidth(ClassLoader classLoader,
                                                       TargetCache.Bundle bundle) {
        Method layoutMethod = bundle.largeScreenLayoutMethod;
        if (layoutMethod == null || bundle.largeScreenFullWidthClass == null || classLoader == null) {
            return false;
        }
        try {
            Class<?> fullWidthCls = Class.forName(bundle.largeScreenFullWidthClass, false, classLoader);
            Object singleton = null;
            for (Field f : fullWidthCls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && f.getType() == fullWidthCls) {
                    f.setAccessible(true);
                    singleton = f.get(null);
                    if (singleton != null) {
                        break;
                    }
                }
            }
            if (singleton == null) {
                return false;
            }
            Class<?>[] ifaces = fullWidthCls.getInterfaces();
            if (ifaces.length == 0) {
                return false;
            }
            Class<?> layoutIface = ifaces[0];
            Class<?>[] params = layoutMethod.getParameterTypes();
            int layoutIdx = -1;
            for (int i = 0; i < params.length; i++) {
                if (params[i] == layoutIface) {
                    layoutIdx = i;
                    break;
                }
            }
            if (layoutIdx < 0) {
                return false;
            }
            final Object fullWidthSingleton = singleton;
            final int targetIdx = layoutIdx;
            layoutMethod.setAccessible(true);
            return Runtime.hook(layoutMethod, chain -> {
                if (shouldForceFullWidth(chain.getArg(targetIdx), fullWidthSingleton,
                        Runtime.bool(Config.KEY_LARGE_SCREEN_FULL_WIDTH, true))) {
                    Object[] args = chain.getArgs().toArray();
                    args[targetIdx] = fullWidthSingleton;
                    return chain.proceed(args);
                }
                return chain.proceed();
            }) != null;
        } catch (Throwable throwable) {
            Runtime.error("largeScreenFullWidth install failed", throwable);
            return false;
        }
    }

    /** 纯函数判定（供单测覆盖）：仅在开关开启且当前非 FullWidth 时替换。 */
    public static boolean shouldForceFullWidth(Object currentLayout,
                                               Object fullWidthSingleton,
                                               boolean enabled) {
        return enabled && fullWidthSingleton != null && currentLayout != fullWidthSingleton;
    }

    /**
     * 旁路 {@code com.x.compose.core.e1#g(Modifier, boolean)} 与 {@code e1#h(Modifier, boolean)}
     * 在个人主页、探索、搜索、媒体页内部的 600dp 二次居中限宽。
     */
    private static boolean installHorizontalInsetBypass(TargetCache.Bundle bundle) {
        if (bundle.horizontalInsetMethods.isEmpty()) {
            return false;
        }
        for (Method caller : bundle.horizontalInsetCallers) {
            Runtime.deoptimize(caller);
        }
        int hooked = 0;
        for (Method m : bundle.horizontalInsetMethods) {
            m.setAccessible(true);
            Runtime.deoptimize(m);
            if (Runtime.hook(m, chain -> {
                if (Runtime.bool(Config.KEY_LARGE_SCREEN_FULL_WIDTH, true)) {
                    Object modifier = chain.getArg(0);
                    if (modifier != null) {
                        return modifier;
                    }
                }
                return chain.proceed();
            }) != null) {
                hooked++;
            }
        }
        return hooked > 0;
    }

    /**
     * 解锁折叠屏内屏（800.7dp 整窗 / 728.2dp 右区）的私信（聊天）左右分栏与设置左右分栏：
     * <ol>
     *   <li>将 {@code com.x.compose.core.e1#f(Composer)} 的 840dp EXPANDED 门槛桥接为原厂
     *       600x480 {@code e1#e(true, e1#a(composer))}（内屏返回 true，外屏返回 false）；</li>
     *   <li>在私信分栏 {@code BoxWithConstraints} 闭包 {@code j0#invoke} 读取 {@code c0#d()}（maxWidth）
     *       时一次性将 {@code [550dp, 760dp)} 提升至 {@code 760dp} 触发 {@code ChildPanelsMode.DUAL}；</li>
     *   <li>将私信双栏左侧会话列表宽度从 360dp 收窄至 310dp（使右侧聊天详情区达到 418.2dp &gt; 400dp）。</li>
     * </ol>
     */
    private static boolean installLargeScreenDmSplit(ClassLoader classLoader,
                                                     TargetCache.Bundle bundle) {
        Method expandedCheck = bundle.windowExpandedCheckMethod;
        Method windowSize = bundle.windowSizeMethod;
        Method mediumCheck = bundle.windowMediumCheckMethod;
        Method dmLambda = bundle.dmPanelsBoxLambdaMethod;
        Method boxMaxW = bundle.boxMaxWidthMethod;
        if (expandedCheck == null || windowSize == null || mediumCheck == null
                || dmLambda == null || boxMaxW == null
                || bundle.dmComponentClass == null || classLoader == null) {
            return false;
        }
        try {
            final Class<?> dmCompCls = Class.forName(bundle.dmComponentClass, false, classLoader);
            final List<Field> lambdaObjFields = new ArrayList<>();
            for (Field f : dmLambda.getDeclaringClass().getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                    f.setAccessible(true);
                    lambdaObjFields.add(f);
                }
            }

            expandedCheck.setAccessible(true);
            windowSize.setAccessible(true);
            mediumCheck.setAccessible(true);
            Runtime.deoptimize(expandedCheck);
            for (Method caller : bundle.windowExpandedCallers) {
                Runtime.deoptimize(caller);
            }
            boolean gate1 = Runtime.hook(expandedCheck, chain -> {
                if (Runtime.bool(Config.KEY_LARGE_SCREEN_DM_SPLIT, true)) {
                    try {
                        Object composer = chain.getArg(0);
                        Object sizeObj = windowSize.invoke(null, composer);
                        if (sizeObj != null) {
                            Object isMedium = mediumCheck.invoke(null, Boolean.TRUE, sizeObj);
                            if (isMedium instanceof Boolean) {
                                return isMedium;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return chain.proceed();
            }) != null;

            dmLambda.setAccessible(true);
            boxMaxW.setAccessible(true);
            Runtime.deoptimize(dmLambda);
            Runtime.deoptimize(boxMaxW);

            boolean gate2Lambda = Runtime.hook(dmLambda, chain -> {
                boolean active = Runtime.bool(Config.KEY_LARGE_SCREEN_DM_SPLIT, true)
                        && isDmPanelsLambda(chain.getThisObject(), dmCompCls, lambdaObjFields);
                if (!active) {
                    return chain.proceed();
                }
                IN_DM_PANELS_BOX.set(Boolean.TRUE);
                try {
                    return chain.proceed();
                } finally {
                    IN_DM_PANELS_BOX.set(Boolean.FALSE);
                }
            }) != null;

            boolean gate2Box = Runtime.hook(boxMaxW, chain -> {
                if (!Boolean.TRUE.equals(IN_DM_PANELS_BOX.get())) {
                    return chain.proceed();
                }
                IN_DM_PANELS_BOX.set(Boolean.FALSE);
                Object raw = chain.proceed();
                if (raw instanceof Float) {
                    return coerceDmBoxMaxWidth((Float) raw, true);
                }
                return raw;
            }) != null;

            if (bundle.panelsLayoutMethod != null) {
                installDmLeftPaneWidthTuner(bundle.panelsLayoutMethod);
            }
            return gate1 && gate2Lambda && gate2Box;
        } catch (Throwable throwable) {
            Runtime.error("largeScreenDmSplit install failed", throwable);
            return false;
        }
    }

    private static void installDmLeftPaneWidthTuner(Method panelsLayoutMethod) {
        try {
            Field widthField = null;
            for (Field f : panelsLayoutMethod.getDeclaringClass().getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == float.class) {
                    f.setAccessible(true);
                    widthField = f;
                    break;
                }
            }
            if (widthField == null) {
                return;
            }
            final Field targetField = widthField;
            panelsLayoutMethod.setAccessible(true);
            Runtime.deoptimize(panelsLayoutMethod);
            Runtime.hook(panelsLayoutMethod, chain -> {
                if (Runtime.bool(Config.KEY_LARGE_SCREEN_DM_SPLIT, true)) {
                    try {
                        Object self = chain.getThisObject();
                        if (self != null) {
                            float cur = targetField.getFloat(self);
                            float tuned = adjustDmLeftPaneWidth(cur, true);
                            if (tuned != cur) {
                                targetField.setFloat(self, tuned);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {
        }
    }

    /** 纯函数判定（供单测覆盖）：识别持有私信分栏组件 {@code com.x.dm.tab.pane.h} 的 R8 合并闭包实例。 */
    public static boolean isDmPanelsLambda(Object lambdaInstance,
                                           Class<?> dmComponentClass,
                                           List<Field> objectFields) {
        if (lambdaInstance == null || dmComponentClass == null || objectFields == null) {
            return false;
        }
        for (Field f : objectFields) {
            try {
                Object val = f.get(lambdaInstance);
                if (dmComponentClass.isInstance(val)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** 纯函数判定（供单测覆盖）：将折叠屏内屏私信右半区可用宽度 [550dp, 760dp) 提升至 DUAL 门槛 760dp。 */
    public static float coerceDmBoxMaxWidth(float widthDp, boolean enabled) {
        if (enabled && widthDp >= 550.0f && widthDp < 760.0f) {
            return 760.0f;
        }
        return widthDp;
    }

    /** 纯函数判定（供单测覆盖）：将私信双栏默认 360dp 左会话列表宽度收窄至 310dp，为右侧聊天留出 >400dp 空间。 */
    public static float adjustDmLeftPaneWidth(float currentWidthDp, boolean enabled) {
        if (enabled && Math.abs(currentWidthDp - 360.0f) < 0.5f) {
            return 310.0f;
        }
        return currentWidthDp;
    }
}
