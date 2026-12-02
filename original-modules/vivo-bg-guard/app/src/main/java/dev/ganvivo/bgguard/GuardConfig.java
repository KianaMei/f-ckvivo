package dev.ganvivo.bgguard;

import org.json.JSONArray;
import org.json.JSONException;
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
        } else if (tier == TIER_NONE) {
            // An explicit opt-out also applies to system lists that have not loaded yet.
            excludedPackages.add(pkg);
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
        } catch (JSONException e) {
            throw new IllegalStateException("Cannot serialize background guard settings", e);
        }
    }

    public static GuardConfig parse(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(raw);
            if (o.getInt("v") != 1) return null;
            GuardConfig c = new GuardConfig();
            if (o.has("master")) c.masterEnabled = o.getBoolean("master");
            if (o.has("sync_hp")) c.syncHighPowerEnabled = o.getBoolean("sync_hp");
            if (o.has("sync_lock")) c.syncLockedAppsEnabled = o.getBoolean("sync_lock");
            if (o.has("oom")) c.oomAdjProtectEnabled = o.getBoolean("oom");
            if (o.has("iron_nofreeze")) c.protectFreezeForIron = o.getBoolean("iron_nofreeze");
            if (o.has("game_yield")) c.autoYieldOnGame = o.getBoolean("game_yield");
            if (o.has("valve_mb")) c.memValveMb = clampInt(o.getInt("valve_mb"), 512, 4096);
            if (o.has("crit_mb")) c.criticalMemMb = clampInt(o.getInt("crit_mb"), 384, 1280);
            readJsonArray(o.getJSONArray("iron"), c.ironPackages);
            readJsonArray(o.getJSONArray("std"), c.standardManualPackages);
            readJsonArray(o.getJSONArray("excl"), c.excludedPackages);
            return c;
        } catch (JSONException invalid) {
            return null;
        }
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

    private static void readJsonArray(JSONArray arr, Set<String> out) throws JSONException {
        for (int i = 0; i < arr.length(); i++) {
            Object item = arr.get(i);
            if (!(item instanceof String) || ((String) item).trim().isEmpty()) {
                throw new JSONException("Invalid package in protection list");
            }
            out.add(((String) item).trim());
        }
    }

    private static int clampInt(int v, int min, int max) {
        if (v < min) return min;
        if (v > max) return max;
        return v;
    }
}
