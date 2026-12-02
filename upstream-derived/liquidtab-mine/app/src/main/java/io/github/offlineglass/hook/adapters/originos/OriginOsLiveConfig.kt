package io.github.offlineglass.hook.adapters.originos

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.targets.OriginOsSystemTargets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dual-channel live configuration bridge for OriginOS 7 system processes
 * (SystemUI, SystemUIPlugin/:island, BBKLauncher2).
 *
 * Reads LSPosed remote preferences (`offline_glass`) directly with a 120ms
 * coalesced change listener, and also accepts immediate `ACTION_CONFIG_RESPONSE`
 * broadcasts from the Manager app so every slider and switch applies live with
 * zero SystemUI or Launcher restart.
 */
internal object OriginOsLiveConfig {
    private const val TAG = "LiquidTabOriginOS"
    private const val PREF_FILE = "offline_glass"
    private const val COALESCE_MS = 120L

    private val initialized = AtomicBoolean(false)
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val configs = ConcurrentHashMap<String, GlassConfig>()
    private val revisions = ConcurrentHashMap<String, Long>()
    private val listeners = ConcurrentHashMap<String, CopyOnWriteArrayList<(GlassConfig) -> Unit>>()
    private val pendingDispatch = ConcurrentHashMap.newKeySet<String>()
    private val lastDispatchAt = ConcurrentHashMap<String, Long>()

    @Volatile
    private var remotePrefs: SharedPreferences? = null

    @Suppress("FieldCanBeLocal")
    private var prefListenerKeep: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun ensureInitialized(processName: String) {
        if (!initialized.compareAndSet(false, true)) return
        initRemotePrefs(processName)
        installBroadcastReceiverHook()
    }

    fun current(packageName: String): GlassConfig {
        configs[packageName]?.let { return it }
        val loaded = readFromRemote(packageName) ?: defaultFor(packageName)
        configs[packageName] = loaded
        return loaded
    }

    fun subscribe(packageName: String, listener: (GlassConfig) -> Unit) {
        listeners.computeIfAbsent(packageName) { CopyOnWriteArrayList() }.add(listener)
    }

    private fun defaultFor(packageName: String): GlassConfig {
        // Safe cold-start defaults before preferences exist:
        // SystemUI & Launcher2 use identity (1.0f) multipliers -> visual no-op until tuned;
        // Atom Island enables native liquid glass cleanly.
        return GlassConfig(enabled = true).normalized(packageName)
    }

    private fun initRemotePrefs(processName: String) {
        val prefs = runCatching {
            XposedBridge.framework().getRemotePreferences(PREF_FILE)
        }.onFailure {
            Log.w(TAG, "remote prefs unavailable in $processName: $it")
        }.getOrNull() ?: return

        remotePrefs = prefs
        for (pkg in OriginOsSystemTargets.systemPackages) {
            readFromRemote(pkg)?.let { configs[pkg] = it }
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null) return@OnSharedPreferenceChangeListener
            val matched = OriginOsSystemTargets.systemPackages.filter { pkg ->
                key == "revision" || key == "app_$pkg" || key.startsWith("appcfg_${pkg}_")
            }
            if (matched.isEmpty()) return@OnSharedPreferenceChangeListener
            matched.forEach { scheduleRemoteReload(it) }
        }
        prefListenerKeep = listener
        runCatching { prefs.registerOnSharedPreferenceChangeListener(listener) }
            .onFailure { Log.w(TAG, "register remote pref listener failed: $it") }
    }

    private fun scheduleRemoteReload(packageName: String) {
        val now = SystemClock.uptimeMillis()
        val last = lastDispatchAt[packageName] ?: 0L
        val delay = if (now - last >= COALESCE_MS) 0L else (last + COALESCE_MS - now).coerceAtLeast(1L)
        if (!pendingDispatch.add(packageName)) return
        val task = Runnable {
            pendingDispatch.remove(packageName)
            lastDispatchAt[packageName] = SystemClock.uptimeMillis()
            val updated = readFromRemote(packageName) ?: return@Runnable
            val rev = runCatching { remotePrefs?.getLong("revision", -1L) ?: -1L }.getOrDefault(-1L)
            accept(packageName, updated, rev)
        }
        if (delay == 0L) main.post(task) else main.postDelayed(task, delay)
    }

    private fun installBroadcastReceiverHook() {
        val registered = AtomicBoolean(false)
        runCatching {
            XposedBridge.hookAllMethods(Application::class.java, "attach", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val context = param.args.firstOrNull() as? Context ?: return
                    if (!registered.compareAndSet(false, true)) return
                    val app = context.applicationContext ?: context
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(ctx: Context?, intent: Intent?) {
                            val extras = intent?.extras ?: return
                            val pkg = extras.getString(ConfigContract.KEY_PACKAGE) ?: return
                            if (!OriginOsSystemTargets.isOriginOsTarget(pkg)) return
                            if (extras.getBoolean(ConfigContract.KEY_TRANSIENT_PREVIEW, false)) return
                            val rev = extras.getLong(ConfigContract.KEY_REVISION, -1L)
                            val parsed = GlassConfig.fromBundle(extras).normalized(pkg)
                            accept(pkg, parsed, rev)
                        }
                    }
                    runCatching {
                        app.registerReceiver(
                            receiver,
                            IntentFilter(ConfigContract.ACTION_CONFIG_RESPONSE),
                            ConfigContract.CONFIG_SYNC_PERMISSION,
                            main,
                            Context.RECEIVER_EXPORTED,
                        )
                    }.onFailure {
                        Log.w(TAG, "register OriginOS config receiver failed: $it")
                    }
                }
            })
        }.onFailure {
            Log.w(TAG, "hook Application.attach for OriginOS live config failed: $it")
        }
    }

    private fun accept(packageName: String, config: GlassConfig, revision: Long) {
        val prevRev = revisions[packageName] ?: -1L
        if (revision >= 0L && prevRev > revision) return
        if (revision >= 0L) revisions[packageName] = revision
        val prev = configs.put(packageName, config)
        if (prev == config) return
        val subs = listeners[packageName] ?: return
        main.post {
            for (sub in subs) {
                runCatching { sub(config) }
                    .onFailure { Log.w(TAG, "OriginOS config subscriber error ($packageName)", it) }
            }
        }
    }

    private fun readFromRemote(packageName: String): GlassConfig? = runCatching {
        val p = remotePrefs ?: return null
        if (!p.contains("revision")) return null
        val enabled = p.getBoolean("app_$packageName", true)
        val hasOverride = p.getBoolean("appcfg_${packageName}_override", false)
        val prefix = if (hasOverride) "appcfg_${packageName}_" else "glass_"
        val d = GlassConfig()
        GlassConfig(
            enabled = enabled,
            originGlassTint = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_GLASS_TINT, d.originGlassTint),
            originGlassBlur = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_GLASS_BLUR, d.originGlassBlur),
            originGlassSat = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_GLASS_SAT, d.originGlassSat),
            originGlassAlpha = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_GLASS_ALPHA, d.originGlassAlpha),
            originGlassRefraction = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_GLASS_REFRACTION, d.originGlassRefraction),
            originGlassRefractionRange = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_GLASS_REFRACTION_RANGE, d.originGlassRefractionRange),
            originGlassLight = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_GLASS_LIGHT, d.originGlassLight),
            originGlassLightWidth = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_GLASS_LIGHT_WIDTH, d.originGlassLightWidth),
            originGlassDispersion = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_GLASS_DISPERSION, d.originGlassDispersion),
            originCcTint = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_CC_TINT, d.originCcTint),
            originCcBlur = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_CC_BLUR, d.originCcBlur),
            originBgBlur = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_BG_BLUR, d.originBgBlur),
            originExcludeOtherWindows = p.getBoolean(prefix + ConfigContract.KEY_ORIGIN_EXCLUDE_OTHER_WINDOWS, d.originExcludeOtherWindows),
            originNcTextGlass = p.getBoolean(prefix + ConfigContract.KEY_ORIGIN_NC_TEXT_GLASS, d.originNcTextGlass),
            originIslandStyle = p.getString(prefix + ConfigContract.KEY_ORIGIN_ISLAND_STYLE, d.originIslandStyle) ?: d.originIslandStyle,
            originIslandBlur = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_ISLAND_BLUR, d.originIslandBlur),
            originIslandRefraction = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_ISLAND_REFRACTION, d.originIslandRefraction),
            originIslandRefractionRange = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_ISLAND_REFRACTION_RANGE, d.originIslandRefractionRange),
            originIslandLight = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_ISLAND_LIGHT, d.originIslandLight),
            originIslandFps = p.getInt(prefix + ConfigContract.KEY_ORIGIN_ISLAND_FPS, d.originIslandFps),
            originIslandAutoInvert = p.getBoolean(prefix + ConfigContract.KEY_ORIGIN_ISLAND_AUTO_INVERT, d.originIslandAutoInvert),
            originIslandContrastProtection = p.getBoolean(prefix + ConfigContract.KEY_ORIGIN_ISLAND_CONTRAST_PROTECTION, d.originIslandContrastProtection),
            originLauncherDockGlass = p.getBoolean(prefix + ConfigContract.KEY_ORIGIN_LAUNCHER_DOCK_GLASS, d.originLauncherDockGlass),
            originLauncherFolderGlass = p.getBoolean(prefix + ConfigContract.KEY_ORIGIN_LAUNCHER_FOLDER_GLASS, d.originLauncherFolderGlass),
            originLauncherOtherGlass = p.getBoolean(prefix + ConfigContract.KEY_ORIGIN_LAUNCHER_OTHER_GLASS, d.originLauncherOtherGlass),
            originLauncherDockRadius = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_LAUNCHER_DOCK_RADIUS, d.originLauncherDockRadius),
            originLauncherWidgetShade = p.getFloat(prefix + ConfigContract.KEY_ORIGIN_LAUNCHER_WIDGET_SHADE, d.originLauncherWidgetShade),
        ).normalized(packageName)
    }.getOrNull()
}
