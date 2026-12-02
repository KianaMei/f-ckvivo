package dev.ganvivo.installerunlocker;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * libxposed API 102 模块入口。
 * 作用域仅限软件包安装程序、i管家与安全中心，零 system_server 介入，免重启生效。
 */
public final class LibXposedEntry extends XposedModule {

    static final String VERSION = "0.1.1";
    static final String PKG_INSTALLER = "com.android.packageinstaller";
    static final String PKG_IQOO_SECURE = "com.iqoo.secure";
    static final String PKG_SAFECENTER = "com.vivo.safecenter";

    private static final Set<String> INSTALLED =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        String proc = param == null ? "null" : param.getProcessName();
        boolean isSys = param != null && param.isSystemServer();
        Logx.i("Loaded v" + VERSION + " process=" + proc + " systemServer=" + isSys);
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        if (param == null) {
            return;
        }
        String pkg = param.getPackageName();
        ClassLoader cl = param.getClassLoader();
        if (cl == null) {
            cl = param.getDefaultClassLoader();
        }
        if (pkg == null || cl == null) {
            return;
        }

        String key = pkg + "@" + System.identityHashCode(cl);
        if (!INSTALLED.add(key)) {
            return;
        }

        int count;
        if (PKG_INSTALLER.equals(pkg)) {
            count = PkgInstallerHooks.install(this, cl);
        } else if (PKG_IQOO_SECURE.equals(pkg)) {
            count = IqooSecureHooks.install(this, cl);
        } else if (PKG_SAFECENTER.equals(pkg)) {
            count = SafeCenterHooks.install(this, cl);
        } else {
            INSTALLED.remove(key);
            return;
        }

        if (count == 0) {
            INSTALLED.remove(key);
        }
        Logx.i("Package ready pkg=" + pkg + " hooks=" + count);
    }
}
