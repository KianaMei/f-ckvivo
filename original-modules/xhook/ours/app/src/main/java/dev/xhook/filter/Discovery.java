package dev.xhook.filter;

import android.content.Context;
import android.content.pm.ApplicationInfo;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;
import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import dev.xhook.Runtime;

/**
 * 统一的 DexKit 结构发现（带持久化缓存，全面适配 X 12.42–12.45.1+ R8 跨包合并）。
 *
 * <ol>
 *   <li><b>数据层咽喉（itemBuilder）</b>：定位唯一接收 {@code (?, LinkedHashMap, LinkedHashMap, ?)}
 *       且调用 {@code UrtTimelinePost.<init>} 的静态方法（不限包名，兼容 R8 跨包合并到
 *       {@code org.chromium.*} 等类），并收集直接 callers 供 deoptimize。</li>
 *   <li><b>渲染层边界（AvailablePost / list lambda）</b>：不限包名扫描第一参数为帖子 UI 模型
 *       且含 {@code Composer}/{@code int} 的 static void 方法（兼容 R8 合并到 {@code mlkit_*}、
 *       {@code com.x.video.tab.*} 等类），动态推导 URT 条目基接口查找 {@code Function2} 列表 lambda
 *       （兼容 12.45.1 的 {@code com.x.urt.r2} 与 {@code androidx.compose.material.r0}）。</li>
 *   <li><b>刷新守卫</b>：同步发现 URT 仓库自动刷新方法与旧版 Home 重选方法。</li>
 * </ol>
 */
public final class Discovery {
    private static final String PROMOTED_TO_STRING = "TimelinePromotedMetadata(";
    private static final String URT_POST_TO_STRING = "UrtTimelinePost(";
    private static final String AVAILABLE_POST_TO_STRING = "AvailablePost(";

    private static final String POST_PACKAGE = "com.x.urt.items.post";
    private static final String URT_ROOT_PREFIX = "com.x.urt.";
    private static final String LAZY_PACKAGE_PREFIX = "androidx.compose.foundation.lazy.";
    private static final String COMPOSER = "androidx.compose.runtime.Composer";
    private static final String COMPOSER_DESC = "Landroidx/compose/runtime/Composer;";
    private static final String LINKED_HASH_MAP = "java.util.LinkedHashMap";

    private static final String P_HOME = "com.x.home.tabbed.";
    private static final String P_REFRESH = "com.x.repositories.urt.";
    private static final String TYPE_AUTO = "AUTO_REFRESH";
    private static final String TYPE_VIEWPORT = "VIEWPORT_AWARE_AUTO_REFRESH";

    private static final String JUMP_HOME_WARM_LOG =
            "Resetting stack to the Home landing screen after a long background";
    private static final String SETTINGS_REDESIGN_KEY =
            "android_settings_redesign_enabled";
    private static final String NOT_NAVIGATING_PREFIX = "Not navigating to ";
    private static final String POST_URL_PREFIX = "https://x.com/i/status/";
    private static final String USER_PROFILE_ARGS_PREFIX = "UserProfileArgs(lookup=";
    private static final String VIDEO_TAB_ARGS_PREFIX = "VideoTabArgs(pinnedPost=";
    private static final String MEDIA_GALLERY_ARGS_PREFIX = "MediaGalleryArgs(media=";
    private static final String LINK_POST_DETAIL_ARGS_PREFIX = "LinkWithPostDetailArgs(url=";
    private static final String DRAWER_COMPONENT_TAG = "DefaultDrawerComponent";
    private static final String DRAWER_ITEMS_REF =
            "drawerItems(Lcom/x/main/api/landing/DrawerState;)Ljava/util/List;";
    private static final String COMMERCE_STATE_PREFIX = "Commerce(title=";
    private static final String DRAWER_PREMIUM_PREFIX = "Premium(state=";
    private static final String SIDEBAR_PREMIUM_PREFIX = "Premium(destination=";
    private static final String SIDEBAR_ENTRY_WRAPPER_PREFIX = "Entry(entry=";
    private static final String LARGE_SCREEN_FULL_WIDTH = "FullWidth";
    private static final String[] EXTRA_EMBED_PREFIXES = {
            "PremiumSignUpArgs(",
            "SportsLeagueIndexArgs",
            "PaymentRootArgs(",
            "ScheduledCallsArgs",
    };

    private static final String[] LEGACY_HOME_CLASSES = {
            "com.x.home.tabbed.n",
            "com.x.home.tabbed.o",
            "com.x.home.tabbed.k",
            "com.x.home.tabbed.j",
            "com.x.home.tabbed.i",
    };

    private static final String[] MARKERS = {
            "promoted-tweet-",
            "promotedTweet-",
            "rtb-image-ad-",
            "conversationthread-",
            "superhero-",
    };

    private Discovery() {
    }

    /** 先查缓存，未命中时懒加载 DexKit 单轮全量发现并回写缓存。 */
    public static TargetCache.Bundle resolveAll(Context app, ClassLoader classLoader) {
        long startedAt = System.currentTimeMillis();
        String fp = TargetCache.fingerprint(app);
        TargetCache.Bundle cached = TargetCache.load(app, classLoader, fp);
        if (cached != null) {
            Runtime.log("Discovery cache hit in " + (System.currentTimeMillis() - startedAt) + "ms"
                    + " builder=" + (cached.itemBuilder != null)
                    + " lambdas=" + cached.listLambdas.size()
                    + " boundaries=" + cached.renderBoundaries.size()
                    + " refresh=" + cached.refreshMethods.size());
            return cached;
        }

        DexKitBridge bridge = openDexKit(app);
        if (bridge == null) {
            return new TargetCache.Bundle();
        }
        try {
            TargetCache.Bundle bundle = new TargetCache.Bundle();
            bundle.promotedClass = findToStringClass(bridge, PROMOTED_TO_STRING);
            bundle.urtPostClass = findToStringClass(bridge, URT_POST_TO_STRING);
            bundle.availablePostClass = findToStringClass(bridge, AVAILABLE_POST_TO_STRING);

            LinkedHashSet<String> items = new LinkedHashSet<>();
            if (bundle.availablePostClass != null) {
                items.add(bundle.availablePostClass);
            }
            if (bundle.promotedClass != null) {
                items.addAll(findItemClasses(bridge, bundle.promotedClass));
            }
            bundle.itemClasses.addAll(items);

            if (bundle.urtPostClass != null) {
                findItemBuilder(bridge, classLoader, bundle.urtPostClass, bundle);
            }
            if (!bundle.itemClasses.isEmpty()) {
                bundle.itemRenderMethods.addAll(
                        findItemRenderMethods(bridge, classLoader, bundle.itemClasses));
                Set<String> baseInterfaces = collectUrtBaseInterfaces(classLoader, bundle.itemClasses);
                bundle.listLambdas.addAll(
                        findListLambdas(bridge, classLoader, baseInterfaces));
                findRenderBoundaries(bridge, classLoader, bundle.itemClasses, bundle);
            }
            bundle.homeReselectMethods.addAll(findHomeReselect(bridge, classLoader));
            bundle.refreshMethods.addAll(findRefreshMethods(bridge, classLoader));
            findNavAndHistoryTargets(bridge, classLoader, bundle);

            TargetCache.save(app, fp, bundle);
            Runtime.log("Discovery full scan in " + (System.currentTimeMillis() - startedAt) + "ms"
                    + " promoted=" + bundle.promotedClass
                    + " urtPost=" + bundle.urtPostClass
                    + " availPost=" + bundle.availablePostClass
                    + " builder=" + (bundle.itemBuilder == null ? "none"
                    : bundle.itemBuilder.getDeclaringClass().getName() + "#" + bundle.itemBuilder.getName())
                    + " builderCallers=" + bundle.itemBuilderCallers.size()
                    + " lambdas=" + bundle.listLambdas.size()
                    + " boundaries=" + bundle.renderBoundaries.size()
                    + " boundaryCallers=" + bundle.boundaryCallers.size()
                    + " home=" + bundle.homeReselectMethods.size()
                    + " refresh=" + bundle.refreshMethods.size()
                    + " jumpHome=" + (bundle.jumpHomeGuardMethod != null)
                    + " embedDecider=" + (bundle.tabEmbedDeciderMethod != null)
                    + " extraEmbed=" + bundle.extraEmbedArgsClasses.size()
                    + " navPush=" + bundle.navPushMethods.size()
                    + " commerce=" + bundle.drawerStateCommerceClass
                    + " sidebar=" + (bundle.sidebarRenderMethod != null && bundle.sidebarIconMethod != null)
                    + " subcompose=" + (bundle.sidebarSubcomposeMethod != null)
                    + " drawer=" + (bundle.drawerItemsMethod != null && bundle.drawerClickMethod != null)
                    + " fullWidth=" + (bundle.largeScreenLayoutMethod != null
                    && bundle.largeScreenFullWidthClass != null)
                    + " dmSplit=" + (bundle.windowExpandedCheckMethod != null
                    && bundle.dmPanelsBoxLambdaMethod != null
                    && bundle.boxMaxWidthMethod != null)
                    + " insetMethods=" + bundle.horizontalInsetMethods.size());
            return bundle;
        } catch (Throwable throwable) {
            Runtime.error("Discovery full scan failed", throwable);
            return new TargetCache.Bundle();
        } finally {
            try {
                bridge.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static DexKitBridge openDexKit(Context app) {
        try {
            long t0 = System.currentTimeMillis();
            try {
                System.loadLibrary("dexkit");
            } catch (Throwable first) {
                ApplicationInfo moduleInfo =
                        Runtime.api() == null ? null : Runtime.api().getModuleApplicationInfo();
                if (moduleInfo == null || moduleInfo.nativeLibraryDir == null) {
                    throw first;
                }
                System.load(new File(moduleInfo.nativeLibraryDir, "libdexkit.so")
                        .getAbsolutePath());
            }
            DexKitBridge bridge = DexKitBridge.create(app.getApplicationInfo().sourceDir);
            Runtime.log("DexKit ready in " + (System.currentTimeMillis() - t0) + "ms");
            return bridge;
        } catch (Throwable throwable) {
            Runtime.error("DexKit init failed", throwable);
            return null;
        }
    }

    /** 找 toString 含特定 data-class 前缀的顶层模型类（如 TimelinePromotedMetadata( / UrtTimelinePost(）。 */
    static String findToStringClass(DexKitBridge bridge, String prefix) {
        if (bridge == null) {
            return null;
        }
        try {
            FindMethod query = new FindMethod();
            query.matcher(MethodMatcher.create()
                    .name("toString")
                    .paramCount(0)
                    .usingStrings(Collections.singletonList(prefix),
                            StringMatchType.StartsWith, false));
            MethodDataList list = bridge.findMethod(query);
            for (MethodData data : list) {
                String owner = data.getDeclaredClassName();
                if (owner != null && owner.indexOf('$') < 0 && owner.indexOf('.') >= 0) {
                    return owner;
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("discovery toString(" + prefix + ") failed", throwable);
        }
        try {
            FindClass query = new FindClass();
            query.matcher(ClassMatcher.create().usingStrings(
                    Collections.singletonList(prefix), StringMatchType.Contains, false));
            for (ClassData data : bridge.findClass(query)) {
                String name = data.getName();
                if (name != null && name.indexOf('$') < 0 && name.indexOf('.') >= 0) {
                    return name;
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("discovery class(" + prefix + ") failed", throwable);
        }
        return null;
    }

    /** 找直接持有 promoted-metadata 字段的条目模型（如 12.42 g6 / 12.45.1 k6）。 */
    static List<String> findItemClasses(DexKitBridge bridge, String promotedClassName) {
        List<String> items = new ArrayList<>();
        if (bridge == null || promotedClassName == null) {
            return items;
        }
        String descriptor = "L" + promotedClassName.replace('.', '/') + ";";
        try {
            FindClass query = new FindClass();
            query.matcher(ClassMatcher.create().className(
                    POST_PACKAGE + ".", StringMatchType.StartsWith, false));
            query.searchPackages(POST_PACKAGE);
            for (ClassData data : bridge.findClass(query)) {
                String name = data.getName();
                if (!isDirectlyInPackage(name, POST_PACKAGE)) {
                    continue;
                }
                for (FieldData field : data.getFields()) {
                    String type = field.getTypeName();
                    if (promotedClassName.equals(type) || descriptor.equals(type)) {
                        items.add(name);
                        break;
                    }
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("ad discovery: item class query failed", throwable);
        }
        return items;
    }

    /**
     * 找数据层总咽喉 itemBuilder（不限包名，兼容 R8 合并到非 com.x 类）：
     * 静态方法、4 参且第 1/2 参为 LinkedHashMap、且内部调用 {@code UrtTimelinePost.<init>}。
     */
    private static void findItemBuilder(DexKitBridge bridge,
                                        ClassLoader classLoader,
                                        String urtPostClass,
                                        TargetCache.Bundle out) {
        try {
            FindMethod query = new FindMethod();
            query.matcher(MethodMatcher.create()
                    .modifiers(Modifier.STATIC)
                    .paramCount(4)
                    .addInvoke(MethodMatcher.create()
                            .declaredClass(urtPostClass, StringMatchType.Equals, false)
                            .name("<init>")));
            MethodDataList list = bridge.findMethod(query);
            List<MethodData> matched = new ArrayList<>();
            for (MethodData data : list) {
                List<String> params = data.getParamTypeNames();
                if (params == null || params.size() != 4) {
                    continue;
                }
                if (LINKED_HASH_MAP.equals(params.get(1))
                        && LINKED_HASH_MAP.equals(params.get(2))
                        && !"void".equals(data.getReturnTypeName())
                        && !"boolean".equals(data.getReturnTypeName())) {
                    matched.add(data);
                }
            }
            if (matched.size() != 1) {
                Runtime.log("itemBuilder matched " + matched.size() + " times (skipped)");
                return;
            }
            MethodData winner = matched.get(0);
            Method method = winner.getMethodInstance(classLoader);
            if (method == null || !Modifier.isStatic(method.getModifiers())) {
                return;
            }
            method.setAccessible(true);
            out.itemBuilder = method;
            collectCallers(winner, classLoader, out.itemBuilderCallers, 24);
        } catch (Throwable throwable) {
            Runtime.error("itemBuilder discovery failed", throwable);
        }
    }

    /**
     * 全 APK 找帖子渲染 composable 边界（不限包名，兼容 R8 跨包合并进 mlkit / video.tab）：
     * static void、第 0 参是条目模型、参数含 Composer 与 int，并收集直接 callers 供 deoptimize。
     */
    private static void findRenderBoundaries(DexKitBridge bridge,
                                             ClassLoader classLoader,
                                             List<String> itemClasses,
                                             TargetCache.Bundle out) {
        Set<String> items = new HashSet<>(itemClasses);
        Set<String> seen = new HashSet<>();
        Set<String> seenCallers = new HashSet<>();
        try {
            FindMethod query = new FindMethod();
            query.matcher(MethodMatcher.create()
                    .modifiers(Modifier.STATIC)
                    .returnType("void"));
            for (MethodData data : bridge.findMethod(query)) {
                List<String> params = data.getParamTypeNames();
                if (params == null || params.isEmpty()) {
                    continue;
                }
                if (!items.contains(params.get(0))) {
                    continue;
                }
                if (!hasComposer(params) || !hasInt(params)) {
                    continue;
                }
                String key = data.getDescriptor();
                if (!seen.add(key)) {
                    continue;
                }
                try {
                    Method method = data.getMethodInstance(classLoader);
                    if (method == null || method.getReturnType() != void.class
                            || !Modifier.isStatic(method.getModifiers())
                            || Modifier.isAbstract(method.getModifiers())
                            || Modifier.isNative(method.getModifiers())) {
                        continue;
                    }
                    out.renderBoundaries.add(method);
                    collectCallersDedup(data, classLoader, out.boundaryCallers, seenCallers, 48);
                } catch (Throwable throwable) {
                    Runtime.error("ad discovery: boundary resolve failed: " + key, throwable);
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("ad discovery: render boundary query failed", throwable);
        }
    }

    static List<Method> findItemRenderMethods(DexKitBridge bridge,
                                              ClassLoader classLoader,
                                              List<String> itemClasses) {
        List<Method> result = new ArrayList<>();
        if (bridge == null || itemClasses.isEmpty()) {
            return result;
        }
        Set<String> seen = new HashSet<>();
        for (String itemName : itemClasses) {
            try {
                FindClass query = new FindClass();
                query.matcher(ClassMatcher.create()
                        .className(itemName, StringMatchType.Equals, false));
                for (ClassData data : bridge.findClass(query)) {
                    collectRenderers(data, classLoader, result, seen);
                    for (ClassData iface : data.getInterfaces()) {
                        collectRenderers(iface, classLoader, result, seen);
                    }
                }
            } catch (Throwable throwable) {
                Runtime.error("ad discovery: item renderer query failed: " + itemName, throwable);
            }
        }
        return result;
    }

    private static void collectRenderers(ClassData data,
                                         ClassLoader classLoader,
                                         List<Method> out,
                                         Set<String> seen) {
        for (MethodData methodData : data.getMethods()) {
            List<String> params = methodData.getParamTypeNames();
            if (params == null || !hasComposer(params) || !hasInt(params)) {
                continue;
            }
            try {
                Method method = methodData.getMethodInstance(classLoader);
                if (method == null || method.getReturnType() != void.class
                        || Modifier.isAbstract(method.getModifiers())
                        || Modifier.isNative(method.getModifiers())) {
                    continue;
                }
                if (!seen.add(method.getDeclaringClass().getName() + "#" + method.getName())) {
                    continue;
                }
                out.add(method);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 从帖子条目模型的接口继承树动态推导 com.x.urt 根包基接口（如 12.42 v1 / 12.45.1 r2）。 */
    private static Set<String> collectUrtBaseInterfaces(ClassLoader classLoader,
                                                        List<String> itemClasses) {
        Set<String> result = new LinkedHashSet<>();
        Set<Class<?>> visited = new HashSet<>();
        for (String name : itemClasses) {
            try {
                collectUrtInterfacesWalk(Class.forName(name, false, classLoader), visited, result);
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    private static void collectUrtInterfacesWalk(Class<?> type,
                                                 Set<Class<?>> visited,
                                                 Set<String> out) {
        if (type == null || !visited.add(type)) {
            return;
        }
        String name = type.getName();
        if (type.isInterface() && isDirectlyInPackage(name, "com.x.urt")) {
            out.add(name);
        }
        for (Class<?> iface : type.getInterfaces()) {
            collectUrtInterfacesWalk(iface, visited, out);
        }
        collectUrtInterfacesWalk(type.getSuperclass(), visited, out);
    }

    /**
     * 全 APK 找把时间线条目渲染进 Lazy 列表的 Function2 Composer lambda：
     * 不限包名（兼容 R8 跨包合并进 {@code androidx.compose.material.r0} 等类），
     * 构造器同时接收条目基接口与 {@code androidx.compose.foundation.lazy.*}。
     */
    private static List<Method> findListLambdas(DexKitBridge bridge,
                                                ClassLoader classLoader,
                                                Set<String> baseInterfaces) {
        List<Method> result = new ArrayList<>();
        if (bridge == null || baseInterfaces.isEmpty()) {
            return result;
        }
        Set<String> seen = new HashSet<>();
        try {
            FindClass query = new FindClass();
            query.matcher(ClassMatcher.create().addInterface(
                    "kotlin.jvm.functions.Function2", StringMatchType.Equals, false));
            for (ClassData data : bridge.findClass(query)) {
                if (data.getName() == null || data.getName().indexOf('$') >= 0) {
                    continue;
                }
                boolean matchesCtor = false;
                for (MethodData methodData : data.getMethods()) {
                    if (!"<init>".equals(methodData.getMethodName())) {
                        continue;
                    }
                    List<String> params = methodData.getParamTypeNames();
                    if (params == null) {
                        continue;
                    }
                    boolean hasBase = false;
                    boolean hasLazy = false;
                    for (String p : params) {
                        if (baseInterfaces.contains(p)) {
                            hasBase = true;
                        }
                        if (p.startsWith(LAZY_PACKAGE_PREFIX)) {
                            hasLazy = true;
                        }
                    }
                    if (hasBase && hasLazy) {
                        matchesCtor = true;
                        break;
                    }
                }
                if (!matchesCtor) {
                    continue;
                }
                for (MethodData methodData : data.getMethods()) {
                    if (!"invoke".equals(methodData.getMethodName())) {
                        continue;
                    }
                    try {
                        Method method = methodData.getMethodInstance(classLoader);
                        if (method == null || Modifier.isStatic(method.getModifiers())
                                || method.getParameterCount() != 2) {
                            continue;
                        }
                        if (!seen.add(method.getDeclaringClass().getName() + "#invoke")) {
                            continue;
                        }
                        result.add(method);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("ad discovery: list lambda query failed", throwable);
        }
        return result;
    }

    private static List<Method> findHomeReselect(DexKitBridge bridge, ClassLoader classLoader) {
        List<Method> result = new ArrayList<>();
        try {
            FindClass query = new FindClass();
            query.searchPackages("com.x.home.tabbed");
            for (ClassData data : bridge.findClass(query)) {
                String name = data.getName();
                if (name == null || !name.startsWith(P_HOME)) {
                    continue;
                }
                try {
                    Class<?> type = Class.forName(name, false, classLoader);
                    if (!matchesHomeReselectClass(type)) {
                        continue;
                    }
                    for (Method method : type.getDeclaredMethods()) {
                        if (isHomeReselectMethod(method)) {
                            result.add(method);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("Home reselect scan failed", throwable);
        }
        if (!result.isEmpty()) {
            return result;
        }
        for (String name : LEGACY_HOME_CLASSES) {
            try {
                Class<?> type = Class.forName(name, false, classLoader);
                for (Method method : type.getDeclaredMethods()) {
                    if (isHomeReselectMethod(method)) {
                        result.add(method);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    private static boolean isHomeReselectMethod(Method method) {
        return !Modifier.isStatic(method.getModifiers())
                && !Modifier.isAbstract(method.getModifiers())
                && method.getReturnType() == boolean.class
                && method.getParameterCount() == 2
                && method.getParameterTypes()[0] == boolean.class
                && method.getParameterTypes()[1] == boolean.class;
    }

    private static boolean matchesHomeReselectClass(Class<?> type) {
        if (type.isInterface() || Modifier.isAbstract(type.getModifiers())
                || !Modifier.isFinal(type.getModifiers())) {
            return false;
        }
        int matches = 0;
        for (Method method : type.getDeclaredMethods()) {
            if (isHomeReselectMethod(method)) {
                matches++;
            }
        }
        if (matches != 1) {
            return false;
        }
        boolean hasInstant = false;
        for (Field field : type.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())
                    && "kotlin.time.Instant".equals(field.getType().getName())) {
                hasInstant = true;
                break;
            }
        }
        if (!hasInstant) {
            return false;
        }
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            for (Method method : field.getType().getMethods()) {
                if (method.getReturnType() == int.class
                        && Arrays.equals(method.getParameterTypes(),
                        new Class[]{String.class, int.class})) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<Method> findRefreshMethods(DexKitBridge bridge, ClassLoader classLoader) {
        List<Method> result = new ArrayList<>();
        try {
            MethodMatcher matcher = new MethodMatcher();
            matcher.declaredClass(P_REFRESH, StringMatchType.StartsWith, true);
            matcher.returnType("void");
            matcher.paramCount(2);
            FindMethod query = new FindMethod();
            query.matcher(matcher);
            query.searchPackages("com.x.repositories.urt");
            for (MethodData data : bridge.findMethod(query)) {
                if (!data.isMethod() || data.getParamCount() != 2) {
                    continue;
                }
                List<String> params = data.getParamTypeNames();
                if (params.size() != 2 || !isAutoRefreshEnum(params.get(0), classLoader)) {
                    continue;
                }
                try {
                    Method method = data.getMethodInstance(classLoader);
                    if (method == null || Modifier.isStatic(method.getModifiers())
                            || Modifier.isAbstract(method.getModifiers())) {
                        continue;
                    }
                    if (method.getParameterTypes()[0].isEnum()) {
                        result.add(method);
                        if (result.size() >= 6) {
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("RefreshGuard refresh query failed", throwable);
        }
        return result;
    }

    private static boolean isAutoRefreshEnum(String typeName, ClassLoader classLoader) {
        if (typeName == null) {
            return false;
        }
        try {
            Class<?> type = Class.forName(typeName, false, classLoader);
            if (!type.isEnum()) {
                return false;
            }
            boolean auto = false;
            boolean viewport = false;
            Object[] constants = type.getEnumConstants();
            if (constants == null) {
                return false;
            }
            for (Object constant : constants) {
                String name = ((Enum<?>) constant).name();
                if (TYPE_AUTO.equals(name)) {
                    auto = true;
                } else if (TYPE_VIEWPORT.equals(name)) {
                    viewport = true;
                }
            }
            return auto && viewport;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void collectCallers(MethodData target,
                                       ClassLoader classLoader,
                                       List<Method> out,
                                       int limit) {
        collectCallersDedup(target, classLoader, out, new HashSet<>(), limit);
    }

    /**
     * 0.5.0 导航守卫与永久浏览历史目标发现（全结构锚点，零硬编码混淆名）。
     */
    private static void findNavAndHistoryTargets(DexKitBridge bridge,
                                                 ClassLoader classLoader,
                                                 TargetCache.Bundle out) {
        if (bridge == null || out == null) {
            return;
        }
        findJumpHomeGuard(bridge, classLoader, out);
        findTabEmbedTargets(bridge, classLoader, out);
        findNavigationPushTargets(bridge, classLoader, out);
        findHistoryEntryTargets(bridge, classLoader, out);
        findWindowAndSplitTargets(bridge, classLoader, out);
    }

    /** 定位 5 分钟后台超时回首页判定器（tx0#a(List)Z）及其调用方（ba#a 等）。 */
    private static void findJumpHomeGuard(DexKitBridge bridge,
                                          ClassLoader classLoader,
                                          TargetCache.Bundle out) {
        try {
            FindMethod query = new FindMethod();
            query.matcher(MethodMatcher.create()
                    .usingStrings(Collections.singletonList(JUMP_HOME_WARM_LOG),
                            StringMatchType.Equals, false));
            query.searchPackages("com.x.android.main");
            for (MethodData callerData : bridge.findMethod(query)) {
                if (callerData.isMethod()) {
                    try {
                        Method callerMethod = callerData.getMethodInstance(classLoader);
                        if (callerMethod != null) {
                            callerMethod.setAccessible(true);
                            out.jumpHomeCallers.add(callerMethod);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                for (MethodData invoked : callerData.getInvokes()) {
                    if (!invoked.isMethod()) {
                        continue;
                    }
                    String owner = invoked.getDeclaredClassName();
                    List<String> params = invoked.getParamTypeNames();
                    if (owner != null && owner.startsWith("com.x.android.main.")
                            && "boolean".equals(invoked.getReturnTypeName())
                            && params != null && params.size() == 1
                            && "java.util.List".equals(params.get(0))) {
                        Method guard = invoked.getMethodInstance(classLoader);
                        if (guard != null && !Modifier.isAbstract(guard.getModifiers())) {
                            guard.setAccessible(true);
                            out.jumpHomeGuardMethod = guard;
                            collectCallersDedup(invoked, classLoader, out.jumpHomeCallers,
                                    new HashSet<>(), 8);
                            return;
                        }
                    }
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("jumpHomeGuard discovery failed", throwable);
        }
    }

    /** 定位右侧嵌套渲染判定器（v#l(pp, boolean, vd)Z）与额外放行页面类（zm/or/zl/qp）。 */
    private static void findTabEmbedTargets(DexKitBridge bridge,
                                            ClassLoader classLoader,
                                            TargetCache.Bundle out) {
        try {
            FindMethod query = new FindMethod();
            query.matcher(MethodMatcher.create()
                    .paramCount(3)
                    .returnType("boolean")
                    .usingStrings(Collections.singletonList(SETTINGS_REDESIGN_KEY),
                            StringMatchType.Equals, false));
            for (MethodData data : bridge.findMethod(query)) {
                List<String> params = data.getParamTypeNames();
                if (params != null && params.size() == 3 && "boolean".equals(params.get(1))) {
                    Method method = data.getMethodInstance(classLoader);
                    if (method != null && !Modifier.isAbstract(method.getModifiers())) {
                        method.setAccessible(true);
                        out.tabEmbedDeciderMethod = method;
                        break;
                    }
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("tabEmbedDecider discovery failed", throwable);
        }

        for (String prefix : EXTRA_EMBED_PREFIXES) {
            String cls = findToStringClass(bridge, prefix);
            if (cls != null && !out.extraEmbedArgsClasses.contains(cls)) {
                out.extraEmbedArgsClasses.add(cls);
            }
        }
    }

    /** 定位根栈与 Tab 内导航入口（ea#v、o#F/I/D0）以及 PostDetail/UserProfile 基类。 */
    private static void findNavigationPushTargets(DexKitBridge bridge,
                                                  ClassLoader classLoader,
                                                  TargetCache.Bundle out) {
        Set<String> seen = new HashSet<>();
        try {
            FindMethod query = new FindMethod();
            query.matcher(MethodMatcher.create()
                    .returnType("void")
                    .usingStrings(Collections.singletonList(NOT_NAVIGATING_PREFIX),
                            StringMatchType.Equals, false));
            for (MethodData data : bridge.findMethod(query)) {
                List<String> params = data.getParamTypeNames();
                if (params == null) {
                    continue;
                }
                Method method = data.getMethodInstance(classLoader);
                if (method == null || Modifier.isStatic(method.getModifiers())
                        || Modifier.isAbstract(method.getModifiers())) {
                    continue;
                }
                method.setAccessible(true);
                if (params.size() == 2 && "boolean".equals(params.get(1))) {
                    // 根栈路由 ea#v(pp, boolean)
                    addMethodUnique(method, out.navPushMethods, seen);
                    out.rootStackClass = method.getDeclaringClass().getName();
                    out.screenArgsInterface = params.get(0);
                } else if (params.size() == 3 && "boolean".equals(params.get(2))) {
                    // Tab 内路由 o#F(pp, u, boolean) 及其同类的 o#I / o#D0
                    addMethodUnique(method, out.navPushMethods, seen);
                    Class<?> ppType = method.getParameterTypes()[0];
                    Class<?> ownerType = method.getParameterTypes()[1];
                    if (out.screenArgsInterface == null) {
                        out.screenArgsInterface = ppType.getName();
                    }
                    for (Method sibling : method.getDeclaringClass().getDeclaredMethods()) {
                        if (Modifier.isStatic(sibling.getModifiers())
                                || Modifier.isAbstract(sibling.getModifiers())) {
                            continue;
                        }
                        Class<?>[] sp = sibling.getParameterTypes();
                        if (sp.length == 3 && sp[0] == ppType && sp[1] == ownerType
                                && sp[2] == boolean.class && sibling.getReturnType() == void.class) {
                            sibling.setAccessible(true);
                            addMethodUnique(sibling, out.navPushMethods, seen);
                        } else if (sp.length == 2 && sp[0] == List.class
                                && sibling.getReturnType() == boolean.class) {
                            sibling.setAccessible(true);
                            addMethodUnique(sibling, out.navPushMethods, seen);
                        }
                    }
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("navPush discovery failed", throwable);
        }

        // PostDetailArgs 基类（抽象类 qm，s() 含 "https://x.com/i/status/"）
        try {
            FindMethod query = new FindMethod();
            query.matcher(MethodMatcher.create()
                    .paramCount(0)
                    .returnType("java.lang.String")
                    .usingStrings(Collections.singletonList(POST_URL_PREFIX),
                            StringMatchType.Equals, false));
            query.searchPackages("com.x.navigation");
            for (MethodData data : bridge.findMethod(query)) {
                String owner = data.getDeclaredClassName();
                if (owner == null || owner.indexOf('$') >= 0) {
                    continue;
                }
                Class<?> cls = Class.forName(owner, false, classLoader);
                if (Modifier.isAbstract(cls.getModifiers()) && !cls.isInterface()) {
                    out.postDetailBaseClass = owner;
                    break;
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("postDetailBase discovery failed", throwable);
        }

        out.userProfileArgsClass = findToStringClass(bridge, USER_PROFILE_ARGS_PREFIX);
        out.videoTabArgsClass = findToStringClass(bridge, VIDEO_TAB_ARGS_PREFIX);
        out.mediaGalleryArgsClass = findToStringClass(bridge, MEDIA_GALLERY_ARGS_PREFIX);
        out.linkWithPostDetailArgsClass = findToStringClass(bridge, LINK_POST_DETAIL_ARGS_PREFIX);
    }

    /** 定位内屏 72dp 侧边栏、外屏左滑抽屉的渲染/图标/点击方法以及内屏 FullWidth 布局方法。 */
    private static void findHistoryEntryTargets(DexKitBridge bridge,
                                                ClassLoader classLoader,
                                                TargetCache.Bundle out) {
        out.drawerPremiumItemClass = findToStringClass(bridge, DRAWER_PREMIUM_PREFIX);
        out.sidebarEntryPremiumClass = findToStringClass(bridge, SIDEBAR_PREMIUM_PREFIX);

        Class<?> drawerActionInterface = null;
        Class<?> drawerItemInterface = null;
        Class<?> drawerStateInterface = null;
        if (out.drawerPremiumItemClass != null) {
            try {
                Class<?> k0Cls = Class.forName(out.drawerPremiumItemClass, false, classLoader);
                Class<?>[] ifaces = k0Cls.getInterfaces();
                if (ifaces.length > 0) {
                    drawerActionInterface = ifaces[0];
                    Class<?>[] superIfaces = drawerActionInterface.getInterfaces();
                    drawerItemInterface = superIfaces.length > 0 ? superIfaces[0] : drawerActionInterface;
                }
                for (java.lang.reflect.Constructor<?> ctor : k0Cls.getDeclaredConstructors()) {
                    Class<?>[] p = ctor.getParameterTypes();
                    if (p.length == 1 && p[0].isInterface()) {
                        drawerStateInterface = p[0];
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (drawerStateInterface == null && out.sidebarEntryPremiumClass != null) {
            try {
                Class<?> uCls = Class.forName(out.sidebarEntryPremiumClass, false, classLoader);
                for (java.lang.reflect.Constructor<?> ctor : uCls.getDeclaredConstructors()) {
                    Class<?>[] p = ctor.getParameterTypes();
                    if (p.length == 2 && p[1].isInterface()) {
                        drawerStateInterface = p[1];
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        out.drawerStateCommerceClass = findCommerceStateClass(bridge, classLoader, drawerStateInterface);

        // 1. DefaultDrawerComponent（b0）：查找 b0#i(pp) 与 b0#k(x)
        try {
            FindMethod query = new FindMethod();
            query.matcher(MethodMatcher.create()
                    .usingStrings(Collections.singletonList(DRAWER_COMPONENT_TAG),
                            StringMatchType.Equals, false));
            query.searchPackages("com.x.main.landing");
            for (MethodData data : bridge.findMethod(query)) {
                String owner = data.getDeclaredClassName();
                if (owner != null && owner.indexOf('$') < 0) {
                    out.drawerComponentClass = owner;
                    break;
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("drawerComponent discovery failed", throwable);
        }

        if (out.drawerComponentClass != null) {
            try {
                Class<?> b0Cls = Class.forName(out.drawerComponentClass, false, classLoader);
                Class<?> ppCls = out.screenArgsInterface == null
                        ? null : Class.forName(out.screenArgsInterface, false, classLoader);
                for (Method method : b0Cls.getDeclaredMethods()) {
                    if (Modifier.isStatic(method.getModifiers())
                            || method.getReturnType() != void.class) {
                        continue;
                    }
                    Class<?>[] params = method.getParameterTypes();
                    if (params.length != 1) {
                        continue;
                    }
                    if (ppCls != null && params[0] == ppCls && out.drawerPushMethod == null) {
                        method.setAccessible(true);
                        out.drawerPushMethod = method;
                    } else if (drawerActionInterface != null
                            && params[0] == drawerActionInterface
                            && out.drawerClickMethod == null) {
                        method.setAccessible(true);
                        out.drawerClickMethod = method;
                    }
                }
            } catch (Throwable throwable) {
                Runtime.error("drawerComponent methods discovery failed", throwable);
            }
        }

        // 2. 外屏抽屉条目生成 lambda：v#invoke(Object)
        try {
            FindClass query = new FindClass();
            query.matcher(ClassMatcher.create()
                    .usingStrings(Collections.singletonList(DRAWER_ITEMS_REF),
                            StringMatchType.Equals, false));
            query.searchPackages("com.x.main.landing");
            for (ClassData data : bridge.findClass(query)) {
                Class<?> cls = data.getInstance(classLoader);
                if (cls == null) {
                    continue;
                }
                Method invoke = cls.getDeclaredMethod("invoke", Object.class);
                invoke.setAccessible(true);
                out.drawerItemsMethod = invoke;
                break;
            }
        } catch (Throwable throwable) {
            Runtime.error("drawerItems discovery failed", throwable);
        }

        // 3. 外屏抽屉图标解析：com.x.main.drawer.a0#g(q0) -> com.x.icons.b
        if (drawerItemInterface != null) {
            try {
                FindMethod query = new FindMethod();
                query.matcher(MethodMatcher.create()
                        .modifiers(Modifier.STATIC)
                        .paramCount(1)
                        .paramTypes(Collections.singletonList(drawerItemInterface.getName())));
                query.searchPackages("com.x.main.drawer");
                for (MethodData data : bridge.findMethod(query)) {
                    String ret = data.getReturnTypeName();
                    if (ret != null && ret.startsWith("com.x.icons.")) {
                        Method method = data.getMethodInstance(classLoader);
                        if (method != null) {
                            method.setAccessible(true);
                            out.drawerIconMethod = method;
                            collectCallersDedup(data, classLoader, out.drawerIconCallers,
                                    new HashSet<>(), 8);
                            break;
                        }
                    }
                }
            } catch (Throwable throwable) {
                Runtime.error("drawerIcon discovery failed", throwable);
            }
        }

        // 4. 内屏侧边栏图标 d0#o(v, boolean)、侧边栏主组合器 d0#i 与内屏布局壳 d0#l + FullWidth 单例 d.a
        out.largeScreenFullWidthClass = findLargeScreenFullWidthClass(bridge, classLoader);
        Class<?> largeScreenLayoutIface = null;
        if (out.largeScreenFullWidthClass != null) {
            try {
                Class<?> fullWidthCls = Class.forName(out.largeScreenFullWidthClass, false, classLoader);
                Class<?>[] fIfaces = fullWidthCls.getInterfaces();
                if (fIfaces.length > 0) {
                    largeScreenLayoutIface = fIfaces[0];
                }
            } catch (Throwable ignored) {
            }
        }

        if (out.sidebarEntryPremiumClass != null) {
            try {
                Class<?> uCls = Class.forName(out.sidebarEntryPremiumClass, false, classLoader);
                Class<?>[] uIfaces = uCls.getInterfaces();
                if (uIfaces.length > 0) {
                    Class<?> vIface = uIfaces[0];
                    FindMethod query = new FindMethod();
                    query.matcher(MethodMatcher.create()
                            .modifiers(Modifier.STATIC)
                            .paramCount(2)
                            .paramTypes(Arrays.asList(vIface.getName(), "boolean")));
                    query.searchPackages("com.x.main.largescreen");
                    for (MethodData data : bridge.findMethod(query)) {
                        String ret = data.getReturnTypeName();
                        if (ret != null && ret.startsWith("com.x.icons.")) {
                            Method iconMethod = data.getMethodInstance(classLoader);
                            if (iconMethod != null) {
                                iconMethod.setAccessible(true);
                                out.sidebarIconMethod = iconMethod;
                                collectCallersDedup(data, classLoader, out.sidebarIconCallers,
                                        new HashSet<>(), 8);
                                Class<?> d0Class = iconMethod.getDeclaringClass();
                                out.sidebarRenderMethod = findSidebarRenderMethod(d0Class, vIface);
                                out.largeScreenLayoutMethod = findLargeScreenLayoutMethod(
                                        d0Class, vIface, largeScreenLayoutIface);
                                break;
                            }
                        }
                    }
                    findSidebarSubcomposeTarget(bridge, classLoader, vIface, out);
                }
            } catch (Throwable throwable) {
                Runtime.error("sidebar discovery failed", throwable);
            }
        }
    }

    /** 定位内屏侧栏条目包装类 e0（Entry(entry=）及 Subcompose 方法 h0#b(h2, h, long, g0) 与其调用方。 */
    private static void findSidebarSubcomposeTarget(DexKitBridge bridge,
                                                    ClassLoader classLoader,
                                                    Class<?> vIface,
                                                    TargetCache.Bundle out) {
        try {
            FindMethod e0Query = new FindMethod();
            e0Query.matcher(MethodMatcher.create()
                    .name("toString")
                    .paramCount(0)
                    .returnType("java.lang.String")
                    .usingStrings(Collections.singletonList(SIDEBAR_ENTRY_WRAPPER_PREFIX),
                            StringMatchType.StartsWith, false));
            e0Query.searchPackages("com.x.main.largescreen");
            Class<?> e0Cls = null;
            Class<?> g0Iface = null;
            for (MethodData data : bridge.findMethod(e0Query)) {
                String owner = data.getDeclaredClassName();
                if (owner == null || owner.indexOf('$') >= 0) {
                    continue;
                }
                try {
                    Class<?> candidate = Class.forName(owner, false, classLoader);
                    Class<?>[] ifaces = candidate.getInterfaces();
                    if (ifaces.length == 0) {
                        continue;
                    }
                    boolean hasVField = false;
                    for (Field f : candidate.getDeclaredFields()) {
                        if (!Modifier.isStatic(f.getModifiers()) && f.getType() == vIface) {
                            hasVField = true;
                            break;
                        }
                    }
                    if (hasVField) {
                        e0Cls = candidate;
                        g0Iface = ifaces[0];
                        out.sidebarEntryWrapperClass = owner;
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (e0Cls == null || g0Iface == null) {
                return;
            }

            FindMethod h0Query = new FindMethod();
            h0Query.matcher(MethodMatcher.create()
                    .modifiers(Modifier.STATIC)
                    .paramCount(4));
            h0Query.searchPackages("com.x.main.largescreen");
            for (MethodData data : bridge.findMethod(h0Query)) {
                List<String> params = data.getParamTypeNames();
                if (params == null || params.size() != 4) {
                    continue;
                }
                if (!"long".equals(params.get(2)) || !g0Iface.getName().equals(params.get(3))) {
                    continue;
                }
                Method m = data.getMethodInstance(classLoader);
                if (m == null || !m.getParameterTypes()[0].isInterface()
                        || !List.class.isAssignableFrom(m.getReturnType())) {
                    continue;
                }
                m.setAccessible(true);
                out.sidebarSubcomposeMethod = m;
                collectCallersDedup(data, classLoader, out.sidebarSubcomposeCallers,
                        new HashSet<>(), 8);
                break;
            }
        } catch (Throwable throwable) {
            Runtime.error("sidebarSubcompose discovery failed", throwable);
        }
    }

    /**
     * 定位内屏分栏（私信双栏 + 设置双栏）与子页面 600dp 限宽的窗口断点方法：
     * <ul>
     *   <li>{@code com.x.compose.core.e1#a(Composer)}：获取 {@code WindowSizeClass}；</li>
     *   <li>{@code com.x.compose.core.e1#e(boolean, a)}：600x480 中等窗口判定；</li>
     *   <li>{@code com.x.compose.core.e1#f(Composer)}：原厂硬编码 840dp EXPANDED 门槛（阻断了 Fold6 内屏 800.7dp 的私信与设置双栏）；</li>
     *   <li>{@code com.x.compose.core.e1#g/h(Modifier, boolean)}：子页面（主页/探索/搜索/媒体）内部的 600dp 居中限宽包装器；</li>
     *   <li>{@code j0#invoke(Object, Object, Object)} + {@code c0#d()} + {@code panels.c#a}：私信右半区 760dp 二道门槛与 360dp 左栏宽度。</li>
     * </ul>
     */
    private static void findWindowAndSplitTargets(DexKitBridge bridge,
                                                  ClassLoader classLoader,
                                                  TargetCache.Bundle out) {
        try {
            FindMethod sizeQuery = new FindMethod();
            sizeQuery.matcher(MethodMatcher.create()
                    .modifiers(Modifier.STATIC)
                    .paramCount(1)
                    .paramTypes(Collections.singletonList(COMPOSER)));
            sizeQuery.searchPackages("com.x.compose.core");

            String e1ClassName = null;
            Class<?> e1Cls = null;
            Class<?> windowSizeCls = null;
            for (MethodData data : bridge.findMethod(sizeQuery)) {
                String ret = data.getReturnTypeName();
                if (ret != null && ret.startsWith("androidx.window.core.layout.")) {
                    Method m = data.getMethodInstance(classLoader);
                    if (m != null) {
                        m.setAccessible(true);
                        out.windowSizeMethod = m;
                        e1Cls = m.getDeclaringClass();
                        e1ClassName = e1Cls.getName();
                        windowSizeCls = m.getReturnType();
                        break;
                    }
                }
            }
            if (e1Cls == null || e1ClassName == null || windowSizeCls == null) {
                return;
            }

            for (Method m : e1Cls.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 2 && p[0] == boolean.class && p[1] == windowSizeCls
                        && m.getReturnType() == boolean.class) {
                    m.setAccessible(true);
                    out.windowMediumCheckMethod = m;
                } else if (p.length == 2
                        && "androidx.compose.ui.Modifier".equals(p[0].getName())
                        && p[1] == boolean.class
                        && m.getReturnType() == p[0]) {
                    m.setAccessible(true);
                    out.horizontalInsetMethods.add(m);
                }
            }

            // 收集 e1#g 与 e1#h 的调用方供 deoptimize，以及定位 e1#f(Composer)Z 与其调用方
            FindMethod e1MethodsQuery = new FindMethod();
            e1MethodsQuery.matcher(MethodMatcher.create()
                    .declaredClass(e1ClassName, StringMatchType.Equals, false)
                    .modifiers(Modifier.STATIC));
            e1MethodsQuery.searchPackages("com.x.compose.core");
            Set<String> seenInsetCallers = new HashSet<>();
            MethodData dmCallerData = null;
            for (MethodData data : bridge.findMethod(e1MethodsQuery)) {
                List<String> params = data.getParamTypeNames();
                if (params == null) {
                    continue;
                }
                if (params.size() == 2
                        && "androidx.compose.ui.Modifier".equals(params.get(0))
                        && "boolean".equals(params.get(1))) {
                    collectCallersDedup(data, classLoader, out.horizontalInsetCallers,
                            seenInsetCallers, 48);
                } else if (params.size() == 1
                        && COMPOSER.equals(params.get(0))
                        && "boolean".equals(data.getReturnTypeName())) {
                    MethodData matchedDmCaller = null;
                    boolean hasSplitCaller = false;
                    for (MethodData caller : data.getCallers()) {
                        String callerOwner = caller.getDeclaredClassName();
                        if (callerOwner == null) {
                            continue;
                        }
                        if (callerOwner.startsWith("com.x.dm.")) {
                            hasSplitCaller = true;
                            matchedDmCaller = caller;
                        } else if (callerOwner.startsWith("com.x.settings.")) {
                            hasSplitCaller = true;
                        }
                    }
                    if (hasSplitCaller) {
                        Method fMethod = data.getMethodInstance(classLoader);
                        if (fMethod != null) {
                            fMethod.setAccessible(true);
                            out.windowExpandedCheckMethod = fMethod;
                            collectCallersDedup(data, classLoader, out.windowExpandedCallers,
                                    new HashSet<>(), 8);
                            dmCallerData = matchedDmCaller;
                        }
                    }
                }
            }

            if (dmCallerData == null) {
                return;
            }
            List<String> dmCallerParams = dmCallerData.getParamTypeNames();
            if (dmCallerParams != null && !dmCallerParams.isEmpty()) {
                out.dmComponentClass = dmCallerParams.get(0);
            }
            if (out.dmComponentClass == null) {
                return;
            }

            String j0ClassName = null;
            for (MethodData inv : dmCallerData.getInvokes()) {
                if (!inv.isConstructor()) {
                    continue;
                }
                List<String> cParams = inv.getParamTypeNames();
                if (cParams != null && cParams.contains("boolean")
                        && cParams.contains(out.dmComponentClass)) {
                    j0ClassName = inv.getDeclaredClassName();
                    break;
                }
            }
            if (j0ClassName == null) {
                return;
            }

            Class<?> j0Cls = Class.forName(j0ClassName, false, classLoader);
            Method j0Invoke = j0Cls.getDeclaredMethod("invoke",
                    Object.class, Object.class, Object.class);
            j0Invoke.setAccessible(true);
            out.dmPanelsBoxLambdaMethod = j0Invoke;

            FindMethod j0Query = new FindMethod();
            j0Query.matcher(MethodMatcher.create()
                    .declaredClass(j0ClassName, StringMatchType.Equals, false)
                    .name("invoke")
                    .paramCount(3));
            for (MethodData j0Data : bridge.findMethod(j0Query)) {
                for (MethodData inv : j0Data.getInvokes()) {
                    String invOwner = inv.getDeclaredClassName();
                    if (invOwner == null) {
                        continue;
                    }
                    if (inv.isMethod() && inv.getParamCount() == 0
                            && "float".equals(inv.getReturnTypeName())
                            && invOwner.startsWith("androidx.compose.foundation.layout.")
                            && out.boxMaxWidthMethod == null) {
                        Method maxW = inv.getMethodInstance(classLoader);
                        if (maxW != null) {
                            maxW.setAccessible(true);
                            out.boxMaxWidthMethod = maxW;
                        }
                    } else if (inv.isConstructor()
                            && invOwner.startsWith("com.x.compose.decompose.panels.")
                            && out.panelsLayoutMethod == null) {
                        try {
                            Class<?> panelsCls = Class.forName(invOwner, false, classLoader);
                            for (Method pm : panelsCls.getDeclaredMethods()) {
                                if (!Modifier.isStatic(pm.getModifiers())
                                        && pm.getReturnType() == void.class
                                        && pm.getParameterCount() >= 4) {
                                    pm.setAccessible(true);
                                    out.panelsLayoutMethod = pm;
                                    break;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("windowAndSplitTargets discovery failed", throwable);
        }
    }

    private static String findCommerceStateClass(DexKitBridge bridge,
                                                 ClassLoader classLoader,
                                                 Class<?> stateInterface) {
        if (bridge == null) {
            return null;
        }
        String pkg = stateInterface != null && stateInterface.getPackage() != null
                ? stateInterface.getPackage().getName() : "com.x.main.api.landing";
        String found = searchCommerceState(bridge, classLoader, stateInterface, pkg);
        if (found != null) {
            return found;
        }
        return searchCommerceState(bridge, classLoader, stateInterface, null);
    }

    private static String searchCommerceState(DexKitBridge bridge,
                                              ClassLoader classLoader,
                                              Class<?> stateInterface,
                                              String pkg) {
        try {
            FindMethod query = new FindMethod();
            query.matcher(MethodMatcher.create()
                    .name("toString")
                    .paramCount(0)
                    .returnType("java.lang.String")
                    .usingStrings(Collections.singletonList(COMMERCE_STATE_PREFIX),
                            StringMatchType.StartsWith, false));
            if (pkg != null && !pkg.isEmpty()) {
                query.searchPackages(pkg);
            }
            for (MethodData data : bridge.findMethod(query)) {
                String owner = data.getDeclaredClassName();
                if (owner == null || owner.indexOf('$') >= 0) {
                    continue;
                }
                if (matchesCommerceState(owner, classLoader, stateInterface)) {
                    return owner;
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("commerceState discovery failed", throwable);
        }
        return null;
    }

    private static boolean matchesCommerceState(String className,
                                                ClassLoader classLoader,
                                                Class<?> stateInterface) {
        try {
            Class<?> cls = Class.forName(className, false, classLoader);
            if (cls.isInterface() || Modifier.isAbstract(cls.getModifiers())) {
                return false;
            }
            if (stateInterface != null && !stateInterface.isAssignableFrom(cls)) {
                return false;
            }
            cls.getDeclaredConstructor(String.class);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String findLargeScreenFullWidthClass(DexKitBridge bridge,
                                                        ClassLoader classLoader) {
        try {
            FindMethod query = new FindMethod();
            query.matcher(MethodMatcher.create()
                    .name("toString")
                    .paramCount(0)
                    .returnType("java.lang.String")
                    .usingStrings(Collections.singletonList(LARGE_SCREEN_FULL_WIDTH),
                            StringMatchType.Equals, false));
            query.searchPackages("com.x.main.largescreen");
            for (MethodData data : bridge.findMethod(query)) {
                String owner = data.getDeclaredClassName();
                if (owner == null || owner.indexOf('$') >= 0) {
                    continue;
                }
                try {
                    Class<?> cls = Class.forName(owner, false, classLoader);
                    if (cls.isInterface() || cls.getInterfaces().length == 0) {
                        continue;
                    }
                    for (Field f : cls.getDeclaredFields()) {
                        if (Modifier.isStatic(f.getModifiers()) && f.getType() == cls) {
                            return owner;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("largeScreenFullWidth discovery failed", throwable);
        }
        return null;
    }

    private static Method findLargeScreenLayoutMethod(Class<?> d0Class,
                                                      Class<?> vIface,
                                                      Class<?> layoutIface) {
        if (d0Class == null || vIface == null || layoutIface == null) {
            return null;
        }
        for (Method method : d0Class.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers())
                    || method.getReturnType() != void.class) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            if (params.length < 20) {
                continue;
            }
            boolean hasList = false;
            boolean hasV = false;
            boolean hasLayout = false;
            boolean hasComposer = false;
            for (Class<?> param : params) {
                if (param == List.class) {
                    hasList = true;
                } else if (param == vIface) {
                    hasV = true;
                } else if (param == layoutIface) {
                    hasLayout = true;
                } else if (COMPOSER.equals(param.getName())) {
                    hasComposer = true;
                }
            }
            if (hasList && hasV && hasLayout && hasComposer) {
                method.setAccessible(true);
                return method;
            }
        }
        return null;
    }

    private static Method findSidebarRenderMethod(Class<?> d0Class, Class<?> vIface) {
        Method best = null;
        for (Method method : d0Class.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers())
                    || method.getReturnType() != void.class) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            if (params.length < 16) {
                continue;
            }
            boolean hasList = false;
            boolean hasV = false;
            boolean hasComposer = false;
            for (Class<?> param : params) {
                if (param == List.class) {
                    hasList = true;
                } else if (param == vIface) {
                    hasV = true;
                } else if (COMPOSER.equals(param.getName())) {
                    hasComposer = true;
                }
            }
            if (hasList && hasV && hasComposer) {
                if (best == null || params.length < best.getParameterTypes().length) {
                    best = method;
                }
            }
        }
        if (best != null) {
            best.setAccessible(true);
        }
        return best;
    }

    private static void addMethodUnique(Method method, List<Method> out, Set<String> seen) {
        String key = method.getDeclaringClass().getName() + "#" + method.getName()
                + Arrays.toString(method.getParameterTypes());
        if (seen.add(key)) {
            out.add(method);
        }
    }

    private static void collectCallersDedup(MethodData target,
                                            ClassLoader classLoader,
                                            List<Method> out,
                                            Set<String> seen,
                                            int limit) {
        try {
            for (MethodData caller : target.getCallers()) {
                if (out.size() >= limit) {
                    break;
                }
                if (!caller.isMethod()) {
                    continue;
                }
                if (!seen.add(caller.getDescriptor())) {
                    continue;
                }
                try {
                    Method m = caller.getMethodInstance(classLoader);
                    if (m != null && !Modifier.isAbstract(m.getModifiers())
                            && !Modifier.isNative(m.getModifiers())) {
                        out.add(m);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasComposer(List<String> params) {
        for (String param : params) {
            if (COMPOSER.equals(param) || COMPOSER_DESC.equals(param)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasInt(List<String> params) {
        for (String param : params) {
            if ("int".equals(param) || "I".equals(param)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDirectlyInPackage(String className, String packageName) {
        if (className == null || !className.startsWith(packageName + ".")) {
            return false;
        }
        return className.indexOf('.', packageName.length() + 1) < 0;
    }

    // ---------------------------------------------------------------- legacy
    static List<Method> findTimelineMethods(ClassLoader classLoader, DexKitBridge bridge) {
        if (bridge == null) {
            return Collections.emptyList();
        }
        try {
            List<Candidate> candidates = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (String marker : MARKERS) {
                try {
                    collect(bridge, marker, classLoader, candidates, seen);
                } catch (Throwable ignored) {
                }
            }
            candidates.sort(Comparator.comparingInt(c -> c.score));
            List<Method> result = new ArrayList<>();
            for (Candidate candidate : candidates) {
                if (result.size() >= 12) {
                    break;
                }
                result.add(candidate.method);
            }
            return result;
        } catch (Throwable throwable) {
            Runtime.error("legacy discovery failed", throwable);
            return Collections.emptyList();
        }
    }

    private static void collect(DexKitBridge bridge,
                                String marker,
                                ClassLoader classLoader,
                                List<Candidate> out,
                                Set<String> seen) {
        MethodMatcher matcher = new MethodMatcher();
        matcher.usingStrings(Collections.singletonList(marker), StringMatchType.Contains, false);
        matcher.declaredClass("com.x", StringMatchType.StartsWith, true);

        FindMethod query = new FindMethod();
        query.matcher(matcher);
        query.searchPackages("com.x");

        for (MethodData data : bridge.findMethod(query)) {
            String returnType = data.getReturnTypeName();
            List<String> params = data.getParamTypeNames();
            boolean returnList = isListType(returnType);
            boolean paramList = false;
            for (String param : params) {
                if (isListType(param)) {
                    paramList = true;
                    break;
                }
            }
            if ((!returnList && !paramList) || params.size() > 4) {
                continue;
            }
            String key = data.getDescriptor();
            if (!seen.add(key)) {
                continue;
            }
            try {
                Method method = data.getMethodInstance(classLoader);
                if (method == null || Modifier.isAbstract(method.getModifiers())) {
                    continue;
                }
                int score = returnList ? (returnType.contains("ImmutableList") ? 0 : 1) : 2;
                out.add(new Candidate(method, score));
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isListType(String type) {
        if (type == null) {
            return false;
        }
        return type.endsWith("List") || type.endsWith("List<")
                || "java.util.Collection".equals(type)
                || type.contains("kotlinx.collections.immutable");
    }

    private static final class Candidate {
        final Method method;
        final int score;

        Candidate(Method method, int score) {
            this.method = method;
            this.score = score;
        }
    }
}
