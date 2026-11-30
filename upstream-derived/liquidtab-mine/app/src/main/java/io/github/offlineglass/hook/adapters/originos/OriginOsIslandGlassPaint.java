/*
 * Adapted from LuZe0y/FucSuperX GlassPaint.java (GPL-3.0).
 * Upstream: https://github.com/LuZe0y/FucSuperX
 */
package io.github.offlineglass.hook.adapters.originos;

import android.graphics.Color;
import android.graphics.Paint;

/**
 * Replaces ContainerAnimatorCommon.mPaint for Atom Island: stays transparent
 * while native Liquid Glass material is active and the capsule is not a camera
 * dot, and restores opaque fill immediately when disabled or collapsed to dot.
 */
final class OriginOsIslandGlassPaint extends Paint {
    private final Paint delegate;
    private int savedColor;
    private int savedAlpha = 255;
    private boolean transparent;

    OriginOsIslandGlassPaint(Paint original) {
        super(original);
        this.delegate = original;
        this.savedColor = original.getColor();
        this.savedAlpha = original.getAlpha();
    }

    void setTransparent(boolean enable) {
        if (this.transparent == enable) return;
        this.transparent = enable;
        if (enable) {
            super.setColor(Color.TRANSPARENT);
            super.setAlpha(0);
        } else {
            super.setColor(savedColor);
            super.setAlpha(savedAlpha);
        }
    }

    @Override
    public void setColor(int color) {
        this.savedColor = color;
        this.savedAlpha = Color.alpha(color);
        delegate.setColor(color);
        super.setColor(transparent ? Color.TRANSPARENT : color);
    }

    @Override
    public void setAlpha(int a) {
        this.savedAlpha = a;
        delegate.setAlpha(a);
        super.setAlpha(transparent ? 0 : a);
    }
}
