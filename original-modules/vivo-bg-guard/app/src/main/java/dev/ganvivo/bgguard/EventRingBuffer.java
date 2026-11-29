package dev.ganvivo.bgguard;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * 纯内存环形拦截记录器（驻留 com.vivo.sps 内存，绝不写磁盘文件）。
 */
public final class EventRingBuffer {

    public static final String VERDICT_BLOCKED_IRON = "BLOCKED_IRON";
    public static final String VERDICT_BLOCKED_STD = "BLOCKED_STD";
    public static final String VERDICT_BLOCKED_FREEZE = "BLOCKED_FREEZE";
    public static final String VERDICT_ALLOW_MANUAL = "ALLOW_MANUAL";
    public static final String VERDICT_ALLOW_LOW_MEM = "ALLOW_LOW_MEM";
    public static final String VERDICT_ALLOW_GAME = "ALLOW_GAME";
    public static final String VERDICT_ALLOW_RELEASE = "ALLOW_RELEASE";
    public static final String VERDICT_ALLOW_PAUSED = "ALLOW_PAUSED";

    private static final int MAX_EVENTS = 220;
    private static final long DEDUPE_MS = 650L;

    private static final Object LOCK = new Object();
    private static final Deque<String> RING = new ArrayDeque<String>(MAX_EVENTS);
    private static final Map<String, Long> RECENT_DEDUPE = new HashMap<String, Long>();

    private static int sSeq = 0;
    private static int sTotalBlocked = 0;
    private static int sBlockedIron = 0;
    private static int sBlockedStd = 0;
    private static int sBlockedFreeze = 0;
    private static int sAllowManual = 0;
    private static int sAllowValve = 0;

    private EventRingBuffer() {
    }

    static void record(String pkg, String verdict, String actionType, String reason, int tier, int memAvailMb) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        String safeAction = sanitize(actionType);
        String safeReason = sanitize(reason);
        String dedupeKey = pkg + "|" + verdict + "|" + safeAction;

        synchronized (LOCK) {
            Long prev = RECENT_DEDUPE.get(dedupeKey);
            if (prev != null && (now - prev.longValue()) < DEDUPE_MS) {
                return;
            }
            RECENT_DEDUPE.put(dedupeKey, Long.valueOf(now));
            if (RECENT_DEDUPE.size() > 160) {
                RECENT_DEDUPE.clear();
            }

            sSeq++;
            if (VERDICT_BLOCKED_IRON.equals(verdict)) {
                sTotalBlocked++;
                sBlockedIron++;
            } else if (VERDICT_BLOCKED_STD.equals(verdict)) {
                sTotalBlocked++;
                sBlockedStd++;
            } else if (VERDICT_BLOCKED_FREEZE.equals(verdict)) {
                sTotalBlocked++;
                sBlockedFreeze++;
            } else if (VERDICT_ALLOW_MANUAL.equals(verdict)) {
                sAllowManual++;
            } else if (VERDICT_ALLOW_LOW_MEM.equals(verdict)
                    || VERDICT_ALLOW_GAME.equals(verdict)
                    || VERDICT_ALLOW_RELEASE.equals(verdict)) {
                sAllowValve++;
            }

            String line = now + "|" + sSeq + "|" + verdict + "|" + sanitize(pkg)
                    + "|" + tier + "|" + memAvailMb + "|" + safeAction + "|" + safeReason;
            if (RING.size() >= MAX_EVENTS) {
                RING.removeFirst();
            }
            RING.addLast(line);
        }
    }

    static ArrayList<String> snapshotEvents() {
        synchronized (LOCK) {
            return new ArrayList<String>(RING);
        }
    }

    static int[] snapshotCounters() {
        synchronized (LOCK) {
            return new int[]{
                    sTotalBlocked,
                    sBlockedIron,
                    sBlockedStd,
                    sBlockedFreeze,
                    sAllowManual,
                    sAllowValve
            };
        }
    }

    static void clear() {
        synchronized (LOCK) {
            RING.clear();
            RECENT_DEDUPE.clear();
            sTotalBlocked = 0;
            sBlockedIron = 0;
            sBlockedStd = 0;
            sBlockedFreeze = 0;
            sAllowManual = 0;
            sAllowValve = 0;
        }
    }

    private static String sanitize(String s) {
        if (s == null) {
            return "";
        }
        return s.replace('|', '/').replace('\n', ' ').replace('\r', ' ').trim();
    }
}
