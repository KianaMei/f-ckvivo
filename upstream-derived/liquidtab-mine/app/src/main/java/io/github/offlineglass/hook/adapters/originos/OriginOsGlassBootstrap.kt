package io.github.offlineglass.hook.adapters.originos

import android.util.Log
import dalvik.system.BaseDexClassLoader
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage
import io.github.offlineglass.targets.OriginOsSystemTargets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unified LSPosed entry point for OriginOS 7 native Liquid Glass targets:
 *  - `com.android.systemui` (SystemGlass + VivoDynamicBlurBg + NcTextGlass + dynamic plugin discovery)
 *  - `com.vivo.systemuiplugin` (`:island` Atom Island Liquid Glass + non-island SystemGlass/NcTextGlass)
 *  - `com.bbk.launcher2` (OriginOS 7 Launcher Dock / Folders / Widgets / Popups + GPU dispersion)
 *
 * Strictly gated by `OriginOsSystemTargets.isOriginOs7` and zero `system_server` hooks.
 */
internal object OriginOsGlassBootstrap {
    private const val TAG = "LiquidTabOriginOS"
    private const val PLUGIN_APK_MARKER = "SystemUIPlugin.apk"
    private val pluginLoaderHooked = AtomicBoolean(false)
    @Volatile
    private var systemUiClassLoader: ClassLoader? = null

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (!OriginOsSystemTargets.isOriginOs7) return
        val pkg = lpparam.packageName
        val proc = lpparam.processName
        if (!OriginOsSystemTargets.isOriginOsTarget(pkg)) return

        OriginOsLiveConfig.ensureInitialized(proc)
        Log.i(TAG, "OriginOS 7 glass bootstrap pkg=$pkg proc=$proc")

        when (pkg) {
            OriginOsSystemTargets.PKG_SYSTEMUI -> {
                if (proc == OriginOsSystemTargets.PKG_SYSTEMUI) {
                    systemUiClassLoader = lpparam.classLoader
                    OriginOsSystemGlassHook.install(lpparam.classLoader, proc)
                    installPluginLoaderObserver(proc)
                } else if (proc.endsWith(":island")) {
                    OriginOsIslandGlassHook.installViewHooks()
                    installPluginLoaderObserver(proc)
                }
            }
            OriginOsSystemTargets.PKG_ISLAND -> {
                if (proc.endsWith(":island")) {
                    OriginOsIslandGlassHook.installForPluginLoader(lpparam.classLoader)
                } else {
                    OriginOsSystemGlassHook.install(lpparam.classLoader, proc)
                    OriginOsIslandGlassHook.installForPluginLoader(lpparam.classLoader)
                    systemUiClassLoader?.let { sysCl ->
                        OriginOsNcTextGlassHook.installIfPresent(lpparam.classLoader, sysCl)
                    }
                }
            }
            OriginOsSystemTargets.PKG_LAUNCHER -> {
                if (proc == OriginOsSystemTargets.PKG_LAUNCHER) {
                    OriginOsLauncherGlassHook.install(lpparam.classLoader)
                }
            }
        }
    }

    /**
     * SystemUI dynamically loads `com.vivo.systemuiplugin` into its own process
     * via `BaseDexClassLoader` / `PathClassLoader` (for Notification Center headers
     * and, on some OriginOS builds, Atom Island). Observe plugin DEX creation so
     * hooks bind automatically regardless of APK install path (`/system/priv-app`
     * or `/data/app`).
     */
    private fun installPluginLoaderObserver(processName: String) {
        if (!pluginLoaderHooked.compareAndSet(false, true)) return
        val xposed = XposedBridge.framework()
        for (ctor in BaseDexClassLoader::class.java.declaredConstructors) {
            val params = ctor.parameterTypes
            if (params.isEmpty() || params[0] != String::class.java) continue
            runCatching {
                xposed.hook(ctor).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    val res = chain.proceed()
                    val dexPath = chain.getArg(0) as? String
                    if (dexPath != null && isSystemUiPluginDex(dexPath)) {
                        val loader = chain.thisObject as? ClassLoader
                        if (loader != null) {
                            Log.i(TAG, "Detected dynamic SystemUIPlugin loader in $processName: $dexPath")
                            if (processName == OriginOsSystemTargets.PKG_SYSTEMUI) {
                                systemUiClassLoader?.let { sysCl ->
                                    OriginOsNcTextGlassHook.installIfPresent(loader, sysCl)
                                }
                            }
                            OriginOsIslandGlassHook.installForPluginLoader(loader)
                        }
                    }
                    res
                }
            }
        }
    }

    private fun isSystemUiPluginDex(dexPath: String): Boolean =
        dexPath.contains(PLUGIN_APK_MARKER) ||
            dexPath.contains("${OriginOsSystemTargets.PKG_ISLAND}-") ||
            dexPath.contains("/${OriginOsSystemTargets.PKG_ISLAND}/")
}
