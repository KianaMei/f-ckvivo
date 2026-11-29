package dev.ganvivo.bgguard;

import android.os.Bundle;
import android.os.IBinder;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 底层双通道保活桥（通过 com.vivo.sps 原生 Binder 通道与 system_server 通信，零 system_server Hook）。
 */
final class OomBridge {

    static final String POLICY_NAME = "vivo_bg_guard";
    static final String SKIPPER_OWNER = "VIVO_BG_GUARD";

    static final int ADJ_IRON = 445;
    static final int ADJ_STANDARD = 515;
    static final int ADJ_MAX = 1002;

    private static volatile ClassLoader sSpsClassLoader;
    private static volatile Method sSetBundleMethod;
    private static volatile Object sDirectIrm;
    private static volatile Method sDirectSetBundle;
    private static volatile Object sSkipperInstance;
    private static volatile Method sSkipperUpdate;

    private static volatile int sActiveOomCount = 0;
    private static volatile int sActiveSkipperCount = 0;
    private static volatile boolean sOomAvailable = false;

    private OomBridge() {
    }

    static void init(ClassLoader cl) {
        sSpsClassLoader = cl;
        resolveBridges();
    }

    static int getActiveOomCount() {
        return sActiveOomCount;
    }

    static int getActiveSkipperCount() {
        return sActiveSkipperCount;
    }

    static boolean isOomAvailable() {
        return sOomAvailable;
    }

    private static void resolveBridges() {
        ClassLoader cl = sSpsClassLoader;
        if (cl == null) {
            return;
        }
        if (sSetBundleMethod == null) {
            try {
                Class<?> a0 = Class.forName("g.a0", false, cl);
                Method q = a0.getDeclaredMethod("q", String.class, Bundle.class);
                q.setAccessible(true);
                sSetBundleMethod = q;
                sOomAvailable = true;
            } catch (Throwable ignored) {
            }
        }
        if (sSetBundleMethod == null && sDirectIrm == null) {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Method getSvc = sm.getDeclaredMethod("getService", String.class);
                Object binder = getSvc.invoke(null, "rms");
                if (binder instanceof IBinder) {
                    Class<?> rmNative = Class.forName("com.vivo.rms.sdk.RMNative", false, cl);
                    Method asIf = rmNative.getDeclaredMethod("asInterface", IBinder.class);
                    Object irm = asIf.invoke(null, binder);
                    if (irm != null) {
                        Method setBundle = irm.getClass().getMethod("setBundle", String.class, Bundle.class);
                        setBundle.setAccessible(true);
                        sDirectIrm = irm;
                        sDirectSetBundle = setBundle;
                        sOomAvailable = true;
                    }
                }
            } catch (Throwable t) {
                Logx.w("OomBridge fallback IRM resolve failed", t);
            }
        }
        if (sSkipperInstance == null) {
            try {
                Class<?> skipperCls = Class.forName("g.d", false, cl);
                Method getInst = skipperCls.getDeclaredMethod("k");
                getInst.setAccessible(true);
                Object inst = getInst.invoke(null);
                Method upd = skipperCls.getDeclaredMethod("q", String.class, List.class);
                upd.setAccessible(true);
                if (inst != null) {
                    sSkipperInstance = inst;
                    sSkipperUpdate = upd;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean sendOomBundle(Bundle bundle) {
        resolveBridges();
        try {
            if (sSetBundleMethod != null) {
                Object ret = sSetBundleMethod.invoke(null, "oom_common_override", bundle);
                return !(ret instanceof Boolean) || ((Boolean) ret).booleanValue();
            }
            if (sDirectIrm != null && sDirectSetBundle != null) {
                Object ret = sDirectSetBundle.invoke(sDirectIrm, "oom_common_override", bundle);
                return !(ret instanceof Boolean) || ((Boolean) ret).booleanValue();
            }
        } catch (Throwable t) {
            Logx.w("OomBridge sendOomBundle failed", t);
        }
        return false;
    }

    private static void updateAmsSkipper(List<String> pkgs) {
        resolveBridges();
        try {
            if (sSkipperInstance != null && sSkipperUpdate != null) {
                sSkipperUpdate.invoke(sSkipperInstance, SKIPPER_OWNER, pkgs);
                sActiveSkipperCount = pkgs == null ? 0 : pkgs.size();
            }
        } catch (Throwable t) {
            Logx.w("OomBridge updateAmsSkipper failed", t);
        }
    }

    static synchronized void syncProtection(
            boolean enableOom,
            Collection<String> ironPkgs,
            Collection<String> standardPkgs) {
        clearOomOnly();

        ArrayList<String> allSkip = new ArrayList<String>();
        if (ironPkgs != null) {
            allSkip.addAll(ironPkgs);
        }
        if (standardPkgs != null) {
            for (String s : standardPkgs) {
                if (!allSkip.contains(s)) {
                    allSkip.add(s);
                }
            }
        }

        if (!enableOom || allSkip.isEmpty()) {
            sActiveOomCount = 0;
            updateAmsSkipper(allSkip);
            return;
        }

        ArrayList<Integer> uids = new ArrayList<Integer>();
        ArrayList<String> pkgs = new ArrayList<String>();
        ArrayList<String> procs = new ArrayList<String>();
        ArrayList<Integer> mins = new ArrayList<Integer>();
        ArrayList<Integer> maxs = new ArrayList<Integer>();
        ArrayList<Integer> adjs = new ArrayList<Integer>();
        ArrayList<Integer> states = new ArrayList<Integer>();
        ArrayList<Integer> grps = new ArrayList<Integer>();
        ArrayList<Integer> durs = new ArrayList<Integer>();

        if (ironPkgs != null) {
            for (String p : ironPkgs) {
                appendEntry(uids, pkgs, procs, mins, maxs, adjs, states, grps, durs, p, ADJ_IRON);
            }
        }
        if (standardPkgs != null) {
            for (String p : standardPkgs) {
                if (ironPkgs != null && ironPkgs.contains(p)) {
                    continue;
                }
                appendEntry(uids, pkgs, procs, mins, maxs, adjs, states, grps, durs, p, ADJ_STANDARD);
            }
        }

        if (pkgs.isEmpty()) {
            sActiveOomCount = 0;
            updateAmsSkipper(Collections.<String>emptyList());
            return;
        }

        Bundle b = new Bundle();
        b.putInt("act", 1);
        b.putString("policy", POLICY_NAME);
        b.putInt("up", 1);
        b.putIntegerArrayList("uid", uids);
        b.putStringArrayList("pkg", pkgs);
        b.putStringArrayList("proc", procs);
        b.putIntegerArrayList("min", mins);
        b.putIntegerArrayList("max", maxs);
        b.putIntegerArrayList("adj", adjs);
        b.putIntegerArrayList("state", states);
        b.putIntegerArrayList("grp", grps);
        b.putIntegerArrayList("dur_mills", durs);

        boolean ok = sendOomBundle(b);
        sActiveOomCount = ok ? pkgs.size() : 0;
        updateAmsSkipper(allSkip);
    }

    static synchronized void removeSinglePackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        try {
            ArrayList<Integer> uids = new ArrayList<Integer>(1);
            uids.add(Integer.valueOf(0));
            ArrayList<String> pkgs = new ArrayList<String>(1);
            pkgs.add(pkg);
            ArrayList<String> procs = new ArrayList<String>(1);
            procs.add(null);

            Bundle b = new Bundle();
            b.putInt("act", 2);
            b.putString("policy", POLICY_NAME);
            b.putInt("up", 1);
            b.putIntegerArrayList("uid", uids);
            b.putStringArrayList("pkg", pkgs);
            b.putStringArrayList("proc", procs);
            sendOomBundle(b);
        } catch (Throwable ignored) {
        }
    }

    static synchronized void clearAll() {
        clearOomOnly();
        sActiveOomCount = 0;
        updateAmsSkipper(Collections.<String>emptyList());
    }

    private static void clearOomOnly() {
        Bundle b = new Bundle();
        b.putInt("act", 4);
        b.putString("policy", POLICY_NAME);
        b.putInt("up", 1);
        sendOomBundle(b);
    }

    private static void appendEntry(
            ArrayList<Integer> uids,
            ArrayList<String> pkgs,
            ArrayList<String> procs,
            ArrayList<Integer> mins,
            ArrayList<Integer> maxs,
            ArrayList<Integer> adjs,
            ArrayList<Integer> states,
            ArrayList<Integer> grps,
            ArrayList<Integer> durs,
            String pkg,
            int adj) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        uids.add(Integer.valueOf(0));
        pkgs.add(pkg);
        procs.add(null);
        mins.add(Integer.valueOf(adj));
        maxs.add(Integer.valueOf(ADJ_MAX));
        adjs.add(Integer.valueOf(adj));
        states.add(Integer.valueOf(-1));
        grps.add(Integer.valueOf(-1));
        durs.add(Integer.valueOf(-1));
    }
}
