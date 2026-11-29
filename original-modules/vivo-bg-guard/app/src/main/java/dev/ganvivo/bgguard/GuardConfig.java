package dev.ganvivo.bgguard;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 「vivo后台保护计划」用户配置模型（纯 JSON 序列化，同时用于本机 SharedPreferences 与 Settings.Global 同步）。
 */
public final class GuardConfig {

    public static final String SETTINGS_GLOBAL_KEY = "ganvivo_bg_guard_cfg_v1";

    public static final int TIER_NONE = 0;      // 不干预
    public static final int TIER_STANDARD = 1;  // 常规护航（自动继承允许后台高耗电 / 手动加入）
    public static final int TIER_IRON = 2;      // 铁桶保活（最高优先级 + 防冻结 + 更强底层护航）

    public boolean masterEnabled = true;
    public boolean syncHighPowerEnabled = true;
    public boolean syncLockedAppsEnabled = true;
    public boolean oomAdjProtectEnabled = true;
    public boolean protectFreezeForIron = true;
    public boolean autoYieldOnGame = true;
    public int memValveMb = 1536;
    public int criticalMemMb = 650;

    public final Set<String> ironPackages = new LinkedHashSet<String>();
    public final Set<String> standardManualPackages = new LinkedHashSet<String>();
    public final Set<String> excludedPackages = new LinkedHashSet<String>();

    public GuardConfig copy() {
        GuardConfig c = new GuardConfig();
        c.masterEnabled = this.masterEnabled;
        c.syncHighPowerEnabled = this.syncHighPowerEnabled;
        c.syncLockedAppsEnabled = this.syncLockedAppsEnabled;
        c.oomAdjProtectEnabled = this.oomAdjProtectEnabled;
        c.protectFreezeForIron = this.protectFreezeForIron;
        c.autoYieldOnGame = this.autoYieldOnGame;
        c.memValveMb = this.memValveMb;
        c.criticalMemMb = this.criticalMemMb;
        c.ironPackages.addAll(this.ironPackages);
        c.standardManualPackages.addAll(this.standardManualPackages);
        c.excludedPackages.addAll(this.excludedPackages);
        return c;
    }

    public void setPackageTier(String pkg, int tier, boolean inAutoSyncedList) {
        if (pkg == null || pkg.trim().isEmpty()) {
            return;
        }
        ironPackages.remove(pkg);
        standardManualPackages.remove(pkg);
        excludedPackages.remove(pkg);
        if (tier == TIER_IRON) {
            ironPackages.add(pkg);
        } else if (tier == TIER_STANDARD) {
            if (!inAutoSyncedList) {
                standardManualPackages.add(pkg);
            }
        } else {
            if (inAutoSyncedList) {
                excludedPackages.add(pkg);
            }
        }
    }

    public int effectiveTier(String pkg, Set<String> sysHighPower, Set<String> sysLocked) {
        if (pkg == null || pkg.isEmpty()) {
            return TIER_NONE;
        }
        if (excludedPackages.contains(pkg)) {
            return TIER_NONE;
        }
        if (ironPackages.contains(pkg)) {
            return TIER_IRON;
        }
        if (standardManualPackages.contains(pkg)) {
            return TIER_STANDARD;
        }
        if (syncHighPowerEnabled && sysHighPower != null && sysHighPower.contains(pkg)) {
            return TIER_STANDARD;
        }
        if (syncLockedAppsEnabled && sysLocked != null && sysLocked.contains(pkg)) {
            return TIER_STANDARD;
        }
        return TIER_NONE;
    }

    public String toJsonString() {
        try {
            JSONObject o = new JSONObject();
            o.put("v", 1);
            o.put("master", masterEnabled);
            o.put("sync_hp", syncHighPowerEnabled);
            o.put("sync_lock", syncLockedAppsEnabled);
            o.put("oom", oomAdjProtectEnabled);
            o.put("iron_nofreeze", protectFreezeForIron);
            o.put("game_yield", autoYieldOnGame);
            o.put("valve_mb", clampInt(memValveMb, 512, 4096));
            o.put("crit_mb", clampInt(criticalMemMb, 384, 1280));
            o.put("iron", toJsonArray(ironPackages));
            o.put("std", toJsonArray(standardManualPackages));
            o.put("excl", toJsonArray(excludedPackages));
            return o.toString();
        } catch (Throwable ignored) {
            return "{}";
        }
    }

    public static GuardConfig fromJsonString(String raw) {
        GuardConfig c = new GuardConfig();
        if (raw == null || raw.trim().isEmpty()) {
            return c;
        }
        try {
            JSONObject o = new JSONObject(raw);
            c.masterEnabled = o.optBoolean("master", true);
            c.syncHighPowerEnabled = o.optBoolean("sync_hp", true);
            c.syncLockedAppsEnabled = o.optBoolean("sync_lock", true);
            c.oomAdjProtectEnabled = o.optBoolean("oom", true);
            c.protectFreezeForIron = o.optBoolean("iron_nofreeze", true);
            c.autoYieldOnGame = o.optBoolean("game_yield", true);
            c.memValveMb = clampInt(o.optInt("valve_mb", 1536), 512, 4096);
            c.criticalMemMb = clampInt(o.optInt("crit_mb", 650), 384, 1280);
            readJsonArray(o.optJSONArray("iron"), c.ironPackages);
            readJsonArray(o.optJSONArray("std"), c.standardManualPackages);
            readJsonArray(o.optJSONArray("excl"), c.excludedPackages);
        } catch (Throwable ignored) {
        }
        return c;
    }

    private static JSONArray toJsonArray(Set<String> set) {
        JSONArray arr = new JSONArray();
        for (String s : set) {
            if (s != null && !s.isEmpty()) {
                arr.put(s);
            }
        }
        return arr;
    }

    private static void readJsonArray(JSONArray arr, Set<String> out) {
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "");
            if (s != null && !s.trim().isEmpty()) {
                out.add(s.trim());
            }
        }
    }

    private static int clampInt(int v, int min, int max) {
        if (v < min) return min;
        if (v > max) return max;
        return v;
    }
}
