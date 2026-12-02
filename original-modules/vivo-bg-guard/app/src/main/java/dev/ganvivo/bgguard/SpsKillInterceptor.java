package dev.ganvivo.bgguard;

import android.app.ActivityManager;
import android.content.Context;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * com.vivo.sps 全链路清理与冻结拦截器（仅 Hook com.vivo.sps 进程内部，绝不碰 system_server）。
 */
final class SpsKillInterceptor {

    private static final Set<String> MANUAL_SWIPE_CALLERS = new HashSet<String>(Arrays.asList(
            "com.bbk.launcher2",
            "com.vivo.upslide",
            "com.vivo.recents",
            "com.android.systemui",
            "com.android.launcher3"
    ));

    private static volatile int sHookCount = 0;
    private static volatile boolean sRmsForceStopReady;

    private SpsKillInterceptor() {
    }

    static int getHookCount() {
        return sHookCount;
    }

    static boolean hasRmsForceStopHooks() {
        return sRmsForceStopReady;
    }

    static int install(XposedModule module, ClassLoader cl, boolean rmsProcess) {
        int count = 0;
        count += hookManualSwipePassthrough(module, cl);
        count += hookActionExecutors(module, cl);
        count += hookRmsAndAmsFallbacks(module, cl);
        if (rmsProcess) {
            count += hookRmsForceStop(module, cl);
        }
        sHookCount = count;
        Logx.i("SpsKillInterceptor installed hooks=" + count);
        return count;
    }

    // g.n0.killPackage checks the Binder caller before dispatching to g0.b.c0.
    // z2.a.v can go straight to l(String), bypassing both o(...) and b(...).
    private static int hookRmsForceStop(XposedModule module, ClassLoader cl) {
        Class<?> callerType = Hooks.findClassOrNull("com.sp.sdk.SpCallerRecord", cl);
        Method request = callerType == null ? null : Hooks.findMethod(
                Hooks.findClassOrNull("g0.b", cl), "c0", callerType, String.class, String.class,
                int.class, boolean.class, boolean.class, boolean.class, boolean.class);
        Method stop = Hooks.findMethod(Hooks.findClassOrNull("z2.a", cl), "l", String.class);
        boolean requestInstalled = hookVoidStop(module, request, chain -> {
            List<?> args = chain.getArgs();
            String caller = extractCallerPkg(args.get(0));
            String reason = args.get(2) instanceof String ? (String) args.get(2) : "";
            if (isManualSwipeCaller(caller) && "single-cleaner".equalsIgnoreCase(reason)) {
                GuardPolicyEngine.grantManualSwipeTicket((String) args.get(1));
            }
            return handleForceStop(chain, (String) args.get(1), caller + " " + reason);
        });
        boolean stopInstalled = hookVoidStop(module, stop, chain -> handleForceStop(
                chain, (String) chain.getArgs().get(0), "RMS internalForceStopPackage"));
        sRmsForceStopReady = requestInstalled && stopInstalled;
        return (requestInstalled ? 1 : 0) + (stopInstalled ? 1 : 0);
    }

    private static boolean hookVoidStop(XposedModule module, Method method, XposedInterface.Hooker hooker) {
        if (method == null || method.getReturnType() != void.class) {
            return false;
        }
        try {
            Hooks.hook(module, method, hooker);
            return true;
        } catch (Throwable t) {
            Logx.w("RMS force-stop hook failed: " + method, t);
            return false;
        }
    }

    private static Object handleForceStop(XposedInterface.Chain chain, String pkg, String reason) throws Throwable {
        GuardPolicyEngine.Decision dec = GuardPolicyEngine.evaluateKill(pkg, false);
        if (dec.verdict != null) {
            EventRingBuffer.record(pkg, dec.verdict, "force_stop", reason.trim(), dec.tier, dec.memAvailMb);
        }
        return dec.shouldBlock ? null : chain.proceed();
    }

    private static int hookManualSwipePassthrough(XposedModule module, ClassLoader cl) {
        int count = 0;
        Class<?> cleanerCls = Hooks.findClassOrNull("w.i", cl);
        if (cleanerCls == null) {
            return 0;
        }
        count += Hooks.hookAllByName(module, cleanerCls, "o", new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                try {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length >= 4 && args[2] instanceof String) {
                        String pkg = (String) args[2];
                        String caller = args[3] instanceof String ? (String) args[3] : "";
                        if (isManualSwipeCaller(caller)) {
                            GuardPolicyEngine.grantManualSwipeTicket(pkg);
                        }
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            }
        });

        count += Hooks.hookAllByName(module, cleanerCls, "D", new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                try {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length >= 2 && args[1] instanceof List) {
                        String caller = extractCallerPkg(args[0]);
                        if (isManualSwipeCaller(caller)) {
                            for (Object item : (List<?>) args[1]) {
                                Object pkgObj = Hooks.getFieldValue(item, "pkgName");
                                if (pkgObj instanceof String) {
                                    GuardPolicyEngine.grantManualSwipeTicket((String) pkgObj);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            }
        });
        return count;
    }

    private static int hookActionExecutors(XposedModule module, ClassLoader cl) {
        int count = 0;
        count += hookActionC(module, cl, "com.vivo.nrms.action.i", "force_stop", true);
        count += hookActionC(module, cl, "com.vivo.nrms.action.j", "full_kill", true);
        count += hookActionC(module, cl, "com.vivo.nrms.action.l", "kill_proc", false);
        count += hookActionC(module, cl, "com.vivo.nrms.action.p", "lmk_signal", false);
        return count;
    }

    private static int hookActionC(
            XposedModule module,
            ClassLoader cl,
            String className,
            final String actionTag,
            final boolean isPkgTarget) {
        Class<?> cls = Hooks.findClassOrNull(className, cl);
        if (cls == null) {
            return 0;
        }
        return Hooks.hookAllByName(module, cls, "c", new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                Object[] args = chain.getArgs().toArray();
                if (args.length < 2 || !(args[0] instanceof List)) {
                    return chain.proceed();
                }
                List<?> rawTargets = (List<?>) args[0];
                if (rawTargets.isEmpty()) {
                    return chain.proceed();
                }
                List<?> rawParams = (args[1] instanceof List) ? (List<?>) args[1] : null;
                if (rawParams != null && rawParams.size() != rawTargets.size()) return chain.proceed();
                String reason = extractActionReason(chain.getThisObject());

                ArrayList<Object> keptTargets = new ArrayList<Object>(rawTargets.size());
                ArrayList<Object> keptParams = rawParams != null ? new ArrayList<Object>(rawParams.size()) : null;
                boolean modified = false;

                for (int i = 0; i < rawTargets.size(); i++) {
                    Object item = rawTargets.get(i);
                    String pkg = isPkgTarget ? extractPkgFromPkgRecord(item) : extractPkgFromProcRecord(item);
                    GuardPolicyEngine.Decision dec = GuardPolicyEngine.evaluateKill(pkg, false);
                    if (dec.verdict != null) {
                        EventRingBuffer.record(pkg, dec.verdict, actionTag, reason, dec.tier, dec.memAvailMb);
                    }
                    if (dec.shouldBlock) {
                        modified = true;
                    } else {
                        keptTargets.add(item);
                        if (keptParams != null) {
                            keptParams.add(rawParams.get(i));
                        }
                    }
                }

                if (!modified) {
                    return chain.proceed();
                }
                if (keptTargets.isEmpty()) {
                    return null;
                }
                args[0] = keptTargets;
                if (rawParams != null) {
                    args[1] = keptParams;
                }
                return chain.proceed(args);
            }
        });
    }

    private static int hookRmsAndAmsFallbacks(XposedModule module, ClassLoader cl) {
        int count = 0;

        Class<?> rmsMgr = Hooks.findClassOrNull("g.a0", cl);
        if (rmsMgr != null) {
            count += Hooks.hookAllByName(module, rmsMgr, "t", new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length >= 3 && args[0] instanceof String) {
                        String pkg = (String) args[0];
                        String reason = args[2] instanceof String ? (String) args[2] : "rms_stop";
                        GuardPolicyEngine.Decision dec = GuardPolicyEngine.evaluateKill(pkg, false);
                        if (dec.verdict != null) {
                            EventRingBuffer.record(pkg, dec.verdict, "force_stop", reason, dec.tier, dec.memAvailMb);
                        }
                        if (dec.shouldBlock) {
                            return null;
                        }
                    }
                    return chain.proceed();
                }
            });

            count += Hooks.hookAllByName(module, rmsMgr, "i", new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length >= 3 && args[0] instanceof int[] && args[1] instanceof int[]) {
                        int[] pids = (int[]) args[0];
                        int[] adjs = (int[]) args[1];
                        if (pids.length == 0 || pids.length != adjs.length) {
                            return chain.proceed();
                        }
                        String reason = args[2] instanceof String ? (String) args[2] : "rms_kill";
                        Map<Integer, String> pidToPkg = buildPidPkgMap();
                        ArrayList<Integer> keptPids = new ArrayList<Integer>(pids.length);
                        ArrayList<Integer> keptAdjs = new ArrayList<Integer>(pids.length);
                        boolean modified = false;

                        for (int i = 0; i < pids.length; i++) {
                            int pid = pids[i];
                            String pkg = pidToPkg.get(Integer.valueOf(pid));
                            GuardPolicyEngine.Decision dec = GuardPolicyEngine.evaluateKill(pkg, false);
                            if (dec.verdict != null) {
                                EventRingBuffer.record(pkg, dec.verdict, "kill_proc", reason, dec.tier, dec.memAvailMb);
                            }
                            if (dec.shouldBlock) {
                                modified = true;
                            } else {
                                keptPids.add(Integer.valueOf(pid));
                                keptAdjs.add(Integer.valueOf(adjs[i]));
                            }
                        }
                        if (!modified) {
                            return chain.proceed();
                        }
                        if (keptPids.isEmpty()) {
                            return null;
                        }
                        int[] newPids = new int[keptPids.size()];
                        int[] newAdjs = new int[keptAdjs.size()];
                        for (int i = 0; i < keptPids.size(); i++) {
                            newPids[i] = keptPids.get(i).intValue();
                            newAdjs[i] = keptAdjs.get(i).intValue();
                        }
                        args[0] = newPids;
                        args[1] = newAdjs;
                        return chain.proceed(args);
                    }
                    return chain.proceed();
                }
            });

            count += Hooks.hookAllByName(module, rmsMgr, "c", new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length >= 3 && args[0] instanceof int[] && args[1] instanceof String[]) {
                        int[] pids = (int[]) args[0];
                        String[] pkgs = (String[]) args[1];
                        String reason = args[2] instanceof String ? (String) args[2] : "freeze";
                        int n = pids.length;
                        if (n == 0 || n != pkgs.length) {
                            return chain.proceed();
                        }
                        ArrayList<Integer> keptPids = new ArrayList<Integer>(n);
                        ArrayList<String> keptPkgs = new ArrayList<String>(n);
                        boolean modified = false;

                        for (int i = 0; i < n; i++) {
                            String pkg = packageOfProcess(pkgs[i]);
                            GuardPolicyEngine.Decision dec = GuardPolicyEngine.evaluateKill(pkg, true);
                            if (dec.verdict != null) {
                                EventRingBuffer.record(pkg, dec.verdict, "freeze", reason, dec.tier, dec.memAvailMb);
                            }
                            if (dec.shouldBlock) {
                                modified = true;
                            } else {
                                keptPids.add(Integer.valueOf(pids[i]));
                                keptPkgs.add(pkgs[i]);
                            }
                        }
                        if (!modified) {
                            return chain.proceed();
                        }
                        if (keptPids.isEmpty()) {
                            return Boolean.FALSE;
                        }
                        int[] newPids = new int[keptPids.size()];
                        for (int i = 0; i < keptPids.size(); i++) {
                            newPids[i] = keptPids.get(i).intValue();
                        }
                        args[0] = newPids;
                        args[1] = keptPkgs.toArray(new String[0]);
                        return chain.proceed(args);
                    }
                    return chain.proceed();
                }
            });
        }

        Class<?> helperCls = Hooks.findClassOrNull("com.sp.sdk.ams.SpKillPackageHelper", cl);
        if (helperCls != null) {
            count += Hooks.hookAllByName(module, helperCls, "doKillPackageInSP", new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length >= 5 && args[0] instanceof String) {
                        String pkg = (String) args[0];
                        String reason = args[4] instanceof String ? (String) args[4] : "sp_kill";
                        GuardPolicyEngine.Decision dec = GuardPolicyEngine.evaluateKill(pkg, false);
                        if (dec.verdict != null) {
                            EventRingBuffer.record(pkg, dec.verdict, "sp_kill", reason, dec.tier, dec.memAvailMb);
                        }
                        if (dec.shouldBlock) {
                            return null;
                        }
                    }
                    return chain.proceed();
                }
            });
            count += Hooks.hookAllByName(module, helperCls, "forceStopPackage", new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length >= 4 && args[0] instanceof String) {
                        String pkg = (String) args[0];
                        String reason = args[3] instanceof String ? (String) args[3] : "sp_force_stop";
                        GuardPolicyEngine.Decision dec = GuardPolicyEngine.evaluateKill(pkg, false);
                        if (dec.verdict != null) {
                            EventRingBuffer.record(pkg, dec.verdict, "force_stop", reason, dec.tier, dec.memAvailMb);
                        }
                        if (dec.shouldBlock) {
                            return null;
                        }
                    }
                    return chain.proceed();
                }
            });
        }

        Class<?> amDel = Hooks.findClassOrNull("z2.a", cl);
        if (amDel != null) {
            count += Hooks.hookAllByName(module, amDel, "o", new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length >= 4 && args[0] instanceof String) {
                        String pkg = (String) args[0];
                        String reason = args[3] instanceof String ? (String) args[3] : "am_kill_pkg";
                        GuardPolicyEngine.Decision dec = GuardPolicyEngine.evaluateKill(pkg, false);
                        if (dec.verdict != null) {
                            EventRingBuffer.record(pkg, dec.verdict, "full_kill", reason, dec.tier, dec.memAvailMb);
                        }
                        if (dec.shouldBlock) {
                            return null;
                        }
                    }
                    return chain.proceed();
                }
            });
            count += Hooks.hookAllByName(module, amDel, "b", new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length >= 1 && args[0] instanceof String) {
                        String pkg = (String) args[0];
                        GuardPolicyEngine.Decision dec = GuardPolicyEngine.evaluateKill(pkg, false);
                        if (dec.verdict != null) {
                            EventRingBuffer.record(pkg, dec.verdict, "force_stop", "am_force_stop", dec.tier, dec.memAvailMb);
                        }
                        if (dec.shouldBlock) {
                            return null;
                        }
                    }
                    return chain.proceed();
                }
            });
        }

        return count;
    }

    private static boolean isManualSwipeCaller(String caller) {
        if (caller == null || caller.isEmpty()) {
            return false;
        }
        return MANUAL_SWIPE_CALLERS.contains(caller);
    }

    private static String extractCallerPkg(Object spCallerRecord) {
        Object v = Hooks.getFieldValue(spCallerRecord, "callingPkgName");
        return v instanceof String ? (String) v : "";
    }

    private static String extractActionReason(Object actionObj) {
        if (actionObj == null) {
            return "";
        }
        Object owner = Hooks.getFieldValue(actionObj, "b");
        if (owner == null) {
            return "";
        }
        Object reason = Hooks.getFieldValue(owner, "f");
        Object feature = Hooks.getFieldValue(owner, "d");
        String r = reason instanceof String ? (String) reason : "";
        String f = feature != null ? String.valueOf(feature) : "";
        if (!r.isEmpty() && !f.isEmpty()) {
            return r + " (" + f + ")";
        }
        return !r.isEmpty() ? r : f;
    }

    private static String extractPkgFromPkgRecord(Object pkgRecord) {
        if (pkgRecord == null) {
            return null;
        }
        try {
            Method m = Hooks.findMethod(pkgRecord.getClass(), "n");
            if (m != null && m.getReturnType() == String.class) {
                Object res = m.invoke(pkgRecord);
                if (res instanceof String) {
                    return (String) res;
                }
            }
        } catch (Throwable ignored) {
        }
        Object f = Hooks.getFieldValue(pkgRecord, "b");
        return f instanceof String ? (String) f : null;
    }

    private static String extractPkgFromProcRecord(Object procRecord) {
        if (procRecord == null) {
            return null;
        }
        try {
            Method y = Hooks.findMethod(procRecord.getClass(), "y");
            if (y != null) {
                Object pkgRec = y.invoke(procRecord);
                String pkg = extractPkgFromPkgRecord(pkgRec);
                if (pkg != null && !pkg.isEmpty()) {
                    return pkg;
                }
            }
        } catch (Throwable ignored) {
        }
        Object fPkgRec = Hooks.getFieldValue(procRecord, "s");
        String pkg = extractPkgFromPkgRecord(fPkgRec);
        if (pkg != null && !pkg.isEmpty()) {
            return pkg;
        }
        Object procName = Hooks.getFieldValue(procRecord, "b");
        return procName instanceof String ? packageOfProcess((String) procName) : null;
    }

    private static String packageOfProcess(String name) {
        if (name == null) return null;
        int colon = name.indexOf(':');
        return colon > 0 ? name.substring(0, colon) : name;
    }

    private static Map<Integer, String> buildPidPkgMap() {
        Map<Integer, String> map = new HashMap<Integer, String>();
        Context ctx = GuardPolicyEngine.getContext();
        if (ctx == null) {
            return map;
        }
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                return map;
            }
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs != null) {
                for (ActivityManager.RunningAppProcessInfo p : procs) {
                    if (p != null && p.pkgList != null && p.pkgList.length > 0) {
                        map.put(Integer.valueOf(p.pid), p.pkgList[0]);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return map;
    }
}
