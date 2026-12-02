package io.github.offlineglass.hook.adapters.originos;

import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.SystemClock;
import android.text.Layout;
import android.text.Spanned;
import android.text.style.CharacterStyle;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Draw-driven glyph contrast for bound island capsules. Call on the UI thread. */
final class OriginOsIslandTextShadow {
    private static final long SCAN_INTERVAL_MS = 200L;
    private static final int MAX_DEPTH = 16;
    private static final int MAX_VIEWS = 128;
    private static final int SHADOW_COLOR = 0x60000000;

    private final Map<View, Capsule> capsules = new WeakHashMap<>();
    private final View.OnAttachStateChangeListener capsuleDetach = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) { restore(view); }
    };

    void update(View capsule, boolean protect) {
        if (capsule == null) return;
        if (!protect || !capsule.isAttachedToWindow() || capsule.getWindowVisibility() != View.VISIBLE) {
            restore(capsule);
            return;
        }
        Capsule state = capsules.get(capsule);
        if (state == null) {
            state = new Capsule();
            capsules.put(capsule, state);
            capsule.addOnAttachStateChangeListener(capsuleDetach);
        }
        long now = SystemClock.uptimeMillis();
        if (now >= state.nextScanAt) state.scan(capsule, now);
    }

    void restoreAll() {
        for (var entry : capsules.entrySet()) {
            View root = entry.getKey();
            if (root != null) root.removeOnAttachStateChangeListener(capsuleDetach);
            entry.getValue().restore();
        }
        capsules.clear();
    }

    private void restore(View root) {
        Capsule state = capsules.remove(root);
        if (state == null) return;
        root.removeOnAttachStateChangeListener(capsuleDetach);
        state.restore();
    }

    private static boolean eligible(TextView text, Rect visible) {
        if (!text.isAttachedToWindow() || !text.getGlobalVisibleRect(visible)
                || text.getTextColors().isStateful()) return false;
        int color = text.getCurrentTextColor();
        int low = Math.min(Color.red(color), Math.min(Color.green(color), Color.blue(color)));
        int high = Math.max(Color.red(color), Math.max(Color.green(color), Color.blue(color)));
        if (Color.alpha(color) < 0xcc || low < 0xe8 || high - low > 0x10) return false;

        Paint paint = text.getPaint();
        if (paint.getShader() != null || paint.getColorFilter() != null) return false;
        CharSequence content = text.getText();
        if (content.length() == 0 || hasCharacterStyles(content)) return false;
        Layout layout = text.getLayout();
        return layout == null || layout.getText() == content || !hasCharacterStyles(layout.getText());
    }

    private static boolean hasCharacterStyles(CharSequence text) {
        return text instanceof Spanned spanned
                && spanned.getSpans(0, text.length(), CharacterStyle.class).length != 0;
    }

    private static boolean rootVisible(View root) {
        if (!root.isShown()) return false;
        for (ViewParent parent = root.getParent(); parent instanceof View view; parent = view.getParent()) {
            if (view.getAlpha() <= 0f) return false;
        }
        return true;
    }

    private static final class Capsule implements View.OnAttachStateChangeListener {
        private final Map<TextView, OwnedShadow> owned = new WeakHashMap<>();
        private final Set<TextView> superseded = Collections.newSetFromMap(new WeakHashMap<>());
        private final Rect visible = new Rect();
        private long nextScanAt;

        void scan(View root, long now) {
            nextScanAt = now + SCAN_INTERVAL_MS;
            if (rootVisible(root)) {
                float density = root.getResources().getDisplayMetrics().density;
                Shadow shadow = new Shadow(1.125f * density, 0f, 0.375f * density, SHADOW_COLOR);
                visit(root, 0, MAX_VIEWS, shadow, now);
            }
            var iterator = owned.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                TextView text = entry.getKey();
                if (text == null) continue;
                OwnedShadow state = entry.getValue();
                boolean stillOwned = state.applied.matches(text);
                if (stillOwned && state.seenAt == now) continue;
                iterator.remove();
                text.removeOnAttachStateChangeListener(this);
                if (stillOwned) {
                    state.original.apply(text);
                } else {
                    // Native won the shadow slot. Leave it alone for this protection session.
                    superseded.add(text);
                }
            }
        }

        private int visit(View view, int depth, int remaining, Shadow shadow, long now) {
            remaining--;
            if (view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0f) return remaining;
            if (view instanceof TextView text) {
                if (!superseded.contains(text) && eligible(text, visible)) {
                    OwnedShadow state = owned.get(text);
                    if (state != null) {
                        state.seenAt = now;
                    } else {
                        Shadow original = new Shadow(text.getShadowRadius(), text.getShadowDx(),
                                text.getShadowDy(), text.getShadowColor());
                        if (!original.isVisible() && original.matches(text)) {
                            owned.put(text, new OwnedShadow(original, shadow, now));
                            text.addOnAttachStateChangeListener(this);
                            shadow.apply(text);
                        }
                    }
                }
            } else if (view instanceof ViewGroup group && depth < MAX_DEPTH) {
                for (int i = 0; remaining > 0 && i < group.getChildCount(); i++) {
                    remaining = visit(group.getChildAt(i), depth + 1, remaining, shadow, now);
                }
            }
            return remaining;
        }

        @Override public void onViewAttachedToWindow(View view) {}

        @Override public void onViewDetachedFromWindow(View view) {
            if (view instanceof TextView text) {
                OwnedShadow state = owned.remove(text);
                if (state != null) release(text, state);
            }
        }

        void restore() {
            for (var entry : owned.entrySet()) {
                TextView text = entry.getKey();
                if (text != null) release(text, entry.getValue());
            }
            owned.clear();
            superseded.clear();
        }

        private void release(TextView text, OwnedShadow state) {
            text.removeOnAttachStateChangeListener(this);
            if (state.applied.matches(text)) state.original.apply(text);
        }
    }

    private static final class OwnedShadow {
        final Shadow original;
        final Shadow applied;
        long seenAt;

        OwnedShadow(Shadow original, Shadow applied, long seenAt) {
            this.original = original;
            this.applied = applied;
            this.seenAt = seenAt;
        }
    }

    private record Shadow(float radius, float dx, float dy, int color) {
        boolean isVisible() {
            return radius > 0f && Color.alpha(color) != 0;
        }

        boolean matches(TextView text) {
            Paint paint = text.getPaint();
            return text.getShadowRadius() == radius && text.getShadowDx() == dx
                    && text.getShadowDy() == dy && text.getShadowColor() == color
                    && paint.getShadowLayerRadius() == radius && paint.getShadowLayerDx() == dx
                    && paint.getShadowLayerDy() == dy && paint.getShadowLayerColorLong() == Color.pack(color);
        }

        void apply(TextView text) {
            text.setShadowLayer(radius, dx, dy, color);
        }
    }
}
