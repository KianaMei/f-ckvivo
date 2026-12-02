import io.github.offlineglass.hook.adapters.originos.OriginOsGlassMath;

/**
 * Host JVM unit test verifying all OriginOS 7 native Liquid Glass invariants:
 * - VivoDynamicBlurBg crash guard (>= raw * 0.05f, never 0f when raw > 0)
 * - Drift-free 10-field BlurGeometry scaling across repeated calls
 * - Volume overlay (2020) always skipped + excludeOtherWindows protecting popups/workbench
 * - Camera-dot geometry exclusion
 * - Atom Island style resolver (strong/medium/folder x light/dark)
 * - Launcher2 public XML view surface classification & per-surface toggles
 * - Dock corner radius & stroke width bounds
 */
public final class verify_originos_glass_math {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError("FAIL: " + message);
    }

    private static void checkClose(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1e-4f) {
            throw new AssertionError("FAIL: " + message + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        // 1. VivoDynamicBlurBg crash guard: 0f multiplier must clamp to >= raw * 0.05f
        checkClose(OriginOsGlassMath.scaleBgBlur(1.0f, 0.0f), 0.05f, "bgBlur 0x must floor at 5%");
        checkClose(OriginOsGlassMath.scaleBgBlur(0.8f, 0.0f), 0.04f, "bgBlur 0.8 * 0.05");
        checkClose(OriginOsGlassMath.scaleBgBlur(0.8f, 0.01f), 0.04f, "bgBlur below 5% clamps to 5%");
        checkClose(OriginOsGlassMath.scaleBgBlur(0.8f, 1.0f), 0.8f, "bgBlur 1x exact passthrough");
        checkClose(OriginOsGlassMath.scaleBgBlur(0.8f, 1.5f), 1.2f, "bgBlur 1.5x");
        checkClose(OriginOsGlassMath.scaleBgBlur(0.0f, 0.5f), 0.0f, "bgBlur raw=0 stays 0");
        checkClose(OriginOsGlassMath.scaleBgBlur(0.8f, Float.NaN), 0.8f, "bgBlur NaN falls back to 1x");

        // 2. Drift-free 10-field BlurGeometry scaling
        float[] orig = {0.2f, 20f, 0.4f, 0.3f, 0.1f, 1.0f, 120f, 40f, 0.5f, 4f};
        float[] cur = orig.clone();
        float[] out1 = new float[10];
        OriginOsGlassMath.scaleGeometryNoDrift(orig, null, cur, 0.5f, 1.5f, 0.5f, 0.8f, 2.0f, 1.25f, 1.5f, 1.5f, out1);
        checkClose(out1[0], 0.1f, "blur 0.5x");
        checkClose(out1[1], 30f, "sat 1.5x");
        checkClose(out1[2], 0.2f, "mask1 0.5x");
        checkClose(out1[5], 0.8f, "alpha 0.8x");
        checkClose(out1[6], 240f, "refr 2x");
        checkClose(out1[7], 50f, "refrR 1.25x");
        checkClose(out1[8], 0.75f, "light 1.5x");
        checkClose(out1[9], 6f, "lightW 1.5x");

        // Second pass with cur == out1 (framework reused geometry object): must NOT drift!
        float[] out2 = new float[10];
        OriginOsGlassMath.scaleGeometryNoDrift(orig, out1, out1.clone(), 0.5f, 1.5f, 0.5f, 0.8f, 2.0f, 1.25f, 1.5f, 1.5f, out2);
        for (int i = 0; i < 10; i++) {
            checkClose(out2[i], out1[i], "second pass no drift field " + i);
        }

        // Restoring to 1.0x multipliers must recover exact original factory values!
        float[] outRestored = new float[10];
        OriginOsGlassMath.scaleGeometryNoDrift(orig, out2, out2.clone(), 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, outRestored);
        checkClose(outRestored[0], 0.2f, "restore blur");
        checkClose(outRestored[6], 120f, "restore refr");
        checkClose(outRestored[9], 4f, "restore lightW");

        // 3. Window-type exclusion filter
        check(OriginOsGlassMath.shouldSkipSystemWindowType(2020, false), "volume overlay ALWAYS skipped (exclOther=false)");
        check(OriginOsGlassMath.shouldSkipSystemWindowType(2020, true), "volume overlay ALWAYS skipped (exclOther=true)");
        check(!OriginOsGlassMath.shouldSkipSystemWindowType(2000, true), "status bar allowed");
        check(!OriginOsGlassMath.shouldSkipSystemWindowType(2040, true), "notification shade allowed");
        check(OriginOsGlassMath.shouldSkipSystemWindowType(2038, true), "overlay popup skipped when exclOther=true");
        check(!OriginOsGlassMath.shouldSkipSystemWindowType(2038, false), "overlay popup allowed when exclOther=false");
        check(!OriginOsGlassMath.shouldSkipSystemWindowType(-1, true), "unknown window type not skipped prematurely");

        // 4. Camera-dot geometry classifier
        check(OriginOsGlassMath.isCameraDot(75f, 75f), "75x75 camera dot detected");
        check(OriginOsGlassMath.isCameraDot(90f, 80f), "90x80 near-circular dot detected");
        check(!OriginOsGlassMath.isCameraDot(320f, 112f), "320x112 small capsule is NOT dot");
        check(!OriginOsGlassMath.isCameraDot(280f, 96f), "wide capsule is NOT dot");
        check(!OriginOsGlassMath.isCameraDot(0f, 0f), "empty rect is NOT dot");

        // 5. Atom Island preset style resolver & Plan A bright-backdrop smoked glass
        check(OriginOsGlassMath.resolveIslandStyle("strong", false) == 409, "strong light -> 409");
        check(OriginOsGlassMath.resolveIslandStyle("strong", true) == 411, "strong dark -> 411");
        check(OriginOsGlassMath.resolveIslandStyle("medium", false) == 410, "medium light -> 410");
        check(OriginOsGlassMath.resolveIslandStyle("medium", true) == 412, "medium dark -> 412");
        check(OriginOsGlassMath.resolveIslandStyle("folder", false) == 0, "folder light -> 0");
        check(OriginOsGlassMath.resolveIslandStyle("folder", true) == 0, "folder dark -> 0");
        check(OriginOsGlassMath.resolveIslandStyle("dark_strong", false) == 411, "dark_strong day -> 411");
        check(OriginOsGlassMath.resolveIslandStyle("dark_strong", true) == 411, "dark_strong night -> 411");
        check(OriginOsGlassMath.resolveIslandStyle("unknown", false) == 409, "fallback -> strong");

        // Plan A dynamic promotion to smoked dark glass 411 on bright backdrops or displayId!=0 fallback
        check(OriginOsGlassMath.resolveIslandStyle("strong", false, true, false) == 409, "strong day dark-bg stays 409");
        check(OriginOsGlassMath.resolveIslandStyle("strong", false, true, true) == 411, "strong day bright-bg -> smoked 411");
        check(OriginOsGlassMath.resolveIslandStyle("medium", false, true, true) == 411, "medium day bright-bg -> smoked 411");
        check(OriginOsGlassMath.resolveIslandStyle("strong", false, false, true) == 409, "autoSmoked off stays 409");
        check(OriginOsGlassMath.resolveIslandStyle("dark_strong", false, false, false) == 411, "dark_strong ignores autoSmoked=false");
        check(OriginOsGlassMath.useDarkFolderRecipe(false, true, true), "folder day bright-bg uses dark scrim recipe");
        check(!OriginOsGlassMath.useDarkFolderRecipe(false, true, false), "folder day dark-bg stays light recipe");
        check(OriginOsGlassMath.isSmokedDarkIsland("strong", false, true, true), "promoted 411 is smoked");
        check(OriginOsGlassMath.isSmokedDarkIsland("dark_strong", false, false, false), "dark_strong is smoked");
        check(!OriginOsGlassMath.isSmokedDarkIsland("strong", false, true, false), "day dark-bg 409 is not smoked");

        // Sampling gate (avoid unnecessary SurfaceFlinger sampling in night or all-day dark_strong)
        check(OriginOsGlassMath.needsBackdropSampling("strong", false, true), "strong day autoSmoked needs sampler");
        check(OriginOsGlassMath.needsBackdropSampling("medium", false, true), "medium day autoSmoked needs sampler");
        check(OriginOsGlassMath.needsBackdropSampling("folder", false, true), "folder day autoSmoked needs sampler");
        check(!OriginOsGlassMath.needsBackdropSampling("dark_strong", false, true), "dark_strong skips sampler");
        check(!OriginOsGlassMath.needsBackdropSampling("strong", true, true), "night mode skips sampler");
        check(!OriginOsGlassMath.needsBackdropSampling("strong", false, false), "autoSmoked off skips sampler");

        // Luminance hysteresis (0.48 high / 0.38 low)
        check(!OriginOsGlassMath.nextBrightBackdropState(false, 0.48f), "luma 0.48 does not trip from dark");
        check(OriginOsGlassMath.nextBrightBackdropState(false, 0.49f), "luma 0.49 trips to bright");
        check(OriginOsGlassMath.nextBrightBackdropState(true, 0.40f), "luma 0.40 stays bright inside hysteresis band");
        check(!OriginOsGlassMath.nextBrightBackdropState(true, 0.38f), "luma 0.38 drops back to dark");
        check(OriginOsGlassMath.nextBrightBackdropState(true, Float.NaN), "NaN preserves current state");

        // Legacy high blur values must remain in the optical range on every island preset.
        checkClose(OriginOsGlassMath.resolveIslandBlurRadius(0.0f, 411, true), 0.02f, "smoked glass keeps a slight frost floor");
        checkClose(OriginOsGlassMath.resolveIslandBlurRadius(0.15f, 411, true), 0.06f, "smoked glass caps legacy frost");
        checkClose(OriginOsGlassMath.resolveIslandBlurRadius(0.31962296f, 0, false), 0.06f, "saved folder blur must retain texture");
        checkClose(OriginOsGlassMath.resolveIslandBlurRadius(0.0f, 409, false), 0.0f, "light 409 honors 0.0f crystal");
        checkClose(OriginOsGlassMath.resolveIslandBlurRadius(Float.NaN, 409, false), 0.02f, "invalid radius uses the low optical default");

        // Capsule hairline stroke & bounded sampler retry backoff
        check(OriginOsGlassMath.resolveIslandStrokeColor(false, false, false, false) == OriginOsGlassMath.ISLAND_STROKE_NATIVE, "off restores native stroke");
        check(OriginOsGlassMath.resolveIslandStrokeColor(true, true, false, true) == OriginOsGlassMath.ISLAND_STROKE_NATIVE, "dot restores native stroke");
        check(OriginOsGlassMath.resolveIslandStrokeColor(true, false, false, true) == OriginOsGlassMath.ISLAND_STROKE_DARK_HAIRLINE, "bright day uses dark hairline");
        check(OriginOsGlassMath.resolveIslandStrokeColor(true, false, true, false) == 0, "night dark-bg uses borderless stroke");
        check(OriginOsGlassMath.samplerBackoffMs(1) == 2_000L, "backoff attempt 1 = 2s");
        check(OriginOsGlassMath.samplerBackoffMs(2) == 4_000L, "backoff attempt 2 = 4s");
        check(OriginOsGlassMath.samplerBackoffMs(5) == 30_000L, "backoff capped at 30s");

        // 6. BBKLauncher2 surface classification & toggles
        check(OriginOsGlassMath.classifyLauncherSurface("com.bbk.launcher2.ui.hotseat.NinePatchInsideBlurView")
                == OriginOsGlassMath.SURFACE_DOCK, "Dock surface");
        check(OriginOsGlassMath.classifyLauncherSurface("com.bbk.launcher2.folder.OriginFolderIconBlurView")
                == OriginOsGlassMath.SURFACE_FOLDER, "Folder surface");
        check(OriginOsGlassMath.classifyLauncherSurface("com.bbk.launcher2.launcherBasic.popup.PopupBgBlurView")
                == OriginOsGlassMath.SURFACE_POPUP, "Popup surface");
        check(OriginOsGlassMath.classifyLauncherSurface("com.bbk.launcher2.ui.allapps.DrawerBlurView")
                == OriginOsGlassMath.SURFACE_DRAWER, "Drawer surface");
        check(OriginOsGlassMath.isLauncherSurfaceEnabled(OriginOsGlassMath.SURFACE_DOCK, true, false, false), "dock only on");
        check(!OriginOsGlassMath.isLauncherSurfaceEnabled(OriginOsGlassMath.SURFACE_FOLDER, true, false, false), "folder off");
        check(OriginOsGlassMath.isLauncherSurfaceEnabled(OriginOsGlassMath.SURFACE_POPUP, false, false, true), "popup follows other");

        // 7. Dock corner radius & stroke width bounds
        check(OriginOsGlassMath.scaleCornerRadius(64, 1.0f) == 64, "dock radius 1.0x");
        check(OriginOsGlassMath.scaleCornerRadius(64, 1.5f) == 96, "dock radius 1.5x");
        check(OriginOsGlassMath.scaleCornerRadius(64, 2.5f) == 96, "dock radius clamped at 1.5x");
        check(OriginOsGlassMath.scaleCornerRadius(64, 0.2f) == 32, "dock radius clamped at 0.5x");
        check(OriginOsGlassMath.scaleStrokeWidth(4, 1.5f) == 6, "stroke width 1.5x");
        check(OriginOsGlassMath.scaleStrokeWidth(4, 0f) == 0, "stroke width 0x");

        // 8. Glass preset range & identity check
        check(OriginOsGlassMath.isGlassPresetStyle(401) && OriginOsGlassMath.isGlassPresetStyle(434), "401..434 valid");
        check(!OriginOsGlassMath.isGlassPresetStyle(400) && !OriginOsGlassMath.isGlassPresetStyle(435), "outside 401..434 invalid");
        check(OriginOsGlassMath.isIdentityMultipliers(1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 0f), "factory identity");
        check(!OriginOsGlassMath.isIdentityMultipliers(1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 0.25f), "non-zero dispersion not identity");

        System.out.println("PASS: verify_originos_glass_math (all OriginOS 7 optical & safety assertions passed)");
    }
}
