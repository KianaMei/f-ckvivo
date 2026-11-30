/*
 * Adapted from LuZe0y/FucSuperX ModuleEntry.java (GPL-3.0).
 * Upstream: https://github.com/LuZe0y/FucSuperX
 */
package io.github.offlineglass.hook.adapters.originos;

import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.ColorMatrixColorFilter;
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
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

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
 * OriginOS 7 Atom Island native Liquid Glass engine.
 *
 * Replaces DynamicCapsuleContainer's opaque black fill with native OriginOS 7
 * framework glass presets (409/410 light, 411/412 dark, or BBKLauncher2 folder
 * strong-glass recipe 0), with camera-dot exclusion, frame-synced setMaterialRegion,
 * refresh-rate matching, opaque music/charging cleanup, and bright-background
 * auto-inversion via CompositionSamplingListener.
 *
 * Non-destructive live ON/OFF: toggling the switch restores the original opaque
 * capsule and clears material without killing SystemUIPlugin.
 */
final class OriginOsIslandGlassHook {
    private static final String TAG = "LiquidTabOriginIsland";
    private static final String CONTAINER_CLASS = "com.vivo.island.view.DynamicCapsuleContainer";
    private static final String ANIMATOR_CLASS = "com.vivo.island.animation.ContainerAnimatorCommon";
    private static final int CONTENT_TYPE = 2;
    private static final int STROKE_ORIG = 0x26FFFFFF;
    private static final float INVERT_HI = 0.6f;
    private static final float INVERT_LO = 0.5f;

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
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final OriginOsIslandGlassHook INSTANCE = new OriginOsIslandGlassHook();

    private volatile GlassConfig config = OriginOsLiveConfig.INSTANCE.current(OriginOsSystemTargets.PKG_ISLAND);
    private final Set<Object> animators =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private Field fBlurVisible, fPaint, fMainCapsule, fContainer, fSmallLight, fBigLight, fStroke;
    private Method mSysNeedBlur, mUpdateBlur, mGetDisplayRect, mGetDisplayRadius, mIsAppTransition;
    private Method mSetRegion, mBlurRadius, mGlassCustom, mInnerLight, mCustom13;
    private Method mTimelineEnable, mTimelineLight, mClearMaterial;

    private volatile boolean isDot;
    private final RectF lastRegion = new RectF();
    private float lastRadius = -1f;
    private long lastBgScan, lastPagScan, lastRevive;

    private final Map<View, Drawable> hiddenBg = new WeakHashMap<>();
    private final Map<View, Float> hiddenLight = new WeakHashMap<>();
    private final Map<View, RenderEffect> theirFx = new WeakHashMap<>();
    private final Map<View, Integer> keyed = new WeakHashMap<>();
    private final Map<View, Boolean> pagViews = new WeakHashMap<>();
    private RenderEffect unblackFx;
    private boolean selfFx;

    private CompositionSamplingListener sampler;
    private View samplerHost;
    private final Rect sampleRect = new Rect();
    private long lastSampleReg, lastTextScan;
    private volatile boolean lightBg;
    private boolean invertBroken;
    private Paint invertPaint;
    private final Map<View, Integer> inverted = new WeakHashMap<>();
    private final Map<Integer, String> idNames = new HashMap<>();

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
                    GlassConfig c = config;
                    if (!c.getEnabled()) return chain.proceed();
                    int style = resolveStyle(v.getResources().getConfiguration(), c);
                    Object[] args = chain.getArgs().toArray();
                    args[0] = style;
                    args[1] = CONTENT_TYPE;
                    Object res = chain.proceed(args);
                    applyFps(v, c);
                    if (style == OriginOsGlassMath.ISLAND_STYLE_FOLDER) {
                        applyFolderRecipe(v, c);
                    } else {
                        tuneEdgeAndOptics(v, c);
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
                    // Skip native black mask override so framework glass preset 409..412 stays transparent.
                    if (resolveStyle(v.getResources().getConfiguration(), c) != OriginOsGlassMath.ISLAND_STYLE_FOLDER) {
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
                updateTextInvert(anim, blurVisible, c);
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
        for (Object anim : list) {
            if (anim == null) continue;
            try {
                View container = fContainer == null ? null : (View) fContainer.get(anim);
                if (!c.getEnabled()) {
                    setPaintTransparent(anim, false);
                    restoreOpaqueBackgrounds();
                    restoreEffectLights();
                    restoreLumaKey();
                    stopSampler();
                    if (container != null) {
                        applyInvert(container, false);
                        if (mClearMaterial != null) {
                            try { mClearMaterial.invoke(container); } catch (Throwable ignored) {}
                        }
                        container.invalidate();
                    }
                    if (fStroke != null) {
                        Object p = fStroke.get(anim);
                        if (p instanceof Paint paint) paint.setColor(STROKE_ORIG);
                    }
                } else if (container != null && container.isAttachedToWindow()) {
                    // Re-apply style live on the active container without restarting process.
                    int style = resolveStyle(container.getResources().getConfiguration(), c);
                    try {
                        View.class.getMethod("setMaterialForce", int.class, int.class)
                                .invoke(container, style, CONTENT_TYPE);
                    } catch (Throwable ignored) {}
                    if (mUpdateBlur != null && !fBlurVisible.getBoolean(anim) && shouldForceBlur(anim)) {
                        try { mUpdateBlur.invoke(anim, Boolean.TRUE); } catch (Throwable ignored) {}
                    }
                    container.invalidate();
                }
            } catch (Throwable t) {
                Log.w(TAG, "onConfigChanged replay failed", t);
            }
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
            int want = (blurVisible && !isDot) ? 0 : STROKE_ORIG;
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

    private void tuneEdgeAndOptics(View v, GlassConfig c) {
        try {
            float blur = Math.max(0f, c.getOriginIslandBlur());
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

    private void applyFolderRecipe(View v, GlassConfig c) {
        boolean night = (v.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        IN_RECIPE.set(Boolean.TRUE);
        try {
            float ri = c.getOriginIslandRefraction() >= 0f ? c.getOriginIslandRefraction() : 140f;
            float rr = c.getOriginIslandRefractionRange() >= 0f ? c.getOriginIslandRefractionRange() : 60f;
            tryInvoke(v, "setGlassEffectCustomized", new Class<?>[]{float.class, float.class}, ri, rr);
            tryInvoke(v, "setGlassEffectInnerStrokeLight",
                    new Class<?>[]{int.class, float.class, float.class, float.class, float.class, int.class, float.class},
                    -1, 0.45f, 0f, 1f, 1f, 4, 0.4f);
            float blur = Math.max(0f, c.getOriginIslandBlur());
            if (mCustom13 == null) {
                for (Method m : View.class.getMethods()) {
                    if ("setMaterialCustomized".equals(m.getName()) && m.getParameterCount() == 13) {
                        mCustom13 = m;
                        break;
                    }
                }
            }
            if (mCustom13 != null) {
                if (night) {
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

    private void updateTextInvert(Object anim, boolean blurVisible, GlassConfig c) {
        if (invertBroken) return;
        try {
            View container = fContainer == null ? null : (View) fContainer.get(anim);
            if (container == null) return;
            RectF r = (c.getOriginIslandAutoInvert() && blurVisible && !isDot) ? readDisplayRect(anim) : null;
            if (r == null || r.isEmpty()) {
                stopSampler();
                applyInvert(container, false);
                return;
            }
            ensureSampler(container, r);
            applyInvert(container, lightBg);
        } catch (Throwable t) {
            invertBroken = true;
            Log.w(TAG, "bright-bg auto-invert disabled: " + t);
        }
    }

    private void ensureSampler(View container, RectF r) throws Throwable {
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
        Object root = container.getRootSurfaceControl();
        if (root == null || container.getDisplay() == null) return;
        SurfaceControl sc = (SurfaceControl) root.getClass().getMethod("getSurfaceControl").invoke(root);
        if (sc == null || !sc.isValid()) return;
        if (sampler == null) {
            sampler = new CompositionSamplingListener(container.getContext().getMainExecutor()) {
                @Override
                public void onSampleCollected(float luma) {
                    boolean next = lightBg ? luma > INVERT_LO : luma > INVERT_HI;
                    if (next == lightBg) return;
                    lightBg = next;
                    View h = samplerHost;
                    if (h != null) h.postInvalidateOnAnimation();
                }
            };
        } else if (samplerHost != null) {
            CompositionSamplingListener.unregister(sampler);
        }
        CompositionSamplingListener.register(sampler, container.getDisplay().getDisplayId(), sc, want);
        sampleRect.set(want);
        samplerHost = container;
        lastSampleReg = now;
    }

    private void stopSampler() {
        if (sampler != null && samplerHost != null) {
            try {
                CompositionSamplingListener.unregister(sampler);
            } catch (Throwable ignored) {}
        }
        samplerHost = null;
        sampleRect.setEmpty();
        lightBg = false;
    }

    private void applyInvert(View root, boolean on) {
        if (!on) {
            if (inverted.isEmpty()) return;
            for (Map.Entry<View, Integer> e : inverted.entrySet()) {
                if (e.getKey() != null) e.getKey().setLayerType(e.getValue(), null);
            }
            inverted.clear();
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastTextScan < 250 && !inverted.isEmpty()) return;
        lastTextScan = now;
        if (invertPaint == null) {
            invertPaint = new Paint();
            invertPaint.setColorFilter(new ColorMatrixColorFilter(new float[]{
                    -1, 0, 0, 0, 255,
                    0, -1, 0, 0, 255,
                    0, 0, -1, 0, 255,
                    0, 0, 0, 1, 0}));
        }
        scanText(root, 0);
    }

    private void scanText(View v, int depth) {
        if (depth > 16 || v.getVisibility() != View.VISIBLE) return;
        String name = idName(v);
        if ("menu_media".equals(name) || "album_view".equals(name)) return;
        if (v instanceof TextView || isProgress(v)
                || (v instanceof ImageView && "iv_menu_item".equals(name))) {
            if (!inverted.containsKey(v)) {
                inverted.put(v, v.getLayerType());
                v.setLayerType(View.LAYER_TYPE_HARDWARE, invertPaint);
            }
            return;
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) scanText(vg.getChildAt(i), depth + 1);
        }
    }

    private static boolean isProgress(View v) {
        if (v instanceof ProgressBar) return true;
        CharSequence cn = v.getAccessibilityClassName();
        return cn != null && (cn.toString().endsWith("SeekBar") || cn.toString().endsWith("ProgressBar"));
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

    private static int resolveStyle(Configuration cfg, GlassConfig c) {
        boolean night = (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return OriginOsGlassMath.resolveIslandStyle(c.getOriginIslandStyle(), night);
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
