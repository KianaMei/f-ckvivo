/*
 * Adapted from LuZe0y/FucSuperX NcTextGlass.java & NcTextGlassShader.java (GPL-3.0).
 * Upstream: https://github.com/LuZe0y/FucSuperX
 */
package io.github.offlineglass.hook.adapters.originos;

import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.RuntimeShader;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewParent;
import android.widget.TextView;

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
 * Renders OriginOS 7 Notification Center header clock & date with native Liquid Glass
 * glyphs via VivoNotificationBlurController + View.setVibrancyEffect(RuntimeShader, 4).
 * Strictly limited to Notification Center headers (VivoSimpleHeaderContainer ancestor);
 * Control Center headers are untouched.
 */
final class OriginOsNcTextGlassHook {
    private static final String TAG = "LiquidTabOriginNcText";
    private static final String HEADER_CLASS =
            "com.vivo.systemuiplugin.systemui.statusbar.header.VivoQSHeader";
    private static final String NC_CONTAINER_CLASS =
            "com.vivo.systemuiplugin.systemui.VivoSimpleHeaderContainer";
    private static final String PLUGIN_PKG = OriginOsSystemTargets.PKG_ISLAND;
    private static final int CONTENT_TYPE = 2;
    private static final int GLYPH_EFFECT = 4;
    private static final float STROKE_SCALE = 1.25f;
    private static final float REFRACTION_INTENSITY_SCALE = 0.08f / 160f;
    private static final float REFRACTION_RANGE_SCALE = 0.70f / 56f;

    private static final String SHADER_SOURCE = """
            uniform shader uContext;
            uniform shader uBackground;
            uniform shader sdfTex;
            uniform float2 texSize;
            uniform float2 sdfTexSize;
            uniform float2 uBackgroundSize;
            uniform float2 uContextSize;

            uniform float4 uTint;
            uniform float4 uLight;
            uniform float4 uStroke;
            uniform float4 uMaterial;

            float3 ncBackdrop(float2 coord, float distance, float2 normal, float4 backdrop) {
                float backdropAlpha = max(backdrop.a, 0.00001);
                float3 base = backdrop.rgb / backdropAlpha;
                if (uMaterial.x <= 0.0 || uMaterial.y <= 0.0) return base;
                float epsilon = 2.0 / max(1.0, sdfTexSize.y);
                float edgeFade = 1.0 - smoothstep(0.0, epsilon, distance);
                float boundary = saturate((distance + uMaterial.y) / (epsilon + uMaterial.y)) * edgeFade;
                float bend = 1.0 - cos(boundary * 1.57079633);
                float2 offset = -normal * uMaterial.x * bend * edgeFade * texSize;
                float4 warped = uBackground.eval(coord + offset);
                float coverage = saturate(warped.a / backdropAlpha);
                return base * (1.0 - coverage) + warped.rgb / max(backdropAlpha, warped.a);
            }

            float4 main(float2 coord) {
                float glyphAlpha = uContext.eval(coord).a * uMaterial.w;
                if (glyphAlpha <= 0.0) return float4(0.0);

                float3 sdf = sdfTex.eval(coord).xyz;
                float distance = sdf.x / (16.0 * sqrt(2.0));
                float2 normal = sdf.yz / max(length(sdf.yz), 0.00001);

                float4 fill = float4(uTint.rgb * uTint.a, uTint.a);
                float4 backdrop = uBackground.eval(coord);
                if (backdrop.a > 0.0) {
                    float3 color = ncBackdrop(coord, distance, normal, backdrop);
                    float gray = dot(color, float3(0.299, 0.587, 0.114));
                    color = saturate(mix(float3(gray), color, uMaterial.z));
                    color = mix(color, uTint.rgb, uTint.a);
                    fill = mix(fill, float4(color, 1.0), saturate(backdrop.a));
                }

                float edge = uStroke.x > 0.0 ? saturate(1.0 - abs(sdf.x) / uStroke.x) : 0.0;
                float facing = dot(normal, float2(-0.70710678, -0.70710678));
                float direction = max(0.0, facing) * uStroke.z + max(0.0, -facing) * uStroke.w;
                float rim = direction * edge * edge * uLight.a;
                float3 lightColor = uLight.rgb;
                if (fill.a > uTint.a) {
                    float3 base = fill.rgb / fill.a;
                    float mid = 0.5 * (min(base.r, min(base.g, base.b)) + max(base.r, max(base.g, base.b)));
                    lightColor = saturate(lightColor + (base - mid) * uStroke.y);
                }
                return (float4(lightColor * rim, rim) + fill * (1.0 - rim)) * glyphAlpha;
            }
            """;

    private static final ThreadLocal<Float> APPLYING_BLUR = new ThreadLocal<>();
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private record Preset(
            int tintColor, float tintOpacity, int lightColor, float lightIntensity,
            float lightWidth, float lightSaturation, float refractionIntensity, float refractionRange) {}

    private record Applied(int style, boolean night, GlassConfig config, Preset preset, RuntimeShader shader) {}

    private final ClassLoader systemUiLoader;
    private final Map<View, Boolean> headers = new WeakHashMap<>();
    private final Map<TextView, Applied> applied = new WeakHashMap<>();
    private final View.OnAttachStateChangeListener detachListener = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View v) {}
        @Override public void onViewDetachedFromWindow(View v) {
            if (v instanceof TextView tv) clearView(tv);
        }
    };

    private volatile GlassConfig config = OriginOsLiveConfig.INSTANCE.current(OriginOsSystemTargets.PKG_SYSTEMUI);
    private boolean unavailable;
    private Field fClock;
    private int idDate;

    private Method mGetGlassStyle, mSetDynamicColors, mSetMaterialForce, mSetVibrancy, mClearMaterial;
    private Method mGetBlurGeometry;
    private Field fTintColor, fTintOpacity, fLightColor, fLightIntensity, fLightWidth, fLightSat, fRefrInt, fRefrRange;

    private OriginOsNcTextGlassHook(ClassLoader systemUiLoader) {
        this.systemUiLoader = systemUiLoader;
    }

    static Float applyingBlur() {
        return APPLYING_BLUR.get();
    }

    static void installIfPresent(ClassLoader pluginLoader, ClassLoader systemUiLoader) {
        if (pluginLoader == null || systemUiLoader == null) return;
        Class<?> headerClass;
        try {
            headerClass = Class.forName(HEADER_CLASS, false, pluginLoader);
        } catch (ClassNotFoundException e) {
            return;
        }
        if (!INSTALLED.compareAndSet(false, true)) return;
        try {
            new OriginOsNcTextGlassHook(systemUiLoader).install(headerClass, pluginLoader);
        } catch (Throwable t) {
            INSTALLED.set(false);
            Log.w(TAG, "nc text glass install failed", t);
        }
    }

    private void install(Class<?> headerClass, ClassLoader pluginLoader) throws Throwable {
        XposedInterface xposed = XposedBridge.framework();
        fClock = headerClass.getDeclaredField("mHeaderClock");
        fClock.setAccessible(true);

        OriginOsLiveConfig.INSTANCE.subscribe(OriginOsSystemTargets.PKG_SYSTEMUI, next -> {
            config = next;
            MAIN.post(this::refreshAll);
            return kotlin.Unit.INSTANCE;
        });

        hookHeaderMethod(xposed, headerClass, "updateClockResource", boolean.class);
        hookHeaderMethod(xposed, headerClass, "onAttachedToWindow");
        hookHeaderMethod(xposed, headerClass, "onConfigurationChanged", Configuration.class);
        hookHeaderMethod(xposed, headerClass, "onLayout",
                boolean.class, int.class, int.class, int.class, int.class);
        try {
            hookHeaderMethod(xposed, headerClass, "onGlassMaterialLevelChanged");
        } catch (NoSuchMethodException ignored) {}

        // Use short fade transition when glyph glass is active so fake flying clock doesn't overlap.
        try {
            Method shortAnim = headerClass.getDeclaredMethod("runShortAnimation");
            xposed.hook(shortAnim).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View h = (View) chain.getThisObject();
                return (isActive() && isNotificationHeader(h)) ? Boolean.TRUE : chain.proceed();
            });
            Class<?> controller = Class.forName(
                    "com.vivo.systemui.animation.header.VivoQsHeaderTransitionAnimationController",
                    false, systemUiLoader);
            Method enableAnim = controller.getDeclaredMethod("enableAnimation");
            xposed.hook(enableAnim).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain ->
                    isActive() ? Boolean.FALSE : chain.proceed());
        } catch (Throwable ignored) {}

        try {
            Class<?> spring = Class.forName(
                    "com.vivo.systemuiplugin.systemui.qs.anim.QSGridSpringDisplayableKt",
                    false, pluginLoader);
            Method scaleView = spring.getDeclaredMethod("applySoftEffectScale", View.class, float.class);
            xposed.hook(scaleView).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View view = (View) chain.getArg(0);
                if (isActive() && applied.containsKey(view) && !Float.valueOf(0f).equals(chain.getArg(1))) {
                    return chain.proceed(new Object[]{view, 0f});
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        Log.i(TAG, "OriginOS 7 Notification Center glass text hook installed");
    }

    private void hookHeaderMethod(XposedInterface xposed, Class<?> cls, String name, Class<?>... params)
            throws NoSuchMethodException {
        Method m = cls.getDeclaredMethod(name, params);
        xposed.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object r = chain.proceed();
            if (chain.getThisObject() instanceof View h) {
                track(h);
                applyHeader(h);
            }
            return r;
        });
    }

    private boolean isActive() {
        GlassConfig c = config;
        return !unavailable && c.getEnabled() && c.getOriginNcTextGlass();
    }

    private void track(View h) {
        synchronized (headers) {
            if (!headers.containsKey(h)) headers.put(h, null);
        }
    }

    private boolean isNotificationHeader(View h) {
        Boolean cached;
        synchronized (headers) {
            cached = headers.get(h);
        }
        if (cached != null) return cached;
        ViewParent p = h.getParent();
        if (p == null) return false;
        boolean nc = false;
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            if (NC_CONTAINER_CLASS.equals(p.getClass().getName())) {
                nc = true;
                break;
            }
        }
        synchronized (headers) {
            headers.put(h, nc);
        }
        return nc;
    }

    private void refreshAll() {
        List<View> list;
        synchronized (headers) {
            list = new ArrayList<>(headers.keySet());
        }
        for (View h : list) {
            if (h != null) applyHeader(h);
        }
    }

    private void applyHeader(View h) {
        if (!isNotificationHeader(h)) return;
        TextView clock = readClock(h);
        TextView date = readDate(h);
        if (!isActive()) {
            clearView(clock);
            clearView(date);
            return;
        }
        if (clock == null || !clock.isAttachedToWindow()) return;
        try {
            resolveApi();
            int style = (Integer) mGetGlassStyle.invoke(null, clock, 1, false);
            if (style <= 0) {
                clearView(clock);
                clearView(date);
                return;
            }
            boolean night = (clock.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            applyTextView(clock, style, night);
            applyTextView(date, style, night);
        } catch (Throwable t) {
            unavailable = true;
            clearView(clock);
            clearView(date);
            Log.w(TAG, "nc glass text unavailable on this ROM build", t);
        }
    }

    private void applyTextView(TextView tv, int style, boolean night) throws Exception {
        if (tv == null || !tv.isAttachedToWindow()) return;
        GlassConfig current = config;
        Applied old = applied.get(tv);
        if (old != null && old.style == style && old.night == night && sameGlyphParams(old.config, current)) {
            return;
        }
        RuntimeShader shader = old != null ? old.shader : new RuntimeShader(SHADER_SOURCE);
        Preset preset;
        if (old == null || old.style != style || Float.compare(old.config.getOriginGlassBlur(), current.getOriginGlassBlur()) != 0) {
            APPLYING_BLUR.set(current.getOriginGlassBlur());
            boolean ok;
            try {
                ok = Boolean.TRUE.equals(mSetMaterialForce.invoke(tv, style, CONTENT_TYPE));
            } finally {
                APPLYING_BLUR.remove();
            }
            if (!ok) return;
            if (old == null) {
                applied.put(tv, new Applied(style, night, current, null, shader));
                tv.addOnAttachStateChangeListener(detachListener);
            }
            mSetDynamicColors.invoke(null, tv, false);
            preset = readPreset(tv);
        } else {
            preset = old.preset;
        }
        if (preset == null) return;
        configureShader(shader, preset, current, night);
        mSetVibrancy.invoke(tv, shader, GLYPH_EFFECT);
        applied.put(tv, new Applied(style, night, current, preset, shader));
        tv.invalidate();
        if (tv.getParent() instanceof View parent) parent.invalidate();
    }

    private void clearView(TextView tv) {
        if (tv == null || applied.remove(tv) == null) return;
        tv.removeOnAttachStateChangeListener(detachListener);
        try {
            if (mClearMaterial != null) mClearMaterial.invoke(tv);
            tv.invalidate();
        } catch (Throwable ignored) {}
    }

    private void resolveApi() throws Exception {
        if (mGetGlassStyle != null) return;
        Class<?> ctrl = Class.forName("com.vivo.blur.VivoNotificationBlurController", false, systemUiLoader);
        mGetGlassStyle = ctrl.getMethod("getGlassStyle", View.class, int.class, boolean.class);
        mSetDynamicColors = ctrl.getMethod("setBlurDynamicColorParams", View.class, boolean.class);
        mSetMaterialForce = View.class.getMethod("setMaterialForce", int.class, int.class);
        mSetVibrancy = View.class.getMethod("setVibrancyEffect", RuntimeShader.class, int.class);
        mClearMaterial = View.class.getMethod("clearMaterial");
        mGetBlurGeometry = View.class.getMethod("getBlurGeometry", int.class);
        Class<?> geomType = mGetBlurGeometry.getReturnType();
        fTintColor = geomType.getField("mMaskColor_1");
        fTintOpacity = geomType.getField("mMaskOpacity_1");
        fLightColor = geomType.getField("mLightColor");
        fLightIntensity = geomType.getField("mLight1Intensity");
        fLightWidth = geomType.getField("mLight1StrokeWidth");
        fLightSat = geomType.getField("mLight1Saturation");
        fRefrInt = geomType.getField("mRefractionIntensity");
        fRefrRange = geomType.getField("mRefractionRange");
    }

    private Preset readPreset(View view) throws Exception {
        Object g = mGetBlurGeometry.invoke(view, 0);
        if (g == null) return null;
        return new Preset(
                fTintColor.getInt(g), fTintOpacity.getFloat(g),
                fLightColor.getInt(g), fLightIntensity.getFloat(g),
                fLightWidth.getFloat(g), fLightSat.getFloat(g),
                fRefrInt.getFloat(g), fRefrRange.getFloat(g));
    }

    private static void configureShader(RuntimeShader shader, Preset preset, GlassConfig c, boolean night) {
        setColor(shader, "uTint", preset.tintColor, preset.tintOpacity * 0.25f * c.getOriginGlassTint());
        setColor(shader, "uLight", preset.lightColor, preset.lightIntensity * c.getOriginGlassLight());
        shader.setFloatUniform(
                "uStroke",
                preset.lightWidth * STROKE_SCALE * c.getOriginGlassLightWidth(),
                preset.lightSaturation,
                night ? 10f / 65f : 1f,
                (night ? 6f : 25f) / 65f);
        shader.setFloatUniform(
                "uMaterial",
                preset.refractionIntensity * REFRACTION_INTENSITY_SCALE * c.getOriginGlassRefraction(),
                preset.refractionRange * REFRACTION_RANGE_SCALE * c.getOriginGlassRefractionRange(),
                c.getOriginGlassSat(),
                c.getOriginGlassAlpha());
    }

    private static void setColor(RuntimeShader shader, String name, int color, float opacity) {
        shader.setFloatUniform(
                name,
                Color.red(color) / 255f,
                Color.green(color) / 255f,
                Color.blue(color) / 255f,
                Math.min(1f, Math.max(0f, opacity * (Color.alpha(color) / 255f))));
    }

    private static boolean sameGlyphParams(GlassConfig a, GlassConfig b) {
        return Float.compare(a.getOriginGlassTint(), b.getOriginGlassTint()) == 0
                && Float.compare(a.getOriginGlassBlur(), b.getOriginGlassBlur()) == 0
                && Float.compare(a.getOriginGlassSat(), b.getOriginGlassSat()) == 0
                && Float.compare(a.getOriginGlassAlpha(), b.getOriginGlassAlpha()) == 0
                && Float.compare(a.getOriginGlassRefraction(), b.getOriginGlassRefraction()) == 0
                && Float.compare(a.getOriginGlassRefractionRange(), b.getOriginGlassRefractionRange()) == 0
                && Float.compare(a.getOriginGlassLight(), b.getOriginGlassLight()) == 0
                && Float.compare(a.getOriginGlassLightWidth(), b.getOriginGlassLightWidth()) == 0;
    }

    private TextView readClock(View h) {
        try {
            Object o = fClock.get(h);
            return o instanceof TextView tv ? tv : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private TextView readDate(View h) {
        if (idDate == 0) {
            idDate = h.getResources().getIdentifier("right_date", "id", PLUGIN_PKG);
            if (idDate == 0) idDate = 0x770b06b5;
        }
        View v = h.findViewById(idDate);
        return v instanceof TextView tv ? tv : null;
    }
}
