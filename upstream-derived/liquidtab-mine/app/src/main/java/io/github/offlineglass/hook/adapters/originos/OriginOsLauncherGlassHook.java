package io.github.offlineglass.hook.adapters.originos;

import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.offlineglass.config.GlassConfig;
import io.github.offlineglass.hook.compat.XposedBridge;
import io.github.offlineglass.targets.OriginOsSystemTargets;

/**
 * OriginOS 7 BBKLauncher2 (`com.bbk.launcher2`) native Liquid Glass fusion.
 *
 * Uses the framework VivoViewImpl, BlurMaterial and VivoBlurRender hooks and the
 * public XML view com.bbk.launcher2.ui.hotseat.NinePatchInsideBlurView.
 *
 * Controls native glass optics and Dock corners live, with an optional dark
 * mask for recognized workspace widget plates.
 */
final class OriginOsLauncherGlassHook {
    private static final String TAG = "LiquidTabOriginLauncher";
    private static final String DOCK_BLUR_CLASS = "com.bbk.launcher2.ui.hotseat.NinePatchInsideBlurView";
    private static final String[] GEOM_FIELDS = {
            "mBlurRadius", "mSaturation", "mMaskOpacity_1", "mMaskOpacity_2", "mMaskOpacity_3",
            "mFinalOpacity", "mRefractionIntensity", "mRefractionRange",
            "mLight1Intensity", "mLight1StrokeWidth"
    };

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadLocal<Boolean> REPLAYING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private volatile GlassConfig config = OriginOsLiveConfig.INSTANCE.current(OriginOsSystemTargets.PKG_LAUNCHER);

    private Field fImplView;
    private final Field[] geomFields = new Field[GEOM_FIELDS.length];
    private Method mCustom10, mCustom14, mGlassCustom, mInnerLight, mSetDispersion;

    private final Map<Object, Object[]> customOrig = new WeakHashMap<>();
    private final Map<Object, float[]> glassOrig = new WeakHashMap<>();
    private final Map<Object, Object[]> lightOrig = new WeakHashMap<>();
    private final Map<Object, Boolean> dispersionTouched = new WeakHashMap<>();
    private final Map<Object, float[][]> geomCache = new WeakHashMap<>();
    private final Map<View, Boolean> dockViews = new WeakHashMap<>();
    private final Set<View> widgetGlassViews = Collections.newSetFromMap(new WeakHashMap<>());

    static void install(ClassLoader launcherClassLoader) {
        if (!INSTALLED.compareAndSet(false, true)) return;
        try {
            new OriginOsLauncherGlassHook().installInternal(launcherClassLoader);
        } catch (Throwable t) {
            INSTALLED.set(false);
            Log.w(TAG, "OriginOS Launcher2 glass hook install failed", t);
        }
    }

    private void installInternal(ClassLoader launcherClassLoader) throws Throwable {
        XposedInterface xposed = XposedBridge.framework();
        OriginOsLiveConfig.INSTANCE.subscribe(OriginOsSystemTargets.PKG_LAUNCHER, next -> {
            GlassConfig previous = config;
            config = next;
            boolean replayShade = widgetShade(previous) != widgetShade(next);
            boolean replayOptics = opticsChanged(previous, next);
            if (replayShade || replayOptics) MAIN.post(() -> {
                if (replayShade) replayWidgetShades();
                if (replayOptics) replayAll();
            });
            return kotlin.Unit.INSTANCE;
        });

        Class<?> implClass = Class.forName("android.view.VivoViewImpl");
        fImplView = findField(implClass, "mView");
        try {
            mSetDispersion = implClass.getDeclaredMethod("setGlassEffectDispersion", float.class);
            mSetDispersion.setAccessible(true);
        } catch (NoSuchMethodException ignored) {}

        for (Method m : implClass.getDeclaredMethods()) {
            String name = m.getName();
            int n = m.getParameterCount();
            if ("setMaterialCustomized".equals(name) && (n == 10 || n == 14)) {
                m.setAccessible(true);
                if (n == 10) mCustom10 = m;
                else mCustom14 = m;
                final boolean has3 = (n == 14);
                xposed.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object impl = chain.getThisObject();
                    Object[] args = chain.getArgs().toArray();
                    if (!Boolean.TRUE.equals(REPLAYING.get())) {
                        synchronized (customOrig) {
                            customOrig.put(impl, args.clone());
                        }
                    }
                    GlassConfig c = config;
                    if (!shouldApplyToImpl(impl, c)) return chain.proceed(args);
                    scaleCustomArgs(args, has3, c);
                    return chain.proceed(args);
                });
            } else if ("setGlassEffectCustomized".equals(name) && n == 2) {
                m.setAccessible(true);
                mGlassCustom = m;
                xposed.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object impl = chain.getThisObject();
                    float rawRi = (Float) chain.getArg(0);
                    float rawRr = (Float) chain.getArg(1);
                    if (!Boolean.TRUE.equals(REPLAYING.get())) {
                        synchronized (glassOrig) {
                            glassOrig.put(impl, new float[]{rawRi, rawRr});
                        }
                    }
                    GlassConfig c = config;
                    Object res;
                    if (!shouldApplyToImpl(impl, c)) {
                        res = chain.proceed();
                        applyDispersion(impl, 0f);
                    } else {
                        float scaledRi = OriginOsGlassMath.scaleNonNegative(rawRi, c.getOriginGlassRefraction());
                        float scaledRr = OriginOsGlassMath.scaleNonNegative(rawRr, c.getOriginGlassRefractionRange());
                        res = chain.proceed(new Object[]{scaledRi, scaledRr});
                        applyDispersion(impl, c.getOriginGlassDispersion());
                    }
                    return res;
                });
            } else if ("setGlassEffectInnerStrokeLight".equals(name) && n == 7) {
                m.setAccessible(true);
                mInnerLight = m;
                xposed.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object impl = chain.getThisObject();
                    Object[] args = chain.getArgs().toArray();
                    if (!Boolean.TRUE.equals(REPLAYING.get())) {
                        synchronized (lightOrig) {
                            lightOrig.put(impl, args.clone());
                        }
                    }
                    GlassConfig c = config;
                    if (!shouldApplyToImpl(impl, c)) return chain.proceed(args);
                    args[1] = OriginOsGlassMath.scaleNonNegative((Float) args[1], c.getOriginGlassLight());
                    args[5] = OriginOsGlassMath.scaleStrokeWidth((Integer) args[5], c.getOriginGlassLightWidth());
                    return chain.proceed(args);
                });
            }
        }

        // Also cover any BlurMaterial 401..434 preset surfaces in BBKLauncher2.
        installPresetGeometryHook(xposed);
        // Optional Dock corner radius scaling on public XML view NinePatchInsideBlurView.
        installDockCornerHook(xposed, launcherClassLoader);
        OriginOsGlassShade.install(xposed, (view, baseBlackOpacity) -> shadeForWidget(view), TAG);

        Log.i(TAG, "OriginOS 7 BBKLauncher2 native Liquid Glass hooks installed");
    }

    private void installPresetGeometryHook(XposedInterface xposed) {
        try {
            Class<?> blurMat = Class.forName("android.view.blur.BlurMaterial");
            Method resolve = null;
            for (Method m : blurMat.getDeclaredMethods()) {
                if ("resolveGlassEffectBlurGeometryByStyle".equals(m.getName()) && m.getParameterCount() == 2) {
                    resolve = m;
                    break;
                }
            }
            if (resolve == null) return;
            Class<?> geomClass = resolve.getParameterTypes()[0];
            for (int i = 0; i < GEOM_FIELDS.length; i++) {
                Field f = findField(geomClass, GEOM_FIELDS[i]);
                if (f == null) return;
                geomFields[i] = f;
            }
            xposed.hook(resolve).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                Object g = chain.getArg(0);
                int style = (Integer) chain.getArg(1);
                GlassConfig c = config;
                if (g == null || !c.getEnabled() || !OriginOsGlassMath.isGlassPresetStyle(style)) {
                    return r;
                }
                scaleGeometry(g, c);
                return r;
            });
        } catch (Throwable t) {
            Log.w(TAG, "Launcher BlurMaterial preset hook skipped: " + t);
        }
    }

    private void installDockCornerHook(XposedInterface xposed, ClassLoader cl) {
        if (cl == null) return;
        try {
            Class<?> dockClass = Class.forName(DOCK_BLUR_CLASS, false, cl);
            Method getRadius = dockClass.getDeclaredMethod("getHotSeatBGCornerRadius");
            xposed.hook(getRadius).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                if (self instanceof View v) {
                    synchronized (dockViews) {
                        dockViews.put(v, Boolean.TRUE);
                    }
                }
                Object r = chain.proceed();
                if (!(r instanceof Integer raw)) return r;
                GlassConfig c = config;
                if (!c.getEnabled() || !c.getOriginLauncherDockGlass()) return r;
                return OriginOsGlassMath.scaleCornerRadius(raw, c.getOriginLauncherDockRadius());
            });
        } catch (Throwable t) {
            Log.w(TAG, "Dock corner radius hook skipped: " + t);
        }
    }

    private void scaleGeometry(Object geom, GlassConfig c) {
        try {
            float[] cur = new float[10];
            for (int i = 0; i < 10; i++) cur[i] = geomFields[i].getFloat(geom);
            float[][] pair;
            synchronized (geomCache) {
                pair = geomCache.get(geom);
                if (pair == null) {
                    pair = new float[][]{cur.clone(), null};
                    geomCache.put(geom, pair);
                }
            }
            float[] out = new float[10];
            OriginOsGlassMath.scaleGeometryNoDrift(
                    pair[0], pair[1], cur,
                    c.getOriginGlassBlur(), c.getOriginGlassSat(), c.getOriginGlassTint(),
                    c.getOriginGlassAlpha(), c.getOriginGlassRefraction(), c.getOriginGlassRefractionRange(),
                    c.getOriginGlassLight(), c.getOriginGlassLightWidth(),
                    out);
            pair[1] = out;
            for (int i = 0; i < 10; i++) geomFields[i].setFloat(geom, out[i]);
        } catch (Throwable ignored) {}
    }

    private static void scaleCustomArgs(Object[] args, boolean has3, GlassConfig c) {
        args[0] = OriginOsGlassMath.scaleNonNegative((Float) args[0], c.getOriginGlassBlur());
        args[1] = OriginOsGlassMath.scaleSaturation((Float) args[1], c.getOriginGlassSat());
        args[3] = OriginOsGlassMath.scaleOpacity((Float) args[3], c.getOriginGlassTint());
        args[6] = OriginOsGlassMath.scaleOpacity((Float) args[6], c.getOriginGlassTint());
        if (has3) {
            args[9] = OriginOsGlassMath.scaleOpacity((Float) args[9], c.getOriginGlassTint());
            args[11] = OriginOsGlassMath.scaleAlpha((Float) args[11], c.getOriginGlassAlpha());
        } else {
            args[8] = OriginOsGlassMath.scaleAlpha((Float) args[8], c.getOriginGlassAlpha());
        }
    }

    private void applyDispersion(Object impl, float rawValue) {
        if (mSetDispersion == null) return;
        float want = OriginOsGlassMath.clamp(rawValue, 0f, 2f, 0f);
        boolean touched;
        synchronized (dispersionTouched) {
            touched = Boolean.TRUE.equals(dispersionTouched.get(impl));
        }
        if (want <= 0f && !touched) return;
        try {
            mSetDispersion.invoke(impl, want);
            synchronized (dispersionTouched) {
                if (want > 0f) dispersionTouched.put(impl, Boolean.TRUE);
                else dispersionTouched.remove(impl);
            }
        } catch (Throwable ignored) {}
    }

    private float shadeForWidget(View view) {
        if (!OriginOsLauncherWidgetContrast.matches(
                view,
                node -> node.getParent() instanceof View parent ? parent : null,
                node -> OriginOsLauncherWidgetContrast.classifyClass(node.getClass()),
                OriginOsLauncherGlassHook::hasVendorTemplateId)) {
            return 0f;
        }
        // Retain the matches at zero opacity so an existing widget can opt in live.
        synchronized (widgetGlassViews) {
            widgetGlassViews.add(view);
        }
        return widgetShade(config);
    }

    private static boolean hasVendorTemplateId(View view) {
        int id = view.getId();
        if (id == View.NO_ID) return false;
        try {
            return OriginOsLauncherWidgetContrast.isVendorTemplateId(view.getResources().getResourceName(id));
        } catch (Resources.NotFoundException ignored) {
            return false;
        }
    }

    private static float widgetShade(GlassConfig c) {
        return OriginOsLauncherWidgetContrast.opacity(
                c.getEnabled(), c.getOriginLauncherOtherGlass(), c.getOriginLauncherWidgetShade());
    }

    private void replayWidgetShades() {
        List<View> widgets;
        synchronized (widgetGlassViews) {
            widgets = new ArrayList<>(widgetGlassViews);
        }
        for (View widget : widgets) {
            if (widget != null && widget.isAttachedToWindow()) {
                OriginOsGlassShade.refresh(widget);
            }
        }
    }

    private static boolean opticsChanged(GlassConfig previous, GlassConfig next) {
        return previous.getEnabled() != next.getEnabled()
                || previous.getOriginLauncherDockGlass() != next.getOriginLauncherDockGlass()
                || previous.getOriginLauncherFolderGlass() != next.getOriginLauncherFolderGlass()
                || previous.getOriginLauncherOtherGlass() != next.getOriginLauncherOtherGlass()
                || previous.getOriginLauncherDockRadius() != next.getOriginLauncherDockRadius()
                || previous.getOriginGlassBlur() != next.getOriginGlassBlur()
                || previous.getOriginGlassSat() != next.getOriginGlassSat()
                || previous.getOriginGlassTint() != next.getOriginGlassTint()
                || previous.getOriginGlassAlpha() != next.getOriginGlassAlpha()
                || previous.getOriginGlassRefraction() != next.getOriginGlassRefraction()
                || previous.getOriginGlassRefractionRange() != next.getOriginGlassRefractionRange()
                || previous.getOriginGlassLight() != next.getOriginGlassLight()
                || previous.getOriginGlassLightWidth() != next.getOriginGlassLightWidth()
                || previous.getOriginGlassDispersion() != next.getOriginGlassDispersion();
    }

    private void replayAll() {
        List<Map.Entry<Object, Object[]>> customSnap;
        synchronized (customOrig) {
            customSnap = new ArrayList<>(customOrig.entrySet());
        }
        List<Map.Entry<Object, float[]>> glassSnap;
        synchronized (glassOrig) {
            glassSnap = new ArrayList<>(glassOrig.entrySet());
        }
        List<Map.Entry<Object, Object[]>> lightSnap;
        synchronized (lightOrig) {
            lightSnap = new ArrayList<>(lightOrig.entrySet());
        }
        List<View> docks;
        synchronized (dockViews) {
            docks = new ArrayList<>(dockViews.keySet());
        }

        REPLAYING.set(Boolean.TRUE);
        try {
            if (mGlassCustom != null) {
                for (Map.Entry<Object, float[]> e : glassSnap) {
                    Object impl = e.getKey();
                    float[] orig = e.getValue();
                    if (impl == null || orig == null) continue;
                    View v = implView(impl);
                    if (v == null || !v.isAttachedToWindow()) continue;
                    try {
                        mGlassCustom.invoke(impl, orig[0], orig[1]);
                        v.invalidate();
                    } catch (Throwable ignored) {}
                }
            }
            if (mInnerLight != null) {
                for (Map.Entry<Object, Object[]> e : lightSnap) {
                    Object impl = e.getKey();
                    Object[] orig = e.getValue();
                    if (impl == null || orig == null) continue;
                    View v = implView(impl);
                    if (v == null || !v.isAttachedToWindow()) continue;
                    try {
                        mInnerLight.invoke(impl, orig.clone());
                        v.invalidate();
                    } catch (Throwable ignored) {}
                }
            }
            for (Map.Entry<Object, Object[]> e : customSnap) {
                Object impl = e.getKey();
                Object[] orig = e.getValue();
                if (impl == null || orig == null) continue;
                View v = implView(impl);
                if (v == null || !v.isAttachedToWindow()) continue;
                Method target = orig.length == 14 ? mCustom14 : mCustom10;
                if (target == null) continue;
                try {
                    target.invoke(impl, orig.clone());
                    v.invalidate();
                } catch (Throwable ignored) {}
            }
            for (View dock : docks) {
                if (dock != null && dock.isAttachedToWindow()) {
                    try {
                        dock.getClass().getMethod("setBackgroundRadius").invoke(dock);
                    } catch (Throwable ignored) {}
                    dock.invalidate();
                }
            }
        } finally {
            REPLAYING.set(Boolean.FALSE);
        }
    }

    private boolean shouldApplyToImpl(Object impl, GlassConfig c) {
        if (!c.getEnabled()) return false;
        View v = implView(impl);
        if (v == null) return c.getOriginLauncherOtherGlass();
        int surface = OriginOsGlassMath.classifyLauncherSurface(v.getClass().getName());
        return OriginOsGlassMath.isLauncherSurfaceEnabled(
                surface,
                c.getOriginLauncherDockGlass(),
                c.getOriginLauncherFolderGlass(),
                c.getOriginLauncherOtherGlass());
    }

    private View implView(Object impl) {
        if (impl == null || fImplView == null) return null;
        try {
            Object v = fImplView.get(impl);
            return v instanceof View view ? view : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }
}
