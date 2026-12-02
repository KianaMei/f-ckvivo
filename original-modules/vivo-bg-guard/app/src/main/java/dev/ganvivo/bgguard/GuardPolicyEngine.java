package dev.ganvivo.bgguard;

import android.app.ActivityManager;
import android.app.Application;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 运行在 com.vivo.sps 内的后台保护核心策略引擎。
 */
public final class GuardPolicyEngine {

    public static final int VALVE_NORMAL = 0;
    public static final int VALVE_LOW_MEM = 1;
    public static final int VALVE_GAME = 2;
    public static final int VALVE_RELEASE = 3;
    public static final int VALVE_CRITICAL = 4;

    private static final Uri URI_HIGH_POWER_TABLE =
            Uri.parse("content://com.vivo.abe.highpower.provider/malicelist");
    private static final Uri URI_HIGH_POWER_ROOT =
            Uri.parse("content://com.vivo.abe.highpower.provider");
    private static final Uri URI_LOCKED_UPSLIDE =
            Uri.parse("content://com.vivo.upslide.speedup.provider/speedupwhitelist");
    private static final Uri URI_LOCKED_LAUNCHER =
            Uri.parse("content://com.android.launcher.speedup.provider/speedupwhitelist");

    private static final long MANUAL_SWIPE_TTL_MS = 4500L;
    private static final long MEMINFO_CACHE_MS = 1500L;
    private static final long GAME_CHECK_CACHE_MS = 4000L;
    private static final long SYS_LIST_MIN_REFRESH_MS = 3000L;

    static final class Decision {
        final boolean shouldBlock;
        final String verdict;
        final int tier;
        final int memAvailMb;

        Decision(boolean shouldBlock, String verdict, int tier, int memAvailMb) {
            this.shouldBlock = shouldBlock;
            this.verdict = verdict;
            this.tier = tier;
            this.memAvailMb = memAvailMb;
        }
    }

    private static final Object LOCK = new Object();
    private static volatile Context sContext;
    private static volatile ClassLoader sClassLoader;
    private static volatile boolean sInitialized = false;
    private static volatile boolean sRmsProcess;
    // Registered-only broadcasts and their elapsed-time sequence belong to this boot.
    private static long sNewestConfigSequence;
    private static volatile Handler sMainHandler;

    private static GuardConfig sConfig = new GuardConfig();
    private static final Set<String> sSystemHighPower = new LinkedHashSet<String>();
    private static final Set<String> sSystemLocked = new LinkedHashSet<String>();
    private static final Set<String> sGamePackages = new LinkedHashSet<String>();
    private static final Map<String, Long> sManualSwipeTickets = new HashMap<String, Long>();

    private static volatile long sLastMemReadMs = 0L;
    private static volatile int sCachedMemAvailMb = 4096;
    private static volatile int sCachedMemTotalMb = 16384;

    private static volatile long sLastGameCheckMs = 0L;
    private static volatile String sActiveForegroundGame = "";

    private static volatile long sTier1ReleaseUntilMs = 0L;
    private static volatile int sLastOomValveState = -1;
    private static volatile long sLastSysRefreshMs = 0L;

    private GuardPolicyEngine() {
    }

    static void attach(Application app, ClassLoader cl, boolean rmsProcess) {
        if (app == null) {
            return;
        }
        synchronized (LOCK) {
            sContext = app;
            if (cl != null) {
                sClassLoader = cl;
            }
            if (sInitialized) {
                return;
            }
            sInitialized = true;
            sRmsProcess = rmsProcess;
            sMainHandler = new Handler(Looper.getMainLooper());
        }

        if (rmsProcess) {
            OomBridge.init(sClassLoader);
        }
        registerObservers();
        loadConfigFromGlobalSettings();
        refreshSystemListsAsync(true);
        Logx.i("GuardPolicyEngine attached in " + Application.getProcessName());
    }

    static Context getContext() {
        return sContext;
    }

    static GuardConfig getConfigCopy() {
        synchronized (LOCK) {
            return sConfig.copy();
        }
    }

    static boolean isConfigPersisted() {
        try {
            String raw = Settings.Global.getString(sContext.getContentResolver(), GuardConfig.SETTINGS_GLOBAL_KEY);
            GuardConfig disk = GuardConfig.parse(raw);
            return disk != null && disk.toJsonString().equals(getConfigCopy().toJsonString());
        } catch (RuntimeException e) {
            return false;
        }
    }

    static synchronized void applyNewConfig(GuardConfig newCfg, long sequence) {
        if (!sRmsProcess || newCfg == null || sequence <= 0 || sequence < sNewestConfigSequence) {
            return;
        }
        sNewestConfigSequence = sequence;
        if (!saveConfigToGlobalSettings(newCfg)) {
            return;
        }
        synchronized (LOCK) {
            sConfig = newCfg.copy();
        }
        syncOomBridgeNow(true);
    }

    static void triggerTier1Release(long durationMs) {
        long dur = durationMs > 0L ? durationMs : 30_000L;
        sTier1ReleaseUntilMs = SystemClock.elapsedRealtime() + dur;
        syncOomBridgeNow(true);
        Handler h = sMainHandler;
        if (h != null) {
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    syncOomBridgeNow(true);
                }
            }, dur + 500L);
        }
    }

    static boolean isTier1ReleaseActive() {
        return SystemClock.elapsedRealtime() < sTier1ReleaseUntilMs;
    }

    static long getTier1ReleaseRemainingSec() {
        long rem = sTier1ReleaseUntilMs - SystemClock.elapsedRealtime();
        return rem > 0L ? (rem + 999L) / 1000L : 0L;
    }

    static void grantManualSwipeTicket(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        int tier;
        synchronized (LOCK) {
            tier = sConfig.effectiveTier(pkg, sSystemHighPower, sSystemLocked);
            if (tier == GuardConfig.TIER_NONE) return;
            sManualSwipeTickets.put(pkg, now + MANUAL_SWIPE_TTL_MS);
        }
        syncOomBridgeNow(true);
        EventRingBuffer.record(pkg, EventRingBuffer.VERDICT_ALLOW_MANUAL, "manual_swipe",
                "你在最近任务手动划掉了卡片", tier, getMemAvailMb());
        Handler h = sMainHandler;
        if (h != null) {
            h.postDelayed(() -> syncOomBridgeNow(true), MANUAL_SWIPE_TTL_MS);
        }
    }

    static boolean hasManualSwipeTicket(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            Long exp = sManualSwipeTickets.get(pkg);
            if (exp == null) {
                return false;
            }
            if (now < exp.longValue()) {
                return true;
            }
            sManualSwipeTickets.remove(pkg);
            return false;
        }
    }

    static Decision evaluateKill(String pkg, boolean isFreeze) {
        if (pkg == null || pkg.isEmpty() || "dev.ganvivo.bgguard".equals(pkg)) {
            return new Decision(false, null, GuardConfig.TIER_NONE, getMemAvailMb());
        }
        if ("com.vivo.sps".equals(pkg) || "android".equals(pkg) || "com.android.systemui".equals(pkg)) {
            return new Decision(false, null, GuardConfig.TIER_NONE, getMemAvailMb());
        }

        GuardConfig cfg;
        int tier;
        synchronized (LOCK) {
            cfg = sConfig;
            tier = cfg.effectiveTier(pkg, sSystemHighPower, sSystemLocked);
        }

        int availMb = getMemAvailMb();
        int valve = computeValveState(cfg, availMb);
        if (sRmsProcess) maybeSyncOomOnValveTransition(valve);
        if (tier == GuardConfig.TIER_NONE) {
            return new Decision(false, null, GuardConfig.TIER_NONE, availMb);
        }
        if (!cfg.masterEnabled) {
            return new Decision(false, EventRingBuffer.VERDICT_ALLOW_PAUSED, tier, availMb);
        }

        if (hasManualSwipeTicket(pkg)) {
            return new Decision(false, EventRingBuffer.VERDICT_ALLOW_MANUAL, tier, availMb);
        }

        if (isFreeze) {
            if (tier == GuardConfig.TIER_IRON && cfg.protectFreezeForIron) {
                if (valve == VALVE_CRITICAL) {
                    return new Decision(false, EventRingBuffer.VERDICT_ALLOW_LOW_MEM, tier, availMb);
                }
                return new Decision(true, EventRingBuffer.VERDICT_BLOCKED_FREEZE, tier, availMb);
            }
            return new Decision(false, null, tier, availMb);
        }

        if (valve == VALVE_CRITICAL) {
            return new Decision(false, EventRingBuffer.VERDICT_ALLOW_LOW_MEM, tier, availMb);
        }

        if (tier == GuardConfig.TIER_IRON) {
            return new Decision(true, EventRingBuffer.VERDICT_BLOCKED_IRON, tier, availMb);
        }

        if (valve == VALVE_RELEASE) {
            return new Decision(false, EventRingBuffer.VERDICT_ALLOW_RELEASE, tier, availMb);
        }
        if (valve == VALVE_LOW_MEM) {
            return new Decision(false, EventRingBuffer.VERDICT_ALLOW_LOW_MEM, tier, availMb);
        }
        if (valve == VALVE_GAME) {
            return new Decision(false, EventRingBuffer.VERDICT_ALLOW_GAME, tier, availMb);
        }

        return new Decision(true, EventRingBuffer.VERDICT_BLOCKED_STD, tier, availMb);
    }

    static int currentValveState() {
        GuardConfig cfg;
        synchronized (LOCK) {
            cfg = sConfig;
        }
        return computeValveState(cfg, getMemAvailMb());
    }

    private static int computeValveState(GuardConfig cfg, int availMb) {
        if (availMb > 0 && availMb < cfg.criticalMemMb) {
            return VALVE_CRITICAL;
        }
        if (isTier1ReleaseActive()) {
            return VALVE_RELEASE;
        }
        if (availMb > 0 && availMb < cfg.memValveMb) {
            return VALVE_LOW_MEM;
        }
        if (cfg.autoYieldOnGame && !getActiveForegroundGame().isEmpty()) {
            return VALVE_GAME;
        }
        return VALVE_NORMAL;
    }

    private static void maybeSyncOomOnValveTransition(int newValve) {
        if (newValve == sLastOomValveState) {
            return;
        }
        syncOomBridgeNow(false);
    }

    static synchronized void syncOomBridgeNow(boolean force) {
        // OomCommonList and the AMS skipper are shared by both SPS processes.
        if (!sRmsProcess) {
            return;
        }
        GuardConfig cfg;
        Set<String> iron = new LinkedHashSet<String>();
        Set<String> standard = new LinkedHashSet<String>();
        synchronized (LOCK) {
            cfg = sConfig.copy();
            for (String p : cfg.ironPackages) {
                if (!cfg.excludedPackages.contains(p)) {
                    iron.add(p);
                }
            }
            for (String p : cfg.standardManualPackages) {
                if (!cfg.excludedPackages.contains(p) && !iron.contains(p)) {
                    standard.add(p);
                }
            }
            if (cfg.syncHighPowerEnabled) {
                for (String p : sSystemHighPower) {
                    if (!cfg.excludedPackages.contains(p) && !iron.contains(p)) {
                        standard.add(p);
                    }
                }
            }
            if (cfg.syncLockedAppsEnabled) {
                for (String p : sSystemLocked) {
                    if (!cfg.excludedPackages.contains(p) && !iron.contains(p)) {
                        standard.add(p);
                    }
                }
            }
            long now = SystemClock.elapsedRealtime();
            sManualSwipeTickets.values().removeIf(expiry -> expiry <= now);
            iron.removeAll(sManualSwipeTickets.keySet());
            standard.removeAll(sManualSwipeTickets.keySet());
        }

        int availMb = getMemAvailMb();
        int valve = computeValveState(cfg, availMb);
        if (!force && valve == sLastOomValveState) {
            return;
        }
        sLastOomValveState = valve;

        if (!cfg.masterEnabled || valve == VALVE_CRITICAL) {
            OomBridge.clearAll();
            return;
        }

        Collection<String> effectiveStd = (valve == VALVE_NORMAL)
                ? standard
                : Collections.<String>emptyList();
        OomBridge.syncProtection(cfg.oomAdjProtectEnabled, iron, effectiveStd);
    }

    static ArrayList<String> snapshotSystemHighPower() {
        synchronized (LOCK) {
            return new ArrayList<String>(sSystemHighPower);
        }
    }

    static ArrayList<String> snapshotSystemLocked() {
        synchronized (LOCK) {
            return new ArrayList<String>(sSystemLocked);
        }
    }

    static String getActiveForegroundGame() {
        long now = SystemClock.elapsedRealtime();
        if (now - sLastGameCheckMs < GAME_CHECK_CACHE_MS) {
            return sActiveForegroundGame;
        }
        sLastGameCheckMs = now;
        Context ctx = sContext;
        if (ctx == null) {
            sActiveForegroundGame = "";
            return "";
        }
        Set<String> games;
        synchronized (LOCK) {
            if (sGamePackages.isEmpty()) {
                sActiveForegroundGame = "";
                return "";
            }
            games = new HashSet<String>(sGamePackages);
        }
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                sActiveForegroundGame = "";
                return "";
            }
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs != null) {
                for (ActivityManager.RunningAppProcessInfo p : procs) {
                    if (p.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                            && p.pkgList != null) {
                        for (String pkg : p.pkgList) {
                            if (games.contains(pkg)) {
                                sActiveForegroundGame = pkg;
                                return pkg;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        sActiveForegroundGame = "";
        return "";
    }

    static int getMemAvailMb() {
        readMemInfoIfStale();
        return sCachedMemAvailMb;
    }

    static int getMemTotalMb() {
        readMemInfoIfStale();
        return sCachedMemTotalMb;
    }

    private static void readMemInfoIfStale() {
        long now = SystemClock.elapsedRealtime();
        if (now - sLastMemReadMs < MEMINFO_CACHE_MS) {
            return;
        }
        sLastMemReadMs = now;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/meminfo"));
            String line;
            int found = 0;
            while ((line = br.readLine()) != null && found < 2) {
                if (line.startsWith("MemTotal:")) {
                    sCachedMemTotalMb = parseMemInfoKbToMb(line);
                    found++;
                } else if (line.startsWith("MemAvailable:")) {
                    sCachedMemAvailMb = parseMemInfoKbToMb(line);
                    found++;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static int parseMemInfoKbToMb(String line) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length >= 2) {
            try {
                long kb = Long.parseLong(parts[1]);
                return (int) (kb / 1024L);
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    static void refreshSystemListsAsync(final boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && (now - sLastSysRefreshMs) < SYS_LIST_MIN_REFRESH_MS) {
            return;
        }
        sLastSysRefreshMs = now;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                refreshSystemListsSync();
            }
        }, "BgGuard-SysSync");
        t.start();
    }

    static void refreshSystemListsSync() {
        Context ctx = sContext;
        if (ctx == null) {
            return;
        }
        Set<String> hp = queryHighPowerList(ctx);
        Set<String> locked = queryLockedApps(ctx);
        Set<String> games = queryPerfGameList(ctx);

        synchronized (LOCK) {
            if (hp != null) {
                sSystemHighPower.clear();
                sSystemHighPower.addAll(hp);
            }
            if (locked != null) {
                sSystemLocked.clear();
                sSystemLocked.addAll(locked);
            }
            if (games != null) {
                sGamePackages.clear();
                sGamePackages.addAll(games);
            }
        }
        syncOomBridgeNow(true);
    }

    private static Set<String> queryHighPowerList(Context ctx) {
        Set<String> out = new LinkedHashSet<String>();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                    URI_HIGH_POWER_TABLE,
                    new String[]{"package"},
                    "userKill=0",
                    null,
                    null);
            if (c != null) {
                int idx = c.getColumnIndex("package");
                while (c.moveToNext()) {
                    String pkg = idx >= 0 ? c.getString(idx) : null;
                    if (pkg != null && !pkg.trim().isEmpty()) {
                        out.add(pkg.trim());
                    }
                }
            }
            return out;
        } catch (Throwable t) {
            Logx.w("queryHighPowerList failed", t);
            return null;
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Set<String> queryLockedApps(Context ctx) {
        Set<String> out = new LinkedHashSet<String>();
        ClassLoader cl = sClassLoader;
        if (cl != null) {
            try {
                Class<?> lamCls = Class.forName("n1.b", false, cl);
                Method getInst = lamCls.getDeclaredMethod("f");
                getInst.setAccessible(true);
                Object lam = getInst.invoke(null);
                if (lam != null) {
                    Method getList = lamCls.getDeclaredMethod("g");
                    getList.setAccessible(true);
                    Object listObj = getList.invoke(lam);
                    if (listObj instanceof List) {
                        for (Object item : (List<?>) listObj) {
                            Object pkgObj = Hooks.getFieldValue(item, "b");
                            if (pkgObj instanceof String && !((String) pkgObj).isEmpty()) {
                                out.add((String) pkgObj);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (out.isEmpty()) {
            querySpeedUpProvider(ctx, URI_LOCKED_UPSLIDE, out);
            if (out.isEmpty()) {
                querySpeedUpProvider(ctx, URI_LOCKED_LAUNCHER, out);
            }
        }
        return out;
    }

    private static void querySpeedUpProvider(Context ctx, Uri uri, Set<String> out) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(uri, null, null, null, null);
            if (c != null) {
                int idx = c.getColumnIndex("pkgname");
                while (c.moveToNext()) {
                    String pkg = idx >= 0 ? c.getString(idx) : null;
                    if (pkg != null && !pkg.trim().isEmpty()) {
                        out.add(pkg.trim());
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Set<String> queryPerfGameList(Context ctx) {
        Set<String> out = new LinkedHashSet<String>();
        try {
            String raw = Settings.System.getString(ctx.getContentResolver(), "perf_game_list");
            if (raw != null && !raw.trim().isEmpty()) {
                String[] parts = raw.split("[:;,\\s]+");
                for (String p : parts) {
                    if (p != null && p.contains(".")) {
                        out.add(p.trim());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void registerObservers() {
        Context ctx = sContext;
        if (ctx == null) {
            return;
        }
        try {
            ContentResolver cr = ctx.getContentResolver();
            cr.registerContentObserver(Settings.Global.getUriFor(GuardConfig.SETTINGS_GLOBAL_KEY), false,
                    new ContentObserver(sMainHandler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            if (loadConfigFromGlobalSettings()) syncOomBridgeNow(true);
                        }
                    });
            cr.registerContentObserver(URI_HIGH_POWER_ROOT, true, new ContentObserver(sMainHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    refreshSystemListsAsync(true);
                }
            });
            cr.registerContentObserver(URI_LOCKED_UPSLIDE, true, new ContentObserver(sMainHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    refreshSystemListsAsync(true);
                }
            });
        } catch (Throwable t) {
            Logx.w("registerObservers failed", t);
        }
    }

    private static boolean loadConfigFromGlobalSettings() {
        Context ctx = sContext;
        if (ctx == null) {
            return false;
        }
        try {
            String raw = Settings.Global.getString(ctx.getContentResolver(), GuardConfig.SETTINGS_GLOBAL_KEY);
            GuardConfig stored = GuardConfig.parse(raw);
            if (stored == null && raw != null) return false;
            GuardConfig next = stored == null ? new GuardConfig() : stored;
            synchronized (LOCK) {
                if (sConfig.toJsonString().equals(next.toJsonString())) return false;
                sConfig = next;
                return true;
            }
        } catch (Throwable t) {
            Logx.w("loadConfigFromGlobalSettings failed", t);
            return false;
        }
    }

    private static boolean saveConfigToGlobalSettings(GuardConfig cfg) {
        Context ctx = sContext;
        if (ctx == null || cfg == null) {
            return false;
        }
        try {
            return Settings.Global.putString(
                    ctx.getContentResolver(),
                    GuardConfig.SETTINGS_GLOBAL_KEY,
                    cfg.toJsonString());
        } catch (Throwable t) {
            Logx.w("saveConfigToGlobalSettings failed", t);
            return false;
        }
    }

    static HashMap<String, Integer> sampleRunningAppMemoryMb() {
        HashMap<String, Integer> map = new HashMap<String, Integer>();
        Context ctx = sContext;
        if (ctx == null) {
            return map;
        }
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                return map;
            }
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs == null || procs.isEmpty()) {
                return map;
            }
            Method getPss = resolveGetPssMethod();
            int count = 0;
            for (ActivityManager.RunningAppProcessInfo p : procs) {
                if (p == null || p.uid < 10000 || p.pkgList == null || p.pkgList.length == 0) {
                    continue;
                }
                String pkg = p.pkgList[0];
                if (pkg == null || pkg.isEmpty()) {
                    continue;
                }
                int mb = 0;
                if (getPss != null && count < 60) {
                    try {
                        Object kbObj = getPss.invoke(null, Integer.valueOf(p.pid));
                        if (kbObj instanceof Integer && ((Integer) kbObj).intValue() > 0) {
                            mb = Math.max(1, ((Integer) kbObj).intValue() / 1024);
                        }
                    } catch (Throwable ignored) {
                    }
                    count++;
                }
                if (mb == 0) {
                    mb = readStatmRssMb(p.pid);
                }
                Integer prev = map.get(pkg);
                map.put(pkg, Integer.valueOf((prev == null ? 0 : prev.intValue()) + Math.max(1, mb)));
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    private static volatile Method sGetPssMethod;
    private static volatile boolean sGetPssChecked = false;

    private static Method resolveGetPssMethod() {
        if (sGetPssChecked) {
            return sGetPssMethod;
        }
        sGetPssChecked = true;
        ClassLoader cl = sClassLoader;
        if (cl == null) {
            return null;
        }
        try {
            Class<?> a0 = Class.forName("g.a0", false, cl);
            Method h = a0.getDeclaredMethod("h", Integer.TYPE);
            h.setAccessible(true);
            sGetPssMethod = h;
        } catch (Throwable ignored) {
        }
        return sGetPssMethod;
    }

    private static int readStatmRssMb(int pid) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/" + pid + "/statm"));
            String line = br.readLine();
            if (line != null) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 2) {
                    long pages = Long.parseLong(parts[1]);
                    return (int) Math.max(1L, (pages * 4L) / 1024L);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return 1;
    }
}
