package com.local.liquidglass;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Native ART Java engine for liquid_glass_global (ExteraLess 13.1.x & NagramXF 13.2.x).
 *
 * Eliminates Python/JNI bridge crossings, CPython GIL contention, redundant hot-path
 * hooks (LiteMode.isEnabled, SharedConfig.chatBlurEnabled, BBD*.draw), MessageDrawable.setAlpha
 * flip-flopping, and per-frame Path reconstruction.
 */
public final class LiquidGlassCore {
    private static final float BLUR_DOWNSCALE = 7.0f;
    private static final int BLUR_RADIUS = 7;
    private static final int BUBBLE_MAX_ALPHA = 160;
    private static final int MAX_TILE_ENTRIES = 4;
    private static final int MAX_STACK_DEPTH = 8;

    private static final Thread MAIN_THREAD = Looper.getMainLooper().getThread();
    private static final Object LOCK = new Object();
    private static final Integer[] INT_CACHE = new Integer[256];

    static {
        for (int i = 0; i < INT_CACHE.length; i++) {
            INT_CACHE[i] = Integer.valueOf(i);
        }
    }

    // Settings
    private static volatile boolean enabled = true;
    private static volatile boolean bubbleFrost = true;
    private static volatile boolean installed = false;

    // Hooks & diagnostics
    private static final List<XC_MethodHook.Unhook> unhooks = new ArrayList<>();
    private static final Map<String, String> installedMap = new LinkedHashMap<>();
    private static final List<String> diagLines = new ArrayList<>();
    private static final Set<String> diagOnceKeys = new HashSet<>();
    private static final Set<String> hookedListClasses = new HashSet<>();

    // Counters
    private static volatile int topbarCount = 0;
    private static volatile int providerHits = 0;
    private static volatile int tintHits = 0;
    private static volatile int barClearCount = 0;
    private static volatile int bubbleHits = 0;
    private static volatile int factoryHits = 0;
    private static volatile int tileHits = 0;
    private static volatile int tileRebuilds = 0;
    private static volatile long pathCacheHits = 0L;
    private static volatile long pathCacheMisses = 0L;
    private static volatile boolean tileBuiltLogged = false;
    private static volatile boolean chatBlurNativeOk = false;
    private static volatile boolean liteFieldPatched = false;

    // 1-second rolling main-thread timing telemetry (matches PluginsWatchdog 1s window)
    private static long perfWindowStartNs = 0L;
    private static long perfWindowNs = 0L;
    private static int perfWindowCalls = 0;
    private static volatile long perfLastWindowNs = 0L;
    private static volatile long perfPeakWindowNs = 0L;
    private static volatile int perfLastWindowCalls = 0;
    private static volatile int perfPeakWindowCalls = 0;

    // Cached classes & reflection handles
    private static Class<?> clsBbd;
    private static Class<?> clsBbdRn;
    private static Class<?> clsLiteMode;
    private static Field fBgColor;
    private static Field fRnInvalidated;
    private static Field fBbdRenderNodeImpl;
    private static Method mImplOnColorsChanged;
    private static Field fAbBlur;

    // LiteMode fields & saved originals
    private static int liteMask = 262144 | 256;
    private static Field fLiteLoaded;
    private static Field fLiteValue;
    private static Field fLitePresetHigh;
    private static Field fLitePresetMed;
    private static Field fLitePresetLow;
    private static Field fLitePresetSaver;
    private static Method mLiteLoadPref;
    private static boolean liteSaved = false;
    private static int origLiteValue;
    private static int origPresetHigh;
    private static int origPresetMed;
    private static int origPresetLow;
    private static int origPresetSaver;
    private static int addedLiteValueBits;

    // ChatActivity / SizeNotifierFrameLayout / ChatMessageCell / MessageDrawable handles
    private static Method mChatGetActionBar;
    private static Method mChatGetFragmentView;
    private static Method mAbSetDrawBlurBg;
    private static Method mAuMakeBlurBitmap;
    private static Method mMdDrawCached3;
    private static Method mMdDraw2;

    private static Field fChatList;
    private static Field fPullOff;
    private static Field fDrawLvYoff;

    private static Field fBgView;
    private static Field fBgDrawable;
    private static Field fTx;
    private static Field fTy;
    private static Field fBty;
    private static Field fBottomClip;
    private static Field fThemeAnim;
    private static Field fSkipBg;
    private static Field fDrawingBlur;

    private static Field fCanBgParent;
    private static Field fCurMsg;
    private static Field fCurGroup;
    private static Field fTransYOff;

    private static Field fMdIsSelected;
    private static Field fMdTopNear;
    private static Field fMdBottomNear;
    private static Field fMdBotButtons;
    private static Field fMdDrawFull;
    private static Field fMdOvRadius;
    private static Field fMdOvRounding;
    private static Field fScBubbleRadius;
    private static Field fPdpLastRect;

    // Live references (weak so views/drawables can be GC'd cleanly)
    private static final WeakHashMap<Object, Integer> bbdOrigColors = new WeakHashMap<>();
    private static final WeakHashMap<Object, WeakReference<Object>> lvToFrag = new WeakHashMap<>();
    private static final IdentityHashMap<Object, TileEntry> entries = new IdentityHashMap<>();
    private static final WeakHashMap<Object, PathSig> pathSigMap = new WeakHashMap<>();
    private static int entrySeq = 0;
    private static Paint tileSatPaint = null;

    // Zero-allocation main-thread frame & cell stacks
    private static int frameDepth = 0;
    private static final TileEntry[] frameEntry = new TileEntry[MAX_STACK_DEPTH];
    private static final float[] frameBaseX = new float[MAX_STACK_DEPTH];
    private static final float[] frameBaseY = new float[MAX_STACK_DEPTH];

    private static int ctxDepth = 0;
    private static final TileEntry[] ctxEntry = new TileEntry[MAX_STACK_DEPTH];
    private static final float[] ctxTx = new float[MAX_STACK_DEPTH];
    private static final float[] ctxTy = new float[MAX_STACK_DEPTH];
    private static final Object[] ctxCell = new Object[MAX_STACK_DEPTH];
    private static final Object[] ctxFirstDrawable = new Object[MAX_STACK_DEPTH];
    private static boolean inFrostDraw = false;

    // Reusable invoke arg arrays (main thread only, zero allocation)
    private static final Object[] DRAW_ARGS_3 = new Object[3];
    private static final Object[] DRAW_ARGS_2 = new Object[2];

    private LiquidGlassCore() {
    }

    private static final class TileEntry {
        final Object cv;
        View bg;
        Object bgDrawable;
        int bw;
        int bh;
        Bitmap bmp;
        BitmapShader shader;
        Matrix matrix;
        Paint paint;
        int lastAlpha = 255;
        boolean bakedOk = true;
        float baseTx;
        float baseTy;
        int baseBty;
        boolean needRebuild;
        int seq;

        TileEntry(Object cv, int seq) {
            this.cv = cv;
            this.seq = seq;
        }

        void recycle() {
            Bitmap b = this.bmp;
            this.bmp = null;
            this.shader = null;
            if (this.paint != null) {
                try {
                    this.paint.setShader(null);
                } catch (Throwable ignored) {
                }
            }
            if (b != null) {
                try {
                    if (!b.isRecycled()) {
                        b.recycle();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static final class PathSig {
        Object lastDrawable;
        long shapeSig;
    }

    // ---------------- Telemetry ----------------

    private static void recordMainNs(long deltaNs) {
        if (Thread.currentThread() != MAIN_THREAD) {
            return;
        }
        long now = System.nanoTime();
        if (perfWindowStartNs == 0L) {
            perfWindowStartNs = now;
        } else if (now - perfWindowStartNs >= 1000000000L) {
            long completedNs = perfWindowNs;
            int completedCalls = perfWindowCalls;
            perfLastWindowNs = completedNs;
            perfLastWindowCalls = completedCalls;
            if (completedNs > perfPeakWindowNs) {
                perfPeakWindowNs = completedNs;
            }
            if (completedCalls > perfPeakWindowCalls) {
                perfPeakWindowCalls = completedCalls;
            }
            perfWindowStartNs = now;
            perfWindowNs = 0L;
            perfWindowCalls = 0;
        }
        perfWindowNs += deltaNs;
        perfWindowCalls++;
    }

    // ---------------- Reflection Helpers ----------------

    private static Class<?> findClass(String name) {
        try {
            return Class.forName(name, false, LiquidGlassCore.class.getClassLoader());
        } catch (Throwable ignored) {
            try {
                return Class.forName(name);
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    private static Field findField(Class<?> cls, String name) {
        if (cls == null) {
            return null;
        }
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> cls, String name, int paramCount) {
        if (cls == null) {
            return null;
        }
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                for (Method m : cur.getDeclaredMethods()) {
                    if (m.getName().equals(name) && m.getParameterTypes().length == paramCount
                            && !Modifier.isAbstract(m.getModifiers())) {
                        m.setAccessible(true);
                        return m;
                    }
                }
            } catch (Throwable ignored) {
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private static Method findMethodExact(Class<?> cls, String name, Class<?>... types) {
        if (cls == null) {
            return null;
        }
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                Method m = cur.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
    }

    private static void diag(String line) {
        synchronized (diagLines) {
            if (diagLines.size() < 120) {
                diagLines.add(line);
            }
        }
    }

    private static void diagOnce(String key, String line) {
        synchronized (diagOnceKeys) {
            if (!diagOnceKeys.add(key)) {
                return;
            }
        }
        diag(line);
    }

    private static int hookMethods(Class<?> cls, String name, int paramCount, XC_MethodHook cb, String statKey) {
        if (cls == null) {
            installedMap.put(statKey, "0(无类)");
            return 0;
        }
        int matched = 0;
        int ok = 0;
        String err = null;
        try {
            for (Method m : cls.getDeclaredMethods()) {
                if (!m.getName().equals(name)) {
                    continue;
                }
                if (paramCount >= 0 && m.getParameterTypes().length != paramCount) {
                    continue;
                }
                if (Modifier.isAbstract(m.getModifiers())) {
                    continue;
                }
                matched++;
                try {
                    m.setAccessible(true);
                    XC_MethodHook.Unhook u = XposedBridge.hookMethod(m, cb);
                    if (u != null) {
                        synchronized (LOCK) {
                            unhooks.add(u);
                        }
                        ok++;
                    }
                } catch (Throwable t) {
                    err = String.valueOf(t);
                }
            }
        } catch (Throwable t) {
            installedMap.put(statKey, "err:" + t);
            return 0;
        }
        if (matched == 0) {
            installedMap.put(statKey, "0(无方法)");
        } else if (ok == 0) {
            installedMap.put(statKey, "0/" + matched + ":" + err);
        } else {
            installedMap.put(statKey, String.valueOf(ok));
        }
        return ok;
    }

    // ---------------- LiteMode Field Patch (0 hot-path hooks!) ----------------

    private static void initLiteMode() {
        clsLiteMode = findClass("org.telegram.messenger.LiteMode");
        if (clsLiteMode == null) {
            installedMap.put("lite_mode", "0(无类)");
            return;
        }
        int flagLg = 262144;
        int flagBlur = 256;
        try {
            Field fLg = clsLiteMode.getField("FLAG_LIQUID_GLASS");
            flagLg = fLg.getInt(null);
        } catch (Throwable ignored) {
        }
        try {
            Field fBl = clsLiteMode.getField("FLAG_CHAT_BLUR");
            flagBlur = fBl.getInt(null);
        } catch (Throwable ignored) {
        }
        liteMask = flagLg | flagBlur;

        fLiteLoaded = findField(clsLiteMode, "loaded");
        fLiteValue = findField(clsLiteMode, "value");
        fLitePresetHigh = findField(clsLiteMode, "PRESET_HIGH");
        fLitePresetMed = findField(clsLiteMode, "PRESET_MEDIUM");
        fLitePresetLow = findField(clsLiteMode, "PRESET_LOW");
        fLitePresetSaver = findField(clsLiteMode, "PRESET_POWER_SAVER");
        mLiteLoadPref = findMethod(clsLiteMode, "loadPreference", 0);

        if (fLiteValue != null) {
            try {
                if (fLiteLoaded != null && !fLiteLoaded.getBoolean(null) && mLiteLoadPref != null) {
                    mLiteLoadPref.invoke(null);
                }
                origLiteValue = fLiteValue.getInt(null);
                if (fLitePresetHigh != null) origPresetHigh = fLitePresetHigh.getInt(null);
                if (fLitePresetMed != null) origPresetMed = fLitePresetMed.getInt(null);
                if (fLitePresetLow != null) origPresetLow = fLitePresetLow.getInt(null);
                if (fLitePresetSaver != null) origPresetSaver = fLitePresetSaver.getInt(null);
                addedLiteValueBits = liteMask & (~origLiteValue);
                liteSaved = true;

                if (enabled) {
                    applyLiteFields();
                }

                int h1 = hookMethods(clsLiteMode, "loadPreference", 0, new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        if (enabled) {
                            applyLiteFields();
                        }
                    }
                }, "lite_load_pref");

                int h2 = hookMethods(clsLiteMode, "setAllFlags", 1, new XC_MethodHook() {
                    @Override
                    public void beforeHookedMethod(MethodHookParam param) {
                        if (!enabled || param.args == null || param.args.length == 0) {
                            return;
                        }
                        if (param.args[0] instanceof Integer) {
                            int v = (Integer) param.args[0];
                            if ((v & liteMask) != liteMask) {
                                param.args[0] = v | liteMask;
                            }
                        }
                    }
                }, "lite_set_flags");

                liteFieldPatched = true;
                installedMap.put("lite_mode", "字段直写(0热钩,load=" + h1 + ",set=" + h2 + ")");
                diag("[lite] LiteMode 已改字段直写（零 isEnabled 热钩），mask=" + liteMask);
                return;
            } catch (Throwable t) {
                diag("[lite!!] 字段直写失败，回退 Java Hook: " + t);
            }
        }

        // Fallback: Java-side isEnabled hook (still ~100x faster than Python)
        final int mask = liteMask;
        XC_MethodHook liteCb = new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                if (!enabled || param.args == null || param.args.length == 0) {
                    return;
                }
                if (param.args[0] instanceof Integer) {
                    int arg = (Integer) param.args[0];
                    if ((arg & mask) != 0 && (arg & (~mask)) == 0) {
                        param.setResult(Boolean.TRUE);
                    }
                }
            }
        };
        hookMethods(clsLiteMode, "isEnabled", 1, liteCb, "lite_enabled");
        hookMethods(clsLiteMode, "isEnabledSetting", 1, liteCb, "lite_flag");
    }

    private static void applyLiteFields() {
        if (fLiteValue == null) {
            return;
        }
        try {
            fLiteValue.setInt(null, fLiteValue.getInt(null) | liteMask);
            if (fLitePresetHigh != null) fLitePresetHigh.setInt(null, fLitePresetHigh.getInt(null) | liteMask);
            if (fLitePresetMed != null) fLitePresetMed.setInt(null, fLitePresetMed.getInt(null) | liteMask);
            if (fLitePresetLow != null) fLitePresetLow.setInt(null, fLitePresetLow.getInt(null) | liteMask);
            if (fLitePresetSaver != null) fLitePresetSaver.setInt(null, fLitePresetSaver.getInt(null) | liteMask);
        } catch (Throwable ignored) {
        }
    }

    private static void restoreLiteFields() {
        if (!liteSaved || fLiteValue == null) {
            return;
        }
        try {
            int cur = fLiteValue.getInt(null);
            fLiteValue.setInt(null, cur & (~addedLiteValueBits));
            if (fLitePresetHigh != null) fLitePresetHigh.setInt(null, origPresetHigh);
            if (fLitePresetMed != null) fLitePresetMed.setInt(null, origPresetMed);
            if (fLitePresetLow != null) fLitePresetLow.setInt(null, origPresetLow);
            if (fLitePresetSaver != null) fLitePresetSaver.setInt(null, origPresetSaver);
        } catch (Throwable ignored) {
        }
    }

    // ---------------- BlurredBackgroundDrawable Tint (updateColors only, 0 draw() hooks!) ----------------

    private static void invalidateBbd(Object d) {
        if (d == null) {
            return;
        }
        try {
            if (fRnInvalidated != null && clsBbdRn != null && clsBbdRn.isInstance(d)) {
                fRnInvalidated.setBoolean(d, true);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (fBbdRenderNodeImpl != null && mImplOnColorsChanged != null) {
                Object impl = fBbdRenderNodeImpl.get(d);
                if (impl != null) {
                    mImplOnColorsChanged.invoke(impl);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (d instanceof Drawable) {
                ((Drawable) d).invalidateSelf();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void refreshAllTrackedBbds() {
        List<Map.Entry<Object, Integer>> snap;
        synchronized (bbdOrigColors) {
            snap = new ArrayList<>(bbdOrigColors.entrySet());
        }
        if (fBgColor == null) {
            return;
        }
        for (Map.Entry<Object, Integer> e : snap) {
            Object d = e.getKey();
            Integer origBox = e.getValue();
            if (d == null || origBox == null) {
                continue;
            }
            int orig = origBox;
            try {
                int target = orig;
                if (enabled && orig != 0 && ((orig >>> 24) & 0xFF) > 100) {
                    target = (orig & 0x00FFFFFF) | 0x64000000;
                }
                fBgColor.setInt(d, target);
                invalidateBbd(d);
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------------- Bubble Frost Helpers ----------------

    private static boolean isDrawingBlur() {
        if (fDrawingBlur == null) {
            return false;
        }
        try {
            return fDrawingBlur.getBoolean(null);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean shouldDrawInParent(Object cell) {
        if (cell == null || fCanBgParent == null || fCurMsg == null || fCurGroup == null) {
            return false;
        }
        try {
            return fCanBgParent.getBoolean(cell)
                    && fCurMsg.get(cell) != null
                    && fCurGroup.get(cell) == null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Paint getSaturationPaint() {
        Paint p = tileSatPaint;
        if (p != null) {
            return p;
        }
        p = new Paint(Paint.FILTER_BITMAP_FLAG);
        try {
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(2.0f);
            p.setColorFilter(new ColorMatrixColorFilter(cm));
        } catch (Throwable ignored) {
        }
        tileSatPaint = p;
        return p;
    }

    private static void evictIfNeeded() {
        while (entries.size() > MAX_TILE_ENTRIES) {
            Object oldestKey = null;
            int oldestSeq = Integer.MAX_VALUE;
            for (Map.Entry<Object, TileEntry> e : entries.entrySet()) {
                if (e.getValue().seq < oldestSeq) {
                    oldestSeq = e.getValue().seq;
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey == null) {
                break;
            }
            TileEntry old = entries.remove(oldestKey);
            if (old != null) {
                old.recycle();
            }
        }
    }

    private static boolean rebuildEntryBitmap(TileEntry entry, Object cv, View bg, Object curDr, int w, int h, float themeAnim) {
        if (mAuMakeBlurBitmap == null) {
            return false;
        }
        int savedClip = 0;
        if (fBottomClip != null) {
            try {
                savedClip = fBottomClip.getInt(cv);
                if (savedClip != 0) {
                    fBottomClip.setInt(cv, 0);
                }
            } catch (Throwable ignored) {
                savedClip = 0;
            }
        }
        Bitmap bmp = null;
        try {
            bmp = (Bitmap) mAuMakeBlurBitmap.invoke(null, bg, BLUR_DOWNSCALE, BLUR_RADIUS);
        } catch (Throwable t) {
            diagOnce("blurerr", "[tile!!] makeBlurBitmap 失败: " + t);
        } finally {
            if (savedClip != 0 && fBottomClip != null) {
                try {
                    fBottomClip.setInt(cv, savedClip);
                } catch (Throwable ignored) {
                }
            }
        }
        if (bmp == null) {
            diagOnce("nullbmp", "[tile!!] 糊位图是空的");
            return false;
        }

        boolean bakedOk = false;
        try {
            Paint sat = getSaturationPaint();
            Bitmap baked = Bitmap.createBitmap(bmp.getWidth(), bmp.getHeight(), Bitmap.Config.ARGB_8888);
            if (baked != null) {
                Canvas c = new Canvas(baked);
                c.drawBitmap(bmp, 0f, 0f, sat);
                try {
                    bmp.recycle();
                } catch (Throwable ignored) {
                }
                bmp = baked;
                bakedOk = true;
            }
        } catch (Throwable t) {
            diagOnce("bake", "[tile!!] 烤饱和度失败: " + t);
            bakedOk = false;
        }

        BitmapShader shader = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix mat = entry.matrix != null ? entry.matrix : new Matrix();
        Paint paint = entry.paint;
        if (paint == null || entry.bakedOk != bakedOk) {
            paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            if (!bakedOk) {
                try {
                    ColorMatrix cm = new ColorMatrix();
                    cm.setSaturation(2.0f);
                    paint.setColorFilter(new ColorMatrixColorFilter(cm));
                } catch (Throwable ignored) {
                }
            }
            entry.bakedOk = bakedOk;
            entry.lastAlpha = 255;
        }
        paint.setShader(shader);

        Bitmap oldBmp = entry.bmp;
        entry.bg = bg;
        entry.bgDrawable = curDr;
        entry.bw = w;
        entry.bh = h;
        entry.bmp = bmp;
        entry.shader = shader;
        entry.matrix = mat;
        entry.paint = paint;

        try {
            entry.baseTx = fTx != null ? fTx.getFloat(cv) : 0f;
            entry.baseTy = fTy != null ? fTy.getFloat(cv) : 0f;
            entry.baseBty = fBty != null ? fBty.getInt(cv) : 0;
        } catch (Throwable ignored) {
        }
        entry.needRebuild = (themeAnim < 0.999f);

        if (oldBmp != null && oldBmp != bmp) {
            try {
                if (!oldBmp.isRecycled()) {
                    oldBmp.recycle();
                }
            } catch (Throwable ignored) {
            }
        }

        tileRebuilds++;
        if (!tileBuiltLogged) {
            tileBuiltLogged = true;
            diag("[tile] 原生 Java 子像素糊位图已建好 " + w + "x" + h + " (baked=" + bakedOk + ")");
        }
        return true;
    }

    private static TileEntry ensureEntry(Object cv) {
        if (cv == null || fBgView == null) {
            return null;
        }
        try {
            if (fSkipBg != null && fSkipBg.getBoolean(cv)) {
                return null;
            }
            Object bgObj = fBgView.get(cv);
            if (!(bgObj instanceof View)) {
                return null;
            }
            View bg = (View) bgObj;
            int w = bg.getWidth();
            int h = bg.getHeight();
            if (w <= 0 || h <= 0) {
                return null;
            }
            Object curDr = null;
            if (fBgDrawable != null) {
                curDr = fBgDrawable.get(cv);
                if (curDr == null) {
                    return null;
                }
            }
            float themeAnim = 1.0f;
            if (fThemeAnim != null) {
                try {
                    themeAnim = fThemeAnim.getFloat(cv);
                } catch (Throwable ignored) {
                    themeAnim = 1.0f;
                }
            }

            TileEntry entry = entries.get(cv);
            if (entry == null) {
                entry = new TileEntry(cv, ++entrySeq);
                entries.put(cv, entry);
                evictIfNeeded();
            }

            boolean needBuild = (entry.bmp == null || entry.bmp.isRecycled()
                    || entry.bw != w || entry.bh != h
                    || entry.bg != bg
                    || (fBgDrawable != null && curDr != entry.bgDrawable)
                    || (entry.needRebuild && themeAnim >= 0.999f));

            if (needBuild) {
                if (!rebuildEntryBitmap(entry, cv, bg, curDr, w, h, themeAnim)) {
                    return null;
                }
            }
            return entry;
        } catch (Throwable t) {
            diagOnce("ensure", "[tile!!] 准备壁纸糊图失败: " + t);
            return null;
        }
    }

    private static float readPullY(Object lv) {
        if (fPullOff == null || fDrawLvYoff == null || lv == null) {
            return 0f;
        }
        WeakReference<Object> ref;
        synchronized (lvToFrag) {
            ref = lvToFrag.get(lv);
        }
        Object frag = ref != null ? ref.get() : null;
        if (frag == null) {
            return 0f;
        }
        try {
            if (fPullOff.getFloat(frag) != 0f) {
                return fDrawLvYoff.getFloat(frag);
            }
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    private static void invalidateListAndChildren(Object lvObj) {
        if (!(lvObj instanceof ViewGroup)) {
            return;
        }
        ViewGroup lv = (ViewGroup) lvObj;
        try {
            int n = lv.getChildCount();
            for (int i = 0; i < n; i++) {
                View ch = lv.getChildAt(i);
                if (ch != null) {
                    ch.invalidate();
                }
            }
            lv.invalidate();
        } catch (Throwable ignored) {
        }
    }

    private static void invalidateAllLists() {
        final List<Object> snap;
        synchronized (lvToFrag) {
            snap = new ArrayList<>(lvToFrag.keySet());
        }
        if (snap.isEmpty()) {
            return;
        }
        Runnable r = new Runnable() {
            @Override
            public void run() {
                for (Object lv : snap) {
                    invalidateListAndChildren(lv);
                }
            }
        };
        if (Thread.currentThread() == MAIN_THREAD) {
            r.run();
        } else {
            new Handler(Looper.getMainLooper()).post(r);
        }
    }

    private static void ensureListHooked(Object lv) {
        if (lv == null) {
            return;
        }
        Class<?> lvCls = lv.getClass();
        String clsName = lvCls.getName();
        synchronized (hookedListClasses) {
            if (!hookedListClasses.add(clsName)) {
                return;
            }
        }
        XC_MethodHook listHook = new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                if (Thread.currentThread() != MAIN_THREAD) {
                    return;
                }
                long t0 = System.nanoTime();
                int d = frameDepth;
                if (d < MAX_STACK_DEPTH) {
                    frameEntry[d] = null;
                    frameBaseX[d] = 0f;
                    frameBaseY[d] = 0f;
                }
                frameDepth = d + 1;
                if (enabled && bubbleFrost && d < MAX_STACK_DEPTH) {
                    try {
                        if (!isDrawingBlur()) {
                            Object lvObj = param.thisObject;
                            if (lvObj instanceof View) {
                                View lvView = (View) lvObj;
                                Object cv = lvView.getParent();
                                TileEntry entry = ensureEntry(cv);
                                if (entry != null && entry.bg != null) {
                                    float tx = fTx != null ? fTx.getFloat(cv) : 0f;
                                    float ty = fTy != null ? fTy.getFloat(cv) : 0f;
                                    int bty = fBty != null ? fBty.getInt(cv) : 0;
                                    float ox = tx - entry.baseTx;
                                    float oy = (ty + bty) - (entry.baseTy + entry.baseBty);
                                    float pullY = readPullY(lvObj);
                                    frameEntry[d] = entry;
                                    frameBaseX[d] = entry.bg.getX() + ox - lvView.getX();
                                    frameBaseY[d] = entry.bg.getY() + oy - (lvView.getY() + pullY);
                                }
                            }
                        }
                    } catch (Throwable t) {
                        diagOnce("frame", "[tile!!] 列表帧准备异常: " + t);
                    }
                }
                recordMainNs(System.nanoTime() - t0);
            }

            @Override
            public void afterHookedMethod(MethodHookParam param) {
                if (Thread.currentThread() != MAIN_THREAD) {
                    return;
                }
                if (frameDepth > 0) {
                    frameDepth--;
                    if (frameDepth < MAX_STACK_DEPTH) {
                        frameEntry[frameDepth] = null;
                    }
                }
            }
        };

        int count = 0;
        Class<?> cur = lvCls;
        while (cur != null && cur != Object.class) {
            count = hookMethods(cur, "drawChatBackgroundElements", 2, listHook, "list_draw_bg");
            if (count > 0) {
                diag("[tile] 动态挂钩列表背景绘制 " + cur.getName() + " (x" + count + ")");
                break;
            }
            cur = cur.getSuperclass();
        }
        if (count <= 0) {
            cur = lvCls;
            while (cur != null && cur != Object.class) {
                count = hookMethods(cur, "drawChatBackgroundElements", 1, listHook, "list_draw_bg");
                if (count > 0) {
                    diag("[tile] 动态挂钩列表背景绘制(1参) " + cur.getName() + " (x" + count + ")");
                    break;
                }
                cur = cur.getSuperclass();
            }
        }
        if (count > 0) {
            invalidateListAndChildren(lv);
        }
    }

    private static void registerChatRefs(Object fragment, Object contentView) {
        if (fragment == null || contentView == null || fChatList == null) {
            return;
        }
        try {
            Object lv = fChatList.get(fragment);
            if (lv != null) {
                synchronized (lvToFrag) {
                    lvToFrag.put(lv, new WeakReference<>(fragment));
                }
                ensureListHooked(lv);
            }
        } catch (Throwable ignored) {
        }
    }

    private static TileEntry resolveFallbackFrame(View cell, float[] outBaseXY) {
        try {
            Object lvObj = cell.getParent();
            if (!(lvObj instanceof View)) {
                return null;
            }
            ensureListHooked(lvObj);
            View lv = (View) lvObj;
            Object cv = lv.getParent();
            TileEntry entry = ensureEntry(cv);
            if (entry == null || entry.bg == null) {
                return null;
            }
            float tx = fTx != null ? fTx.getFloat(cv) : 0f;
            float ty = fTy != null ? fTy.getFloat(cv) : 0f;
            int bty = fBty != null ? fBty.getInt(cv) : 0;
            float ox = tx - entry.baseTx;
            float oy = (ty + bty) - (entry.baseTy + entry.baseBty);
            outBaseXY[0] = entry.bg.getX() + ox - lv.getX();
            outBaseXY[1] = entry.bg.getY() + oy - lv.getY();
            return entry;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final float[] FALLBACK_XY = new float[2];

    private static long computeShapeSig(Object drawable) {
        int bits = 0;
        int ovRad = 0;
        int ovRndBits = 0;
        int bubRad = 0;
        try {
            if (fMdTopNear != null && fMdTopNear.getBoolean(drawable)) bits |= 1;
            if (fMdBottomNear != null && fMdBottomNear.getBoolean(drawable)) bits |= 2;
            if (fMdBotButtons != null && fMdBotButtons.getBoolean(drawable)) bits |= 4;
            if (fMdDrawFull != null && fMdDrawFull.getBoolean(drawable)) bits |= 8;
            if (fMdOvRadius != null) ovRad = fMdOvRadius.getInt(drawable);
            if (fMdOvRounding != null) ovRndBits = Float.floatToRawIntBits(fMdOvRounding.getFloat(drawable));
            if (fScBubbleRadius != null) bubRad = fScBubbleRadius.getInt(null);
        } catch (Throwable ignored) {
        }
        long hi = (bits & 0xFL) | ((bubRad & 0xFFL) << 4) | ((ovRad & 0xFFFFFL) << 12);
        return (hi << 32) ^ (ovRndBits & 0xFFFFFFFFL);
    }

    // ---------------- Public API (called from Python wrapper) ----------------

    public static synchronized boolean install(boolean initEnabled, boolean initBubbleFrost) {
        if (installed) {
            uninstall();
        }
        enabled = initEnabled;
        bubbleFrost = initBubbleFrost;
        installedMap.clear();
        synchronized (diagLines) {
            diagLines.clear();
            diagLines.add("[CORE] 原生 Java DEX 引擎启动 (SDK=" + Build.VERSION.SDK_INT + ")");
        }
        synchronized (diagOnceKeys) {
            diagOnceKeys.clear();
        }
        synchronized (hookedListClasses) {
            hookedListClasses.clear();
        }

        topbarCount = 0;
        providerHits = 0;
        tintHits = 0;
        barClearCount = 0;
        bubbleHits = 0;
        factoryHits = 0;
        tileHits = 0;
        tileRebuilds = 0;
        pathCacheHits = 0L;
        pathCacheMisses = 0L;
        tileBuiltLogged = false;
        chatBlurNativeOk = false;
        liteFieldPatched = false;
        perfWindowStartNs = 0L;
        perfWindowNs = 0L;
        perfWindowCalls = 0;
        perfLastWindowNs = 0L;
        perfPeakWindowNs = 0L;
        perfLastWindowCalls = 0;
        perfPeakWindowCalls = 0;

        // Resolve classes & cached reflection handles
        clsBbd = findClass("org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable");
        clsBbdRn = findClass("org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawableRenderNode");
        Class<?> clsFactory = findClass("org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory");
        Class<?> clsImpl = findClass("org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable$Impl");
        Class<?> clsImplRn = findClass("org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable$ImplRenderNode");
        Class<?> clsProvider = findClass("org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl");
        Class<?> clsActionBar = findClass("org.telegram.ui.ActionBar.ActionBar");
        Class<?> clsChatActivity = findClass("org.telegram.ui.ChatActivity");
        Class<?> clsSharedConfig = findClass("org.telegram.messenger.SharedConfig");
        Class<?> clsSnfl = findClass("org.telegram.ui.Components.SizeNotifierFrameLayout");
        Class<?> clsCmc = findClass("org.telegram.ui.Cells.ChatMessageCell");
        Class<?> clsMd = findClass("org.telegram.ui.ActionBar.MessageDrawable");
        Class<?> clsPdp = findClass("org.telegram.ui.ActionBar.MessageDrawable$PathDrawParams");
        Class<?> clsAu = findClass("org.telegram.messenger.AndroidUtilities");

        fBgColor = findField(clsBbd, "backgroundColor");
        fRnInvalidated = findField(clsBbdRn, "renderNodeInvalidated");
        fBbdRenderNodeImpl = findField(clsBbd, "renderNodeImpl");
        mImplOnColorsChanged = findMethod(clsImpl, "onColorsChanged", 0);
        fAbBlur = findField(clsActionBar, "blurredBackground");

        mChatGetActionBar = findMethod(clsChatActivity, "getActionBar", 0);
        mChatGetFragmentView = findMethod(clsChatActivity, "getFragmentView", 0);
        mAbSetDrawBlurBg = findMethod(clsActionBar, "setDrawBlurBackground", 1);
        mAuMakeBlurBitmap = findMethodExact(clsAu, "makeBlurBitmap", View.class, float.class, int.class);
        if (clsPdp != null) {
            mMdDrawCached3 = findMethodExact(clsMd, "drawCached", Canvas.class, clsPdp, Paint.class);
        }
        mMdDraw2 = findMethodExact(clsMd, "draw", Canvas.class, Paint.class);

        fChatList = findField(clsChatActivity, "chatListView");
        fPullOff = findField(clsChatActivity, "pullingDownOffset");
        fDrawLvYoff = findField(clsChatActivity, "drawingChatListViewYoffset");

        fBgView = findField(clsSnfl, "backgroundView");
        fBgDrawable = findField(clsSnfl, "backgroundDrawable");
        fTx = findField(clsSnfl, "translationX");
        fTy = findField(clsSnfl, "translationY");
        fBty = findField(clsSnfl, "backgroundTranslationY");
        fBottomClip = findField(clsSnfl, "bottomClip");
        fThemeAnim = findField(clsSnfl, "themeAnimationValue");
        fSkipBg = findField(clsSnfl, "skipBackgroundDrawing");
        fDrawingBlur = findField(clsSnfl, "drawingBlur");

        fCanBgParent = findField(clsCmc, "canDrawBackgroundInParent");
        fCurMsg = findField(clsCmc, "currentMessageObject");
        fCurGroup = findField(clsCmc, "currentMessagesGroup");
        fTransYOff = findField(clsCmc, "transitionYOffsetForDrawables");

        fMdIsSelected = findField(clsMd, "isSelected");
        fMdTopNear = findField(clsMd, "isTopNear");
        fMdBottomNear = findField(clsMd, "isBottomNear");
        fMdBotButtons = findField(clsMd, "botButtonsBottom");
        fMdDrawFull = findField(clsMd, "drawFullBubble");
        fMdOvRadius = findField(clsMd, "overrideRoundRadius");
        fMdOvRounding = findField(clsMd, "overrideRounding");
        fScBubbleRadius = findField(clsSharedConfig, "bubbleRadius");
        fPdpLastRect = findField(clsPdp, "lastRect");

        // 1) LiteMode: field patch + loadPreference/setAllFlags (0 hot-path hooks!)
        initLiteMode();

        // 2) SharedConfig.chatBlurEnabled: skip hook completely when canBlurChat() is already true!
        if (clsSharedConfig != null) {
            boolean canBlur = false;
            try {
                Method mCanBlur = findMethod(clsSharedConfig, "canBlurChat", 0);
                if (mCanBlur != null) {
                    Object res = mCanBlur.invoke(null);
                    canBlur = Boolean.TRUE.equals(res);
                }
            } catch (Throwable ignored) {
            }
            if (canBlur && liteFieldPatched) {
                chatBlurNativeOk = true;
                installedMap.put("chat_blur", "原生放行(0钩)");
            } else {
                hookMethods(clsSharedConfig, "chatBlurEnabled", 0, new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        if (enabled) {
                            param.setResult(Boolean.TRUE);
                        }
                    }
                }, "chat_blur");
            }
        }

        // 3) blur3 Liquid Glass + Tint (updateColors ONLY — 0 per-frame draw() hooks!)
        if (clsBbd != null) {
            hookMethods(clsBbd, "isLiquidGlassEffectEnabled", 0, new XC_MethodHook() {
                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    if (enabled) {
                        param.setResult(Boolean.TRUE);
                    }
                }
            }, "builtin_effect_enabled");

            hookMethods(clsBbd, "updateColors", 0, new XC_MethodHook() {
                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    Object d = param.thisObject;
                    if (d == null || fBgColor == null) {
                        return;
                    }
                    try {
                        int c = fBgColor.getInt(d);
                        synchronized (bbdOrigColors) {
                            bbdOrigColors.put(d, c);
                        }
                        if (!enabled || c == 0) {
                            return;
                        }
                        int a = (c >>> 24) & 0xFF;
                        if (a <= 100) {
                            return;
                        }
                        fBgColor.setInt(d, (c & 0x00FFFFFF) | 0x64000000);
                        if (fRnInvalidated != null && clsBbdRn != null && clsBbdRn.isInstance(d)) {
                            fRnInvalidated.setBoolean(d, true);
                        }
                        if (fBbdRenderNodeImpl != null && mImplOnColorsChanged != null) {
                            Object impl = fBbdRenderNodeImpl.get(d);
                            if (impl != null) {
                                mImplOnColorsChanged.invoke(impl);
                            }
                        }
                        tintHits++;
                        if (tintHits == 1) {
                            diag("[tint] 玻璃 tint 已在 updateColors 压到 100（零 draw 热钩）");
                        }
                    } catch (Throwable t) {
                        diagOnce("tint", "[!!] updateColors tint: " + t);
                    }
                }
            }, "tint_update_bbd");
        }

        if (clsFactory != null) {
            hookMethods(clsFactory, "setLiquidGlassEffectAllowed", 1, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    if (enabled && param.args != null && param.args.length > 0) {
                        param.args[0] = Boolean.TRUE;
                        factoryHits++;
                    }
                }
            }, "factory_effect_allowed");
        }

        XC_MethodHook forceTrueArg0 = new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                if (enabled && param.args != null && param.args.length > 0) {
                    param.args[0] = Boolean.TRUE;
                }
            }
        };
        if (clsImpl != null) {
            hookMethods(clsImpl, "setLiquidGlassEnabled", 1, forceTrueArg0, "impl_glass_enabled");
        }
        if (clsImplRn != null) {
            hookMethods(clsImplRn, "setLiquidGlassEnabled", 1, forceTrueArg0, "implrn_glass_enabled");
        }

        // 4) Pill tint: hook only 2-arg checkBlurEnabled(int, ResourcesProvider) (1-arg delegates to 2-arg)
        if (clsProvider != null) {
            int p2 = hookMethods(clsProvider, "checkBlurEnabled", 2, new XC_MethodHook() {
                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    if (!enabled) {
                        return;
                    }
                    param.setResult(Boolean.FALSE);
                    providerHits++;
                    if (providerHits == 1) {
                        diag("[provider] 药丸 tint 已回半透明分支");
                    }
                }
            }, "provider_blur_off");
            if (p2 == 0) {
                hookMethods(clsProvider, "checkBlurEnabled", -1, new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        if (enabled) {
                            param.setResult(Boolean.FALSE);
                            providerHits++;
                        }
                    }
                }, "provider_blur_off");
            }
        }

        // 5) ActionBar clear solid background (only when background != null)
        if (clsActionBar != null) {
            hookMethods(clsActionBar, "setBackgroundColor", 1, new XC_MethodHook() {
                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    if (!enabled || fAbBlur == null) {
                        return;
                    }
                    Object abObj = param.thisObject;
                    if (!(abObj instanceof View)) {
                        return;
                    }
                    try {
                        View ab = (View) abObj;
                        if (fAbBlur.getBoolean(ab) && ab.getBackground() != null) {
                            ab.setBackground(null);
                            barClearCount++;
                            if (barClearCount == 1) {
                                diag("[bar] 顶栏实色底已清掉");
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "action_bar_color");
        }

        // 6) ChatActivity lifecycle (no blind blur rebuild on every onResume!)
        if (clsChatActivity != null) {
            hookMethods(clsChatActivity, "createView", 1, new XC_MethodHook() {
                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    if (!enabled) {
                        return;
                    }
                    try {
                        Object frag = param.thisObject;
                        Object contentView = param.getResult();
                        if (frag == null || contentView == null) {
                            return;
                        }
                        if (mChatGetActionBar != null && mAbSetDrawBlurBg != null) {
                            Object ab = mChatGetActionBar.invoke(frag);
                            if (ab != null) {
                                mAbSetDrawBlurBg.invoke(ab, contentView);
                                topbarCount++;
                                if (topbarCount == 1) {
                                    diag("[topbar] 顶栏模糊已接上");
                                }
                            }
                        }
                        registerChatRefs(frag, contentView);
                    } catch (Throwable t) {
                        diagOnce("chat_cv", "[!!] chat_create_view: " + t);
                    }
                }
            }, "chat_create_view");

            hookMethods(clsChatActivity, "onResume", 0, new XC_MethodHook() {
                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    if (!enabled || mChatGetFragmentView == null) {
                        return;
                    }
                    try {
                        Object frag = param.thisObject;
                        if (frag == null) {
                            return;
                        }
                        Object fv = mChatGetFragmentView.invoke(frag);
                        if (fv != null) {
                            registerChatRefs(frag, fv);
                            if (bubbleFrost && Thread.currentThread() == MAIN_THREAD && !entries.containsKey(fv)) {
                                ensureEntry(fv);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "chat_resume");

            hookMethods(clsChatActivity, "onFragmentDestroy", 0, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object frag = param.thisObject;
                        if (frag == null) {
                            return;
                        }
                        if (fChatList != null) {
                            Object lv = fChatList.get(frag);
                            if (lv != null) {
                                synchronized (lvToFrag) {
                                    lvToFrag.remove(lv);
                                }
                            }
                        }
                        if (mChatGetFragmentView != null) {
                            Object fv = mChatGetFragmentView.invoke(frag);
                            if (fv != null) {
                                TileEntry old = entries.remove(fv);
                                if (old != null) {
                                    old.recycle();
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "chat_destroy");
        }

        // 7) SizeNotifierFrameLayout wallpaper update -> mark rebuild only when wallpaper actually changes
        if (clsSnfl != null) {
            XC_MethodHook bgChangeCb = new XC_MethodHook() {
                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    if (Thread.currentThread() != MAIN_THREAD) {
                        return;
                    }
                    TileEntry entry = entries.get(param.thisObject);
                    if (entry != null) {
                        entry.needRebuild = true;
                    }
                }
            };
            hookMethods(clsSnfl, "onUpdateBackgroundDrawable", 1, bgChangeCb, "snfl_bg_update");
            hookMethods(clsSnfl, "setBackgroundImage", 2, bgChangeCb, "snfl_set_bg");
        }

        // 8) MessageDrawable: before-hook setAlpha (zero flip-flop!) + path-cached drawCached
        if (clsMd != null) {
            hookMethods(clsMd, "setAlpha", 1, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    if (!enabled || param.args == null || param.args.length == 0) {
                        return;
                    }
                    Object a0 = param.args[0];
                    if (a0 instanceof Integer) {
                        int raw = (Integer) a0;
                        if (raw > 0) {
                            int target = (raw * BUBBLE_MAX_ALPHA) / 255;
                            if (target < raw) {
                                param.args[0] = (target >= 0 && target < INT_CACHE.length) ? INT_CACHE[target] : target;
                                bubbleHits++;
                            }
                        }
                    }
                }
            }, "bubble_alpha");

            hookMethods(clsMd, "drawCached", 2, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    if (inFrostDraw || !enabled || !bubbleFrost || ctxDepth <= 0
                            || Thread.currentThread() != MAIN_THREAD) {
                        return;
                    }
                    int top = ctxDepth - 1;
                    if (top >= MAX_STACK_DEPTH) {
                        return;
                    }
                    TileEntry entry = ctxEntry[top];
                    if (entry == null || entry.bmp == null || entry.bmp.isRecycled()) {
                        return;
                    }
                    Object drawable = param.thisObject;
                    if (!(drawable instanceof Drawable)) {
                        return;
                    }
                    Object firstD = ctxFirstDrawable[top];
                    if (firstD != null && firstD != drawable) {
                        try {
                            if (fMdIsSelected == null || fMdIsSelected.getBoolean(drawable)) {
                                return;
                            }
                        } catch (Throwable ignored) {
                            return;
                        }
                    }
                    Object[] args = param.args;
                    if (args == null || args.length == 0 || !(args[0] instanceof Canvas)) {
                        return;
                    }
                    Canvas canvas = (Canvas) args[0];
                    Object pathParams = args.length > 1 ? args[1] : null;

                    long t0 = System.nanoTime();
                    try {
                        int curA = ((Drawable) drawable).getAlpha();
                        if (curA <= 0) {
                            return;
                        }
                        int frostA = curA >= BUBBLE_MAX_ALPHA ? 255 : (curA * 255) / BUBBLE_MAX_ALPHA;
                        if (frostA > 255) {
                            frostA = 255;
                        }
                        float tx = ctxTx[top];
                        float ty = ctxTy[top];
                        Object cell = ctxCell[top];
                        if (cell != null && fTransYOff != null) {
                            float tyOff = fTransYOff.getFloat(cell);
                            if (tyOff != 0f) {
                                ty -= tyOff;
                            }
                        }

                        Matrix mat = entry.matrix;
                        mat.setScale(BLUR_DOWNSCALE, BLUR_DOWNSCALE);
                        mat.postTranslate(tx, ty);
                        entry.shader.setLocalMatrix(mat);
                        Paint paint = entry.paint;
                        if (entry.lastAlpha != frostA) {
                            paint.setAlpha(frostA);
                            entry.lastAlpha = frostA;
                        }
                        ctxFirstDrawable[top] = drawable;

                        inFrostDraw = true;
                        try {
                            if (pathParams != null && mMdDrawCached3 != null) {
                                long sigVal = computeShapeSig(drawable);
                                PathSig ps = pathSigMap.get(pathParams);
                                if (ps == null) {
                                    ps = new PathSig();
                                    ps.lastDrawable = drawable;
                                    ps.shapeSig = sigVal;
                                    pathSigMap.put(pathParams, ps);
                                    if (fPdpLastRect != null) {
                                        Rect lr = (Rect) fPdpLastRect.get(pathParams);
                                        if (lr != null) {
                                            lr.setEmpty();
                                        }
                                    }
                                    pathCacheMisses++;
                                } else if (ps.lastDrawable != drawable || ps.shapeSig != sigVal) {
                                    ps.lastDrawable = drawable;
                                    ps.shapeSig = sigVal;
                                    if (fPdpLastRect != null) {
                                        Rect lr = (Rect) fPdpLastRect.get(pathParams);
                                        if (lr != null) {
                                            lr.setEmpty();
                                        }
                                    }
                                    pathCacheMisses++;
                                } else {
                                    pathCacheHits++;
                                }
                                DRAW_ARGS_3[0] = canvas;
                                DRAW_ARGS_3[1] = pathParams;
                                DRAW_ARGS_3[2] = paint;
                                mMdDrawCached3.invoke(drawable, DRAW_ARGS_3);
                            } else if (mMdDraw2 != null) {
                                pathCacheMisses++;
                                DRAW_ARGS_2[0] = canvas;
                                DRAW_ARGS_2[1] = paint;
                                mMdDraw2.invoke(drawable, DRAW_ARGS_2);
                            }
                        } finally {
                            DRAW_ARGS_3[0] = null;
                            DRAW_ARGS_3[1] = null;
                            DRAW_ARGS_3[2] = null;
                            DRAW_ARGS_2[0] = null;
                            DRAW_ARGS_2[1] = null;
                            inFrostDraw = false;
                        }
                        tileHits++;
                        if (tileHits == 1) {
                            diag("[tile] 原生 Java + Path 缓存子像素气泡磨砂已接上");
                        }
                    } catch (Throwable t) {
                        diagOnce("paste", "[tile!!] 气泡磨砂绘制异常: " + t);
                    } finally {
                        recordMainNs(System.nanoTime() - t0);
                    }
                }
            }, "md_draw_cached");
        }

        // 9) ChatMessageCell: parent draw + cell context + grouped album background
        if (clsCmc != null) {
            hookMethods(clsCmc, "drawBackgroundInParent", 0, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    if (enabled && bubbleFrost && shouldDrawInParent(param.thisObject)) {
                        param.setResult(Boolean.TRUE);
                    }
                }
            }, "bg_in_parent");

            hookMethods(clsCmc, "drawBackgroundInternal", 2, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    if (Thread.currentThread() != MAIN_THREAD) {
                        return;
                    }
                    int d = ctxDepth;
                    if (d < MAX_STACK_DEPTH) {
                        ctxEntry[d] = null;
                        ctxCell[d] = null;
                        ctxFirstDrawable[d] = null;
                    }
                    ctxDepth = d + 1;
                    if (!enabled || !bubbleFrost || d >= MAX_STACK_DEPTH) {
                        return;
                    }
                    long t0 = System.nanoTime();
                    try {
                        if (isDrawingBlur()) {
                            return;
                        }
                        Object cellObj = param.thisObject;
                        Object[] args = param.args;
                        if (!(cellObj instanceof View) || args == null || args.length == 0) {
                            return;
                        }
                        boolean fromParent = args.length > 1 && Boolean.TRUE.equals(args[1]);
                        if (!fromParent && shouldDrawInParent(cellObj)) {
                            return;
                        }
                        View cell = (View) cellObj;
                        TileEntry entry;
                        float baseX;
                        float baseY;
                        int fd = frameDepth - 1;
                        if (fd >= 0 && fd < MAX_STACK_DEPTH && frameEntry[fd] != null) {
                            entry = frameEntry[fd];
                            baseX = frameBaseX[fd];
                            baseY = frameBaseY[fd];
                        } else {
                            entry = resolveFallbackFrame(cell, FALLBACK_XY);
                            if (entry == null) {
                                return;
                            }
                            baseX = FALLBACK_XY[0];
                            baseY = FALLBACK_XY[1];
                        }
                        ctxEntry[d] = entry;
                        ctxTx[d] = baseX - cell.getX();
                        ctxTy[d] = baseY - cell.getY() - cell.getPaddingTop();
                        ctxCell[d] = cell;
                        ctxFirstDrawable[d] = null;
                    } catch (Throwable t) {
                        diagOnce("bgint", "[tile!!] drawBackgroundInternal 异常: " + t);
                    } finally {
                        recordMainNs(System.nanoTime() - t0);
                    }
                }

                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    if (Thread.currentThread() != MAIN_THREAD) {
                        return;
                    }
                    if (ctxDepth > 0) {
                        ctxDepth--;
                        if (ctxDepth < MAX_STACK_DEPTH) {
                            ctxEntry[ctxDepth] = null;
                            ctxCell[ctxDepth] = null;
                            ctxFirstDrawable[ctxDepth] = null;
                        }
                    }
                }
            }, "tile_paste");

            hookMethods(clsCmc, "drawBackground", 9, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    if (Thread.currentThread() != MAIN_THREAD) {
                        return;
                    }
                    int d = ctxDepth;
                    if (d < MAX_STACK_DEPTH) {
                        ctxEntry[d] = null;
                        ctxCell[d] = null;
                        ctxFirstDrawable[d] = null;
                    }
                    ctxDepth = d + 1;
                    if (!enabled || !bubbleFrost || d >= MAX_STACK_DEPTH) {
                        return;
                    }
                    long t0 = System.nanoTime();
                    try {
                        if (isDrawingBlur()) {
                            return;
                        }
                        Object cellObj = param.thisObject;
                        if (!(cellObj instanceof View)) {
                            return;
                        }
                        TileEntry entry;
                        float baseX;
                        float baseY;
                        int fd = frameDepth - 1;
                        if (fd >= 0 && fd < MAX_STACK_DEPTH && frameEntry[fd] != null) {
                            entry = frameEntry[fd];
                            baseX = frameBaseX[fd];
                            baseY = frameBaseY[fd];
                        } else {
                            entry = resolveFallbackFrame((View) cellObj, FALLBACK_XY);
                            if (entry == null) {
                                return;
                            }
                            baseX = FALLBACK_XY[0];
                            baseY = FALLBACK_XY[1];
                        }
                        ctxEntry[d] = entry;
                        ctxTx[d] = baseX;
                        ctxTy[d] = baseY;
                        ctxCell[d] = null;
                        ctxFirstDrawable[d] = null;
                    } catch (Throwable t) {
                        diagOnce("bggrp", "[tile!!] drawBackground 分组异常: " + t);
                    } finally {
                        recordMainNs(System.nanoTime() - t0);
                    }
                }

                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    if (Thread.currentThread() != MAIN_THREAD) {
                        return;
                    }
                    if (ctxDepth > 0) {
                        ctxDepth--;
                        if (ctxDepth < MAX_STACK_DEPTH) {
                            ctxEntry[ctxDepth] = null;
                            ctxCell[ctxDepth] = null;
                            ctxFirstDrawable[ctxDepth] = null;
                        }
                    }
                }
            }, "tile_group");
        }

        installed = true;
        diag("[CORE] 安装完成，共 " + unhooks.size() + " 个原生 Java Hook: " + installedMap);
        return true;
    }

    public static synchronized void setEnabled(boolean val) {
        enabled = val;
        if (liteFieldPatched) {
            if (val) {
                applyLiteFields();
            } else {
                restoreLiteFields();
            }
        }
        refreshAllTrackedBbds();
        invalidateAllLists();
    }

    public static synchronized void setBubbleFrost(boolean val) {
        bubbleFrost = val;
        invalidateAllLists();
    }

    public static synchronized void uninstall() {
        List<XC_MethodHook.Unhook> copy;
        synchronized (LOCK) {
            copy = new ArrayList<>(unhooks);
            unhooks.clear();
        }
        for (XC_MethodHook.Unhook u : copy) {
            try {
                u.unhook();
            } catch (Throwable ignored) {
            }
        }
        enabled = false;
        if (liteFieldPatched) {
            restoreLiteFields();
        }
        refreshAllTrackedBbds();
        synchronized (bbdOrigColors) {
            bbdOrigColors.clear();
        }
        synchronized (hookedListClasses) {
            hookedListClasses.clear();
        }
        frameDepth = 0;
        ctxDepth = 0;
        inFrostDraw = false;
        for (int i = 0; i < MAX_STACK_DEPTH; i++) {
            frameEntry[i] = null;
            ctxEntry[i] = null;
            ctxCell[i] = null;
            ctxFirstDrawable[i] = null;
        }
        pathSigMap.clear();
        final List<TileEntry> oldEntries = new ArrayList<>(entries.values());
        entries.clear();
        final List<Object> lvs;
        synchronized (lvToFrag) {
            lvs = new ArrayList<>(lvToFrag.keySet());
            lvToFrag.clear();
        }
        Runnable cleanupUi = new Runnable() {
            @Override
            public void run() {
                for (TileEntry e : oldEntries) {
                    e.recycle();
                }
                for (Object lv : lvs) {
                    invalidateListAndChildren(lv);
                }
            }
        };
        if (Thread.currentThread() == MAIN_THREAD) {
            cleanupUi.run();
        } else {
            new Handler(Looper.getMainLooper()).post(cleanupUi);
        }
        installed = false;
    }

    public static String getStatusJson() {
        StringBuilder sb = new StringBuilder(256);
        double lastMs = perfLastWindowNs / 1000000.0;
        double peakMs = perfPeakWindowNs / 1000000.0;
        long totalPath = pathCacheHits + pathCacheMisses;
        double pathRate = totalPath > 0 ? (pathCacheHits * 100.0 / totalPath) : 0.0;
        sb.append("installed=").append(installed)
          .append("\nhooks=").append(unhooks.size())
          .append("\ntopbar=").append(topbarCount)
          .append("\nbar_clear=").append(barClearCount)
          .append("\nprovider=").append(providerHits)
          .append("\ntint=").append(tintHits)
          .append("\nfactory=").append(factoryHits)
          .append("\nbubble=").append(bubbleHits)
          .append("\ntile=").append(tileHits)
          .append("\nrebuilds=").append(tileRebuilds)
          .append("\nchat_blur_native=").append(chatBlurNativeOk)
          .append("\nlite_patched=").append(liteFieldPatched)
          .append("\nperf_last_ms=").append(String.format(Locale.US, "%.2f", lastMs))
          .append("\nperf_peak_ms=").append(String.format(Locale.US, "%.2f", peakMs))
          .append("\nperf_last_calls=").append(perfLastWindowCalls)
          .append("\nperf_peak_calls=").append(perfPeakWindowCalls)
          .append("\npath_hits=").append(pathCacheHits)
          .append("\npath_misses=").append(pathCacheMisses)
          .append("\npath_rate=").append(String.format(Locale.US, "%.1f", pathRate));
        for (Map.Entry<String, String> e : installedMap.entrySet()) {
            sb.append("\nhook.").append(e.getKey()).append("=").append(e.getValue());
        }
        return sb.toString();
    }

    public static String getDiagText() {
        StringBuilder sb = new StringBuilder();
        synchronized (diagLines) {
            for (String s : diagLines) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(s);
            }
        }
        return sb.toString();
    }
}
