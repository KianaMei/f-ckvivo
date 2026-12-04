package dev.ganvivo.imagingunlocker;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 原厂相机「动态照片锁定常开」（基于 VivoCamera 16.2.1.312 字节码逆向）。
 *
 * 原厂把动态照片（pre_camera_live_photo_ui_state）当成互斥里的弱势方：
 *  - 规则引擎 LivePhotoRuleState.changeState：风格/滤镜/HDR/顶栏 AI 视觉/AI 构图/运动抓拍/人像虚化 等互斥项
 *    一旦开启，多数分支直接 setValue("0", …) 持久化写关，互斥项退出后不会恢复；
 *  - 微距 / 运动抓拍 / 高像素 / CloudyMagic 等按钮在各自点击回调里直接 changeSetting(动态照片, "0")；
 *  - LivePhotoSideButton.updateUI 在 isLoseCamera() 时同样持久化写关。
 * 所有写入（规则引擎、按钮、SettingBusinessProcessor.changeSetting/batchChange、UIListPreference）最终都经过
 * ListPreference.setValue(String, boolean)，该方法是唯一落盘入口。
 *
 * 本类的做法：
 *  1. 钩 ListPreference.setValue：非用户触发的「写 0」降级为 setOverrideValue("0")（临时覆盖，不落盘）；
 *  2. 用户经动态照片按钮/顶栏入口手动开关时照常落盘——手动关仅当次相机进程有效；
 *  3. 互斥项全部退出、动态照片可用时，按用户点击的同一写法自动恢复为开；
 *  4. 只在原厂侧边按钮自身「可见且可点」的状态下恢复，不制造原厂 UI 点不出来的组合。
 */
final class LivePhotoLock {

    private static final String KEY = "pre_camera_live_photo_ui_state";
    private static final String SOFT_KEY = "pre_camera_live_photo_ui_soft_state";
    /** 在互斥名单里、但开启并不会关掉动态照片的项（仅用于别的规则联动）。 */
    private static final List<String> NON_CONFLICT = Arrays.asList("pref_camera_shutter_sound_key");

    private static final long SETTLE_MS = 600L;
    private static final long SOFT_BLOCK_MS = 2500L;
    private static final int BREAKER_TRIPS = 6;
    private static final long BREAKER_WINDOW_MS = 30000L;
    private static final long ENABLE_TTL_MS = 3000L;

    // ---- 以下状态仅在相机主线程读写 ----
    private static boolean sWantsOn = true;
    private static int sUserDepth;
    private static int sRuleDepth;
    private static int sAutoDepth;
    private static String sMasterKey;
    private static long sSoftUntil;
    private static List<Object> sPartners;
    private static WeakReference<Object> sButton;
    private static final Map<Object, Boolean> sMine = new WeakHashMap<Object, Boolean>();
    private static final List<Long> sRestores = new ArrayList<Long>();
    private static boolean sTripped;
    private static boolean sRestorePending;
    private static int sLogged;

    private static Handler sHandler;
    private static final Runnable sRestoreTask = new Runnable() {
        @Override
        public void run() {
            sRestorePending = false;
            maybeRestore();
        }
    };

    private static Field fKey;
    private static Field fSettingManager;
    private static boolean sEnabled;
    private static long sEnabledAt = -1L;

    private LivePhotoLock() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        if (sHandler == null) {
            sHandler = new Handler(Looper.getMainLooper());
        }
        int count = 0;

        // 1. 唯一落盘入口：非用户的「写关」降级为临时覆盖
        Class<?> listPref = Hooks.loadClassOrNull("com.android.camera.setting.preference.ListPreference", cl);
        if (listPref != null) {
            try {
                fKey = findField(listPref, "mKey");
            } catch (Throwable ignored) {
                fKey = null;
            }
            count += hookMethod(module, listPref, "setValue",
                    new Class<?>[] { String.class, boolean.class }, new GuardHooker());
        }

        // 2. 规则引擎上下文：整段 changeState / 触发流程内都视为「自动」
        Class<?> liveRule = Hooks.loadClassOrNull(
                "com.android.camera.setting.rule.states.LivePhotoRuleState", cl);
        if (liveRule != null) {
            count += hookMethod(module, liveRule, "changeState",
                    new Class<?>[] { String.class, int.class, boolean.class, boolean.class },
                    new RuleHooker());
            try {
                Class<?> mutexCfg = Hooks.loadClassOrNull(
                        "com.android.camera.setting.rule.RuleTable$MutexConfig", cl);
                Method cfg = mutexCfg == null ? null
                        : Hooks.findMethodOrNull(liveRule, "_configMutex", mutexCfg, List.class);
                if (cfg != null) {
                    Hooks.hook(module, cfg, new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            Object r = chain.proceed();
                            Object arg = chain.getArg(1);
                            if (arg instanceof List && onMainThread()) {
                                sPartners = new ArrayList<Object>((List<?>) arg);
                            }
                            return r;
                        }
                    });
                    count++;
                }
            } catch (Throwable t) {
                Logx.w("LiveLock: partner capture unavailable", t);
            }
        }
        Class<?> ruleMgr = Hooks.loadClassOrNull("com.android.camera.setting.rule.SettingRuleManager", cl);
        if (ruleMgr != null) {
            ContextHooker rule = new ContextHooker(true);
            count += hookAllByName(module, ruleMgr, "triggerStateChange", rule);
            count += hookAllByName(module, ruleMgr, "runAllRule", rule);
            count += hookAllByName(module, ruleMgr, "runPriorityRule", rule);
            count += hookAllByName(module, ruleMgr, "initAllSate", rule);
            count += hookAllByName(module, ruleMgr, "initRuleStateChange", rule);
        }

        // 3. 侧边按钮：updateUI 内为自动上下文；之后安排恢复检查
        Class<?> sideButton = Hooks.loadClassOrNull(
                "com.android.camera.additionnew.livephoto.LivePhotoSideButton", cl);
        if (sideButton != null) {
            try {
                fSettingManager = findField(sideButton, "mSettingManager");
            } catch (Throwable ignored) {
                fSettingManager = null;
            }
            count += hookMethod(module, sideButton, "updateUI", new Class<?>[0], new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    sAutoDepth++;
                    try {
                        return chain.proceed();
                    } finally {
                        sAutoDepth--;
                        sButton = new WeakReference<Object>(chain.getThisObject());
                        scheduleRestore();
                    }
                }
            });
            Class<?> prefList = Hooks.loadClassOrNull("com.android.camera.setting.api.PreferenceList", cl);
            if (prefList != null) {
                count += hookMethod(module, sideButton, "onSettingChanged", new Class<?>[] { prefList },
                        new XposedInterface.Hooker() {
                            @Override
                            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                                Object r = chain.proceed();
                                scheduleRestore();
                                return r;
                            }
                        });
            }
            // 用户手动开关（侧边按钮）
            count += hookMethod(module, sideButton, "changeLivePhotoState", new Class<?>[0],
                    new ContextHooker(false));
        }

        // 4. 其余用户入口：顶栏 Presenter、规格面板、更多面板适配器与引导入口
        ContextHooker user = new ContextHooker(false);
        String[] userSites = new String[] {
                "com.android.camera.ui.commonui.topui.presenters.LivePhotoPresenter:changeLivePhotoState",
                "com.android.camera.additionnew.livephotospecs.LivePhotoSpecsGridAnimEntityBuilder:updateOptionDataSource",
                "com.android.camera.ui.adapter.e:f",
                "com.android.camera.ui.commonui.moreui.j:c"
        };
        for (String site : userSites) {
            Class<?> cls = resolveSite(site, cl);
            if (cls != null) {
                count += hookAllByName(module, cls, site.substring(site.lastIndexOf(':') + 1), user);
            }
        }

        // 5. 已知会「顺手关掉动态照片」的自动写入点（互斥方按钮、模块切换、系统事件）
        ContextHooker auto = new ContextHooker(true);
        String[] autoSites = new String[] {
                "com.android.camera.additionnew.afmf.FocusMicroSideButton:callOnClick",
                "com.android.camera.additionnew.motion.MotionSideButton:e",
                "com.android.camera.additionnew.highresolution.bulider.HighResolutionGridAnimEntityBuilder:updateOptionDataSource",
                "com.android.camera.additionnew.aigc.magic.CloudyMagicSideButton:onSettingChanged",
                "com.android.camera.additionnew.search.SearchNavigator:afterSwitchModule",
                "com.android.camera.module.photobase.r0:z0",
                "gd.e:z",
                "kf.l:handleUICommand",
                "com.android.camera.setting.SettingSupportManager:resetValuesForModule",
                "com.android.camera.setting.SettingSupportManager:resetValuesSessionChanged",
                "com.android.camera.setting.SettingEventProcessor:handleSystemEvent"
        };
        for (String site : autoSites) {
            Class<?> cls = resolveSite(site, cl);
            if (cls != null) {
                count += hookAllByName(module, cls, site.substring(site.lastIndexOf(':') + 1), auto);
            }
        }

        Logx.i("LiveLock: installed " + count + " hooks");
        return count;
    }

    // =====================================================================
    // Hookers
    // =====================================================================

    /** 规则引擎调用 LivePhotoRuleState.changeState：记录当前互斥主项，结束后安排恢复。 */
    private static final class RuleHooker implements XposedInterface.Hooker {
        @Override
        public Object intercept(XposedInterface.Chain chain) throws Throwable {
            if (!onMainThread() || !enabled()) {
                return chain.proceed();
            }
            String prev = sMasterKey;
            sMasterKey = chain.getArg(0) instanceof String ? (String) chain.getArg(0) : null;
            sRuleDepth++;
            try {
                return chain.proceed();
            } finally {
                sRuleDepth--;
                sMasterKey = prev;
                scheduleRestore();
            }
        }
    }

    /** 按名字包一层上下文：auto=true 视为规则/系统自动写入，false 视为用户操作。 */
    private static final class ContextHooker implements XposedInterface.Hooker {
        private final boolean mAuto;

        ContextHooker(boolean auto) {
            mAuto = auto;
        }

        @Override
        public Object intercept(XposedInterface.Chain chain) throws Throwable {
            if (!onMainThread() || !enabled()) {
                return chain.proceed();
            }
            if (mAuto) {
                sRuleDepth++;
            } else {
                sUserDepth++;
            }
            try {
                Object r = chain.proceed();
                scheduleRestore();
                return r;
            } finally {
                if (mAuto) {
                    sRuleDepth--;
                } else {
                    sUserDepth--;
                }
            }
        }
    }

    /** 唯一落盘入口的守卫。热路径：先比 key，再读开关（带 3 秒缓存）。 */
    private static final class GuardHooker implements XposedInterface.Hooker {
        @Override
        public Object intercept(XposedInterface.Chain chain) throws Throwable {
            Object pref = chain.getThisObject();
            Field fk = fKey;
            if (fk == null || !KEY.equals(fk.get(pref)) || !onMainThread() || !enabled()) {
                return chain.proceed();
            }
            boolean off = "0".equals(chain.getArg(0));
            boolean notify = chain.getArg(1) instanceof Boolean
                    && ((Boolean) chain.getArg(1)).booleanValue();
            boolean user = sUserDepth > 0;
            if (!off) {
                if (user) {
                    sWantsOn = true;
                }
                return chain.proceed();
            }
            if (user) {
                // 用户手动关：照常落盘，仅当次相机进程内保持关闭
                sWantsOn = false;
                Logx.i("LiveLock: user turned live photo off (kept off until camera restarts)");
                return chain.proceed();
            }
            if (!sWantsOn) {
                return chain.proceed();
            }
            if (sRuleDepth == 0 && sAutoDepth == 0 && partnersKnown() && !blocked() && notify
                    && clickedInStack()) {
                sWantsOn = false;
                Logx.i("LiveLock: unlisted writer looks like a user toggle, honored: " + writer());
                return chain.proceed();
            }
            // 自动写关：降级为临时覆盖
            String by = sRuleDepth > 0 && sMasterKey != null ? sMasterKey : writer();
            sSoftUntil = SystemClock.uptimeMillis() + SOFT_BLOCK_MS;
            Object r;
            try {
                r = pref.getClass().getMethod("setOverrideValue", String.class, boolean.class)
                        .invoke(pref, "0", Boolean.valueOf(notify));
            } catch (Throwable t) {
                Logx.w("LiveLock: demote failed, falling back to stock write", t);
                return chain.proceed();
            }
            sMine.put(pref, Boolean.TRUE);
            Logx.i("LiveLock: auto off demoted to temporary override (by " + by + ", partners="
                    + activePartners() + ")");
            scheduleRestore();
            return r;
        }
    }

    // =====================================================================
    // Restore
    // =====================================================================

    private static void scheduleRestore() {
        if (!onMainThread() || sHandler == null || !enabled()) {
            return;
        }
        sHandler.removeCallbacks(sRestoreTask);
        if (!sRestorePending) {
            sRestorePending = true;
        }
        sHandler.postDelayed(sRestoreTask, SETTLE_MS);
    }

    private static void maybeRestore() {
        if (!onMainThread() || sTripped) {
            return;
        }
        try {
            Object button = sButton == null ? null : sButton.get();
            Field fsm = fSettingManager;
            if (button == null || fsm == null || !enabled() || !sWantsOn || !partnersKnown()) {
                return;
            }
            Object setting = fsm.get(button);
            if (setting == null) {
                return;
            }
            Object pref = call(setting, "findListPreferenceFromKey", KEY);
            if (pref == null || !(Boolean) call(setting, "isSupportSetting", KEY)) {
                return;
            }
            if (!"0".equals(call(pref, "getValue"))) {
                return;
            }
            if (!(Boolean) callPrivate(button, "isSupportShowLivePhotoUI")
                    || (Boolean) callPrivate(button, "isExceedLimitZoom")) {
                return;
            }
            Object depend = call(setting, "getDependManager");
            if (depend != null && (Boolean) call(depend, "isLoseCamera")) {
                return;
            }
            if (blocked()) {
                return;
            }
            boolean hasOverride = (Boolean) call(pref, "hasOverrideValue");
            if (hasOverride && !sMine.containsKey(pref)) {
                logOnce(1, "LiveLock: stock override still present, waiting");
                return;
            }
            String target = "1";
            Method exists = Hooks.findMethodOrNull(pref.getClass(), "notExitDataItemValue", String.class);
            if (exists != null && (Boolean) exists.invoke(pref, target)) {
                logOnce(2, "LiveLock: value " + target + " not offered here, skip");
                return;
            }
            long now = SystemClock.uptimeMillis();
            sRestores.add(Long.valueOf(now));
            for (int i = sRestores.size() - 1; i >= 0; i--) {
                if (now - sRestores.get(i).longValue() > BREAKER_WINDOW_MS) {
                    sRestores.remove(i);
                }
            }
            if (sRestores.size() > BREAKER_TRIPS) {
                sTripped = true;
                Logx.w("LiveLock: restore loop breaker tripped, lock idle until camera restarts");
                return;
            }
            // 与用户手动点开走完全相同的写法（落盘 + 通知），由原厂规则引擎照常处理后续互斥
            sUserDepth++;
            try {
                call(pref, "setValue", target, Boolean.TRUE);
            } finally {
                sUserDepth--;
            }
            sMine.remove(pref);
            Logx.i("LiveLock: restored live photo -> " + target + " (was off"
                    + (hasOverride ? " by temporary override" : " persistently") + ")");
        } catch (Throwable t) {
            Logx.w("LiveLock: restore check failed", t);
        }
    }

    private static boolean partnersKnown() {
        return sPartners != null;
    }

    /** 互斥项是否仍在生效。保守策略：名单里任一项处于开启即视为冲突。 */
    private static boolean blocked() {
        if (SystemClock.uptimeMillis() < sSoftUntil) {
            return true;
        }
        return !activePartners().isEmpty();
    }

    private static List<String> activePartners() {
        List<String> active = new ArrayList<String>();
        List<Object> partners = sPartners;
        if (partners == null) {
            return active;
        }
        for (Object p : partners) {
            if (p == null) {
                continue;
            }
            try {
                String key = (String) p.getClass().getMethod("getKey").invoke(p);
                if (key == null || NON_CONFLICT.contains(key) || SOFT_KEY.equals(key)) {
                    continue;
                }
                Object st = p.getClass().getMethod("getRuleState").invoke(p);
                if (!(st instanceof Integer) || ((Integer) st).intValue() != 0) {
                    active.add(key);
                }
            } catch (Throwable t) {
                active.add(p.getClass().getName());
            }
        }
        return active;
    }

    // =====================================================================
    // Helpers
    // =====================================================================

    private static boolean enabled() {
        long now = SystemClock.uptimeMillis();
        if (sEnabledAt < 0 || now - sEnabledAt > ENABLE_TTL_MS) {
            sEnabled = FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_LIVE_LOCK);
            sEnabledAt = now;
        }
        return sEnabled;
    }

    private static boolean onMainThread() {
        return Looper.getMainLooper().getThread() == Thread.currentThread();
    }

    private static boolean clickedInStack() {
        for (StackTraceElement e : Thread.currentThread().getStackTrace()) {
            if ("android.view.View".equals(e.getClassName()) && "performClick".equals(e.getMethodName())) {
                return true;
            }
        }
        return false;
    }

    /** 写入来源（栈里第一个相机包内的帧），仅用于日志。 */
    private static String writer() {
        for (StackTraceElement e : Thread.currentThread().getStackTrace()) {
            String c = e.getClassName();
            if (c.startsWith("com.android.camera.") && c.indexOf("ListPreference") < 0
                    && c.indexOf("SettingBusinessProcessor") < 0
                    && !c.endsWith("LivePhotoLock") && !c.endsWith("GuardHooker")) {
                return c.substring(c.lastIndexOf('.') + 1) + "." + e.getMethodName();
            }
        }
        return "?";
    }

    private static void logOnce(int slot, String msg) {
        int bit = 1 << slot;
        if ((sLogged & bit) == 0) {
            sLogged |= bit;
            Logx.i(msg);
        }
    }

    /** 按运行时真实类型取公共方法（含 UIListPreference 的重载）。 */
    private static Object call(Object target, String name, Object... args) throws Exception {
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            types[i] = a instanceof String ? String.class
                    : a instanceof Boolean ? boolean.class : a.getClass();
        }
        return target.getClass().getMethod(name, types).invoke(target, args);
    }

    /** 调用目标类（含父类）上的无参方法；找不到即抛出，绝不默认放行。 */
    private static Object callPrivate(Object target, String name) throws Exception {
        Method m = Hooks.findMethodOrNull(target.getClass(), name);
        if (m == null) {
            throw new NoSuchMethodException(target.getClass().getName() + "#" + name);
        }
        return m.invoke(target);
    }

    private static Class<?> resolveSite(String site, ClassLoader cl) {
        return Hooks.loadClassOrNull(site.substring(0, site.lastIndexOf(':')), cl);
    }

    private static Field findField(Class<?> cls, String name) throws Exception {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // 继续向父类找
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static int hookMethod(XposedModule module, Class<?> cls, String name, Class<?>[] types,
            XposedInterface.Hooker hooker) {
        Method m = Hooks.findMethodOrNull(cls, name, types);
        if (m == null) {
            Logx.d("LiveLock: method not found " + cls.getSimpleName() + "#" + name);
            return 0;
        }
        try {
            Hooks.hook(module, m, hooker);
            return 1;
        } catch (Throwable t) {
            Logx.w("LiveLock: hook failed " + m, t);
            return 0;
        }
    }

    private static int hookAllByName(XposedModule module, Class<?> cls, String name,
            XposedInterface.Hooker hooker) {
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!name.equals(m.getName())) {
                continue;
            }
            try {
                Hooks.hook(module, m, hooker);
                n++;
            } catch (Throwable t) {
                Logx.w("LiveLock: hook failed " + m, t);
            }
        }
        if (n == 0) {
            Logx.d("LiveLock: method not found " + cls.getName() + "#" + name);
        }
        return n;
    }
}
