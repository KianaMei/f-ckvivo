package dev.ganvivo.imagingunlocker;

import android.app.Application;
import android.content.Context;
import android.provider.Settings;

import java.lang.reflect.Method;

/**
 * 分类子开关（Settings.Global，零设备文件，默认全部开启，重启对应 App 即刻生效）。
 * 任意异常均回退默认值，绝不影响宿主稳定。
 */
final class FeatureSwitches {

    static final String KEY_CAM_WATERMARK = "ganvivo_img_cam_watermark";
    static final String KEY_CAM_HUMANITIES = "ganvivo_img_cam_humanities";
    static final String KEY_CAM_PRO_VIDEO = "ganvivo_img_cam_pro_video";
    static final String KEY_CAM_PHOTO_AI = "ganvivo_img_cam_photo_ai";
    static final String KEY_CAM_EXPERIMENTAL = "ganvivo_img_cam_experimental";
    static final String KEY_CAM_LIVE_LOCK = "ganvivo_img_cam_live_lock";
    static final String KEY_GAL_SWITCHES = "ganvivo_img_gal_switches";
    static final String KEY_GAL_WATERMARKS = "ganvivo_img_gal_watermarks";

    private FeatureSwitches() {
    }

    static Application currentApplication() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method m = at.getDeclaredMethod("currentApplication");
            Object app = m.invoke(null);
            return app instanceof Application ? (Application) app : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isEnabled(Context ctx, String key) {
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
