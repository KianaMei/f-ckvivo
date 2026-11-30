package dev.ganvivo.vivoworkbench;

import android.content.Context;
import android.content.res.XmlResourceParser;
import android.inputmethodservice.InputMethodService;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.InputConnection;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * vivo 输入法 Pro（com.vivo.ai.ime.nex，仅主进程）行为增强（兼容 3.9.5.2611252 / 3.9.5.2611202 / 3.9.3 多 Profile）：
 * 1. 英文 26 键 M 的 label_secondary 从 "\" 改为 "/"；
 * 2. 顶部工具栏从 5 槽放宽到 6 槽，常驻“文本编辑”且解除第三方输入框置灰；
 * 3. 文本编辑触控板在第三方输入框接管发送标准 DPAD 方向键与长按选字。
 * 由原 vivo-ime 0.2.3 同步迁移至 libxposed API 102，运行期开关：
 *   settings put global ganvivo_ime_enabled 1 / 0
 */
final class VivoImeHooks {

    private static final int KEYCODE_M = 41;
    private static final int MAX_TOP_TOOLS = 6;
    private static final String TYPE_TEXT_EDITOR = "TEXT_EDITOR";

    private static final class KeyLabelProfile {
        final String label;
        final String parserClass;
        final String parseMethod;
        final String keyClass;
        final String keycodeField;
        final String secondaryField;

        KeyLabelProfile(String label, String parserClass, String parseMethod,
                String keyClass, String keycodeField, String secondaryField) {
            this.label = label;
            this.parserClass = parserClass;
            this.parseMethod = parseMethod;
            this.keyClass = keyClass;
            this.keycodeField = keycodeField;
            this.secondaryField = secondaryField;
        }
    }

    private static final class ToolBarProfile {
        final String label;
        final String toolClass;
        final String dataClass;
        final String typeField;
        final String occupyField;
        final String locationField;
        final String isTopToolMethod;
        final String isSupportedMethod;
        final String composeTopMethod;
        final String fullTopMethod;

        ToolBarProfile(String label, String toolClass, String dataClass,
                String typeField, String occupyField, String locationField,
                String isTopToolMethod, String isSupportedMethod,
                String composeTopMethod, String fullTopMethod) {
            this.label = label;
            this.toolClass = toolClass;
            this.dataClass = dataClass;
            this.typeField = typeField;
            this.occupyField = occupyField;
            this.locationField = locationField;
            this.isTopToolMethod = isTopToolMethod;
            this.isSupportedMethod = isSupportedMethod;
            this.composeTopMethod = composeTopMethod;
            this.fullTopMethod = fullTopMethod;
        }
    }

    private static final class TouchBarCacheProfile {
        final String label;
        final String cacheClass;
        final String icGetter;
        final String typeSupportField;
        final String typeEnableField;
        final String isSupportMethod;

        TouchBarCacheProfile(String label, String cacheClass, String icGetter,
                String typeSupportField, String typeEnableField, String isSupportMethod) {
            this.label = label;
            this.cacheClass = cacheClass;
            this.icGetter = icGetter;
            this.typeSupportField = typeSupportField;
            this.typeEnableField = typeEnableField;
            this.isSupportMethod = isSupportMethod;
        }
    }

    private static final KeyLabelProfile[] KEY_LABEL_PROFILES = {
        new KeyLabelProfile("3.9.5.2611252", "zg.b", "f", "tc.f", "keycode", "g"),
        new KeyLabelProfile("3.9.5", "ah.b", "f", "uc.f", "keycode", "g"),
        new KeyLabelProfile("3.9.3", "ch.a", "f", "yc.d", "keycode", "g"),
    };

    private static final ToolBarProfile[] TOOLBAR_PROFILES = {
        new ToolBarProfile("3.9.5.2611252", "aj.g", "aj.b", "d", "p", "q", "h", "p", "q", "v"),
        new ToolBarProfile("3.9.5", "bj.f", "bj.a", "d", "p", "q", "h", "p", "q", "v"),
        new ToolBarProfile("3.9.3", "dj.e", "dj.b", "b", "n", "o", "m", "u", "r", "w"),
    };

    private static final TouchBarCacheProfile[] TOUCHBAR_CACHE_PROFILES = {
        new TouchBarCacheProfile("3.9.5.2611252", "nl.t", "a", "b", "c", "c"),
        new TouchBarCacheProfile("3.9.5", "ol.q", "a", "b", "c", "c"),
        new TouchBarCacheProfile("3.9.3", "pl.v", "a", "b", "c", "c"),
    };

    private static Field sKeycodeField;
    private static Field sSecondaryField;
    private static Field sTypeField;
    private static Field sLocationField;
    private static Field sOccupyField;
    private static Method sIsTopToolMethod;
    private static Method sIsSupportedMethod;

    private static Method sImeInputConnection;
    private static View sPadView;
    private static boolean sPadActive;
    private static boolean sPadMoved;
    private static boolean sPadSelecting;
    private static float sPadDownX;
    private static float sPadDownY;
    private static float sPadLastX;
    private static float sPadLastY;
    private static float sPadAccX;
    private static float sPadAccY;

    private static final Runnable LONG_PRESS = new Runnable() {
        @Override
        public void run() {
            if (sPadActive && !sPadMoved) {
                sPadSelecting = true;
                View v = sPadView;
                if (v != null) {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                }
            }
        }
    };

    private VivoImeHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        int installed = 0;
        try {
            installed += hookKeyLabels(module, cl);
        } catch (Throwable t) {
            Logx.w("VivoIme: key label hook skipped", t);
        }
        try {
            installed += hookTopToolBar(module, cl);
        } catch (Throwable t) {
            Logx.w("VivoIme: toolbar hook skipped", t);
        }
        try {
            installed += hookTouchBarEnable(module, cl);
        } catch (Throwable t) {
            Logx.w("VivoIme: touchbar enable hook skipped", t);
        }
        try {
            installed += hookTouchPad(module, cl);
        } catch (Throwable t) {
            Logx.w("VivoIme: touchpad hook skipped", t);
        }
        Logx.i("VivoIme: hooks=" + installed);
        return installed;
    }

    private static final class ResolvedTouchBarCache {
        final TouchBarCacheProfile profile;
        final Method icGetter;
        final Field typeSupport;
        final Field typeEnable;
        final Method isSupport;

        ResolvedTouchBarCache(TouchBarCacheProfile profile, Method icGetter,
                Field typeSupport, Field typeEnable, Method isSupport) {
            this.profile = profile;
            this.icGetter = icGetter;
            this.typeSupport = typeSupport;
            this.typeEnable = typeEnable;
            this.isSupport = isSupport;
        }
    }

    private static ResolvedTouchBarCache resolveTouchBarCache(ClassLoader cl) throws NoSuchMethodException {
        for (TouchBarCacheProfile p : TOUCHBAR_CACHE_PROFILES) {
            try {
                Class<?> cacheClass = Hooks.findClassOrNull(p.cacheClass, cl);
                if (cacheClass == null) {
                    continue;
                }
                Method icGetter = cacheClass.getDeclaredMethod(p.icGetter);
                if (!Modifier.isStatic(icGetter.getModifiers())
                        || !InputConnection.class.isAssignableFrom(icGetter.getReturnType())) {
                    continue;
                }
                Field typeSupport = cacheClass.getDeclaredField(p.typeSupportField);
                Field typeEnable = cacheClass.getDeclaredField(p.typeEnableField);
                if (typeSupport.getType() != boolean.class || typeEnable.getType() != boolean.class) {
                    continue;
                }
                Method isSupport = null;
                for (Method m : cacheClass.getDeclaredMethods()) {
                    Class<?>[] params = m.getParameterTypes();
                    if (p.isSupportMethod.equals(m.getName())
                            && m.getReturnType() == boolean.class
                            && params.length == 2
                            && InputMethodService.class.isAssignableFrom(params[1])) {
                        isSupport = m;
                        break;
                    }
                }
                if (isSupport == null) {
                    continue;
                }
                icGetter.setAccessible(true);
                typeSupport.setAccessible(true);
                typeEnable.setAccessible(true);
                isSupport.setAccessible(true);
                return new ResolvedTouchBarCache(p, icGetter, typeSupport, typeEnable, isSupport);
            } catch (Throwable ignored) {
            }
        }
        throw new NoSuchMethodException("TouchBarCache profile not matched");
    }

    private static int hookTouchPad(XposedModule module, ClassLoader cl) throws Throwable {
        ResolvedTouchBarCache resolved = resolveTouchBarCache(cl);
        sImeInputConnection = resolved.icGetter;
        Class<?> panel = Hooks.findClassOrNull("com.vivo.ai.ime.touchBar.TouchBarPanelView", cl);
        if (panel == null) {
            return 0;
        }
        Method onTouch = Hooks.findMethod(panel, "onTouchEvent", MotionEvent.class);
        Hooks.hook(module, onTouch, chain -> {
            try {
                MotionEvent ev = (MotionEvent) chain.getArgs().get(0);
                View view = (View) chain.getThisObject();
                if (ev == null || view == null) {
                    return chain.proceed();
                }
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    sPadActive = false;
                    if (!FeatureSwitches.isEnabled(view.getContext(), FeatureSwitches.KEY_VIVO_IME)) {
                        return chain.proceed();
                    }
                    InputConnection ic = currentInputConnection();
                    if (ic == null || isVivoNativeField(ic)) {
                        return chain.proceed();
                    }
                    sPadActive = true;
                    sPadView = view;
                    sPadMoved = false;
                    sPadSelecting = false;
                    sPadDownX = sPadLastX = ev.getX();
                    sPadDownY = sPadLastY = ev.getY();
                    sPadAccX = sPadAccY = 0f;
                    view.removeCallbacks(LONG_PRESS);
                    view.postDelayed(LONG_PRESS, 450L);
                    if (view.getParent() != null) {
                        view.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return Boolean.TRUE;
                }
                if (!sPadActive) {
                    return chain.proceed();
                }
                if (action == MotionEvent.ACTION_MOVE) {
                    float density = view.getResources().getDisplayMetrics().density;
                    float x = ev.getX();
                    float y = ev.getY();
                    if (!sPadMoved) {
                        int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
                        if (Math.abs(x - sPadDownX) < slop && Math.abs(y - sPadDownY) < slop) {
                            return Boolean.TRUE;
                        }
                        sPadMoved = true;
                        view.removeCallbacks(LONG_PRESS);
                        sPadLastX = x;
                        sPadLastY = y;
                        return Boolean.TRUE;
                    }
                    sPadAccX += x - sPadLastX;
                    sPadAccY += y - sPadLastY;
                    sPadLastX = x;
                    sPadLastY = y;
                    float stepX = 12f * density;
                    float stepY = 36f * density;
                    InputConnection ic = currentInputConnection();
                    if (ic == null) {
                        return Boolean.TRUE;
                    }
                    int budget = 24;
                    while (Math.abs(sPadAccX) >= stepX && budget-- > 0) {
                        boolean right = sPadAccX > 0;
                        sendArrow(ic, right ? KeyEvent.KEYCODE_DPAD_RIGHT
                                : KeyEvent.KEYCODE_DPAD_LEFT, sPadSelecting);
                        sPadAccX += right ? -stepX : stepX;
                    }
                    while (Math.abs(sPadAccY) >= stepY && budget-- > 0) {
                        boolean down = sPadAccY > 0;
                        sendArrow(ic, down ? KeyEvent.KEYCODE_DPAD_DOWN
                                : KeyEvent.KEYCODE_DPAD_UP, sPadSelecting);
                        sPadAccY += down ? -stepY : stepY;
                    }
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    view.removeCallbacks(LONG_PRESS);
                    sPadActive = false;
                    sPadSelecting = false;
                    sPadView = null;
                }
                return Boolean.TRUE;
            } catch (Throwable ignored) {
                return chain.proceed();
            }
        });
        Logx.i("VivoIme: touchpad hooked (" + resolved.profile.label + "/" + resolved.profile.cacheClass + ")");
        return 1;
    }

    private static InputConnection currentInputConnection() {
        try {
            return (InputConnection) sImeInputConnection.invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isVivoNativeField(InputConnection ic) {
        try {
            Method m = ic.getClass().getMethod("getServedViewType");
            Object r = m.invoke(ic);
            return r instanceof Integer && ((Integer) r).intValue() == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void sendArrow(InputConnection ic, int code, boolean shift) {
        long t = SystemClock.uptimeMillis();
        int meta = shift ? (KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON) : 0;
        int flags = KeyEvent.FLAG_SOFT_KEYBOARD | KeyEvent.FLAG_KEEP_TOUCH_MODE;
        int dev = KeyCharacterMap.VIRTUAL_KEYBOARD;
        if (shift) {
            ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_SHIFT_LEFT, 0, meta, dev, 0, flags));
        }
        ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta, dev, 0, flags));
        ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta, dev, 0, flags));
        if (shift) {
            ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP,
                    KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0, dev, 0, flags));
        }
    }

    private static int hookTouchBarEnable(XposedModule module, ClassLoader cl) throws Throwable {
        final ResolvedTouchBarCache resolved = resolveTouchBarCache(cl);
        final Field typeSupport = resolved.typeSupport;
        final Field typeEnable = resolved.typeEnable;
        final Method original = resolved.isSupport;
        final XposedInterface.Invoker<?, Method> originInvoker =
                module.getInvoker(original).setType(XposedInterface.Invoker.Type.ORIGIN);

        Hooks.hook(module, original, chain -> {
            Object res = chain.proceed();
            try {
                if (!Boolean.FALSE.equals(res) || chain.getThisObject() == null) {
                    return res;
                }
                Context ctx = chain.getArgs().size() > 1 && chain.getArgs().get(1) instanceof Context
                        ? (Context) chain.getArgs().get(1) : null;
                if (!FeatureSwitches.isEnabled(ctx, FeatureSwitches.KEY_VIVO_IME)) {
                    return res;
                }
                Object self = chain.getThisObject();
                boolean oldSupport = typeSupport.getBoolean(self);
                boolean oldEnable = typeEnable.getBoolean(self);
                if (oldSupport && oldEnable) {
                    return res;
                }
                Object again;
                typeSupport.setBoolean(self, true);
                typeEnable.setBoolean(self, true);
                try {
                    again = originInvoker.invoke(self, chain.getArgs().toArray());
                } finally {
                    typeSupport.setBoolean(self, oldSupport);
                    typeEnable.setBoolean(self, oldEnable);
                }
                if (Boolean.TRUE.equals(again)) {
                    return Boolean.TRUE;
                }
            } catch (Throwable ignored) {
            }
            return res;
        });
        Logx.i("VivoIme: touchbar enable hooked (" + resolved.profile.label + "/" + resolved.profile.cacheClass + ")");
        return 1;
    }

    private static int hookKeyLabels(XposedModule module, ClassLoader cl) throws Throwable {
        for (KeyLabelProfile p : KEY_LABEL_PROFILES) {
            try {
                final Class<?> keyClass = Hooks.findClassOrNull(p.keyClass, cl);
                if (keyClass == null) {
                    continue;
                }
                Field fCode = keyClass.getField(p.keycodeField);
                Field fSec = keyClass.getField(p.secondaryField);
                if (fCode.getType() != int.class || fSec.getType() != String.class) {
                    continue;
                }
                Class<?> parser = Hooks.findClassOrNull(p.parserClass, cl);
                if (parser == null) {
                    continue;
                }
                Method parseTarget = null;
                for (Method m : parser.getDeclaredMethods()) {
                    Class<?>[] params = m.getParameterTypes();
                    if (p.parseMethod.equals(m.getName())
                            && params.length == 2
                            && XmlResourceParser.class.isAssignableFrom(params[0])
                            && m.getReturnType() == keyClass) {
                        parseTarget = m;
                        break;
                    }
                }
                if (parseTarget == null) {
                    continue;
                }
                sKeycodeField = fCode;
                sSecondaryField = fSec;
                parseTarget.setAccessible(true);
                Hooks.hook(module, parseTarget, chain -> {
                    Object key = chain.proceed();
                    try {
                        if (key == null || !keyClass.isInstance(key)) {
                            return key;
                        }
                        if (!FeatureSwitches.isEnabled(FeatureSwitches.KEY_VIVO_IME)) {
                            return key;
                        }
                        if (sKeycodeField.getInt(key) != KEYCODE_M) {
                            return key;
                        }
                        Object secondary = sSecondaryField.get(key);
                        if ("\\".equals(secondary)) {
                            sSecondaryField.set(key, "/");
                        }
                    } catch (Throwable ignored) {
                    }
                    return key;
                });
                Logx.i("VivoIme: key label hooked (" + p.label + "/" + p.parserClass + "->" + p.keyClass + ")");
                return 1;
            } catch (Throwable ignored) {
            }
        }
        throw new NoSuchMethodException("KeyLabel profile not matched");
    }

    private static int hookTopToolBar(XposedModule module, ClassLoader cl) throws Throwable {
        for (ToolBarProfile p : TOOLBAR_PROFILES) {
            try {
                final Class<?> toolClass = Hooks.findClassOrNull(p.toolClass, cl);
                if (toolClass == null) {
                    continue;
                }
                Field fType = toolClass.getField(p.typeField);
                Field fLoc = toolClass.getField(p.locationField);
                Field fOcc = toolClass.getField(p.occupyField);
                if (!fType.getType().isEnum()
                        || fLoc.getType() != int.class
                        || fOcc.getType() != boolean.class) {
                    continue;
                }
                @SuppressWarnings({"unchecked", "rawtypes"})
                final Object textEditor = Enum.valueOf((Class) fType.getType(), TYPE_TEXT_EDITOR);
                Constructor<?> ctor = toolClass.getConstructor(fType.getType());
                Method mTop = toolClass.getMethod(p.isTopToolMethod);
                Method mSup = toolClass.getMethod(p.isSupportedMethod);
                if (mTop.getReturnType() != boolean.class || mSup.getReturnType() != boolean.class) {
                    continue;
                }
                Class<?> dataClass = Hooks.findClassOrNull(p.dataClass, cl);
                if (dataClass == null) {
                    continue;
                }
                Method mCompose = dataClass.getDeclaredMethod(p.composeTopMethod, boolean.class);
                Method mFull = dataClass.getDeclaredMethod(p.fullTopMethod);
                if (!List.class.isAssignableFrom(mCompose.getReturnType())
                        || !List.class.isAssignableFrom(mFull.getReturnType())) {
                    continue;
                }

                sTypeField = fType;
                sLocationField = fLoc;
                sOccupyField = fOcc;
                sIsTopToolMethod = mTop;
                sIsSupportedMethod = mSup;
                final Constructor<?> toolCtor = ctor;
                final Method fullMethod = mFull;
                fullMethod.setAccessible(true);
                mCompose.setAccessible(true);

                // 1) 文本编辑“场景支持”放行
                Hooks.hook(module, mSup, chain -> {
                    Object res = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self != null && Boolean.FALSE.equals(res)
                                && FeatureSwitches.isEnabled(FeatureSwitches.KEY_VIVO_IME)
                                && isTextEditor(self)) {
                            return Boolean.TRUE;
                        }
                    } catch (Throwable ignored) {
                    }
                    return res;
                });

                // 2) 常驻文本编辑并清除不可用空白槽位
                Hooks.hook(module, mFull, chain -> {
                    Object res = chain.proceed();
                    try {
                        if (!(res instanceof List) || !FeatureSwitches.isEnabled(FeatureSwitches.KEY_VIVO_IME)) {
                            return res;
                        }
                        @SuppressWarnings("unchecked")
                        List<Object> list = (List<Object>) res;
                        Object found = null;
                        for (Object item : list) {
                            if (item != null && isTextEditor(item)) {
                                sOccupyField.setBoolean(item, true);
                                found = item;
                            }
                        }
                        if (found == null) {
                            Object item = toolCtor.newInstance(textEditor);
                            sOccupyField.setBoolean(item, true);
                            sLocationField.setInt(item, 1);
                            list.add(Math.max(0, list.size() - 1), item);
                        }
                        for (int i = list.size() - 1; i >= 0; i--) {
                            Object item = list.get(i);
                            if (item == null || isTextEditor(item)) {
                                continue;
                            }
                            if (!sOccupyField.getBoolean(item)
                                    || !Boolean.TRUE.equals(sIsSupportedMethod.invoke(item))) {
                                list.remove(i);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return res;
                });

                // 3) 顶部列表截断 5 -> MAX_TOP_TOOLS (6)
                Hooks.hook(module, mCompose, chain -> {
                    Object res = chain.proceed();
                    try {
                        if (!Boolean.FALSE.equals(chain.getArgs().get(0))) {
                            return res;
                        }
                        if (!(res instanceof List) || !FeatureSwitches.isEnabled(FeatureSwitches.KEY_VIVO_IME)) {
                            return res;
                        }
                        List<?> list = (List<?>) res;
                        if (list.size() < 2 || containsSplit(list)) {
                            return res;
                        }
                        if (list.size() - 2 >= MAX_TOP_TOOLS) {
                            return res;
                        }
                        Object full = fullMethod.invoke(chain.getThisObject());
                        if (!(full instanceof List)) {
                            return res;
                        }
                        ArrayList<Object> out = new ArrayList<Object>(list);
                        Object tail = out.remove(out.size() - 1);
                        Set<Object> types = new HashSet<Object>();
                        for (Object item : out) {
                            Object type = item == null ? null : sTypeField.get(item);
                            if (type != null) {
                                types.add(type);
                            }
                        }
                        int visible = 0;
                        for (int i = 1; i < out.size(); i++) {
                            Object item = out.get(i);
                            if (item != null && sOccupyField.getBoolean(item)
                                    && Boolean.TRUE.equals(sIsSupportedMethod.invoke(item))) {
                                visible++;
                            }
                        }
                        for (Object candidate : (List<?>) full) {
                            if (visible >= MAX_TOP_TOOLS) {
                                break;
                            }
                            if (candidate == null || !toolClass.isInstance(candidate)) {
                                continue;
                            }
                            if (!Boolean.TRUE.equals(sIsTopToolMethod.invoke(candidate))) {
                                continue;
                            }
                            if (!Boolean.TRUE.equals(sIsSupportedMethod.invoke(candidate))) {
                                continue;
                            }
                            Object type = sTypeField.get(candidate);
                            if (type == null || types.contains(type)) {
                                continue;
                            }
                            sLocationField.setInt(candidate, 1);
                            out.add(candidate);
                            types.add(type);
                            visible++;
                        }
                        out.add(tail);
                        return out;
                    } catch (Throwable ignored) {
                        return res;
                    }
                });

                Logx.i("VivoIme: toolbar hooked (" + p.label + "/" + p.dataClass + "," + p.toolClass + ")");
                return 3;
            } catch (Throwable ignored) {
            }
        }
        throw new NoSuchMethodException("ToolBar profile not matched");
    }

    private static boolean isTextEditor(Object item) {
        try {
            Object type = sTypeField.get(item);
            return type instanceof Enum && TYPE_TEXT_EDITOR.equals(((Enum<?>) type).name());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean containsSplit(List<?> list) {
        try {
            for (Object item : list) {
                Object type = item == null ? null : sTypeField.get(item);
                if (type instanceof Enum) {
                    String name = ((Enum<?>) type).name();
                    if (name.startsWith("SPLIT")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
