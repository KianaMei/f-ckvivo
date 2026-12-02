/*
 * Adapted from LuZe0y/FucSuperX GlassPaint.java (GPL-3.0).
 * Upstream: https://github.com/LuZe0y/FucSuperX
 */
package io.github.offlineglass.hook.adapters.originos;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;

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
    private final RectF lastEdgeBounds = new RectF();
    private final Matrix edgeMatrix = new Matrix();
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final LinearGradient darkEdge = new LinearGradient(0f, 0f, 1f, 1f,
            new int[]{0x07000000, 0x26000000, 0x58000000}, null, Shader.TileMode.CLAMP);
    private final LinearGradient lightEdge = new LinearGradient(0f, 0f, 1f, 1f,
            new int[]{0xccffffff, 0x22ffffff, 0x35ffffff}, null, Shader.TileMode.CLAMP);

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

    /** Draw opposing edge cues after the fill. A uniform backdrop has no refracted detail. */
    void drawGlassEdge(Canvas canvas, RectF bounds, float radius, float density, float strength) {
        if (!transparent || strength <= 0f || bounds.height() < 4f || bounds.width() < 4f) return;
        if (!lastEdgeBounds.equals(bounds)) {
            edgeMatrix.setScale(bounds.width(), bounds.height());
            edgeMatrix.postTranslate(bounds.left, bounds.top);
            darkEdge.setLocalMatrix(edgeMatrix);
            lightEdge.setLocalMatrix(edgeMatrix);
            lastEdgeBounds.set(bounds);
        }
        float width = Math.min(bounds.height() / 6f, Math.max(1f, density * 0.75f));
        edgePaint.setStyle(Paint.Style.STROKE);
        edgePaint.setAlpha(Math.round(255f * Math.min(1f, 0.3f + strength)));
        edgePaint.setShader(darkEdge);
        edgePaint.setStrokeWidth(width);
        drawInsetStroke(canvas, bounds, radius, width * .5f);
        edgePaint.setShader(lightEdge);
        edgePaint.setStrokeWidth(width * .65f);
        drawInsetStroke(canvas, bounds, radius, width * 1.5f);
    }

    private void drawInsetStroke(Canvas canvas, RectF bounds, float radius, float inset) {
        float r = Math.max(0f, radius - inset);
        canvas.drawRoundRect(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset,
                r, r, edgePaint);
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
