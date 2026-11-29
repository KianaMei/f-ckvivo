package dev.xhook.nav;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 从 X 的路由参数对象零硬编码反射提取 {@link HistoryRecord}：
 * <ul>
 *   <li>帖子详情：{@code PostDetailArgs}（{@code qm} 及其子类 {@code FromPostResult} / {@code FromId}）；</li>
 *   <li>用户主页：{@code UserProfileArgs}（{@code ft}）；</li>
 *   <li>视频全屏观看：{@code VideoTabArgs}（{@code tu}，含 {@code pinnedPost} 的 {@code FromResult} / {@code FromId}）；</li>
 *   <li>帖子媒体/视频全屏查看：{@code MediaGalleryArgs}（{@code je}，经 {@code Referrer.post} 提取原帖）；</li>
 *   <li>外链关联帖子：{@code LinkWithPostDetailArgs}（{@code hc}，提取 {@code postId}）。</li>
 * </ul>
 *
 * <p>仅拦截显式页面跳转参数，日常信息流（首页/探索/关注流）滑动与自动播放绝不触发、绝不入库。</p>
 */
public final class HistoryExtractor {
    private static final Method NONE_METHOD = sentinelMethod();

    private static final Map<Class<?>, Method> URL_METHOD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> POST_ID_METHOD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Boolean> POST_RESULT_TYPE_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> AUTHOR_METHOD_CACHE = new ConcurrentHashMap<>();

    private HistoryExtractor() {
    }

    public static HistoryRecord extract(Object screenArgs,
                                        Class<?> postDetailBase,
                                        Class<?> userProfileArgs,
                                        long nowMs) {
        return extract(screenArgs, postDetailBase, userProfileArgs, null, null, null, nowMs);
    }

    public static HistoryRecord extract(Object screenArgs,
                                        Class<?> postDetailBase,
                                        Class<?> userProfileArgs,
                                        Class<?> videoTabArgs,
                                        Class<?> mediaGalleryArgs,
                                        Class<?> linkWithPostDetailArgs,
                                        long nowMs) {
        if (screenArgs == null) {
            return null;
        }
        try {
            if (postDetailBase != null && postDetailBase.isInstance(screenArgs)) {
                return extractPost(screenArgs, nowMs);
            }
            if (userProfileArgs != null && userProfileArgs.isInstance(screenArgs)) {
                return extractProfile(screenArgs, nowMs);
            }
            if (videoTabArgs != null && videoTabArgs.isInstance(screenArgs)) {
                return extractFromMediaOrVideo(screenArgs, nowMs);
            }
            if (mediaGalleryArgs != null && mediaGalleryArgs.isInstance(screenArgs)) {
                return extractFromMediaOrVideo(screenArgs, nowMs);
            }
            if (linkWithPostDetailArgs != null && linkWithPostDetailArgs.isInstance(screenArgs)) {
                return extractFromLinkPost(screenArgs, nowMs);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static HistoryRecord extractPost(Object args, long nowMs) {
        String baseUrl = invokeUrlMethod(args, "https://x.com/");
        long postId = HistoryRecord.extractPostIdFromUrl(baseUrl);
        if (postId <= 0L) {
            postId = invokeLongIdMethod(args);
        }
        Object postResult = findPostResult(args, 2);
        return buildPostRecord(postId, baseUrl, postResult, nowMs);
    }

    /** VideoTabArgs / MediaGalleryArgs：仅在明确携带来源帖子（pinnedPost / referrer.post）时入库。 */
    private static HistoryRecord extractFromMediaOrVideo(Object args, long nowMs) {
        Object postResult = findPostResult(args, 2);
        if (postResult != null) {
            return buildPostRecord(-1L, null, postResult, nowMs);
        }
        // VideoTabArgs.FromId(postId=PostIdentifier(value=long)) 兜底提取 postId
        long postId = findNestedPostId(args, 2);
        if (postId > 1_000_000L) {
            return HistoryRecord.forPost(postId, "https://x.com/i/status/" + postId,
                    "", "", "", nowMs);
        }
        return null;
    }

    /** LinkWithPostDetailArgs：提取字段中的正数 postId（> 1_000_000L）。 */
    private static HistoryRecord extractFromLinkPost(Object args, long nowMs) {
        long postId = findDirectLongField(args);
        if (postId > 1_000_000L) {
            return HistoryRecord.forPost(postId, "https://x.com/i/status/" + postId,
                    "", "", "", nowMs);
        }
        return null;
    }

    private static HistoryRecord buildPostRecord(long postId,
                                                 String baseUrl,
                                                 Object postResult,
                                                 long nowMs) {
        String url = (baseUrl != null && baseUrl.startsWith("https://x.com/")) ? baseUrl : "";
        String authorName = "";
        String authorHandle = "";
        String snippet = "";

        if (postResult != null) {
            String postUrl = invokePublicString(postResult, "getUrl");
            if (postUrl != null && postUrl.startsWith("https://x.com/")
                    && !postUrl.contains("/unavailable/")) {
                url = postUrl;
                authorHandle = HistoryRecord.extractHandleFromStatusUrl(postUrl);
                if (postId <= 0L) {
                    postId = HistoryRecord.extractPostIdFromUrl(postUrl);
                }
            }
            if (postId <= 0L) {
                postId = extractIdFromPostResult(postResult);
            }
            String text = invokePublicString(postResult, "getText");
            if (text != null) {
                snippet = text;
            }
            Object author = invokeAuthorMethod(postResult);
            if (author != null) {
                String name = invokePublicString(author, "getName");
                if (name != null) {
                    authorName = name;
                }
            }
        }
        if (postId <= 0L) {
            return null;
        }
        if (url.isEmpty()) {
            url = "https://x.com/i/status/" + postId;
        }
        return HistoryRecord.forPost(postId, url, authorName, authorHandle, snippet, nowMs);
    }

    private static HistoryRecord extractProfile(Object args, long nowMs) {
        String url = invokeUrlMethod(args, "https://x.com/");
        if (url == null || !url.startsWith("https://x.com/")) {
            return null;
        }
        String handle = HistoryRecord.extractHandleFromProfileUrl(url);
        if (handle.isEmpty()) {
            return null;
        }
        return HistoryRecord.forProfile(url, "", handle, nowMs);
    }

    private static String invokeUrlMethod(Object target, String expectedPrefix) {
        Class<?> cls = target.getClass();
        Method cached = URL_METHOD_CACHE.get(cls);
        if (cached == NONE_METHOD) {
            return null;
        }
        if (cached != null) {
            try {
                Object val = cached.invoke(target);
                return val instanceof String ? (String) val : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
        for (Method m : cls.getMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    || m.getParameterCount() != 0
                    || m.getReturnType() != String.class
                    || "toString".equals(m.getName())) {
                continue;
            }
            try {
                m.setAccessible(true);
                Object val = m.invoke(target);
                if (val instanceof String && ((String) val).startsWith(expectedPrefix)) {
                    URL_METHOD_CACHE.put(cls, m);
                    return (String) val;
                }
            } catch (Throwable ignored) {
            }
        }
        URL_METHOD_CACHE.put(cls, NONE_METHOD);
        return null;
    }

    private static long invokeLongIdMethod(Object target) {
        Class<?> cls = target.getClass();
        Method cached = POST_ID_METHOD_CACHE.get(cls);
        if (cached == NONE_METHOD) {
            return -1L;
        }
        if (cached != null) {
            try {
                Object val = cached.invoke(target);
                return val instanceof Long ? (Long) val : -1L;
            } catch (Throwable ignored) {
                return -1L;
            }
        }
        for (Method m : cls.getMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    || m.getParameterCount() != 0
                    || m.getReturnType() != long.class) {
                continue;
            }
            try {
                m.setAccessible(true);
                Object val = m.invoke(target);
                if (val instanceof Long && (Long) val > 1000L) {
                    POST_ID_METHOD_CACHE.put(cls, m);
                    return (Long) val;
                }
            } catch (Throwable ignored) {
            }
        }
        POST_ID_METHOD_CACHE.put(cls, NONE_METHOD);
        return -1L;
    }

    /** 按运行时实际类型递归查找 PostResult（兼容声明为接口 p6 而运行时为 r1 的字段，以及两层嵌套）。 */
    private static Object findPostResult(Object root, int depth) {
        if (root == null || depth < 0) {
            return null;
        }
        if (isPostResultType(root.getClass())) {
            return root;
        }
        if (depth == 0) {
            return null;
        }
        for (Class<?> c = root.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> ft = f.getType();
                if (ft.isPrimitive() || ft == String.class || ft.isArray()
                        || java.util.Collection.class.isAssignableFrom(ft)
                        || java.util.Map.class.isAssignableFrom(ft)) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(root);
                    if (val == null) {
                        continue;
                    }
                    if (isPostResultType(val.getClass())) {
                        return val;
                    }
                    if (depth > 1 && shouldDescend(val.getClass())) {
                        Object nested = findPostResult(val, depth - 1);
                        if (nested != null) {
                            return nested;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static boolean shouldDescend(Class<?> cls) {
        String name = cls.getName();
        return name.startsWith("com.x.navigation.")
                || name.startsWith("com.x.models.")
                || name.startsWith("NavAndHistoryTest");
    }

    private static boolean isPostResultType(Class<?> cls) {
        Boolean cached = POST_RESULT_TYPE_CACHE.get(cls);
        if (cached != null) {
            return cached;
        }
        boolean matched = hasNoArgMethod(cls, "getText", String.class)
                && hasNoArgMethod(cls, "getUrl", String.class);
        POST_RESULT_TYPE_CACHE.put(cls, matched);
        return matched;
    }

    private static long extractIdFromPostResult(Object postResult) {
        try {
            Method m = postResult.getClass().getMethod("getId");
            Object idObj = m.invoke(postResult);
            if (idObj instanceof Long) {
                return (Long) idObj;
            }
            if (idObj != null) {
                return findDirectLongField(idObj);
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private static long findNestedPostId(Object root, int depth) {
        if (root == null || depth <= 0) {
            return -1L;
        }
        for (Class<?> c = root.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> ft = f.getType();
                if (ft.isPrimitive() || ft == String.class || ft.isArray()) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(root);
                    if (val == null || !shouldDescend(val.getClass())) {
                        continue;
                    }
                    String clsName = val.getClass().getName();
                    if (clsName.startsWith("com.x.models.")) {
                        long direct = findDirectLongField(val);
                        if (direct > 1_000_000L) {
                            return direct;
                        }
                    }
                    long nested = findNestedPostId(val, depth - 1);
                    if (nested > 1_000_000L) {
                        return nested;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return -1L;
    }

    private static long findDirectLongField(Object target) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == long.class) {
                    try {
                        f.setAccessible(true);
                        long val = f.getLong(target);
                        if (val > 1_000_000L) {
                            return val;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return -1L;
    }

    private static Object invokeAuthorMethod(Object postResult) {
        Class<?> cls = postResult.getClass();
        Method cached = AUTHOR_METHOD_CACHE.get(cls);
        if (cached == NONE_METHOD) {
            return null;
        }
        if (cached != null) {
            try {
                return cached.invoke(postResult);
            } catch (Throwable ignored) {
                return null;
            }
        }
        for (Method m : cls.getMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0) {
                continue;
            }
            Class<?> ret = m.getReturnType();
            if (ret.isPrimitive() || ret == String.class || ret == Object.class) {
                continue;
            }
            if (ret.getName().startsWith("com.x.models.")
                    && hasNoArgMethod(ret, "getName", String.class)) {
                m.setAccessible(true);
                AUTHOR_METHOD_CACHE.put(cls, m);
                try {
                    return m.invoke(postResult);
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        AUTHOR_METHOD_CACHE.put(cls, NONE_METHOD);
        return null;
    }

    private static boolean hasNoArgMethod(Class<?> type, String name, Class<?> returnType) {
        try {
            Method m = type.getMethod(name);
            return m.getReturnType() == returnType;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String invokePublicString(Object target, String methodName) {
        try {
            Method m = target.getClass().getMethod(methodName);
            Object val = m.invoke(target);
            return val instanceof String ? (String) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method sentinelMethod() {
        try {
            return Object.class.getDeclaredMethod("toString");
        } catch (Throwable ignored) {
            return null;
        }
    }
}
