package dev.xhook.nav;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.xhook.Config;
import dev.xhook.Runtime;
import dev.xhook.filter.TargetCache;

/**
 * 永久浏览历史采集 + 原生入口注入：
 * <ul>
 *   <li><b>无上限永久采集</b>：拦截根栈与 Tab 内导航（{@code ea#v} / {@code o#F} / {@code o#I} /
 *       {@code o#D0}），自动提取帖子详情（作者、@用户名、正文摘要、URL）与用户主页并异步写入
 *       {@link HistoryStore}（{@code databases/xhook_browsing_history.db}）；</li>
 *   <li><b>内屏 72dp 左侧栏原生入口</b>：向 {@code d0#i} 的快捷列表插入基于 X 原生模型
 *       {@code u(sentinelPp, y0("浏览历史"))} 的条目，并由 {@code d0#o} 返回 X 内置矢量图标
 *       {@code drawable/ic_vector_history}；点击经 {@code b0#i} 拦截弹出 {@link HistorySheet}；</li>
 *   <li><b>外屏左滑抽屉原生入口</b>：向 {@code drawerItems} 返回列表插入 {@code k0(y0("浏览历史"))}
 *       （内屏“更多”菜单自动过滤 {@code k0}，不会重复），图标由 {@code a0#g} 返回同款矢量时钟，
 *       点击经 {@code b0#k} 拦截关闭抽屉并弹出 {@link HistorySheet}；</li>
 *   <li><b>点击直达</b>：优先调用实时捕获的 X 内部路由器 {@code sp#g(url, false)}，内屏直接渲染在右半边。</li>
 * </ul>
 */
public final class HistoryHook {
    private static final String HISTORY_LABEL = "浏览历史";
    private static final String SIDEBAR_HISTORY_SLOT_KEY = "xhook_history_sidebar_slot";
    private static volatile Handler mainHandler;

    private static volatile boolean installed;
    private static WeakReference<Activity> foregroundActivity = new WeakReference<>(null);
    private static WeakReference<Object> activeRouter = new WeakReference<>(null);
    private static volatile Method routerOpenUrlMethod;
    private static volatile Field drawerRouterField;
    private static volatile Field drawerEventBusField;
    private static volatile Method eventBusEmitMethod;
    private static volatile Object drawerCloseEvent;
    private static volatile boolean drawerCloseResolved;

    private static volatile Object sentinelPp;
    private static volatile Object sentinelSidebarEntry;
    private static volatile Object sentinelDrawerItem;
    private static volatile Object historyIcon;

    private static List<?> lastSidebarSource;
    private static List<Object> lastSidebarAugmented;

    private HistoryHook() {
    }

    public static void install(Context context, ClassLoader classLoader, TargetCache.Bundle bundle) {
        if (installed) {
            return;
        }
        installed = true;
        if (context == null || classLoader == null || bundle == null) {
            return;
        }

        Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        HistoryStore store = HistoryStore.get(app);
        trackActivities(app);

        Class<?> postDetailBase = loadClass(bundle.postDetailBaseClass, classLoader);
        Class<?> userProfileArgs = loadClass(bundle.userProfileArgsClass, classLoader);
        Class<?> videoTabArgs = loadClass(bundle.videoTabArgsClass, classLoader);
        Class<?> mediaGalleryArgs = loadClass(bundle.mediaGalleryArgsClass, classLoader);
        Class<?> linkWithPostArgs = loadClass(bundle.linkWithPostDetailArgsClass, classLoader);

        int navHooked = installNavigationRecorders(bundle, store,
                postDetailBase, userProfileArgs, videoTabArgs, mediaGalleryArgs, linkWithPostArgs);
        boolean entriesReady = prepareSentinelsAndIcon(app, classLoader, bundle);
        boolean sidebarHooked = entriesReady && installSidebarHooks(classLoader, bundle, store);
        boolean drawerHooked = entriesReady && installDrawerHooks(bundle, store);

        Runtime.log("HistoryHook installed: nav=" + navHooked
                + " sidebar=" + sidebarHooked
                + " drawer=" + drawerHooked);
    }

    private static int installNavigationRecorders(TargetCache.Bundle bundle,
                                                  HistoryStore store,
                                                  Class<?> postDetailBase,
                                                  Class<?> userProfileArgs,
                                                  Class<?> videoTabArgs,
                                                  Class<?> mediaGalleryArgs,
                                                  Class<?> linkWithPostArgs) {
        if (store == null || (postDetailBase == null && userProfileArgs == null
                && videoTabArgs == null && mediaGalleryArgs == null)) {
            return 0;
        }
        int hooked = 0;
        for (Method method : bundle.navPushMethods) {
            if (method == null) {
                continue;
            }
            method.setAccessible(true);
            final boolean isListArg = method.getParameterCount() >= 1
                    && method.getParameterTypes()[0] == List.class;
            if (Runtime.hook(method, chain -> {
                try {
                    captureRouter(chain.getThisObject());
                    if (Runtime.bool(Config.KEY_BROWSING_HISTORY, true)) {
                        Object arg0 = chain.getArg(0);
                        long now = System.currentTimeMillis();
                        if (isListArg && arg0 instanceof List) {
                            List<?> list = (List<?>) arg0;
                            for (int i = 0; i < list.size(); i++) {
                                recordScreenArg(list.get(i), postDetailBase, userProfileArgs,
                                        videoTabArgs, mediaGalleryArgs, linkWithPostArgs, store, now);
                            }
                        } else {
                            recordScreenArg(arg0, postDetailBase, userProfileArgs,
                                    videoTabArgs, mediaGalleryArgs, linkWithPostArgs, store, now);
                        }
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            }) != null) {
                hooked++;
            }
        }
        return hooked;
    }

    private static void recordScreenArg(Object screenArg,
                                        Class<?> postDetailBase,
                                        Class<?> userProfileArgs,
                                        Class<?> videoTabArgs,
                                        Class<?> mediaGalleryArgs,
                                        Class<?> linkWithPostArgs,
                                        HistoryStore store,
                                        long now) {
        if (screenArg == null || screenArg == sentinelPp) {
            return;
        }
        HistoryRecord record = HistoryExtractor.extract(screenArg,
                postDetailBase, userProfileArgs, videoTabArgs, mediaGalleryArgs, linkWithPostArgs, now);
        if (record != null) {
            store.recordAsync(record);
        }
    }

    private static boolean prepareSentinelsAndIcon(Context app,
                                                   ClassLoader classLoader,
                                                   TargetCache.Bundle bundle) {
        try {
            Class<?> commerceStateCls = loadClass(bundle.drawerStateCommerceClass, classLoader);
            if (commerceStateCls == null) {
                return false;
            }
            Constructor<?> stateCtor = commerceStateCls.getDeclaredConstructor(String.class);
            stateCtor.setAccessible(true);
            Object sentinelState = stateCtor.newInstance(HISTORY_LABEL);

            // 图标对象：new com.x.icons.b(R.drawable.ic_vector_history)
            Class<?> iconCls = null;
            if (bundle.sidebarIconMethod != null) {
                iconCls = bundle.sidebarIconMethod.getReturnType();
            } else if (bundle.drawerIconMethod != null) {
                iconCls = bundle.drawerIconMethod.getReturnType();
            }
            if (iconCls != null) {
                int resId = app.getResources().getIdentifier(
                        "ic_vector_history", "drawable", app.getPackageName());
                if (resId == 0) {
                    resId = app.getResources().getIdentifier(
                            "ic_vector_clock", "drawable", app.getPackageName());
                }
                if (resId != 0) {
                    historyIcon = instantiateIcon(iconCls, resId);
                }
            }

            // 外屏左滑抽屉条目：new k0(y0("浏览历史"))
            Class<?> drawerPremiumCls = loadClass(bundle.drawerPremiumItemClass, classLoader);
            if (drawerPremiumCls != null) {
                Constructor<?> k0Ctor = findSingleArgCtor(drawerPremiumCls, sentinelState.getClass());
                if (k0Ctor != null) {
                    sentinelDrawerItem = k0Ctor.newInstance(sentinelState);
                }
            }

            // 内屏 72dp 左侧栏条目：new u(sentinelPpProxy, y0("浏览历史"))
            Class<?> ppIface = loadClass(bundle.screenArgsInterface, classLoader);
            Class<?> sidebarPremiumCls = loadClass(bundle.sidebarEntryPremiumClass, classLoader);
            if (ppIface != null && ppIface.isInterface() && sidebarPremiumCls != null) {
                Object proxy = Proxy.newProxyInstance(classLoader, new Class<?>[]{ppIface},
                        (p, m, args) -> {
                            String name = m.getName();
                            if ("equals".equals(name)) {
                                return args != null && args.length == 1 && p == args[0];
                            }
                            if ("hashCode".equals(name)) {
                                return 0x58484953;
                            }
                            if ("toString".equals(name)) {
                                return "XHookHistorySentinelArgs";
                            }
                            Class<?> ret = m.getReturnType();
                            if (ret == boolean.class) {
                                return Boolean.FALSE;
                            }
                            if (ret == int.class) {
                                return 0;
                            }
                            if (ret == long.class) {
                                return 0L;
                            }
                            return null;
                        });
                Constructor<?> uCtor = findTwoArgCtor(sidebarPremiumCls, ppIface, sentinelState.getClass());
                if (uCtor != null) {
                    sentinelPp = proxy;
                    sentinelSidebarEntry = uCtor.newInstance(proxy, sentinelState);
                }
            }
            return sentinelSidebarEntry != null || sentinelDrawerItem != null;
        } catch (Throwable throwable) {
            Runtime.error("HistoryHook sentinel init failed", throwable);
            return false;
        }
    }

    private static boolean installSidebarHooks(ClassLoader classLoader,
                                               TargetCache.Bundle bundle,
                                               HistoryStore store) {
        if (sentinelSidebarEntry == null || sentinelPp == null
                || bundle.sidebarRenderMethod == null
                || bundle.drawerPushMethod == null) {
            return false;
        }
        int listIdx = findParamIndex(bundle.sidebarRenderMethod, List.class);
        if (listIdx < 0) {
            return false;
        }

        // 先挂 Subcompose 槽位 key 去重代理（h0#b）：未挂上时绝不注入第二个 u，避免 Compose 重复 Key 崩溃
        if (!installSidebarSubcomposeKeyHook(classLoader, bundle)) {
            return false;
        }

        boolean renderHooked = Runtime.hook(bundle.sidebarRenderMethod, chain -> {
            if (!Runtime.bool(Config.KEY_BROWSING_HISTORY, true)) {
                return chain.proceed();
            }
            try {
                Object raw = chain.getArg(listIdx);
                if (raw instanceof List) {
                    List<?> orig = (List<?>) raw;
                    if (!containsIdentity(orig, sentinelSidebarEntry)) {
                        Object[] args = chain.getArgs().toArray();
                        args[listIdx] = augmentSidebarList(orig, sentinelSidebarEntry);
                        return chain.proceed(args);
                    }
                }
            } catch (Throwable ignored) {
            }
            return chain.proceed();
        }) != null;

        // 同时对 d0#l 做 deoptimize 并兜底注入 List，避免 ART 内联 d0#i 漏掉入口
        if (bundle.largeScreenLayoutMethod != null) {
            Runtime.deoptimize(bundle.largeScreenLayoutMethod);
            int layoutListIdx = findParamIndex(bundle.largeScreenLayoutMethod, List.class);
            if (layoutListIdx >= 0) {
                Runtime.hook(bundle.largeScreenLayoutMethod, chain -> {
                    if (!Runtime.bool(Config.KEY_BROWSING_HISTORY, true)) {
                        return chain.proceed();
                    }
                    try {
                        Object raw = chain.getArg(layoutListIdx);
                        if (raw instanceof List) {
                            List<?> orig = (List<?>) raw;
                            if (!containsIdentity(orig, sentinelSidebarEntry)) {
                                Object[] args = chain.getArgs().toArray();
                                args[layoutListIdx] = augmentSidebarList(orig, sentinelSidebarEntry);
                                return chain.proceed(args);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
            }
        }

        if (bundle.sidebarIconMethod != null && historyIcon != null) {
            Runtime.deoptimize(bundle.sidebarIconMethod);
            for (Method caller : bundle.sidebarIconCallers) {
                Runtime.deoptimize(caller);
            }
            Runtime.hook(bundle.sidebarIconMethod, chain -> {
                if (chain.getArg(0) == sentinelSidebarEntry) {
                    return historyIcon;
                }
                return chain.proceed();
            });
        }

        boolean clickHooked = Runtime.hook(bundle.drawerPushMethod, chain -> {
            captureRouterFromDrawer(chain.getThisObject());
            if (chain.getArg(0) == sentinelPp) {
                openHistorySheet(store);
                return null;
            }
            return chain.proceed();
        }) != null;

        return renderHooked && clickHooked;
    }

    /**
     * 修复 X {@code h0#b} 按 {@code e0.a.getClass()} 生成 Subcompose slotId 导致的重复 key 崩溃：
     * 仅对本模块的 {@link #sentinelSidebarEntry} 包装 {@code SubcomposeMeasureScope} 接口代理，
     * 将其 {@code subcompose(slotId, content)} 的 slotId 替换为唯一常量 {@link #SIDEBAR_HISTORY_SLOT_KEY}，
     * 原生所有条目零开销直通。
     */
    private static boolean installSidebarSubcomposeKeyHook(ClassLoader classLoader,
                                                           TargetCache.Bundle bundle) {
        Method subcomposeCaller = bundle.sidebarSubcomposeMethod;
        if (subcomposeCaller == null || bundle.sidebarEntryWrapperClass == null || classLoader == null) {
            return false;
        }
        try {
            Class<?> e0Cls = Class.forName(bundle.sidebarEntryWrapperClass, false, classLoader);
            Class<?> uCls = sentinelSidebarEntry.getClass();
            Field entryField = null;
            for (Field f : e0Cls.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType().isAssignableFrom(uCls)) {
                    f.setAccessible(true);
                    entryField = f;
                    break;
                }
            }
            if (entryField == null) {
                return false;
            }
            Class<?> scopeIface = subcomposeCaller.getParameterTypes()[0];
            if (!scopeIface.isInterface()) {
                return false;
            }
            Method subcomposeMethod = null;
            for (Method m : scopeIface.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 2 && p[0] == Object.class && List.class.isAssignableFrom(m.getReturnType())) {
                    subcomposeMethod = m;
                    break;
                }
            }
            if (subcomposeMethod == null) {
                return false;
            }

            final Field targetEntryField = entryField;
            final Method targetSubcompose = subcomposeMethod;
            final Class<?> targetScopeIface = scopeIface;
            subcomposeCaller.setAccessible(true);
            Runtime.deoptimize(subcomposeCaller);
            for (Method caller : bundle.sidebarSubcomposeCallers) {
                Runtime.deoptimize(caller);
            }
            return Runtime.hook(subcomposeCaller, chain -> {
                try {
                    Object g0Var = chain.getArg(3);
                    if (g0Var != null && e0Cls.isInstance(g0Var)
                            && targetEntryField.get(g0Var) == sentinelSidebarEntry) {
                        Object origScope = chain.getArg(0);
                        if (origScope != null) {
                            Object proxyScope = wrapSubcomposeScope(
                                    targetScopeIface, origScope, targetSubcompose);
                            Object[] args = chain.getArgs().toArray();
                            args[0] = proxyScope;
                            return chain.proceed(args);
                        }
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            }) != null;
        } catch (Throwable throwable) {
            Runtime.error("HistoryHook subcompose key hook failed", throwable);
            return false;
        }
    }

    /** 公共纯工厂（供 JVM 单测覆盖）：包装 SubcomposeMeasureScope 并仅改写 subcompose 的 slotId。 */
    public static Object wrapSubcomposeScope(Class<?> scopeIface,
                                             Object delegate,
                                             Method subcomposeMethod) {
        return Proxy.newProxyInstance(
                scopeIface.getClassLoader(),
                new Class<?>[]{scopeIface},
                (proxy, method, args) -> {
                    try {
                        if (method.equals(subcomposeMethod) && args != null && args.length == 2) {
                            return method.invoke(delegate, SIDEBAR_HISTORY_SLOT_KEY, args[1]);
                        }
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException ite) {
                        throw ite.getTargetException();
                    }
                });
    }

    private static boolean installDrawerHooks(TargetCache.Bundle bundle, HistoryStore store) {
        if (sentinelDrawerItem == null
                || bundle.drawerItemsMethod == null
                || bundle.drawerClickMethod == null) {
            return false;
        }

        boolean listHooked = Runtime.hook(bundle.drawerItemsMethod, chain -> {
            Object result = chain.proceed();
            if (!Runtime.bool(Config.KEY_BROWSING_HISTORY, true) || !(result instanceof List)) {
                return result;
            }
            try {
                List<?> orig = (List<?>) result;
                if (containsIdentity(orig, sentinelDrawerItem)) {
                    return result;
                }
                List<Object> out = new ArrayList<>(orig.size() + 1);
                int insertAt = findDrawerInsertIndex(orig);
                for (int i = 0; i < orig.size(); i++) {
                    out.add(orig.get(i));
                    if (i == insertAt) {
                        out.add(sentinelDrawerItem);
                    }
                }
                if (insertAt < 0) {
                    out.add(sentinelDrawerItem);
                }
                return out;
            } catch (Throwable ignored) {
                return result;
            }
        }) != null;

        if (bundle.drawerIconMethod != null && historyIcon != null) {
            Runtime.deoptimize(bundle.drawerIconMethod);
            for (Method caller : bundle.drawerIconCallers) {
                Runtime.deoptimize(caller);
            }
            Runtime.hook(bundle.drawerIconMethod, chain -> {
                if (chain.getArg(0) == sentinelDrawerItem) {
                    return historyIcon;
                }
                return chain.proceed();
            });
        }

        boolean clickHooked = Runtime.hook(bundle.drawerClickMethod, chain -> {
            Object drawerComponent = chain.getThisObject();
            captureRouterFromDrawer(drawerComponent);
            if (chain.getArg(0) == sentinelDrawerItem) {
                tryCloseDrawer(drawerComponent);
                openHistorySheet(store);
                return null;
            }
            return chain.proceed();
        }) != null;

        return listHooked && clickHooked;
    }

    /** 插入到“书签/历史”项正下方；找不到时插入到“设置”正上方。 */
    private static int findDrawerInsertIndex(List<?> items) {
        int settingsIdx = -1;
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            if (item == null) {
                continue;
            }
            String s = String.valueOf(item);
            if (s.startsWith("Bookmarks") || s.contains("showsHistory=")) {
                return i;
            }
            if (settingsIdx < 0 && s.startsWith("Settings")) {
                settingsIdx = i;
            }
        }
        return settingsIdx > 0 ? settingsIdx - 1 : -1;
    }

    private static synchronized List<Object> augmentSidebarList(List<?> orig, Object entry) {
        if (lastSidebarSource != null && lastSidebarAugmented != null
                && sameElements(lastSidebarSource, orig)) {
            return lastSidebarAugmented;
        }
        List<Object> copy = new ArrayList<>(orig.size() + 1);
        int insertIdx = Math.min(1, orig.size());
        for (int i = 0; i < orig.size(); i++) {
            if (i == insertIdx) {
                copy.add(entry);
            }
            copy.add(orig.get(i));
        }
        if (insertIdx >= orig.size()) {
            copy.add(entry);
        }
        lastSidebarSource = new ArrayList<>(orig);
        lastSidebarAugmented = Collections.unmodifiableList(copy);
        return lastSidebarAugmented;
    }

    private static boolean sameElements(List<?> a, List<?> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsIdentity(List<?> list, Object target) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == target) {
                return true;
            }
        }
        return false;
    }

    private static void openHistorySheet(HistoryStore store) {
        Activity activity = foregroundActivity.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        HistorySheet.show(activity, store, HistoryHook::navigateToUrl);
    }

    private static void navigateToUrl(Activity activity, String url) {
        if (url == null || url.isEmpty()) {
            return;
        }
        Handler h = mainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            mainHandler = h;
        }
        h.post(() -> {
            Object router = activeRouter.get();
            Method openMethod = routerOpenUrlMethod;
            if (router != null && openMethod != null) {
                try {
                    Object handled = openMethod.invoke(router, url, Boolean.FALSE);
                    if (Boolean.TRUE.equals(handled)) {
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (activity != null && !activity.isFinishing()) {
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    intent.setPackage(activity.getPackageName());
                    intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    activity.startActivity(intent);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void captureRouter(Object candidate) {
        if (candidate == null) {
            return;
        }
        if (routerOpenUrlMethod == null) {
            Method m = findOpenUrlMethod(candidate.getClass());
            if (m != null) {
                routerOpenUrlMethod = m;
            }
        }
        if (routerOpenUrlMethod != null && routerOpenUrlMethod.getDeclaringClass().isInstance(candidate)) {
            activeRouter = new WeakReference<>(candidate);
        }
    }

    private static void captureRouterFromDrawer(Object drawerComponent) {
        if (drawerComponent == null) {
            return;
        }
        try {
            Field f = drawerRouterField;
            if (f == null) {
                for (Field field : drawerComponent.getClass().getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    Method m = findOpenUrlMethod(field.getType());
                    if (m != null) {
                        field.setAccessible(true);
                        drawerRouterField = field;
                        routerOpenUrlMethod = m;
                        f = field;
                        break;
                    }
                }
            }
            if (f != null) {
                Object router = f.get(drawerComponent);
                if (router != null) {
                    activeRouter = new WeakReference<>(router);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Method findOpenUrlMethod(Class<?> type) {
        if (type == null || type.isPrimitive() || type == String.class) {
            return null;
        }
        for (Method m : type.getMethods()) {
            if (Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            if (m.getReturnType() == boolean.class) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 2 && p[0] == String.class && p[1] == boolean.class) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    private static void tryCloseDrawer(Object drawerComponent) {
        if (drawerComponent == null) {
            return;
        }
        try {
            if (!drawerCloseResolved) {
                drawerCloseResolved = true;
                for (Field f : drawerComponent.getClass().getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    if ("com.x.utils.o".equals(f.getType().getName())) {
                        f.setAccessible(true);
                        drawerEventBusField = f;
                        for (Method m : f.getType().getMethods()) {
                            if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == Object.class) {
                                m.setAccessible(true);
                                eventBusEmitMethod = m;
                                break;
                            }
                        }
                        break;
                    }
                }
                ClassLoader cl = drawerComponent.getClass().getClassLoader();
                if (cl != null) {
                    Class<?> closeCls = Class.forName("com.x.main.api.d", false, cl);
                    for (Field sf : closeCls.getDeclaredFields()) {
                        if (Modifier.isStatic(sf.getModifiers()) && sf.getType() == closeCls) {
                            sf.setAccessible(true);
                            drawerCloseEvent = sf.get(null);
                            break;
                        }
                    }
                }
            }
            if (drawerEventBusField != null && eventBusEmitMethod != null && drawerCloseEvent != null) {
                Object bus = drawerEventBusField.get(drawerComponent);
                if (bus != null) {
                    eventBusEmitMethod.invoke(bus, drawerCloseEvent);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void trackActivities(Context app) {
        if (!(app instanceof Application)) {
            return;
        }
        ((Application) app).registerActivityLifecycleCallbacks(
                new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                    }

                    @Override
                    public void onActivityStarted(Activity activity) {
                    }

                    @Override
                    public void onActivityResumed(Activity activity) {
                        foregroundActivity = new WeakReference<>(activity);
                    }

                    @Override
                    public void onActivityPaused(Activity activity) {
                    }

                    @Override
                    public void onActivityStopped(Activity activity) {
                    }

                    @Override
                    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
                    }

                    @Override
                    public void onActivityDestroyed(Activity activity) {
                        if (foregroundActivity.get() == activity) {
                            foregroundActivity = new WeakReference<>(null);
                        }
                    }
                });
    }

    private static int findParamIndex(Method method, Class<?> type) {
        Class<?>[] params = method.getParameterTypes();
        for (int i = 0; i < params.length; i++) {
            if (params[i] == type) {
                return i;
            }
        }
        return -1;
    }

    private static Constructor<?> findSingleArgCtor(Class<?> cls, Class<?> argType) {
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length == 1 && p[0].isAssignableFrom(argType)) {
                c.setAccessible(true);
                return c;
            }
        }
        return null;
    }

    private static Constructor<?> findTwoArgCtor(Class<?> cls, Class<?> arg0, Class<?> arg1) {
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length == 2 && p[0].isAssignableFrom(arg0) && p[1].isAssignableFrom(arg1)) {
                c.setAccessible(true);
                return c;
            }
        }
        return null;
    }

    private static Object instantiateIcon(Class<?> iconCls, int resId) {
        try {
            Constructor<?> twoArg = iconCls.getDeclaredConstructor(int.class, boolean.class);
            twoArg.setAccessible(true);
            return twoArg.newInstance(resId, Boolean.FALSE);
        } catch (Throwable ignored) {
        }
        try {
            Constructor<?> oneArg = iconCls.getDeclaredConstructor(int.class);
            oneArg.setAccessible(true);
            return oneArg.newInstance(resId);
        } catch (Throwable throwable) {
            Runtime.error("HistoryHook icon ctor failed: " + iconCls.getName(), throwable);
            return null;
        }
    }

    private static Class<?> loadClass(String name, ClassLoader classLoader) {
        if (name == null || name.isEmpty() || classLoader == null) {
            return null;
        }
        try {
            return Class.forName(name, false, classLoader);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
