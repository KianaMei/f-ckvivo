/*
 * Adapted from LuZe0y/FucSuperX SystemGlass.java (GPL-3.0).
 * Upstream: https://github.com/LuZe0y/FucSuperX
 */
package io.github.offlineglass.hook.adapters.originos;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.offlineglass.config.GlassConfig;
import io.github.offlineglass.hook.compat.XposedBridge;
import io.github.offlineglass.targets.OriginOsSystemTargets;

/**
 * OriginOS 7 native SystemUI & SystemUIPlugin Liquid Glass optical engine.
 *
 * Hooks framework-level BlurMaterial (presets 401..434), VivoViewImpl
 * (setMaterialCustomized 10/14-arg, setMaterialForce, optional setGlassEffectDispersion),
 * and VivoDynamicBlurBg.setBlurRadius (with >= raw * 0.05f crash guard).
 *
 * All parameter edits replay live on attached views with zero SystemUI restart.
 * Volume overlay (2020) is always excluded; when originExcludeOtherWindows is enabled,
 * BiometricPrompt, split-screen popups, and vivo-workbench overlays are also protected.
 */
final class OriginOsSystemGlassHook {
    private static final String TAG = "LiquidTabOriginSysGlass";
    private static final String BG_CLASS =
            "com.vivo.systemui.statusbar.panel.background.VivoDynamicBlurBg";
    private static final String[] GEOM_FIELDS = {
            "mBlurRadius", "mSaturation", "mMaskOpacity_1", "mMaskOpacity_2", "mMaskOpacity_3",
            "mFinalOpacity", "mRefractionIntensity", "mRefractionRange",
            "mLight1Intensity", "mLight1StrokeWidth"
    };

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadLocal<Boolean> IN_GET_PARAMS = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<Boolean> REPLAYING = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<Object> CURRENT_IMPL = new ThreadLocal<>();

    private volatile GlassConfig config = OriginOsLiveConfig.INSTANCE.current(OriginOsSystemTargets.PKG_SYSTEMUI);

    private final Field[] geomFields = new Field[GEOM_FIELDS.length];
    private final Map<Object, float[][]> geomCache = new WeakHashMap<>();
    private final Map<Object, int[]> trackedGlass = new WeakHashMap<>();
    private final Map<Object, Object[]> customOrig = new WeakHashMap<>();
    private final Map<Object, Boolean> dispersionTouched = new WeakHashMap<>();
    private final Map<Object, float[]> bgBlurOrig = new WeakHashMap<>();

    private Field fImplView, fImplGeom, fGeomStyle;
    private Method mSetMaterialForce, mCustom10, mCustom14, mSetDispersion, mBgSetBlur;

    static void install(ClassLoader classLoader, String processName) {
        if (!INSTALLED.compareAndSet(false, true)) return;
        try {
            new OriginOsSystemGlassHook().installInternal(classLoader, processName);
        } catch (Throwable t) {
            INSTALLED.set(false);
            Log.w(TAG, "OriginOS SystemGlass install failed in " + processName, t);
        }
    }

    private void installInternal(ClassLoader classLoader, String processName) throws Throwable {
        XposedInterface xposed = XposedBridge.framework();
        OriginOsLiveConfig.INSTANCE.subscribe(OriginOsSystemTargets.PKG_SYSTEMUI, next -> {
            config = next;
            MAIN.post(this::replayAll);
            return kotlin.Unit.INSTANCE;
        });

        Class<?> blurMat = Class.forName("android.view.blur.BlurMaterial");
        Method resolve = null;
        for (Method m : blurMat.getDeclaredMethods()) {
            if ("resolveGlassEffectBlurGeometryByStyle".equals(m.getName()) && m.getParameterCount() == 2) {
                resolve = m;
                break;
            }
        }
        if (resolve == null) {
            Log.w(TAG, "BlurMaterial.resolveGlassEffectBlurGeometryByStyle not found");
            return;
        }
        Class<?> geomClass = resolve.getParameterTypes()[0];
        for (int i = 0; i < GEOM_FIELDS.length; i++) {
            Field f = findField(geomClass, GEOM_FIELDS[i]);
            if (f == null) throw new NoSuchFieldException("BlurGeometry." + GEOM_FIELDS[i]);
            geomFields[i] = f;
        }
        fGeomStyle = findField(geomClass, "mStyle");

        xposed.hook(resolve).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object r = chain.proceed();
            if (Boolean.TRUE.equals(IN_GET_PARAMS.get())) return r;
            Object impl = CURRENT_IMPL.get();
            if (impl != null && shouldSkipImpl(impl)) return r;
            Object g = chain.getArg(0);
            int style = (Integer) chain.getArg(1);
            if (g != null && OriginOsGlassMath.isGlassPresetStyle(style)) {
                scaleGeometry(g);
            }
            return r;
        });

        try {
            Method getParams = blurMat.getDeclaredMethod("getGlassEffectParamsByStyle", int.class);
            xposed.hook(getParams).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                IN_GET_PARAMS.set(Boolean.TRUE);
                try {
                    return chain.proceed();
                } finally {
                    IN_GET_PARAMS.set(Boolean.FALSE);
                }
            });
        } catch (NoSuchMethodException ignored) {}

        installVivoViewImplHooks(xposed);
        installBgBlurHook(xposed, classLoader);
        Log.i(TAG, "OriginOS 7 SystemGlass hooks installed in " + processName);
    }

    private void installVivoViewImplHooks(XposedInterface xposed) throws Throwable {
        Class<?> implClass = Class.forName("android.view.VivoViewImpl");
        fImplView = findField(implClass, "mView");
        fImplGeom = findField(implClass, "mBlurGeometry");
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
                    if (shouldSkipImpl(impl)) return chain.proceed();
                    int style = currentStyle(impl);
                    if (style != 0 && !OriginOsGlassMath.isGlassPresetStyle(style)) {
                        return chain.proceed();
                    }
                    Object[] args = chain.getArgs().toArray();
                    if (!Boolean.TRUE.equals(REPLAYING.get())) {
                        synchronized (customOrig) {
                            customOrig.put(impl, args.clone());
                        }
                    }
                    GlassConfig c = config;
                    if (!c.getEnabled()) return chain.proceed(args);
                    scaleCustomArgs(args, has3, style == 0, c);
                    return chain.proceed(args);
                });
            } else if ("setMaterialForce".equals(name) && n == 3) {
                m.setAccessible(true);
                mSetMaterialForce = m;
                xposed.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object impl = chain.getThisObject();
                    int style = (Integer) chain.getArg(0);
                    int ct = (Integer) chain.getArg(1);
                    int pos = (Integer) chain.getArg(2);
                    Object prev = CURRENT_IMPL.get();
                    CURRENT_IMPL.set(impl);
                    Object res;
                    try {
                        res = chain.proceed();
                    } finally {
                        if (prev == null) CURRENT_IMPL.remove();
                        else CURRENT_IMPL.set(prev);
                    }
                    if (OriginOsGlassMath.isGlassPresetStyle(style)) {
                        synchronized (trackedGlass) {
                            trackedGlass.put(impl, new int[]{style, ct, pos});
                        }
                        if (!shouldSkipImpl(impl)) {
                            applyDispersionIfNeeded(impl, config);
                        }
                    } else {
                        synchronized (trackedGlass) {
                            trackedGlass.remove(impl);
                        }
                    }
                    return res;
                });
            }
        }
    }

    private void installBgBlurHook(XposedInterface xposed, ClassLoader cl) {
        if (cl == null) return;
        try {
            Class<?> bgCls = Class.forName(BG_CLASS, false, cl);
            Method setBlur = bgCls.getDeclaredMethod("setBlurRadius", float.class);
            setBlur.setAccessible(true);
            mBgSetBlur = setBlur;
            xposed.hook(setBlur).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object target = chain.getThisObject();
                float raw = (Float) chain.getArg(0);
                if (!Boolean.TRUE.equals(REPLAYING.get())) {
                    synchronized (bgBlurOrig) {
                        bgBlurOrig.put(target, new float[]{raw});
                    }
                }
                GlassConfig c = config;
                if (!c.getEnabled()) return chain.proceed();
                float scaled = OriginOsGlassMath.scaleBgBlur(raw, c.getOriginBgBlur());
                if (Float.compare(scaled, raw) == 0) return chain.proceed();
                return chain.proceed(new Object[]{scaled});
            });
        } catch (ClassNotFoundException ignored) {
            // Expected in non-SystemUI processes.
        } catch (Throwable t) {
            Log.w(TAG, "VivoDynamicBlurBg hook skipped: " + t);
        }
    }

    private void scaleGeometry(Object geom) {
        GlassConfig c = config;
        Float ncBlurOverride = OriginOsNcTextGlassHook.applyingBlur();
        float blurF = ncBlurOverride != null ? ncBlurOverride : (c.getEnabled() ? c.getOriginGlassBlur() : 1f);
        float satF = c.getEnabled() ? c.getOriginGlassSat() : 1f;
        float tintF = c.getEnabled() ? c.getOriginGlassTint() : 1f;
        float alphaF = c.getEnabled() ? c.getOriginGlassAlpha() : 1f;
        float refrF = c.getEnabled() ? c.getOriginGlassRefraction() : 1f;
        float refrRF = c.getEnabled() ? c.getOriginGlassRefractionRange() : 1f;
        float lightF = c.getEnabled() ? c.getOriginGlassLight() : 1f;
        float lightWF = c.getEnabled() ? c.getOriginGlassLightWidth() : 1f;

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
                    blurF, satF, tintF, alphaF, refrF, refrRF, lightF, lightWF,
                    out);
            pair[1] = out;
            for (int i = 0; i < 10; i++) geomFields[i].setFloat(geom, out[i]);
        } catch (Throwable t) {
            Log.w(TAG, "scaleGeometry failed", t);
        }
    }

    private static void scaleCustomArgs(Object[] args, boolean has3, boolean isStyleZero, GlassConfig c) {
        float blurF = isStyleZero ? c.getOriginCcBlur() : c.getOriginGlassBlur();
        float tintF = isStyleZero ? c.getOriginCcTint() : c.getOriginGlassTint();
        float satF = isStyleZero ? 1f : c.getOriginGlassSat();
        float alphaF = isStyleZero ? 1f : c.getOriginGlassAlpha();

        args[0] = OriginOsGlassMath.scaleNonNegative((Float) args[0], blurF);
        args[1] = OriginOsGlassMath.scaleSaturation((Float) args[1], satF);
        args[3] = OriginOsGlassMath.scaleOpacity((Float) args[3], tintF);
        args[6] = OriginOsGlassMath.scaleOpacity((Float) args[6], tintF);
        if (has3) {
            args[9] = OriginOsGlassMath.scaleOpacity((Float) args[9], tintF);
            args[11] = OriginOsGlassMath.scaleAlpha((Float) args[11], alphaF);
        } else {
            args[8] = OriginOsGlassMath.scaleAlpha((Float) args[8], alphaF);
        }
    }

    private void applyDispersionIfNeeded(Object impl, GlassConfig c) {
        if (mSetDispersion == null) return;
        float want = c.getEnabled() ? OriginOsGlassMath.clamp(c.getOriginGlassDispersion(), 0f, 2f, 0f) : 0f;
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

    private void replayAll() {
        List<Map.Entry<Object, int[]>> glassSnapshot;
        synchronized (trackedGlass) {
            glassSnapshot = new ArrayList<>(trackedGlass.entrySet());
        }
        List<Map.Entry<Object, Object[]>> customSnapshot;
        synchronized (customOrig) {
            customSnapshot = new ArrayList<>(customOrig.entrySet());
        }
        List<Map.Entry<Object, float[]>> bgSnapshot;
        synchronized (bgBlurOrig) {
            bgSnapshot = new ArrayList<>(bgBlurOrig.entrySet());
        }

        REPLAYING.set(Boolean.TRUE);
        try {
            if (mSetMaterialForce != null) {
                for (Map.Entry<Object, int[]> e : glassSnapshot) {
                    Object impl = e.getKey();
                    int[] p = e.getValue();
                    if (impl == null || p == null || shouldSkipImpl(impl)) continue;
                    View v = implView(impl);
                    if (v == null || !v.isAttachedToWindow()) continue;
                    try {
                        mSetMaterialForce.invoke(impl, p[0], p[1], p[2]);
                        applyDispersionIfNeeded(impl, config);
                        v.invalidate();
                    } catch (Throwable ignored) {}
                }
            }
            for (Map.Entry<Object, Object[]> e : customSnapshot) {
                Object impl = e.getKey();
                Object[] orig = e.getValue();
                if (impl == null || orig == null || shouldSkipImpl(impl)) continue;
                View v = implView(impl);
                if (v == null || !v.isAttachedToWindow()) continue;
                Method targetMethod = orig.length == 14 ? mCustom14 : mCustom10;
                if (targetMethod == null) continue;
                try {
                    targetMethod.invoke(impl, orig.clone());
                    v.invalidate();
                } catch (Throwable ignored) {}
            }
            if (mBgSetBlur != null) {
                for (Map.Entry<Object, float[]> e : bgSnapshot) {
                    Object bg = e.getKey();
                    float[] raw = e.getValue();
                    if (bg == null || raw == null) continue;
                    try {
                        mBgSetBlur.invoke(bg, raw[0]);
                    } catch (Throwable ignored) {}
                }
            }
        } finally {
            REPLAYING.set(Boolean.FALSE);
        }
    }

    private boolean shouldSkipImpl(Object impl) {
        View v = implView(impl);
        if (v == null) return false;
        if (OriginOsIslandGlassHook.isOwnedView(v)) return true;
        int winType = windowTypeOf(v);
        return OriginOsGlassMath.shouldSkipSystemWindowType(winType, config.getOriginExcludeOtherWindows());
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

    private int currentStyle(Object impl) {
        if (impl == null || fImplGeom == null || fGeomStyle == null) return -1;
        try {
            Object g = fImplGeom.get(impl);
            return g == null ? -1 : fGeomStyle.getInt(g);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int windowTypeOf(View v) {
        try {
            View root = v.getRootView();
            if (root == null) return -1;
            ViewGroup.LayoutParams lp = root.getLayoutParams();
            if (lp instanceof WindowManager.LayoutParams wlp) {
                return wlp.type;
            }
        } catch (Throwable ignored) {}
        return -1;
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
