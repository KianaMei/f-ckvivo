package io.github.offlineglass.targets

/**
 * OriginOS 7 native Liquid Glass system targets (SystemUI, Atom Island, BBKLauncher2).
 * Completely gated to OriginOS 7 devices so non-vivo ROMs (including Xiaomi/HyperOS)
 * never load these hooks or show these system cards.
 */
internal object OriginOsSystemTargets {
    const val KEY_SYSTEMUI = "originos_sysui"
    const val KEY_ISLAND = "originos_island"
    const val KEY_LAUNCHER = "originos_launcher"

    const val PKG_SYSTEMUI = "com.android.systemui"
    const val PKG_ISLAND = "com.vivo.systemuiplugin"
    const val PKG_LAUNCHER = "com.bbk.launcher2"

    val systemPackages: Set<String> = setOf(PKG_SYSTEMUI, PKG_ISLAND, PKG_LAUNCHER)

    val isOriginOs7: Boolean by lazy {
        hasOriginGlassFramework() || readProperty("ro.vivo.os.build.display.id").contains("OriginOS", ignoreCase = true)
    }

    fun isOriginOsTarget(packageName: String): Boolean = packageName in systemPackages

    /**
     * System processes that apply updates live and MUST NEVER be force-stopped when
     * toggling switches in the Manager UI.
     */
    fun isLiveSystemPackage(packageName: String): Boolean = packageName in systemPackages

    fun isAvailable(packageName: String): Boolean =
        if (packageName in systemPackages) isOriginOs7 else true

    fun isVisibleInManager(target: TargetSpec, installedPackages: Set<String>): Boolean =
        if (target.packageName in systemPackages) {
            isOriginOs7 && target.packageName in installedPackages
        } else {
            true
        }

    private fun hasOriginGlassFramework(): Boolean = runCatching {
        Class.forName("android.view.blur.BlurMaterial", false, null)
        Class.forName("android.view.VivoViewImpl", false, null)
        true
    }.getOrDefault(false)

    private fun readProperty(name: String): String = runCatching {
        val process = ProcessBuilder("/system/bin/getprop", name).start()
        try {
            process.inputStream.bufferedReader().use { it.readLine()?.trim().orEmpty() }
        } finally {
            process.destroy()
        }
    }.getOrDefault("")
}
