package io.github.offlineglass.hook.adapters.originos;

/** Host JVM regression tests for the Atom Island backdrop decision. */
public final class OriginOsIslandContrastTest {
    public static void main(String[] args) {
        verifyIndependentControls();
        verifyRegionSamplingAndHysteresis();
        verifyRegistrationChangeAndSilence();
        verifyOpacityComposition();
        System.out.println("PASS: OriginOsIslandContrastTest");
    }

    private static void verifyIndependentControls() {
        check(OriginOsIslandContrast.needsSampling("folder", false, false, true),
                "folder with automatic preset switching off still samples for contrast protection");
        check(!OriginOsIslandContrast.needsSampling("folder", false, false, false),
                "both controls off require no sampling");
        check(OriginOsIslandContrast.needsSampling("folder", false, true, false),
                "automatic preset switching still works with protection off");
        check(OriginOsIslandContrast.needsSampling("dark_strong", true, false, true),
                "the 411 preset can still use contrast protection");
        check(OriginOsGlassMath.resolveIslandStyle("folder", false, false, true) == 0
                        && !OriginOsGlassMath.useDarkFolderRecipe(false, false, true),
                "protection does not switch the selected folder recipe");
    }

    private static void verifyRegionSamplingAndHysteresis() {
        OriginOsIslandContrast contrast = new OriginOsIslandContrast();
        check(contrast.isBrightOrUnknown(), "cold startup is conservative");
        int run = contrast.begin();
        check(!contrast.record(run, 0, 0.15f, 10L) && contrast.isBrightOrUnknown(),
                "one dark region must not remove the fallback while the other has no sample");
        check(!contrast.record(run, 1, 0.70f, 20L) && contrast.isBrightOrUnknown(),
                "a bright region wins over the dark region");
        check(!contrast.record(run, 1, 0.43f, 30L), "bright state persists inside the hysteresis band");
        check(contrast.record(run, 1, 0.38f, 40L) && !contrast.isBrightOrUnknown(),
                "verified dark regions remove the extra shade at the low threshold");
        check(!contrast.record(run, 0, 0.48f, 50L) && !contrast.isBrightOrUnknown(),
                "the high threshold is exclusive when recovering from dark");
        check(contrast.record(run, 0, 0.49f, 60L) && contrast.isBrightOrUnknown(),
                "a single bright region above the high threshold restores shading");
    }

    private static void verifyRegistrationChangeAndSilence() {
        OriginOsIslandContrast contrast = new OriginOsIslandContrast();
        int oldRun = contrast.begin();
        contrast.record(oldRun, 0, 0.1f, 11L);
        contrast.record(oldRun, 1, 0.1f, 21L);
        check(!contrast.isBrightOrUnknown(), "first run has two dark regions");

        contrast.reset();
        check(contrast.isBrightOrUnknown(), "detach or invalid surface immediately resets the decision");
        int newRun = contrast.begin();
        check(!contrast.record(oldRun, 1, 0.05f, 40L), "discard a late callback from the old surface");
        check(!contrast.record(newRun, 0, 0.12f, 50L) && contrast.isBrightOrUnknown(),
                "a late old callback cannot complete the new display's sample pair");
        check(!contrast.record(newRun, 1, Float.NaN, 60L), "NaN is not a valid first sample");
        check(!contrast.record(newRun, 1, -0.1f, 61L), "out-of-range luminance is invalid");
        check(contrast.record(newRun, 1, 0.16f, 70L) && !contrast.isBrightOrUnknown(),
                "two valid dark samples remove the fallback");
        long expiry = 50L + OriginOsIslandContrast.SAMPLE_TIMEOUT_MS;
        check(contrast.nextCheckAt(70L) == expiry, "watchdog tracks the oldest region");
        check(!contrast.expire(expiry - 1L), "fresh samples stay valid before the deadline");
        check(contrast.expire(expiry) && contrast.isBrightOrUnknown(),
                "silence in even one region restores the conservative shade");
        check(contrast.record(newRun, 0, 0.1f, expiry + 1L) && !contrast.isBrightOrUnknown(),
                "fresh values can recover without discarding a healthy registration");
        check(contrast.record(newRun, 0, Float.POSITIVE_INFINITY, expiry + 2L)
                        && contrast.isBrightOrUnknown(),
                "a newly invalid current-region sample restores the fallback");
    }

    private static void verifyOpacityComposition() {
        float lightExtra = OriginOsIslandContrast.additionalBlackOpacity(0f);
        checkClose(lightExtra, 0.18f, "light glass keeps a thin contrast layer");
        check((215f - 55f) * (1f - lightExtra) >= (215f - 55f) * 0.80f,
                "the contrast layer must preserve at least 80% of a refracted edge signal");
        checkClose(OriginOsIslandContrast.additionalBlackOpacity(Float.NaN), 0.18f, "invalid first mask");
        checkClose(OriginOsIslandContrast.additionalBlackOpacity(0.35f), 0.18f, "the mask cannot grow past its optical cap");
        float extra = OriginOsIslandContrast.additionalBlackOpacity(0.50f);
        checkClose(0.50f + 0.50f * extra, 0.56f, "only fill the gap for an already tinted background");
        checkClose(OriginOsIslandContrast.additionalBlackOpacity(0.60f), 0f, "sufficient original dark tint");
        checkClose(OriginOsIslandContrast.additionalBlackOpacity(1f), 0f, "opaque first mask");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void checkClose(float actual, float expected, String message) {
        check(Math.abs(actual - expected) < 1e-5f, message + " expected=" + expected + " actual=" + actual);
    }
}
