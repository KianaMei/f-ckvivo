package dev.xhook.nav;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * 永久浏览历史记录条目（帖子详情 / 用户主页）及纯文本/URL 归一化工具。
 */
public final class HistoryRecord {
    public static final String KIND_POST = "post";
    public static final String KIND_PROFILE = "profile";
    public static final int MAX_SNIPPET_LENGTH = 360;

    public final long id;
    public final String kind;
    public final String itemKey;
    public final String url;
    public final String authorName;
    public final String authorHandle;
    public final String snippet;
    public final long visitedAt;
    public final int visitCount;

    public HistoryRecord(long id,
                         String kind,
                         String itemKey,
                         String url,
                         String authorName,
                         String authorHandle,
                         String snippet,
                         long visitedAt,
                         int visitCount) {
        this.id = id;
        this.kind = kind == null ? KIND_POST : kind;
        this.itemKey = itemKey == null ? "" : itemKey;
        this.url = url == null ? "" : url;
        this.authorName = authorName == null ? "" : authorName;
        this.authorHandle = authorHandle == null ? "" : authorHandle;
        this.snippet = snippet == null ? "" : snippet;
        this.visitedAt = visitedAt;
        this.visitCount = Math.max(1, visitCount);
    }

    public static HistoryRecord forPost(long postId,
                                        String url,
                                        String authorName,
                                        String authorHandle,
                                        String snippet,
                                        long visitedAt) {
        if (postId <= 0L) {
            return null;
        }
        String key = String.valueOf(postId);
        String resolvedUrl = (url == null || url.isEmpty())
                ? "https://x.com/i/status/" + postId : url;
        String handle = normalizeHandle(authorHandle);
        if (handle.isEmpty()) {
            handle = extractHandleFromStatusUrl(resolvedUrl);
        }
        String name = normalizeText(authorName, 80);
        String cleanSnippet = normalizeText(snippet, MAX_SNIPPET_LENGTH);
        return new HistoryRecord(0L, KIND_POST, key, resolvedUrl, name, handle, cleanSnippet,
                visitedAt, 1);
    }

    public static HistoryRecord forProfile(String url,
                                           String authorName,
                                           String authorHandle,
                                           long visitedAt) {
        if (url == null || url.isEmpty()) {
            return null;
        }
        String key = buildProfileKey(url);
        if (key.isEmpty()) {
            return null;
        }
        String handle = normalizeHandle(authorHandle);
        if (handle.isEmpty()) {
            handle = extractHandleFromProfileUrl(url);
        }
        String name = normalizeText(authorName, 80);
        return new HistoryRecord(0L, KIND_PROFILE, key, url, name, handle, "", visitedAt, 1);
    }

    public boolean isPost() {
        return KIND_POST.equals(kind);
    }

    public String displayTitle() {
        if (!authorName.isEmpty()) {
            return authorName;
        }
        if (!authorHandle.isEmpty()) {
            return authorHandle;
        }
        if (isPost()) {
            return "帖子 #" + itemKey;
        }
        return itemKey.startsWith("uid:") ? "用户 " + itemKey.substring(4) : "@" + itemKey;
    }

    public static String normalizeText(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen + 4));
        boolean prevSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isWhitespace(c)) {
                if (sb.length() > 0 && !prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else if (!Character.isISOControl(c)) {
                sb.append(c);
                prevSpace = false;
                if (sb.length() > maxLen) {
                    break;
                }
            }
        }
        String result = sb.toString().trim();
        if (result.length() > maxLen) {
            return result.substring(0, maxLen).trim() + "…";
        }
        return result;
    }

    public static String normalizeHandle(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        while (trimmed.startsWith("@")) {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.isEmpty() || "i".equalsIgnoreCase(trimmed)
                || "unavailable".equalsIgnoreCase(trimmed)) {
            return "";
        }
        return "@" + trimmed;
    }

    /** 从 {@code https://x.com/<handle>/status/<id>} 提取 {@code @handle}，跳过 {@code i}/{@code unavailable}。 */
    public static String extractHandleFromStatusUrl(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        String path = stripHostAndQuery(url);
        if (path.isEmpty()) {
            return "";
        }
        String[] parts = path.split("/");
        if (parts.length >= 3 && "status".equalsIgnoreCase(parts[1])) {
            return normalizeHandle(parts[0]);
        }
        return "";
    }

    /** 从 {@code https://x.com/<handle>} 或 {@code https://x.com/i/user/<id>} 提取可读句柄。 */
    public static String extractHandleFromProfileUrl(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        String path = stripHostAndQuery(url);
        if (path.isEmpty()) {
            return "";
        }
        String[] parts = path.split("/");
        if (parts.length >= 3 && "i".equalsIgnoreCase(parts[0])
                && "user".equalsIgnoreCase(parts[1]) && !parts[2].isEmpty()) {
            return "ID " + parts[2];
        }
        if (parts.length >= 1 && !parts[0].isEmpty() && !"i".equalsIgnoreCase(parts[0])) {
            return normalizeHandle(parts[0]);
        }
        return "";
    }

    /** 为主页 URL 生成稳定的去重主键（小写用户名或 {@code uid:<id>}）。 */
    public static String buildProfileKey(String url) {
        String path = stripHostAndQuery(url);
        if (path.isEmpty()) {
            return "";
        }
        String[] parts = path.split("/");
        if (parts.length >= 3 && "i".equalsIgnoreCase(parts[0])
                && "user".equalsIgnoreCase(parts[1]) && !parts[2].isEmpty()) {
            return "uid:" + parts[2];
        }
        if (parts.length >= 1 && !parts[0].isEmpty() && !"i".equalsIgnoreCase(parts[0])) {
            return parts[0].toLowerCase(Locale.ROOT);
        }
        return "";
    }

    /** 解析 {@code https://x.com/i/status/<id>} 或 {@code https://x.com/<u >/status/<id>} 的数字 postId。 */
    public static long extractPostIdFromUrl(String url) {
        if (url == null || url.isEmpty()) {
            return -1L;
        }
        String path = stripHostAndQuery(url);
        if (path.isEmpty()) {
            return -1L;
        }
        String[] parts = path.split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if ("status".equalsIgnoreCase(parts[i]) || "statuses".equalsIgnoreCase(parts[i])) {
                try {
                    long id = Long.parseLong(parts[i + 1]);
                    return id > 0L ? id : -1L;
                } catch (NumberFormatException ignored) {
                    return -1L;
                }
            }
        }
        return -1L;
    }

    public static String formatTime(long visitedAt, long nowMs) {
        if (visitedAt <= 0L) {
            return "";
        }
        long diff = nowMs - visitedAt;
        if (diff >= 0L && diff < 60_000L) {
            return "刚刚";
        }
        if (diff >= 0L && diff < 3_600_000L) {
            return (diff / 60_000L) + " 分钟前";
        }
        Calendar nowCal = Calendar.getInstance();
        nowCal.setTimeInMillis(nowMs);
        Calendar targetCal = Calendar.getInstance();
        targetCal.setTimeInMillis(visitedAt);

        Date date = new Date(visitedAt);
        if (nowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR)) {
            int dayDiff = nowCal.get(Calendar.DAY_OF_YEAR) - targetCal.get(Calendar.DAY_OF_YEAR);
            if (dayDiff == 0) {
                return "今天 " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(date);
            }
            if (dayDiff == 1) {
                return "昨天 " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(date);
            }
            return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(date);
        }
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(date);
    }

    private static String stripHostAndQuery(String url) {
        String s = url.trim();
        int q = s.indexOf('?');
        if (q >= 0) {
            s = s.substring(0, q);
        }
        int hash = s.indexOf('#');
        if (hash >= 0) {
            s = s.substring(0, hash);
        }
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            int slash = s.indexOf('/', scheme + 3);
            if (slash < 0) {
                return "";
            }
            s = s.substring(slash + 1);
        }
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
