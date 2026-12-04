package dev.ganvivo.vivoworkbench;

import android.app.Application;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * OriginOS 交互工具箱（libxposed API 102 统一入口）。
 *
 * 融合 6 项轻量 OriginOS 系统微调（零 system_server 作用域，6 个独立作用域按包隔离）：
 *  1. 原子工作台 + 外屏四分屏 + 扇形最近任务 + 内屏堆叠切换（com.android.systemui / com.vivo.recents / com.bbk.launcher2）
 *  2. 小窗无极自由调比例（com.android.systemui，共用一次注入）
 *  3. 纯净三指截屏（com.vivo.smartshot）
 *  4. 文件库动作栏扩展 VPortal Plus（com.vivo.vportal，仅主进程）
 *  5. vivo 输入法 Pro 增强（com.vivo.ai.ime.nex，仅主进程）
 *  6. 跨页自动回图标 + 深层文件夹自动展开定位（com.bbk.launcher2，仅主进程，双独立实时开关）
 *  7. 全应用多窗口解锁：小窗按钮 + 已运行任务切小窗 + 分屏（MultiWindowUnlockHooks，零 system_server）
 *
 * 已知缺口：名单外且未运行的 App 从侧边栏拖出仍全屏（server 侧 computeLaunchParams 不算 bounds，不 hook），
 * 先跑起来再从最近任务切小窗即可。
 */
public final class LibXposedEntry extends XposedModule {

    static final String VERSION = "0.4.7";

    private static volatile String sProcessName;

    private static final Set<String> INSTALLED_KEYS =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        String proc = param == null ? null : param.getProcessName();
        sProcessName = proc;
        boolean isSys = param != null && param.isSystemServer();
        Logx.i("OriginToolbox " + VERSION + " loaded process=" + proc + " systemServer=" + isSys);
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
        if ("system_server".equals(currentProcessName())) {
            return;
        }
        if (!OuterScreenGuard.isOriginOs()) {
            return;
        }

        String proc = currentProcessName();
        String key = pkg + "@" + System.identityHashCode(cl);
        if (INSTALLED_KEYS.contains(key)) {
            return;
        }

        Logx.d("onPackageReady pkg=" + pkg + " proc=" + proc + " cl=" + cl.getClass().getSimpleName());

        int installed = 0;
        if ("com.android.systemui".equals(pkg)) {
            if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_WORKBENCH)) {
                installed += SystemUiWorkbenchHooks.install(this, cl);
                installed += SystemUiSplitHooks.install(this, cl);
            }
            installed += FreeformResizeHooks.install(this, cl);
            installed += MultiWindowUnlockHooks.installTaskInfo(this);
            installed += MultiWindowUnlockHooks.installSystemUi(this, cl);
        } else if ("com.vivo.recents".equals(pkg)) {
            if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_WORKBENCH)) {
                int recentsInstalled = RecentsWorkbenchHooks.install(this, cl);
                if (recentsInstalled == 0) {
                    recentsInstalled = PluginBridge.install(this, cl);
                }
                installed += recentsInstalled;
            }
        } else if ("com.bbk.launcher2".equals(pkg)) {
            if (proc == null || "com.bbk.launcher2".equals(proc)) {
                installed += LauncherHomeReturnHooks.install(this, cl);
                installed += MultiWindowUnlockHooks.installLauncher(this, cl);
            }
            installed += MultiWindowUnlockHooks.installTaskInfo(this);
            if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_WORKBENCH)) {
                installed += LauncherSplitHooks.install(this, cl);
                installed += FanRecentsHooks.installLauncherSide(this, cl);
                int recentsInstalled = RecentsWorkbenchHooks.install(this, cl);
                if (recentsInstalled == 0) {
                    recentsInstalled = PluginBridge.install(this, cl);
                }
                installed += recentsInstalled;
            }
        } else if ("com.vivo.smartshot".equals(pkg)) {
            installed += SmartShotCleanHooks.install(this, cl);
        } else if ("com.vivo.vportal".equals(pkg)) {
            if (proc == null || "com.vivo.vportal".equals(proc)) {
                installed += VPortalHooks.install(this, cl);
            }
        } else if ("com.vivo.ai.ime.nex".equals(pkg)) {
            // 严格仅在主进程挂载，绝不触碰 :vivoasr / :webView / :crash
            if ("com.vivo.ai.ime.nex".equals(proc)) {
                installed += VivoImeHooks.install(this, cl);
            }
        }

        if (installed > 0) {
            INSTALLED_KEYS.add(key);
            Logx.i("OriginToolbox ready pkg=" + pkg + " proc=" + proc + " hooks=" + installed);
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
