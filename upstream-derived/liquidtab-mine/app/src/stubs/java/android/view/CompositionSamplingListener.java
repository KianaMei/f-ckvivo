package android.view;

import android.graphics.Rect;

import java.util.concurrent.Executor;

/**
 * Compile-time stub only (excluded from APK DEX). Provided at runtime by Android framework.
 * Adapted from LuZe0y/FucSuperX (GPL-3.0).
 */
public abstract class CompositionSamplingListener {
    public CompositionSamplingListener(Executor executor) {
        throw new RuntimeException("Stub!");
    }

    public abstract void onSampleCollected(float medianLuma);

    public static void register(
        CompositionSamplingListener listener,
        int displayId,
        SurfaceControl stopLayer,
        Rect samplingArea
    ) {
        throw new RuntimeException("Stub!");
    }

    public static void unregister(CompositionSamplingListener listener) {
        throw new RuntimeException("Stub!");
    }

    public void destroy() {
        throw new RuntimeException("Stub!");
    }
}
