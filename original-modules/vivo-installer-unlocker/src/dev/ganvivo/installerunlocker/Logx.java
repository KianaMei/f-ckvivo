package dev.ganvivo.installerunlocker;

import android.util.Log;

/**
 * 纯内存与 logcat 日志（严禁在手机端创建或写入任何临时文件）。
 */
final class Logx {

    static final String TAG = "VivoInstallerUnlocker";

    private Logx() {
    }

    static void i(String msg) {
        try {
            Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    static void w(String msg, Throwable t) {
        try {
            Log.w(TAG, msg, t);
        } catch (Throwable ignored) {
        }
    }

    static void w(String msg) {
        try {
            Log.w(TAG, msg);
        } catch (Throwable ignored) {
        }
    }
}
