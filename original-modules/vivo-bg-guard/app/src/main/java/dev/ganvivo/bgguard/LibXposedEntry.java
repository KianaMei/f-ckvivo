package dev.ganvivo.bgguard;

import android.app.Application;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * vivo后台保护计划（modern libxposed API 102 入口）。
 * com.vivo.sps 包内的主进程与 RMS 清理进程入口。
 */
public final class LibXposedEntry extends XposedModule {

    public static final String VERSION = BuildConfig.VERSION_NAME;
    public static final String TARGET_PKG = "com.vivo.sps";
    public static final String RMS_PROCESS = TARGET_PKG + ":rms";

    private static volatile String sProcessName;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        Logx.attach(this);
        sProcessName = param == null ? null : param.getProcessName();
        boolean isSys = param != null && param.isSystemServer();
        Logx.i("VivoBgGuard " + VERSION + " loaded process=" + sProcessName + " systemServer=" + isSys);
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        if (param == null) {
            return;
        }
        String pkg = param.getPackageName();
        if (!TARGET_PKG.equals(pkg)) {
            return;
        }
        String process = currentProcessName();
        if (!TARGET_PKG.equals(process) && !RMS_PROCESS.equals(process)) {
            return;
        }
        ClassLoader cl = param.getClassLoader();
        if (cl == null) {
            cl = param.getDefaultClassLoader();
        }
        if (cl == null) {
            return;
        }

        int ctrlHooks = ControlResponder.install(this, cl, process);
        int killHooks = SpsKillInterceptor.install(this, cl, RMS_PROCESS.equals(process));
        Logx.i("VivoBgGuard ready proc=" + process
                + " ctrlHooks=" + ctrlHooks + " killHooks=" + killHooks);
    }

    private static String currentProcessName() {
        String p = sProcessName;
        if (p != null && !p.isEmpty()) {
            return p;
        }
        try {
            return Application.getProcessName();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
