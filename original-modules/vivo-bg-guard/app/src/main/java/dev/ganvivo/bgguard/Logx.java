package dev.ganvivo.bgguard;

import android.util.Log;

import io.github.libxposed.api.XposedModule;

public final class Logx {
    public static final String TAG = "OriginOSPerfSavior";
    private static volatile XposedModule sModule;

    private Logx() {
    }

    public static void attach(XposedModule module) {
        sModule = module;
    }

    public static void i(String msg) {
        try {
            XposedModule m = sModule;
            if (m != null) {
                m.log(Log.INFO, TAG, msg);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    public static void w(String msg) {
        try {
            XposedModule m = sModule;
            if (m != null) {
                m.log(Log.WARN, TAG, msg);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            Log.w(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    public static void w(String msg, Throwable tr) {
        try {
            XposedModule m = sModule;
            if (m != null) {
                m.log(Log.WARN, TAG, msg, tr);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            Log.w(TAG, msg, tr);
        } catch (Throwable ignored) {
        }
    }
}
