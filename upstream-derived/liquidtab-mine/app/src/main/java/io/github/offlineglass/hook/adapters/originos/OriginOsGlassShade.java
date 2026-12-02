/*
 * Native mask-slot technique adapted from LuZe0y/FucSuperX's PanelDarkGlass
 * (v3.9, GPL-3.0). The caller selects each eligible island or widget view.
 */
package io.github.offlineglass.hook.adapters.originos;

import android.graphics.Color;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.ExceptionMode;

final class OriginOsGlassShade {
    private static final int SRC_OVER = 0;
    private static volatile Replay currentReplay;

    private OriginOsGlassShade() {}

    @FunctionalInterface
    interface OpacityProvider {
        /** Return an extra black mask alpha for this view. Zero keeps its native material. */
        float opacity(View view, float baseBlackOpacity);
    }

    @FunctionalInterface
    interface Submission {
        Object run() throws Throwable;
    }

    static boolean install(XposedInterface xposed, OpacityProvider provider, String tag) {
        try {
            Class<?> rendererType = Class.forName("android.view.blur.VivoBlurRender");
            Class<?> geometryType = View.class.getMethod("getBlurGeometry", int.class).getReturnType();
            Method submit = rendererType.getMethod("setBlurGeometryToRenderNode", View.class, geometryType, boolean.class);
            Field needsGlass = geometryType.getField("mNeedGlassEffect");
            if (needsGlass.getType() != boolean.class) throw new NoSuchFieldException("mNeedGlassEffect is not boolean");
            Mask base = Mask.find(geometryType, 1);
            Mask primary = Mask.find(geometryType, 3);
            Mask alternate = Mask.find(geometryType, 7);
            if (primary == null && alternate == null) throw new NoSuchFieldException("no compatible spare mask slot");

            xposed.hook(submit).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View view = (View) chain.getArg(0);
                Object geometry = chain.getArg(1);
                if (view == null || geometry == null || !needsGlass.getBoolean(geometry)) {
                    return chain.proceed();
                }
                float baseOpacity = base == null ? 0f : base.blackOpacity(geometry);
                float additional = OriginOsGlassMath.clamp(provider.opacity(view, baseOpacity), 0f, 1f, 0f);
                if (additional <= 0f) return chain.proceed();
                return submitWithBlackMask(geometry, primary, alternate, additional, chain::proceed);
            });
            currentReplay = Replay.find(rendererType, submit, needsGlass);
            return true;
        } catch (Throwable error) {
            Log.w(tag, "native glass shade unavailable", error);
            return false;
        }
    }

    static boolean refresh(View view) {
        Replay replay = currentReplay;
        if (replay == null || !view.isAttachedToWindow()) return false;
        try {
            return replay.refresh(view);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    /** The geometry is shared with the renderer. Return its exact native values after submission. */
    static Object submitWithBlackMask(Object geometry, Mask primary, Mask alternate, float opacity,
            Submission submit) throws Throwable {
        synchronized (geometry) {
            Mask mask = primary != null && primary.isFree(geometry) ? primary : alternate;
            if (mask != null && mask.isFree(geometry)) {
                int colorBefore = mask.color.getInt(geometry);
                int blendBefore = mask.blend.getInt(geometry);
                float opacityBefore = mask.opacity.getFloat(geometry);
                try {
                    mask.color.setInt(geometry, Color.BLACK);
                    mask.blend.setInt(geometry, SRC_OVER);
                    mask.opacity.setFloat(geometry, opacity);
                    return submit.run();
                } finally {
                    mask.opacity.setFloat(geometry, opacityBefore);
                    mask.blend.setInt(geometry, blendBefore);
                    mask.color.setInt(geometry, colorBefore);
                }
            }
        }
        return submit.run();
    }

    record Mask(Field color, Field opacity, Field blend) {
        static Mask find(Class<?> geometry, int slot) {
            try {
                Field color = geometry.getField("mMaskColor_" + slot);
                Field opacity = geometry.getField("mMaskOpacity_" + slot);
                Field blend = geometry.getField("mMaskFusion_" + slot);
                if (color.getType() != int.class || opacity.getType() != float.class || blend.getType() != int.class) {
                    return null;
                }
                if (Modifier.isFinal(color.getModifiers()) || Modifier.isFinal(opacity.getModifiers())
                        || Modifier.isFinal(blend.getModifiers())) return null;
                return new Mask(color, opacity, blend);
            } catch (NoSuchFieldException ignored) {
                return null;
            }
        }

        boolean isFree(Object geometry) throws IllegalAccessException {
            return opacity.getFloat(geometry) == 0f;
        }

        float blackOpacity(Object geometry) throws IllegalAccessException {
            if ((color.getInt(geometry) & 0x00ffffff) != 0 || blend.getInt(geometry) != SRC_OVER) return 0f;
            return OriginOsGlassMath.clamp(opacity.getFloat(geometry), 0f, 1f, 0f);
        }
    }

    private record Replay(Method rootOf, Method rendererOf, Field activeGeometries, Method geometryOf,
                          Method submit, Field needsGlass, boolean staticSubmit) {
        static Replay find(Class<?> renderer, Method submit, Field needsGlass) {
            try {
                Method rootOf = View.class.getMethod("getViewRootImpl");
                Method rendererOf = rootOf.getReturnType().getMethod("getVivoBlurRender");
                Field geometries = renderer.getDeclaredField("mBlurViewGeometries");
                geometries.setAccessible(true);
                // OriginOS 7 wraps the active geometries in a BlurViewGeometries object.
                Method geometryOf = geometries.getType().getMethod("get", View.class);
                geometryOf.setAccessible(true);
                return new Replay(rootOf, rendererOf, geometries, geometryOf, submit, needsGlass,
                        Modifier.isStatic(submit.getModifiers()));
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return null;
            }
        }

        boolean refresh(View view) throws ReflectiveOperationException {
            Object root = rootOf.invoke(view);
            if (root == null) return false;
            Object renderer = rendererOf.invoke(root);
            if (renderer == null) return false;
            Object geometries = activeGeometries.get(renderer);
            if (geometries == null) return false;
            Object geometry = geometryOf.invoke(geometries, view);
            if (geometry == null || !needsGlass.getBoolean(geometry)) return false;
            submit.invoke(staticSubmit ? null : renderer, view, geometry, false);
            view.invalidate();
            return true;
        }
    }
}
