package dev.ganvivo.bgguard;

import android.app.Application;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.ganvivo.bgguard.installer.IqooSecureHooks;
import dev.ganvivo.bgguard.installer.PkgInstallerHooks;
import dev.ganvivo.bgguard.installer.SafeCenterHooks;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * OriginOS性能救星（modern libxposed API 102 入口）。
 *
 * 4 个零 system_server 作用域：
 * 1. com.vivo.sps（主进程 + :rms）— 后台保护、强停拦截、防冻结与 OOM 护航；
 * 2. com.android.packageinstaller — 安装免检（跳过风控/扫描等待/密码/隔离箱）；
 * 3. com.iqoo.secure — i管家查毒短路与事后弹窗拦截；
 * 4. com.vivo.safecenter — 安全中心隔离箱阻断。
 */
public final class LibXposedEntry extends XposedModule {

    public static final String VERSION = BuildConfig.VERSION_NAME;
    public static final String TARGET_PKG = "com.vivo.sps";
    public static final String RMS_PROCESS = TARGET_PKG + ":rms";
    public static final String PKG_INSTALLER = "com.android.packageinstaller";
    public static final String PKG_IQOO_SECURE = "com.iqoo.secure";
    public static final String PKG_SAFECENTER = "com.vivo.safecenter";

    private static final Set<String> INSTALLED =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    private static volatile String sProcessName;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        Logx.attach(this);
        sProcessName = param == null ? null : param.getProcessName();
        boolean isSys = param != null && param.isSystemServer();
        Logx.i("OriginOS性能救星 " + VERSION + " loaded process=" + sProcessName + " systemServer=" + isSys);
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

        if (TARGET_PKG.equals(pkg)) {
            String process = currentProcessName();
            if (!TARGET_PKG.equals(process) && !RMS_PROCESS.equals(process)) {
                return;
            }
            int ctrlHooks = ControlResponder.install(this, cl, process);
            int killHooks = SpsKillInterceptor.install(this, cl, RMS_PROCESS.equals(process));
            Logx.i("OriginOS性能救星 ready proc=" + process
                    + " ctrlHooks=" + ctrlHooks + " killHooks=" + killHooks);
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
        Logx.i("OriginOS性能救星 installer ready pkg=" + pkg + " hooks=" + count);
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
