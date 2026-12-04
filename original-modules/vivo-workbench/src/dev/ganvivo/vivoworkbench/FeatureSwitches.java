package dev.ganvivo.vivoworkbench;

import android.content.Context;
import android.provider.Settings;

/**
 * 统一子模块运行期开关（Settings.Global，默认全部开启，免重启即可生效）。
 * 任意读取异常（如 DirectBoot / 无 Context）均回退 true，绝不拖垮宿主进程。
 */
final class FeatureSwitches {

    static final String KEY_WORKBENCH = "ganvivo_workbench_enabled";
    static final String KEY_FREEFORM_RESIZE = "ganvivo_freeform_resize_enabled";
    static final String KEY_MW_UNLOCK = "ganvivo_mw_unlock_enabled";
    /** 默认 0：系统应用不参与多窗口解锁。 */
    static final String KEY_MW_UNLOCK_SYSTEM = "ganvivo_mw_unlock_system_apps";
    static final String KEY_SMARTSHOT_CLEAN = "ganvivo_smartshot_clean_wake";
    static final String KEY_VPORTAL = "ganvivo_vportal_enabled";
    static final String KEY_VIVO_IME = "ganvivo_ime_enabled";
    static final String KEY_HOME_AUTO_PAGE = "ganvivo_home_auto_page_enabled";
    static final String KEY_HOME_OPEN_FOLDER = "ganvivo_home_auto_open_folder_enabled";

    private FeatureSwitches() {
    }

    static boolean isEnabled(Context ctx, String key) {
        Context c = ctx != null ? ctx : OuterScreenGuard.currentApplication();
        if (c == null) {
            return true;
        }
        try {
            return Settings.Global.getInt(c.getContentResolver(), key, 1) != 0;
        } catch (Throwable ignored) {
            return true;
        }
    }

    static boolean isEnabled(String key) {
        return isEnabled(null, key);
    }

    static boolean trySetEnabled(Context ctx, String key, boolean enabled) {
        if (ctx == null) {
            return false;
        }
        try {
            return Settings.Global.putInt(ctx.getContentResolver(), key, enabled ? 1 : 0);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
