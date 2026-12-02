package dev.ganvivo.bgguard.installer;

import android.app.Application;
import android.content.Context;
import android.provider.Settings;

import java.lang.reflect.Method;

/**
 * 安装免检运行期实时开关（Settings.Global，默认全开 = 1，免重启生效，零设备临时文件）。
 * 键名与原 VivoInstallerUnlocker 保持一致以平滑继承配置。
 */
public final class InstallerSwitches {

    public static final String KEY_BYPASS_RISK = "ganvivo_installer_bypass_risk";
    public static final String KEY_DISABLE_QUARANTINE = "ganvivo_installer_disable_quarantine";

    private InstallerSwitches() {
    }

    public static Application currentApplication() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method m = at.getDeclaredMethod("currentApplication");
            Object app = m.invoke(null);
            return app instanceof Application ? (Application) app : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean isEnabled(Context ctx, String key) {
        Context c = ctx != null ? ctx : currentApplication();
        if (c == null) {
            return true;
        }
        try {
            return Settings.Global.getInt(c.getContentResolver(), key, 1) != 0;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isBypassRisk(Context ctx) {
        return isEnabled(ctx, KEY_BYPASS_RISK);
    }

    public static boolean isDisableQuarantine(Context ctx) {
        return isEnabled(ctx, KEY_DISABLE_QUARANTINE);
    }

    public static boolean trySetEnabled(Context ctx, String key, boolean enabled) {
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
