/*
 * Adapted from LuZe0y/FucSuperX ModuleEntry.java (GPL-3.0).
 * Upstream: https://github.com/LuZe0y/FucSuperX
 */
package io.github.offlineglass.hook.adapters.originos;

import android.app.Application;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.CompositionSamplingListener;
import android.view.Display;
import android.view.SurfaceControl;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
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
 * OriginOS 7 Atom Island native Liquid Glass engine (Plan A).
 *
 * Replaces DynamicCapsuleContainer's opaque black fill with native OriginOS 7
 * framework glass presets (409/410 light, 411/412 smoked dark, or BBKLauncher2
 * folder recipe 0), with:
 * - BlurMaterial.resolveGlassEffectBlurGeometryByStyle hook so blur & refraction
 *   actually apply to preset styles 409..412 (setMaterialBlurRadius is a no-op for style >= 0).
 * - Plan A bright-backdrop adaptation: promotes daytime light glass to smoked dark
 *   glass 411 (or dark folder scrim) + subtle dark hairline on bright screens (and on
 *   non-primary displayId != 0 fallback), keeping native white text, icons, Lottie/PAG,
 *   and colored badges crisp with zero RGB inversion distortion.
 * - DynamicCapsuleContainer.onConfigurationChanged live dark/light sync.
 * - Non-destructive live ON/OFF without killing SystemUIPlugin.
 */
final class OriginOsIslandGlassHook {
    private static final String TAG = "LiquidTabOriginIsland";
    private static final String CONTAINER_CLASS = "com.vivo.island.view.DynamicCapsuleContainer";
    private static final String ANIMATOR_CLASS = "com.vivo.island.animation.ContainerAnimatorCommon";
    private static final int CONTENT_TYPE = 2;

    private static final String UNBLACK_AGSL =
            "uniform shader content;\n"
            + "half4 main(float2 p) {\n"
            + "  half4 c = content.eval(p);\n"
            + "  half m = max(max(c.r, c.g), c.b);\n"
            + "  if (m < 0.004) return half4(0.0);\n"
            + "  return half4(c.rgb, m);\n"
            + "}\n";

    private static final AtomicBoolean VIEW_HOOKS_INSTALLED = new AtomicBoolean(false);
    private static final Set<ClassLoader> HOOKED_LOADERS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<View> OWNED_CONTAINERS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final ThreadLocal<Boolean> IN_RECIPE = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<Boolean> IN_ISLAND_MATERIAL = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<Boolean> ISLAND_SMOKED_CTX = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final OriginOsIslandGlassHook INSTANCE = new OriginOsIslandGlassHook();

    private volatile GlassConfig config = OriginOsLiveConfig.INSTANCE.current(OriginOsSystemTargets.PKG_ISLAND);
    private final Set<Object> animators =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Map<View, Integer> appliedState =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final AtomicBoolean configHooked = new AtomicBoolean(false);
    private final AtomicBoolean reapplyPending = new AtomicBoolean(false);

    private Field fBlurVisible, fPaint, fMainCapsule, fContainer, fSmallLight, fBigLight, fStroke;
    private Field fGeomBlur, fGeomRefr, fGeomRefrRange;
    private Method mSysNeedBlur, mUpdateBlur, mGetDisplayRect, mGetDisplayRadius, mIsAppTransition;
    private Method mSetRegion, mBlurRadius, mGlassCustom, mInnerLight, mCustom13;
    private Method mTimelineEnable, mTimelineLight, mClearMaterial, mSetMaterialForce2;

    private volatile boolean isDot;
    private final RectF lastRegion = new RectF();
    private float lastRadius = -1f;
    private long lastBgScan, lastPagScan, lastRevive;

    private final Map<View, Drawable> hiddenBg = new WeakHashMap<>();
    private final Map<View, Float> hiddenLight = new WeakHashMap<>();
    private final Map<View, RenderEffect> theirFx = new WeakHashMap<>();
    private final Map<View, Integer> keyed = new WeakHashMap<>();
    private final Map<View, Boolean> pagViews = new WeakHashMap<>();
    private final Map<Integer, String> idNames = new HashMap<>();
    private RenderEffect unblackFx;
    private boolean selfFx;

    private CompositionSamplingListener sampler;
    private View samplerHost;
    private final Rect sampleRect = new Rect();
    private long lastSampleReg;
    private volatile boolean lightBg;
    private volatile boolean samplerFallbackDark;
    private int samplerFailCount;
    private long samplerRetryAt;

    private OriginOsIslandGlassHook() {}

    static boolean isOwnedView(View view) {
        if (view == null) return false;
        if (OWNED_CONTAINERS.contains(view)) return true;
        return isContainerClass(view.getClass());
    }

    static void installViewHooks() {
        if (!VIEW_HOOKS_INSTALLED.compareAndSet(false, true)) return;
        INSTANCE.installViewHooksInternal();
    }

    static void installForPluginLoader(ClassLoader cl) {
        if (cl == null) return;
        Class<?> animatorClass;
        try {
            animatorClass = Class.forName(ANIMATOR_CLASS, false, cl);
        } catch (ClassNotFoundException e) {
            return;
        }
        if (!HOOKED_LOADERS.add(cl)) return;
        installViewHooks();
        INSTANCE.installAnimatorHooks(animatorClass, cl);
    }

    private void installViewHooksInternal() {
        XposedInterface xposed = XposedBridge.framework();
        OriginOsLiveConfig.INSTANCE.subscribe(OriginOsSystemTargets.PKG_ISLAND, next -> {
            config = next;
            MAIN.post(this::onConfigChanged);
            return kotlin.Unit.INSTANCE;
        });

        try {
            mClearMaterial = View.class.getMethod("clearMaterial");
        } catch (NoSuchMethodException ignored) {}
        try {
            mSetMaterialForce2 = View.class.getMethod("setMaterialForce", int.class, int.class);
        } catch (NoSuchMethodException ignored) {}

        installGeometryHook(xposed);

        // Intercept View.setMaterialForce(2/3 args) on DynamicCapsuleContainer
        for (Method m : View.class.getDeclaredMethods()) {
            String name = m.getName();
            int n = m.getParameterCount();
            if ("setMaterialForce".equals(name) && (n == 2 || n == 3)) {
                xposed.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object self = chain.getThisObject();
                    if (!(self instanceof View v) || !isContainerClass(self.getClass())) {
                        return chain.proceed();
                    }
                    OWNED_CONTAINERS.add(v);
                    ensureConfigHook(v.getClass());
                    GlassConfig c = config;
                    if (!c.getEnabled()) return chain.proceed();
                    boolean night = isNightMode(v.getResources().getConfiguration());
                    boolean brightOrFallback = lightBg || samplerFallbackDark;
                    int style = OriginOsGlassMath.resolveIslandStyle(
                            c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), brightOrFallback);
                    boolean smoked = OriginOsGlassMath.isSmokedDarkIsland(
                            c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), brightOrFallback);
                    Object[] args = chain.getArgs().toArray();
                    args[0] = style;
                    args[1] = CONTENT_TYPE;
                    boolean prevIn = Boolean.TRUE.equals(IN_ISLAND_MATERIAL.get());
                    boolean prevSmoked = Boolean.TRUE.equals(ISLAND_SMOKED_CTX.get());
                    IN_ISLAND_MATERIAL.set(Boolean.TRUE);
                    ISLAND_SMOKED_CTX.set(smoked);
                    Object res;
                    try {
                        res = chain.proceed(args);
                    } finally {
                        IN_ISLAND_MATERIAL.set(prevIn);
                        ISLAND_SMOKED_CTX.set(prevSmoked);
                    }
                    appliedState.put(v, stateKey(style, smoked));
                    applyFps(v, c);
                    if (style == OriginOsGlassMath.ISLAND_STYLE_FOLDER) {
                        applyFolderRecipe(v, c, smoked);
                    } else {
                        tuneEdgeAndOptics(v, c, style, smoked);
                    }
                    return res;
                });
            } else if ("setMaterialCustomized".equals(name) && n == 10) {
                xposed.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    if (Boolean.TRUE.equals(IN_RECIPE.get())) return chain.proceed();
                    Object self = chain.getThisObject();
                    if (!(self instanceof View v) || !isContainerClass(self.getClass())) {
                        return chain.proceed();
                    }
                    GlassConfig c = config;
                    if (!c.getEnabled()) return chain.proceed();
                    boolean night = isNightMode(v.getResources().getConfiguration());
                    boolean brightOrFallback = lightBg || samplerFallbackDark;
                    int style = OriginOsGlassMath.resolveIslandStyle(
                            c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), brightOrFallback);
                    // Skip native black mask override so framework glass preset 409..412 stays translucent.
                    if (style != OriginOsGlassMath.ISLAND_STYLE_FOLDER) {
                        return null;
                    }
                    return chain.proceed();
                });
            }
        }

        try {
            Method setFx = View.class.getMethod("setRenderEffect", RenderEffect.class);
            xposed.hook(setFx).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (selfFx || !config.getEnabled()) return chain.proceed();
                View v = (View) chain.getThisObject();
                RenderEffect e = (RenderEffect) chain.getArg(0);
                if (e == null) theirFx.remove(v);
                else theirFx.put(v, e);
                if (keyed.containsKey(v)) return chain.proceed(new Object[]{composedUnblack(v)});
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "setRenderEffect hook skipped: " + t);
        }

        Log.i(TAG, "OriginOS 7 Atom Island view hooks installed");
    }

    /**
     * Ported from FucSuperX ModuleEntry.installGeometryHook():
     * VivoViewImpl.setBlurRadius ignores mBlurGeometry updates when mStyle >= 0,
     * so preset styles 409..412 must override BlurGeometry fields right after
     * BlurMaterial.resolveGlassEffectBlurGeometryByStyle().
     */
    private void installGeometryHook(XposedInterface xposed) {
        try {
            Class<?> bm = Class.forName("android.view.blur.BlurMaterial");
            Method resolve = null;
            for (Method m : bm.getDeclaredMethods()) {
                if ("resolveGlassEffectBlurGeometryByStyle".equals(m.getName()) && m.getParameterCount() == 2) {
                    resolve = m;
                    break;
                }
            }
            if (resolve == null) {
                Log.w(TAG, "BlurMaterial.resolveGlassEffectBlurGeometryByStyle not found");
                return;
            }
            Class<?> gc = resolve.getParameterTypes()[0];
            fGeomBlur = findField(gc, "mBlurRadius");
            fGeomRefr = findField(gc, "mRefractionIntensity");
            fGeomRefrRange = findField(gc, "mRefractionRange");
            if (fGeomBlur == null || fGeomRefr == null || fGeomRefrRange == null) {
                Log.w(TAG, "BlurGeometry fields missing; island geometry hook skipped");
                return;
            }
            xposed.hook(resolve).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                if (!Boolean.TRUE.equals(IN_ISLAND_MATERIAL.get()) && !isIslandProcess()) {
                    return r;
                }
                GlassConfig c = config;
                if (!c.getEnabled()) return r;
                Object g = chain.getArg(0);
                int style = (Integer) chain.getArg(1);
                if (g == null || style < OriginOsGlassMath.ISLAND_STYLE_LIGHT_STRONG
                        || style > OriginOsGlassMath.ISLAND_STYLE_DARK_MEDIUM) {
                    return r;
                }
                try {
                    boolean smoked = Boolean.TRUE.equals(ISLAND_SMOKED_CTX.get())
                            || style == OriginOsGlassMath.ISLAND_STYLE_DARK_STRONG
                            || style == OriginOsGlassMath.ISLAND_STYLE_DARK_MEDIUM;
                    float blur = OriginOsGlassMath.resolveIslandBlurRadius(
                            c.getOriginIslandBlur(), style, smoked);
                    fGeomBlur.setFloat(g, blur);
                    float ri = c.getOriginIslandRefraction();
                    if (ri >= 0f) fGeomRefr.setFloat(g, ri);
                    float rr = c.getOriginIslandRefractionRange();
                    if (rr >= 0f) fGeomRefrRange.setFloat(g, rr);
                } catch (Throwable t) {
                    Log.w(TAG, "island geometry override failed: " + t);
                }
                return r;
            });
            Log.i(TAG, "OriginOS 7 Atom Island BlurGeometry hook installed");
        } catch (Throwable t) {
            Log.w(TAG, "island geometry hook failed", t);
        }
    }

    private void ensureConfigHook(Class<?> cls) {
        if (!configHooked.compareAndSet(false, true)) return;
        try {
            Class<?> c = cls;
            while (c != null && !CONTAINER_CLASS.equals(c.getName())) c = c.getSuperclass();
            if (c == null) {
                configHooked.set(false);
                return;
            }
            Method onCfg = c.getDeclaredMethod("onConfigurationChanged", Configuration.class);
            XposedBridge.framework().hook(onCfg).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object res = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof View v && config.getEnabled()) {
                    MAIN.post(() -> reapplyAllAttached(false));
                }
                return res;
            });
            Log.i(TAG, "DynamicCapsuleContainer.onConfigurationChanged hooked");
        } catch (Throwable t) {
            Log.w(TAG, "onConfigurationChanged hook failed: " + t);
        }
    }

    private void installAnimatorHooks(Class<?> cac, ClassLoader cl) {
        try {
            XposedInterface xposed = XposedBridge.framework();
            fBlurVisible = findField(cac, "mBlurVisible");
            fPaint = findField(cac, "mPaint");
            fMainCapsule = findField(cac, "mMainCapsule");
            fContainer = findField(cac, "mContainer");
            fSmallLight = findField(cac, "smallEffectLightView");
            fBigLight = findField(cac, "bigEffectLightView");
            fStroke = findField(cac, "mStrokePaint");
            mSysNeedBlur = findMethod(cac, "isSystemNeedEnableBlur");
            if (fBlurVisible == null || fPaint == null || fMainCapsule == null) {
                Log.w(TAG, "ContainerAnimatorCommon fields missing; island glass disabled");
                return;
            }

            for (Constructor<?> ctor : cac.getDeclaredConstructors()) {
                xposed.hook(ctor).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    Object anim = chain.getThisObject();
                    animators.add(anim);
                    wrapPaint(anim);
                    return r;
                });
            }

            Method uba = cac.getDeclaredMethod("updateBlurAppearance", boolean.class);
            uba.setAccessible(true);
            mUpdateBlur = uba;
            xposed.hook(uba).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object anim = chain.getThisObject();
                animators.add(anim);
                Object want = chain.getArg(0);
                if (config.getEnabled() && Boolean.FALSE.equals(want) && shouldForceBlur(anim)) {
                    return chain.proceed(new Object[]{Boolean.TRUE});
                }
                return chain.proceed();
            });

            Method drawBounds = cac.getDeclaredMethod("drawBounds", android.graphics.Canvas.class);
            xposed.hook(drawBounds).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object anim = chain.getThisObject();
                animators.add(anim);
                wrapPaint(anim);
                GlassConfig c = config;
                if (!c.getEnabled()) {
                    setPaintTransparent(anim, false);
                    return chain.proceed();
                }
                updateDotState(anim);
                boolean blurVisible = fBlurVisible.getBoolean(anim);
                setPaintTransparent(anim, blurVisible && !isDot);
                updateStrokeColor(anim, blurVisible);
                syncRegion(anim, blurVisible);
                Object res = chain.proceed();
                fixOpaqueBackgrounds(anim, blurVisible);
                fixEffectLights(anim, blurVisible);
                fixLumaKey(anim, blurVisible);
                reviveStuckBlur(anim, blurVisible);
                updateBackdropAdaptation(anim, blurVisible, c);
                return res;
            });

            Log.i(TAG, "OriginOS 7 Atom Island animator hooks installed (" + cl + ")");
        } catch (Throwable t) {
            Log.w(TAG, "Atom Island animator hook failed", t);
        }
    }

    private void onConfigChanged() {
        GlassConfig c = config;
        appliedState.clear();
        List<Object> list;
        synchronized (animators) {
            list = new ArrayList<>(animators);
        }
        if (!c.getEnabled()) {
            stopSampler();
            for (Object anim : list) {
                if (anim == null) continue;
                try {
                    View container = fContainer == null ? null : (View) fContainer.get(anim);
                    setPaintTransparent(anim, false);
                    restoreOpaqueBackgrounds();
                    restoreEffectLights();
                    restoreLumaKey();
                    if (container != null) {
                        if (mClearMaterial != null) {
                            try { mClearMaterial.invoke(container); } catch (Throwable ignored) {}
                        }
                        container.invalidate();
                    }
                    if (fStroke != null) {
                        Object p = fStroke.get(anim);
                        if (p instanceof Paint paint) {
                            paint.setColor(OriginOsGlassMath.ISLAND_STROKE_NATIVE);
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "onConfigChanged disable failed", t);
                }
            }
            return;
        }
        reapplyAllAttached(true);
    }

    private void scheduleReapply() {
        if (!reapplyPending.compareAndSet(false, true)) return;
        MAIN.post(() -> {
            reapplyPending.set(false);
            reapplyAllAttached(false);
        });
    }

    private void reapplyAllAttached(boolean force) {
        GlassConfig c = config;
        if (!c.getEnabled()) return;
        List<Object> list;
        synchronized (animators) {
            list = new ArrayList<>(animators);
        }
        for (Object anim : list) {
            if (anim == null) continue;
            try {
                View container = fContainer == null ? null : (View) fContainer.get(anim);
                if (container == null || !container.isAttachedToWindow()) continue;
                boolean blurVisible = fBlurVisible != null && fBlurVisible.getBoolean(anim);
                boolean night = isNightMode(container.getResources().getConfiguration());
                if (!OriginOsGlassMath.needsBackdropSampling(
                        c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert())) {
                    if (samplerHost == container) stopSampler();
                }
                if (blurVisible && !isDot) {
                    boolean brightOrFallback = lightBg || samplerFallbackDark;
                    int wantStyle = OriginOsGlassMath.resolveIslandStyle(
                            c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), brightOrFallback);
                    boolean wantSmoked = OriginOsGlassMath.isSmokedDarkIsland(
                            c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), brightOrFallback);
                    int wantKey = stateKey(wantStyle, wantSmoked);
                    if (force || !Integer.valueOf(wantKey).equals(appliedState.get(container))) {
                        invokeSetMaterialForce(container, wantStyle);
                        lastRadius = -1f;
                        syncRegion(anim, true);
                    }
                    updateStrokeColor(anim, true);
                    container.postInvalidateOnAnimation();
                } else if (force && mUpdateBlur != null && !blurVisible && shouldForceBlur(anim)) {
                    try { mUpdateBlur.invoke(anim, Boolean.TRUE); } catch (Throwable ignored) {}
                    container.postInvalidateOnAnimation();
                }
            } catch (Throwable t) {
                Log.w(TAG, "reapplyAllAttached failed", t);
            }
        }
    }

    private void invokeSetMaterialForce(View container, int style) {
        try {
            if (mSetMaterialForce2 == null) {
                mSetMaterialForce2 = View.class.getMethod("setMaterialForce", int.class, int.class);
            }
            mSetMaterialForce2.invoke(container, style, CONTENT_TYPE);
        } catch (Throwable t) {
            Log.w(TAG, "setMaterialForce(" + style + ") invoke failed: " + t);
        }
    }

    private void wrapPaint(Object anim) {
        try {
            Object p = fPaint.get(anim);
            if (p instanceof OriginOsIslandGlassPaint || !(p instanceof Paint paint)) return;
            fPaint.set(anim, new OriginOsIslandGlassPaint(paint));
        } catch (Throwable ignored) {}
    }

    private void setPaintTransparent(Object anim, boolean transparent) {
        try {
            Object p = fPaint.get(anim);
            if (p instanceof OriginOsIslandGlassPaint gp) {
                gp.setTransparent(transparent);
            }
        } catch (Throwable ignored) {}
    }

    private void updateStrokeColor(Object anim, boolean blurVisible) {
        try {
            if (fStroke == null) return;
            Object p = fStroke.get(anim);
            if (!(p instanceof Paint paint)) return;
            View container = fContainer == null ? null : (View) fContainer.get(anim);
            boolean night = container != null && isNightMode(container.getResources().getConfiguration());
            int want = OriginOsGlassMath.resolveIslandStrokeColor(
                    blurVisible, isDot, night, lightBg || samplerFallbackDark);
            if (paint.getColor() != want) paint.setColor(want);
        } catch (Throwable ignored) {}
    }

    private void updateDotState(Object anim) {
        try {
            RectF r = readDisplayRect(anim);
            isDot = r != null && OriginOsGlassMath.isCameraDot(r.width(), r.height());
        } catch (Throwable ignored) {}
    }

    private boolean shouldForceBlur(Object anim) {
        try {
            if (mSysNeedBlur != null && !Boolean.TRUE.equals(mSysNeedBlur.invoke(anim))) return false;
            Object cap = fMainCapsule.get(anim);
            if (cap == null) return false;
            if (mIsAppTransition == null) {
                mIsAppTransition = cap.getClass().getMethod("isAppTransitionRunning");
            }
            if (Boolean.TRUE.equals(mIsAppTransition.invoke(cap))) return false;
            RectF r = readDisplayRect(anim);
            if (r == null || r.width() < 2f || r.height() < 2f) return false;
            return !OriginOsGlassMath.isCameraDot(r.width(), r.height());
        } catch (Throwable t) {
            return false;
        }
    }

    private RectF readDisplayRect(Object anim) throws Exception {
        Object cap = fMainCapsule.get(anim);
        if (cap == null) return null;
        if (mGetDisplayRect == null) {
            mGetDisplayRect = cap.getClass().getMethod("getDisplayRect");
        }
        return (RectF) mGetDisplayRect.invoke(cap);
    }

    private void syncRegion(Object anim, boolean blurVisible) {
        try {
            if (!blurVisible) {
                lastRadius = -1f;
                return;
            }
            Object cap = fMainCapsule.get(anim);
            Object c = fContainer == null ? null : fContainer.get(anim);
            if (cap == null || c == null) return;
            if (mGetDisplayRadius == null) {
                mGetDisplayRadius = cap.getClass().getMethod("getDisplayRadius");
            }
            if (mSetRegion == null) {
                mSetRegion = c.getClass().getMethod("setMaterialRegion", RectF.class, float.class);
            }
            RectF r = readDisplayRect(anim);
            float rad = (Float) mGetDisplayRadius.invoke(cap);
            if (r == null || r.width() < 2f || r.height() < 2f) return;
            if (r.equals(lastRegion) && Float.compare(rad, lastRadius) == 0) return;
            lastRegion.set(r);
            lastRadius = rad;
            mSetRegion.invoke(c, new RectF(r), rad);
        } catch (Throwable ignored) {}
    }

    private void tuneEdgeAndOptics(View v, GlassConfig c, int style, boolean smoked) {
        try {
            float blur = OriginOsGlassMath.resolveIslandBlurRadius(c.getOriginIslandBlur(), style, smoked);
            if (mBlurRadius == null) {
                mBlurRadius = View.class.getMethod("setMaterialBlurRadius", float.class);
            }
            mBlurRadius.invoke(v, blur);

            float ri = c.getOriginIslandRefraction();
            float rr = c.getOriginIslandRefractionRange();
            if (ri >= 0f || rr >= 0f) {
                if (mGlassCustom == null) {
                    mGlassCustom = View.class.getMethod("setGlassEffectCustomized", float.class, float.class);
                }
                mGlassCustom.invoke(v, ri >= 0f ? ri : 120f, rr >= 0f ? rr : 32f);
            }

            float light = c.getOriginIslandLight();
            if (light >= 0f) {
                if (mInnerLight == null) {
                    mInnerLight = View.class.getMethod(
                            "setGlassEffectInnerStrokeLight",
                            int.class, float.class, float.class, float.class, float.class, int.class, float.class);
                }
                mInnerLight.invoke(v, -1, light, 0f, -1f, -1f, 2, 0.8f);
            }
        } catch (Throwable t) {
            Log.w(TAG, "tuneEdgeAndOptics failed: " + t);
        }
    }

    private void applyFolderRecipe(View v, GlassConfig c, boolean darkRecipe) {
        IN_RECIPE.set(Boolean.TRUE);
        try {
            float ri = c.getOriginIslandRefraction() >= 0f ? c.getOriginIslandRefraction() : 140f;
            float rr = c.getOriginIslandRefractionRange() >= 0f ? c.getOriginIslandRefractionRange() : 60f;
            tryInvoke(v, "setGlassEffectCustomized", new Class<?>[]{float.class, float.class}, ri, rr);
            tryInvoke(v, "setGlassEffectInnerStrokeLight",
                    new Class<?>[]{int.class, float.class, float.class, float.class, float.class, int.class, float.class},
                    -1, 0.45f, 0f, 1f, 1f, 4, 0.4f);
            float blur = OriginOsGlassMath.resolveIslandBlurRadius(
                    c.getOriginIslandBlur(), OriginOsGlassMath.ISLAND_STYLE_FOLDER, darkRecipe);
            if (mCustom13 == null) {
                for (Method m : View.class.getMethods()) {
                    if ("setMaterialCustomized".equals(m.getName()) && m.getParameterCount() == 13) {
                        mCustom13 = m;
                        break;
                    }
                }
            }
            if (mCustom13 != null) {
                if (darkRecipe) {
                    mCustom13.invoke(v, blur, 40f, 0x000000, 0.35f, 2, 0xBFBFBF, 0.08f, 0, 0xFFFFFF, 0f, 0, 1f, 0);
                } else {
                    mCustom13.invoke(v, blur, 20f, 0xE6E6E6, 0.10f, 0, 0x262626, 0.10f, 7, 0xFFFFFF, 0f, 0, 1f, 0);
                }
            }
            if (mTimelineEnable == null) {
                mTimelineEnable = View.class.getMethod("setGlassEffectTimelineEnable", boolean.class);
            }
            if (mTimelineLight == null) {
                mTimelineLight = View.class.getMethod("setGlassEffectTimelineLight",
                        int.class, float.class, float.class, float.class);
            }
            mTimelineEnable.invoke(v, Boolean.TRUE);
            mTimelineLight.invoke(v, 0x19b3c6ff, 0f, -5.955f, 11.91f);
        } catch (Throwable t) {
            Log.w(TAG, "applyFolderRecipe failed: " + t);
        } finally {
            IN_RECIPE.set(Boolean.FALSE);
        }
    }

    private void applyFps(View v, GlassConfig c) {
        int fps = c.getOriginIslandFps();
        if (fps <= 0) {
            Display d = v.getDisplay();
            fps = d == null ? 120 : Math.round(d.getMode().getRefreshRate());
        }
        fps = Math.max(30, Math.min(144, fps));
        tryInvoke(v, "setMaterialFPS", new Class<?>[]{int.class}, fps);
    }

    private void fixOpaqueBackgrounds(Object anim, boolean blurVisible) {
        try {
            if (!blurVisible) {
                restoreOpaqueBackgrounds();
                return;
            }
            if (fContainer == null) return;
            Object c = fContainer.get(anim);
            if (!(c instanceof View v)) return;
            long now = SystemClock.uptimeMillis();
            if (now - lastBgScan < 250) return;
            lastBgScan = now;
            scanBg(v, 0);
        } catch (Throwable ignored) {}
    }

    private void restoreOpaqueBackgrounds() {
        if (hiddenBg.isEmpty()) return;
        for (Map.Entry<View, Drawable> e : hiddenBg.entrySet()) {
            if (e.getKey() != null) e.getKey().setBackground(e.getValue());
        }
        hiddenBg.clear();
    }

    private void scanBg(View v, int depth) {
        if (depth > 14) return;
        if (v.getId() != View.NO_ID && !hiddenBg.containsKey(v)) {
            Drawable bg = v.getBackground();
            if (bg instanceof ColorDrawable cd && Color.alpha(cd.getColor()) > 0
                    && "background_show".equals(idName(v))) {
                hiddenBg.put(v, bg);
                v.setBackground(null);
            }
        }
        if (v instanceof ViewGroup vg && v.getVisibility() != View.GONE) {
            for (int i = 0; i < vg.getChildCount(); i++) scanBg(vg.getChildAt(i), depth + 1);
        }
    }

    private void fixEffectLights(Object anim, boolean blurVisible) {
        try {
            for (Field f : new Field[]{fSmallLight, fBigLight}) {
                if (f == null) continue;
                Object o = f.get(anim);
                if (!(o instanceof View v)) continue;
                if (blurVisible) {
                    if (!hiddenLight.containsKey(v)) hiddenLight.put(v, v.getAlpha());
                    if (v.getAlpha() != 0f) v.setAlpha(0f);
                } else {
                    Float prev = hiddenLight.remove(v);
                    if (prev != null) v.setAlpha(prev);
                }
            }
        } catch (Throwable ignored) {}
    }

    private void restoreEffectLights() {
        for (Map.Entry<View, Float> e : hiddenLight.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) e.getKey().setAlpha(e.getValue());
        }
        hiddenLight.clear();
    }

    private RenderEffect unblack() {
        if (unblackFx == null) {
            unblackFx = RenderEffect.createRuntimeShaderEffect(new RuntimeShader(UNBLACK_AGSL), "content");
        }
        return unblackFx;
    }

    private RenderEffect composedUnblack(View v) {
        RenderEffect t = theirFx.get(v);
        return t == null ? unblack() : RenderEffect.createChainEffect(unblack(), t);
    }

    private void fixLumaKey(Object anim, boolean blurVisible) {
        try {
            Object c = fContainer == null ? null : fContainer.get(anim);
            long now = SystemClock.uptimeMillis();
            if (c instanceof View v && now - lastPagScan > 250) {
                lastPagScan = now;
                findPag(v, 0);
            }
            for (View v : new ArrayList<>(pagViews.keySet())) {
                if (v != null) setKey(v, blurVisible);
            }
        } catch (Throwable ignored) {}
    }

    private void restoreLumaKey() {
        for (View v : new ArrayList<>(keyed.keySet())) {
            if (v != null) setKey(v, false);
        }
    }

    private void findPag(View v, int depth) {
        if (depth > 14) return;
        if (v instanceof TextureView && v.getClass().getName().endsWith("PAGView")) {
            pagViews.put(v, Boolean.TRUE);
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) findPag(vg.getChildAt(i), depth + 1);
        }
    }

    private void setKey(View v, boolean on) {
        boolean has = keyed.containsKey(v);
        if (on == has) return;
        selfFx = true;
        try {
            if (on) {
                keyed.put(v, 0);
                v.setRenderEffect(composedUnblack(v));
            } else {
                keyed.remove(v);
                v.setRenderEffect(theirFx.get(v));
            }
        } catch (Throwable t) {
            keyed.remove(v);
        } finally {
            selfFx = false;
        }
        v.invalidate();
    }

    private void reviveStuckBlur(Object anim, boolean blurVisible) {
        try {
            if (blurVisible || mUpdateBlur == null || fContainer == null) return;
            if (!shouldForceBlur(anim)) return;
            long now = SystemClock.uptimeMillis();
            if (now - lastRevive < 300) return;
            lastRevive = now;
            Object c = fContainer.get(anim);
            if (!(c instanceof View v)) return;
            v.post(() -> {
                try {
                    if (config.getEnabled() && !fBlurVisible.getBoolean(anim) && shouldForceBlur(anim)) {
                        mUpdateBlur.invoke(anim, Boolean.TRUE);
                        v.invalidate();
                    }
                } catch (Throwable ignored) {}
            });
        } catch (Throwable ignored) {}
    }

    /**
     * Plan A bright-backdrop adaptation:
     * Samples median luminance behind DynamicCapsuleContainer and promotes daytime
     * light glass to smoked dark glass (411) when bright (or when displayId != 0
     * precludes CompositionSamplingListener), keeping native white text/icons crisp
     * without destructive RGB ColorMatrix inversion.
     */
    private void updateBackdropAdaptation(Object anim, boolean blurVisible, GlassConfig c) {
        try {
            View container = fContainer == null ? null : (View) fContainer.get(anim);
            if (container == null) return;
            boolean night = isNightMode(container.getResources().getConfiguration());
            boolean needSample = blurVisible && !isDot
                    && OriginOsGlassMath.needsBackdropSampling(
                            c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert());
            if (!needSample) {
                if (samplerHost != null || lightBg || samplerFallbackDark) {
                    stopSampler();
                }
                if (blurVisible && !isDot && isStyleDrifted(container, c, night)) {
                    scheduleReapply();
                }
                return;
            }
            RectF r = readDisplayRect(anim);
            if (r == null || r.isEmpty()) {
                stopSampler();
                return;
            }
            ensureSampler(container, r);
            if (isStyleDrifted(container, c, night)) {
                scheduleReapply();
            }
        } catch (Throwable t) {
            Log.w(TAG, "updateBackdropAdaptation failed: " + t);
        }
    }

    private boolean isStyleDrifted(View container, GlassConfig c, boolean night) {
        boolean brightOrFallback = lightBg || samplerFallbackDark;
        int wantStyle = OriginOsGlassMath.resolveIslandStyle(
                c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), brightOrFallback);
        boolean wantSmoked = OriginOsGlassMath.isSmokedDarkIsland(
                c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), brightOrFallback);
        return !Integer.valueOf(stateKey(wantStyle, wantSmoked)).equals(appliedState.get(container));
    }

    private void ensureSampler(View container, RectF r) {
        Display display = container.getDisplay();
        if (display == null) return;
        int displayId = display.getDisplayId();
        // CompositionSamplingListener.register enforces Preconditions.checkArgument(displayId == 0).
        // Guard non-primary displays cleanly and fall back to smoked dark glass 411 without
        // permanently disabling sampling when the foldable returns to display 0.
        if (displayId != 0) {
            unregisterSamplerOnly();
            lightBg = false;
            if (!samplerFallbackDark) {
                samplerFallbackDark = true;
                scheduleReapply();
            }
            return;
        }

        int[] loc = new int[2];
        container.getLocationOnScreen(loc);
        Rect want = new Rect(
                loc[0] + Math.round(r.left), loc[1] + Math.round(r.top),
                loc[0] + Math.round(r.right), loc[1] + Math.round(r.bottom));
        if (sampler != null && samplerHost == container
                && Math.abs(want.left - sampleRect.left) <= 8
                && Math.abs(want.right - sampleRect.right) <= 8
                && Math.abs(want.top - sampleRect.top) <= 8
                && Math.abs(want.bottom - sampleRect.bottom) <= 8) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (samplerHost != null && now - lastSampleReg < 200) return;
        if (now < samplerRetryAt) return;

        try {
            Object root = container.getRootSurfaceControl();
            if (root == null) return;
            SurfaceControl sc = (SurfaceControl) root.getClass().getMethod("getSurfaceControl").invoke(root);
            if (sc == null || !sc.isValid()) return;
            if (sampler == null) {
                sampler = new CompositionSamplingListener(container.getContext().getMainExecutor()) {
                    @Override
                    public void onSampleCollected(float luma) {
                        boolean next = OriginOsGlassMath.nextBrightBackdropState(lightBg, luma);
                        if (next == lightBg) return;
                        lightBg = next;
                        reapplyAllAttached(false);
                    }
                };
            } else if (samplerHost != null) {
                CompositionSamplingListener.unregister(sampler);
            }
            CompositionSamplingListener.register(sampler, displayId, sc, want);
            sampleRect.set(want);
            samplerHost = container;
            lastSampleReg = now;
            samplerFailCount = 0;
            samplerRetryAt = 0L;
            if (samplerFallbackDark) {
                samplerFallbackDark = false;
                scheduleReapply();
            }
        } catch (Throwable t) {
            samplerFailCount = Math.min(samplerFailCount + 1, 5);
            long backoff = OriginOsGlassMath.samplerBackoffMs(samplerFailCount);
            samplerRetryAt = now + backoff;
            unregisterSamplerOnly();
            boolean changed = !samplerFallbackDark;
            samplerFallbackDark = true;
            Log.w(TAG, "backdrop sampler register failed (attempt " + samplerFailCount
                    + ", retry in " + backoff + "ms, fallback=411): " + t);
            if (changed) scheduleReapply();
        }
    }

    private void unregisterSamplerOnly() {
        if (sampler != null && samplerHost != null) {
            try {
                CompositionSamplingListener.unregister(sampler);
            } catch (Throwable ignored) {}
        }
        samplerHost = null;
        sampleRect.setEmpty();
    }

    private void stopSampler() {
        unregisterSamplerOnly();
        lightBg = false;
        samplerFallbackDark = false;
        samplerFailCount = 0;
        samplerRetryAt = 0L;
    }

    private String idName(View v) {
        int id = v.getId();
        if (id == View.NO_ID) return "";
        String cached = idNames.get(id);
        if (cached != null) return cached;
        String resolved;
        try {
            resolved = v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            resolved = "";
        }
        idNames.put(id, resolved);
        return resolved;
    }

    private static int stateKey(int style, boolean smoked) {
        return (style << 1) | (smoked ? 1 : 0);
    }

    private static boolean isNightMode(Configuration cfg) {
        return (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private static boolean isIslandProcess() {
        String proc = Application.getProcessName();
        return proc != null && proc.endsWith(":island");
    }

    private static boolean isContainerClass(Class<?> cls) {
        for (Class<?> c = cls; c != null && c != View.class; c = c.getSuperclass()) {
            if (CONTAINER_CLASS.equals(c.getName())) return true;
        }
        return false;
    }

    private static void tryInvoke(View v, String name, Class<?>[] types, Object... args) {
        try {
            View.class.getMethod(name, types).invoke(v, args);
        } catch (Throwable ignored) {}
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

    private static Method findMethod(Class<?> cls, String name, Class<?>... types) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }
}
