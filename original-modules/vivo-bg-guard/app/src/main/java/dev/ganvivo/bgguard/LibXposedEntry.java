package dev.ganvivo.bgguard;

import android.app.Application;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * vivo后台保护计划（modern libxposed API 102 入口）。
 * 作用域严格限定为单个系统常驻进程 com.vivo.sps，绝不涉及 system_server。
 */
public final class LibXposedEntry extends XposedModule {

    public static final String VERSION = "0.2.0";
    public static final String TARGET_PKG = "com.vivo.sps";

    private static volatile String sProcessName;

    private static final Set<String> INSTALLED_KEYS =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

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
        ClassLoader cl = param.getClassLoader();
        if (cl == null) {
            cl = param.getDefaultClassLoader();
        }
        if (cl == null) {
            return;
        }

        String key = pkg + "@" + System.identityHashCode(cl);
        if (INSTALLED_KEYS.contains(key)) {
            return;
        }
        INSTALLED_KEYS.add(key);

        int ctrlHooks = ControlResponder.install(this, cl);
        int killHooks = SpsKillInterceptor.install(this, cl);
        Logx.i("VivoBgGuard ready proc=" + currentProcessName()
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
