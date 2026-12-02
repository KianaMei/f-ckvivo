package io.github.offlineglass.hook.adapters.originos;

/** Per-capsule camera-free backdrop decision. Mutations are confined to the UI thread. */
final class OriginOsIslandContrast {
    static final int REGION_COUNT = 2;
    static final long SAMPLE_TIMEOUT_MS = 3_000L;
    private static final float TARGET_BLACK_OPACITY = 0.56f;
    private static final float MAX_GLASS_OVERLAY_OPACITY = 0.18f;
    private static final long NO_SAMPLE = -1L;

    private final float[] lumas = new float[REGION_COUNT];
    private final long[] sampleTimes = new long[REGION_COUNT];
    private int generation;
    private boolean sampling;
    private volatile boolean brightOrUnknown = true;

    static boolean needsSampling(String style, boolean night, boolean autoPreset, boolean protection) {
        return protection || OriginOsGlassMath.needsBackdropSampling(style, night, autoPreset);
    }

    static float additionalBlackOpacity(float base) {
        // Limit the whole-capsule layer so the native lens keeps the incoming texture.
        // A local glyph shadow supplies the remaining foreground separation.
        base = OriginOsGlassMath.clamp(base, 0f, 1f, 0f);
        if (base >= TARGET_BLACK_OPACITY) return 0f;
        return Math.min(MAX_GLASS_OVERLAY_OPACITY, (TARGET_BLACK_OPACITY - base) / (1f - base));
    }

    boolean isBrightOrUnknown() {
        return brightOrUnknown;
    }

    int begin() {
        reset();
        sampling = true;
        return generation;
    }

    void reset() {
        generation++;
        sampling = false;
        for (int i = 0; i < REGION_COUNT; i++) sampleTimes[i] = NO_SAMPLE;
        brightOrUnknown = true;
    }

    boolean record(int token, int region, float luma, long now) {
        if (!sampling || token != generation || region < 0 || region >= REGION_COUNT) return false;
        if (Float.isFinite(luma) && luma >= 0f && luma <= 1f) {
            lumas[region] = luma;
            sampleTimes[region] = now;
        } else {
            sampleTimes[region] = NO_SAMPLE;
        }
        return expire(now);
    }

    boolean expire(long now) {
        boolean next = true;
        if (sampling && allFresh(now)) {
            float peak = 0f;
            for (float luma : lumas) peak = Math.max(peak, luma);
            next = OriginOsGlassMath.nextBrightBackdropState(brightOrUnknown, peak);
        }
        if (next == brightOrUnknown) return false;
        brightOrUnknown = next;
        return true;
    }

    long nextCheckAt(long now) {
        if (!sampling || !allFresh(now)) return now + SAMPLE_TIMEOUT_MS;
        long oldest = sampleTimes[0];
        for (long sampleTime : sampleTimes) oldest = Math.min(oldest, sampleTime);
        return oldest + SAMPLE_TIMEOUT_MS;
    }

    private boolean allFresh(long now) {
        for (long time : sampleTimes) {
            if (time == NO_SAMPLE || now - time >= SAMPLE_TIMEOUT_MS) return false;
        }
        return true;
    }
}
