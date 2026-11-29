package dev.ganvivo.imagingunlocker;

import android.util.Log;

final class Logx {

    private static final String TAG = "VivoImagingUnlocker";

    private Logx() {
    }

    static void d(String msg) {
        Log.d(TAG, msg);
    }

    static void i(String msg) {
        Log.i(TAG, msg);
    }

    static void w(String msg) {
        Log.w(TAG, msg);
    }

    static void w(String msg, Throwable t) {
        Log.w(TAG, msg, t);
    }
}
