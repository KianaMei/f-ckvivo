package io.github.offlineglass.hook.adapters.originos;

/**
 * Pure JVM optical scaling, safety guard, and surface classification math for
 * OriginOS 7 native Liquid Glass hooks (SystemUI, Atom Island, BBKLauncher2).
 *
 * Kept free of Android runtime imports so every invariant is unit-tested on host JVM.
 */
public final class OriginOsGlassMath {
    /** Minimum fraction of raw VivoDynamicBlurBg blur radius; passing 0f crashes SystemUI. */
    public static final float BG_BLUR_MIN_RATIO = 0.05f;

    public static final int GLASS_STYLE_MIN = 401;
    public static final int GLASS_STYLE_MAX = 434;

    public static final int ISLAND_STYLE_FOLDER = 0;
    public static final int ISLAND_STYLE_LIGHT_STRONG = 409;
    public static final int ISLAND_STYLE_LIGHT_MEDIUM = 410;
    public static final int ISLAND_STYLE_DARK_STRONG = 411;
    public static final int ISLAND_STYLE_DARK_MEDIUM = 412;

    public static final int TYPE_STATUS_BAR = 2000;
    public static final int TYPE_VOLUME_OVERLAY = 2020;
    public static final int TYPE_NOTIFICATION_SHADE = 2040;

    public static final int SURFACE_OTHER = 0;
    public static final int SURFACE_DOCK = 1;
    public static final int SURFACE_FOLDER = 2;
    public static final int SURFACE_POPUP = 3;
    public static final int SURFACE_DRAWER = 4;

    private static final float EPS = 1e-4f;

    private OriginOsGlassMath() {}

    public static float clamp(float value, float min, float max, float fallback) {
        if (!Float.isFinite(value)) return fallback;
        return Math.max(min, Math.min(max, value));
    }

    public static boolean isGlassPresetStyle(int style) {
        return style >= GLASS_STYLE_MIN && style <= GLASS_STYLE_MAX;
    }

    public static float scaleOpacity(float raw, float factor) {
        float f = clamp(factor, 0f, 3f, 1f);
        return clamp(raw * f, 0f, 1f, 0f);
    }

    public static float scaleAlpha(float raw, float factor) {
        float f = clamp(factor, 0f, 1f, 1f);
        return clamp(raw * f, 0f, 1f, 1f);
    }

    public static float scaleNonNegative(float raw, float factor) {
        float f = clamp(factor, 0f, 3f, 1f);
        if (!Float.isFinite(raw)) return 0f;
        return Math.max(0f, raw * f);
    }

    public static float scaleSaturation(float raw, float factor) {
        float f = clamp(factor, 0f, 3f, 1f);
        if (!Float.isFinite(raw)) return 0f;
        return raw * f;
    }

    /**
     * Scales pull-down VivoDynamicBlurBg radius while enforcing OriginOS 7's
     * non-zero safety floor (passing 0f to setBlurRadius crashes SystemUI).
     */
    public static float scaleBgBlur(float raw, float factor) {
        if (!Float.isFinite(raw) || raw <= 0f) return raw;
        float f = clamp(factor, 0f, 2f, 1f);
        if (Math.abs(f - 1f) < EPS) return raw;
        return Math.max(raw * BG_BLUR_MIN_RATIO, raw * f);
    }

    public static int scaleStrokeWidth(int raw, float factor) {
        if (raw <= 0) return 0;
        float f = clamp(factor, 0f, 3f, 1f);
        return Math.max(0, Math.round(raw * f));
    }

    public static int scaleCornerRadius(int raw, float factor) {
        if (raw <= 0) return raw;
        float f = clamp(factor, 0.5f, 1.5f, 1f);
        if (Math.abs(f - 1f) < EPS) return raw;
        return Math.max(0, Math.round(raw * f));
    }

    /**
     * Detects Atom Island's camera-hole dot state (height < 104px and near-circular),
     * which must stay opaque black rather than frosted glass.
     */
    public static boolean isCameraDot(float width, float height) {
        return Float.isFinite(width) && Float.isFinite(height)
                && height > 0f && height < 104f && width <= height * 1.2f;
    }

    /**
     * Window-type exclusion filter for SystemGlass.
     * Volume overlay (2020) is ALWAYS skipped. When excludeOtherWindows is enabled,
     * only Status Bar (2000) and Notification Shade (2040) are modified, leaving
     * BiometricPrompt, split-screen popups, and vivo-workbench overlays untouched.
     */
    public static boolean shouldSkipSystemWindowType(int windowType, boolean excludeOtherWindows) {
        if (windowType == TYPE_VOLUME_OVERLAY) return true;
        if (windowType <= 0) return false;
        return excludeOtherWindows
                && windowType != TYPE_STATUS_BAR
                && windowType != TYPE_NOTIFICATION_SHADE;
    }

    public static int resolveIslandStyle(String presetMode, boolean isNight) {
        if ("folder".equalsIgnoreCase(presetMode)) return ISLAND_STYLE_FOLDER;
        boolean medium = "medium".equalsIgnoreCase(presetMode);
        if (isNight) return medium ? ISLAND_STYLE_DARK_MEDIUM : ISLAND_STYLE_DARK_STRONG;
        return medium ? ISLAND_STYLE_LIGHT_MEDIUM : ISLAND_STYLE_LIGHT_STRONG;
    }

    public static int classifyLauncherSurface(String className) {
        if (className == null) return SURFACE_OTHER;
        if (className.endsWith("NinePatchInsideBlurView")) return SURFACE_DOCK;
        if (className.endsWith("OriginFolderIconBlurView")) return SURFACE_FOLDER;
        if (className.endsWith("PopupBgBlurView")) return SURFACE_POPUP;
        if (className.endsWith("DrawerBlurView")) return SURFACE_DRAWER;
        return SURFACE_OTHER;
    }

    public static boolean isLauncherSurfaceEnabled(
            int surface, boolean dockOn, boolean folderOn, boolean otherOn) {
        return switch (surface) {
            case SURFACE_DOCK -> dockOn;
            case SURFACE_FOLDER -> folderOn;
            default -> otherOn;
        };
    }

    public static boolean isIdentityMultipliers(
            float tint, float blur, float sat, float alpha,
            float refr, float refrRange, float light, float lightW, float dispersion) {
        return Math.abs(tint - 1f) < EPS
                && Math.abs(blur - 1f) < EPS
                && Math.abs(sat - 1f) < EPS
                && Math.abs(alpha - 1f) < EPS
                && Math.abs(refr - 1f) < EPS
                && Math.abs(refrRange - 1f) < EPS
                && Math.abs(light - 1f) < EPS
                && Math.abs(lightW - 1f) < EPS
                && Math.abs(dispersion) < EPS;
    }

    /**
     * Drift-free 10-field BlurGeometry scaling (ported from LuZe0y/FucSuperX SystemGlass).
     * Field order:
     *   0: mBlurRadius, 1: mSaturation, 2: mMaskOpacity_1, 3: mMaskOpacity_2,
     *   4: mMaskOpacity_3, 5: mFinalOpacity, 6: mRefractionIntensity,
     *   7: mRefractionRange, 8: mLight1Intensity, 9: mLight1StrokeWidth.
     *
     * If cur[i] differs from prevOut[i] (meaning the framework resolved fresh values),
     * orig[i] is updated to cur[i]; otherwise orig[i] is preserved so repeated calls
     * never compound multiplicatively.
     */
    public static void scaleGeometryNoDrift(
            float[] orig,
            float[] prevOut,
            float[] cur,
            float blurFactor,
            float satFactor,
            float tintFactor,
            float alphaFactor,
            float refrFactor,
            float refrRangeFactor,
            float lightFactor,
            float lightWidthFactor,
            float[] out) {
        for (int i = 0; i < 10; i++) {
            if (prevOut == null || Float.compare(cur[i], prevOut[i]) != 0) {
                orig[i] = cur[i];
            }
        }
        out[0] = scaleNonNegative(orig[0], blurFactor);
        out[1] = scaleSaturation(orig[1], satFactor);
        out[2] = scaleOpacity(orig[2], tintFactor);
        out[3] = scaleOpacity(orig[3], tintFactor);
        out[4] = scaleOpacity(orig[4], tintFactor);
        out[5] = scaleAlpha(orig[5], alphaFactor);
        out[6] = scaleNonNegative(orig[6], refrFactor);
        out[7] = scaleNonNegative(orig[7], refrRangeFactor);
        out[8] = scaleNonNegative(orig[8], lightFactor);
        out[9] = scaleNonNegative(orig[9], lightWidthFactor);
    }
}
