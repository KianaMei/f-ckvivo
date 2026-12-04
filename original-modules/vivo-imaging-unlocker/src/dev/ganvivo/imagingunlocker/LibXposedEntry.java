package dev.ganvivo.imagingunlocker;

import android.app.Application;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * OriginOS 影像全解封（libxposed API 102 入口）。
 *
 * 仅注入两个用户态影像应用主进程，绝不涉及 system_server：
 *  1. com.android.camera（原厂相机）
 *  2. com.vivo.gallery（原厂相册）
 */
public final class LibXposedEntry extends XposedModule {

    static final String VERSION = "0.1.5";

    private static volatile String sProcessName;

    private static final Set<String> INSTALLED_KEYS =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        sProcessName = param == null ? null : param.getProcessName();
        boolean isSys = param != null && param.isSystemServer();
        Logx.i("VivoImagingUnlocker " + VERSION + " loaded process=" + sProcessName
                + " systemServer=" + isSys);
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

        String proc = currentProcessName();
        String key = pkg + "@" + System.identityHashCode(cl);
        if (INSTALLED_KEYS.contains(key)) {
            return;
        }

        int installed = 0;
        if ("com.android.camera".equals(pkg)) {
            installed += CameraUnlockerHooks.install(this, cl);
            installed += LivePhotoLock.install(this, cl);
        } else if ("com.vivo.gallery".equals(pkg)) {
            installed += GalleryUnlockerHooks.install(this, cl);
        }

        if (installed > 0) {
            INSTALLED_KEYS.add(key);
            Logx.i("VivoImagingUnlocker ready pkg=" + pkg + " proc=" + proc
                    + " hooks=" + installed);
        }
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
