/*
 * Adapted from LuZe0y/FucSuperX ModuleEntry.java (GPL-3.0).
 * Upstream: https://github.com/LuZe0y/FucSuperX
 */
package io.github.offlineglass.hook.adapters.originos;

import android.app.Application;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Point;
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

import java.lang.ref.WeakReference;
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
 * - Optional bright-backdrop preset switching and independent native dark shading.
 *   Two capsule content bands drive the decision while native foreground art is retained.
 * - DynamicCapsuleContainer.onConfigurationChanged live dark/light sync.
 * - Non-destructive live ON/OFF without killing SystemUIPlugin.
 */
final class OriginOsIslandGlassHook {
    private static final String TAG = "LiquidTabOriginIsland";
    private static final String CONTAINER_CLASS = "com.vivo.island.view.DynamicCapsuleContainer";
    private static final String ANIMATOR_CLASS = "com.vivo.island.animation.ContainerAnimatorCommon";
    private static final int CONTENT_TYPE = 2;
    private static final int STATE_SHADE = 1;
    private static final long REAPPLY_COALESCE_MS = 48L;
    private static final long SAMPLE_REGISTER_INTERVAL_MS = 200L;
    private static final int SAMPLE_MOVE_TOLERANCE_PX = 8;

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

    private volatile boolean shadeInstalled;
    private final OriginOsIslandTextShadow textShadow = new OriginOsIslandTextShadow();
    private final Map<View, CapsuleBackdrop> backdrops = Collections.synchronizedMap(new WeakHashMap<>());
    private final View.OnAttachStateChangeListener backdropAttachListener = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View v) {}
        @Override public void onViewDetachedFromWindow(View v) { forgetBackdrop(v); }
    };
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

    private Class<?> rootSurfaceType;
    private Method mRootSurface, mLayerId;
    private Field fNativeSurface;
    private boolean layerIdentityResolved;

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
        try {
            shadeInstalled = OriginOsGlassShade.install(xposed, this::additionalBlackOpacity, TAG);
        } catch (Throwable t) {
            Log.w(TAG, "Native island shade unavailable", t);
        }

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
                    boolean brightOrUnknown = isBrightOrUnknown(v);
                    int style = OriginOsGlassMath.resolveIslandStyle(
                            c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), brightOrUnknown);
                    boolean smoked = OriginOsGlassMath.isSmokedDarkIsland(
                            c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), brightOrUnknown);
                    boolean shade = wantsShade(v, c);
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
                    applyFps(v, c);
                    if (style == OriginOsGlassMath.ISLAND_STYLE_FOLDER) {
                        applyFolderRecipe(v, c, smoked);
                    } else {
                        tuneEdgeAndOptics(v, c, style, smoked);
                    }
                    appliedState.put(v, stateKey(style, smoked, shade));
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
                    int style = OriginOsGlassMath.resolveIslandStyle(
                            c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), isBrightOrUnknown(v));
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
                    CapsuleBackdrop backdrop = backdrops.get(v);
                    if (backdrop != null) stopSampling(backdrop);
                    scheduleReapply();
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
                boolean requested = Boolean.TRUE.equals(chain.getArg(0));
                boolean force = config.getEnabled() && !requested && shouldForceBlur(anim);
                if (config.getEnabled() && fContainer != null && fContainer.get(anim) instanceof View v) {
                    // Establish ownership before native material is first submitted, when geometry is known.
                    if ((requested || force) && isCapsule(readDisplayRectQuietly(anim))) {
                        trackBackdrop(v);
                    } else {
                        forgetBackdrop(v);
                    }
                }
                return force ? chain.proceed(new Object[]{Boolean.TRUE}) : chain.proceed();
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
                View v = fContainer == null ? null : (View) fContainer.get(anim);
                RectF bounds = readDisplayRectQuietly(anim);
                boolean blurVisible = fBlurVisible.getBoolean(anim);
                boolean glass = blurVisible && isCapsule(bounds);
                if (v != null) {
                    updateBackdrop(v, c, glass ? bounds : null);
                    if (glass && !Integer.valueOf(desiredState(v, c)).equals(appliedState.get(v))) {
                        scheduleReapply();
                    }
                }
                setPaintTransparent(anim, glass);
                updateStrokeColor(anim, v, glass);
                syncRegion(anim, blurVisible);
                if (v != null) textShadow.update(v, glass && protectsForeground(v, c));
                Object res = chain.proceed();
                if (glass && v != null && fPaint.get(anim) instanceof OriginOsIslandGlassPaint paint) {
                    float half = Math.min(bounds.width(), bounds.height()) * .5f;
                    float radius = Float.isFinite(lastRadius) && lastRadius >= 0f ? Math.min(lastRadius, half) : half;
                    paint.drawGlassEdge((Canvas) chain.getArg(0), bounds, radius,
                            v.getResources().getDisplayMetrics().density, c.getOriginIslandLight());
                }
                fixOpaqueBackgrounds(anim, glass);
                fixEffectLights(anim, glass);
                fixLumaKey(anim, glass);
                reviveStuckBlur(anim, blurVisible);
                return res;
            });

            Log.i(TAG, "OriginOS 7 Atom Island animator hooks installed (" + cl + ")");
        } catch (Throwable t) {
            Log.w(TAG, "Atom Island animator hook failed", t);
        }
    }

    private void onConfigChanged() {
        GlassConfig c = config;
        List<Object> list;
        synchronized (animators) {
            list = new ArrayList<>(animators);
        }
        if (!c.getEnabled()) {
            List<View> managed;
            synchronized (backdrops) {
                managed = new ArrayList<>(backdrops.keySet());
            }
            for (View v : managed) {
                if (v != null) forgetBackdrop(v);
            }
            appliedState.clear();
            textShadow.restoreAll();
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
        MAIN.postDelayed(() -> {
            reapplyPending.set(false);
            reapplyAllAttached(false);
        }, REAPPLY_COALESCE_MS);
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
                RectF bounds = readDisplayRectQuietly(anim);
                boolean glass = blurVisible && isCapsule(bounds);
                updateBackdrop(container, c, glass ? bounds : null);
                if (glass) {
                    int want = desiredState(container, c);
                    Integer previous = appliedState.get(container);
                    boolean shadeOnly = previous != null && (previous ^ want) == STATE_SHADE;
                    boolean changed = false;
                    if (!force && shadeOnly && OriginOsGlassShade.refresh(container)) {
                        appliedState.put(container, want);
                        changed = true;
                    } else if (force || previous == null || previous != want) {
                        changed = invokeSetMaterialForce(container, want >> 2);
                        if (changed) {
                            lastRadius = -1f;
                            syncRegion(anim, true);
                        }
                        // A live preference update also reapplies the optics sliders. Replay the
                        // shade even if the framework's same-style setter short-circuited.
                        if (force && shadeOnly && OriginOsGlassShade.refresh(container)) {
                            appliedState.put(container, want);
                            changed = true;
                        }
                    }
                    boolean strokeChanged = updateStrokeColor(anim, container, true);
                    if (changed || strokeChanged) container.postInvalidateOnAnimation();
                } else if (force && mUpdateBlur != null && !blurVisible && shouldForceBlur(anim)) {
                    try { mUpdateBlur.invoke(anim, Boolean.TRUE); } catch (Throwable ignored) {}
                    container.postInvalidateOnAnimation();
                }
            } catch (Throwable t) {
                Log.w(TAG, "reapplyAllAttached failed", t);
            }
        }
    }

    private boolean invokeSetMaterialForce(View container, int style) {
        try {
            if (mSetMaterialForce2 == null) {
                mSetMaterialForce2 = View.class.getMethod("setMaterialForce", int.class, int.class);
            }
            mSetMaterialForce2.invoke(container, style, CONTENT_TYPE);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "setMaterialForce(" + style + ") invoke failed: " + t);
            return false;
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

    private boolean updateStrokeColor(Object anim, View container, boolean glass) {
        try {
            if (fStroke == null || !(fStroke.get(anim) instanceof Paint paint)) return false;
            boolean night = container != null && isNightMode(container.getResources().getConfiguration());
            boolean directionalEdge = glass && config.getOriginIslandLight() > 0f
                    && fPaint.get(anim) instanceof OriginOsIslandGlassPaint;
            int want = directionalEdge ? Color.TRANSPARENT
                    : OriginOsGlassMath.resolveIslandStrokeColor(glass, false, night, false);
            if (paint.getColor() == want) return false;
            paint.setColor(want);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private RectF readDisplayRectQuietly(Object anim) {
        try {
            return readDisplayRect(anim);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isCapsule(RectF bounds) {
        return bounds != null && Float.isFinite(bounds.width()) && Float.isFinite(bounds.height())
                && bounds.width() >= 2f && bounds.height() >= 2f
                && !OriginOsGlassMath.isCameraDot(bounds.width(), bounds.height());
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
            float light = Math.min(1f, c.getOriginIslandLight() * (0.45f / 0.2f));
            tryInvoke(v, "setGlassEffectInnerStrokeLight",
                    new Class<?>[]{int.class, float.class, float.class, float.class, float.class, int.class, float.class},
                    -1, light, 0f, 1f, 1f, 4, 0.4f);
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

    private int desiredState(View v, GlassConfig c) {
        boolean night = isNightMode(v.getResources().getConfiguration());
        boolean bright = isBrightOrUnknown(v);
        int style = OriginOsGlassMath.resolveIslandStyle(
                c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), bright);
        boolean smoked = OriginOsGlassMath.isSmokedDarkIsland(
                c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), bright);
        return stateKey(style, smoked, wantsShade(v, c));
    }

    private boolean isBrightOrUnknown(View v) {
        CapsuleBackdrop backdrop = backdrops.get(v);
        return backdrop == null || backdrop.contrast.isBrightOrUnknown() || primaryDisplay(v) == null;
    }

    private boolean protectsForeground(View v, GlassConfig c) {
        return c.getEnabled() && c.getOriginIslandContrastProtection()
                && backdrops.containsKey(v) && v.isAttachedToWindow()
                && v.getWindowVisibility() == View.VISIBLE && isBrightOrUnknown(v);
    }

    private boolean wantsShade(View v, GlassConfig c) {
        if (!shadeInstalled || !protectsForeground(v, c)) return false;
        boolean night = isNightMode(v.getResources().getConfiguration());
        // The dark recipes already supply their own tint, including vendor blend modes.
        return !OriginOsGlassMath.isSmokedDarkIsland(
                c.getOriginIslandStyle(), night, c.getOriginIslandAutoInvert(), true);
    }

    private float additionalBlackOpacity(View v, float baseBlackOpacity) {
        return v != null && wantsShade(v, config)
                ? OriginOsIslandContrast.additionalBlackOpacity(baseBlackOpacity) : 0f;
    }

    private CapsuleBackdrop trackBackdrop(View v) {
        if (!v.isAttachedToWindow() || v.getWindowVisibility() != View.VISIBLE) return null;
        CapsuleBackdrop backdrop = backdrops.get(v);
        if (backdrop == null && isContainerClass(v.getClass())) {
            backdrop = new CapsuleBackdrop();
            backdrops.put(v, backdrop);
            v.addOnAttachStateChangeListener(backdropAttachListener);
        }
        return backdrop;
    }

    private void forgetBackdrop(View v) {
        textShadow.update(v, false);
        CapsuleBackdrop backdrop = backdrops.remove(v);
        if (backdrop == null) return;
        Integer previous = appliedState.remove(v);
        v.removeOnAttachStateChangeListener(backdropAttachListener);
        stopSampling(backdrop);
        if (previous != null && (previous & STATE_SHADE) != 0 && config.getEnabled()) {
            MAIN.post(() -> {
                if (config.getEnabled() && v.isAttachedToWindow() && !backdrops.containsKey(v)) {
                    OriginOsGlassShade.refresh(v);
                }
            });
        }
    }

    private void updateBackdrop(View v, GlassConfig c, RectF bounds) {
        CapsuleBackdrop backdrop = bounds == null ? null : trackBackdrop(v);
        if (backdrop == null) {
            forgetBackdrop(v);
            return;
        }
        boolean night = isNightMode(v.getResources().getConfiguration());
        boolean needsSample = OriginOsIslandContrast.needsSampling(c.getOriginIslandStyle(), night,
                c.getOriginIslandAutoInvert(), c.getOriginIslandContrastProtection());
        Display display = needsSample ? primaryDisplay(v) : null;
        SurfaceControl surface = display == null ? null : samplingSurface(v);
        if (surface == null) {
            stopSampling(backdrop);
            return;
        }

        int[] xy = backdrop.location;
        v.getLocationOnScreen(xy);
        Rect want = backdrop.bounds;
        want.set(xy[0] + Math.round(bounds.left), xy[1] + Math.round(bounds.top),
                xy[0] + Math.round(bounds.right), xy[1] + Math.round(bounds.bottom));
        long now = SystemClock.uptimeMillis();
        long layerId = layerIdentity(surface);
        SamplingSession current = backdrop.session;
        if (current != null && current.matchesLayer(surface, layerId) && closeEnough(current.bounds, want)) {
            backdrop.contrast.expire(now);
            return;
        }
        stopSampling(backdrop);
        if (now < backdrop.nextRegisterAt) {
            if (backdrop.invalidateAt != backdrop.nextRegisterAt) {
                backdrop.invalidateAt = backdrop.nextRegisterAt;
                v.postInvalidateDelayed(backdrop.nextRegisterAt - now);
            }
            return;
        }

        Rect clipped = new Rect(want);
        Point size = new Point();
        display.getRealSize(size);
        if (!clipped.intersect(0, 0, size.x, size.y) || clipped.width() < 8 || clipped.height() < 4) return;
        backdrop.nextRegisterAt = now + SAMPLE_REGISTER_INTERVAL_MS;
        try {
            SamplingSession next = new SamplingSession(v, backdrop, surface, layerId, want);
            backdrop.session = next;
            next.register(clipped, display.getDisplayId());
            next.scheduleCheck(now);
            backdrop.failures = 0;
        } catch (Throwable t) {
            stopSampling(backdrop);
            long retryDelay = OriginOsGlassMath.samplerBackoffMs(++backdrop.failures);
            backdrop.nextRegisterAt = now + retryDelay;
            Log.w(TAG, "Island backdrop registration failed; retry on next draw after " + retryDelay + "ms", t);
        }
    }

    private static Display primaryDisplay(View v) {
        Display display = v.getDisplay();
        // CompositionSamplingListener accepts only the default display.
        return display != null && display.getDisplayId() == Display.DEFAULT_DISPLAY
                && display.isValid() && display.getState() != Display.STATE_OFF ? display : null;
    }

    private SurfaceControl samplingSurface(View v) {
        try {
            Object root = v.getRootSurfaceControl();
            if (root == null) return null;
            if (root.getClass() != rootSurfaceType) {
                rootSurfaceType = root.getClass();
                mRootSurface = null;
                mRootSurface = rootSurfaceType.getMethod("getSurfaceControl");
            }
            Object control = mRootSurface == null ? null : mRootSurface.invoke(root);
            return control instanceof SurfaceControl surface && surface.isValid() ? surface : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private long layerIdentity(SurfaceControl surface) {
        // ViewRoot may replace the underlying layer inside the same SurfaceControl object.
        try {
            if (!layerIdentityResolved) {
                layerIdentityResolved = true;
                mLayerId = findMethod(SurfaceControl.class, "getLayerId");
                if (mLayerId == null) fNativeSurface = findField(SurfaceControl.class, "mNativeObject");
            }
            if (mLayerId != null) return ((Number) mLayerId.invoke(surface)).longValue();
            if (fNativeSurface != null) return fNativeSurface.getLong(surface);
        } catch (Throwable ignored) {}
        return 0L;
    }

    private static boolean closeEnough(Rect registered, Rect target) {
        return Math.abs(registered.left - target.left) <= SAMPLE_MOVE_TOLERANCE_PX
                && Math.abs(registered.top - target.top) <= SAMPLE_MOVE_TOLERANCE_PX
                && Math.abs(registered.right - target.right) <= SAMPLE_MOVE_TOLERANCE_PX
                && Math.abs(registered.bottom - target.bottom) <= SAMPLE_MOVE_TOLERANCE_PX;
    }

    private void stopSampling(CapsuleBackdrop backdrop) {
        SamplingSession session = backdrop.session;
        if (session == null && backdrop.contrast.isBrightOrUnknown()) return;
        backdrop.session = null;
        backdrop.contrast.reset();
        if (session != null) session.close();
    }

    private static final class CapsuleBackdrop {
        final OriginOsIslandContrast contrast = new OriginOsIslandContrast();
        final Rect bounds = new Rect();
        final int[] location = new int[2];
        SamplingSession session;
        long nextRegisterAt, invalidateAt;
        int failures;
    }

    private final class SamplingSession implements Runnable {
        final WeakReference<View> host;
        final CapsuleBackdrop backdrop;
        final SurfaceControl surface;
        final long layerId;
        final Rect bounds;
        final int generation;
        final CompositionSamplingListener[] listeners = new CompositionSamplingListener[OriginOsIslandContrast.REGION_COUNT];
        long checkAt;

        SamplingSession(View v, CapsuleBackdrop backdrop, SurfaceControl surface, long layerId, Rect bounds) {
            this.host = new WeakReference<>(v);
            this.backdrop = backdrop;
            this.surface = surface;
            this.layerId = layerId;
            this.bounds = new Rect(bounds);
            this.generation = backdrop.contrast.begin();
        }

        void register(Rect area, int displayId) {
            // Match the usual left/right text and icon positions. Overlap in the middle
            // and stay inside the vertical content band to avoid sampling the capsule rim.
            int insetX = area.width() / 10;
            int insetY = area.height() / 4;
            int overlap = area.width() / 12;
            for (int i = 0; i < listeners.length; i++) {
                int index = i;
                Rect band = new Rect(i == 0 ? area.left + insetX : area.centerX() - overlap,
                        area.top + insetY, i == 0 ? area.centerX() + overlap : area.right - insetX,
                        area.bottom - insetY);
                CompositionSamplingListener listener = new CompositionSamplingListener(MAIN::post) {
                    @Override public void onSampleCollected(float luma) { record(index, luma); }
                };
                listeners[i] = listener;
                CompositionSamplingListener.register(listener, displayId, surface, band);
            }
        }

        boolean matchesLayer(SurfaceControl candidate, long id) {
            return candidate != null && layerId == id && (surface == candidate || id > 0L);
        }

        private boolean validateContext() {
            if (backdrop.session != this) return false;
            View v = host.get();
            if (v != null && config.getEnabled() && v.isAttachedToWindow()
                    && v.getWindowVisibility() == View.VISIBLE && primaryDisplay(v) != null) {
                SurfaceControl candidate = samplingSurface(v);
                if (candidate != null && matchesLayer(candidate, layerIdentity(candidate))) return true;
            }
            stopSampling(backdrop);
            scheduleReapply();
            return false;
        }

        private void record(int index, float luma) {
            if (!validateContext()) return;
            long now = SystemClock.uptimeMillis();
            if (backdrop.contrast.record(generation, index, luma, now)) scheduleReapply();
            scheduleCheck(now);
        }

        void scheduleCheck(long now) {
            long next = backdrop.contrast.nextCheckAt(now);
            if (checkAt != 0L) {
                if (checkAt <= next) return;
                MAIN.removeCallbacks(this);
            }
            checkAt = next;
            MAIN.postAtTime(this, next);
        }

        @Override public void run() {
            checkAt = 0L;
            if (!validateContext()) return;
            long now = SystemClock.uptimeMillis();
            if (backdrop.contrast.expire(now)) scheduleReapply();
            scheduleCheck(now);
        }

        void close() {
            MAIN.removeCallbacks(this);
            for (CompositionSamplingListener listener : listeners) {
                if (listener == null) continue;
                try {
                    listener.destroy();
                } catch (Throwable ignored) {
                    try { CompositionSamplingListener.unregister(listener); } catch (Throwable ignoredAgain) {}
                }
            }
        }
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

    private static int stateKey(int style, boolean smoked, boolean shade) {
        return (style << 2) | (smoked ? 2 : 0) | (shade ? STATE_SHADE : 0);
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
