package dev.ganvivo.installerunlocker;

import android.content.ContextWrapper;
import android.content.Intent;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * 软件包安装程序（com.android.packageinstaller）兼容 Hook。
 * 安装确认、取消和会话结果由系统安装器处理。
 */
final class PkgInstallerHooks {

    private static final String ACTION_RISK_APK = "com.vivo.packageinstaller.riskapk";

    private PkgInstallerHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        int count = 0;
        // 保留系统的确认状态转换，让 ADB 会话通过原有确认路径完成。
        count += installStrategyResultHooks(module, cl);
        count += installRiskScanWaitHooks(module, cl);
        count += installAuthSkipHook(module, cl);
        count += installQuarantineHooks(module, cl);
        count += installRiskBroadcastSuppressHook(module);
        count += installOptionalFallbackHooks(module, cl);
        return count;
    }

    private static int installStrategyResultHooks(XposedModule module, ClassLoader cl) {
        Class<?> vmCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.vivo.viewmodel.InterceptViewModel", cl);
        Class<?> viewStageCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.vivo.model.ViewStage", cl);
        final Class<?> svcDoneCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.vivo.model.InterceptServiceStrategyDone", cl);
        final Class<?> virusDoneCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.vivo.model.VirusScanStrategyDone", cl);
        final Class<?> virusInfoCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.vivo.model.VirusInfo", cl);

        if (vmCls == null || viewStageCls == null) {
            return 0;
        }

        final Constructor<?> virusInfoCtor = virusInfoCls != null
                ? Hooks.findConstructorOrNull(virusInfoCls)
                : null;

        return Hooks.hookMethod(module, vmCls, "onStrategyResult", chain -> {
            Object stage = chain.getArg(0);
            if (stage == null) {
                return chain.proceed();
            }
            try {
                boolean bypassRisk = FeatureSwitches.isBypassRisk(null);
                boolean disableIso = FeatureSwitches.isDisableQuarantine(null);
                if (!bypassRisk && !disableIso) {
                    return chain.proceed();
                }

                if (svcDoneCls != null && svcDoneCls.isInstance(stage)) {
                    Object resp = Hooks.invokeOrNull(stage, "getInterceptServiceResponse");
                    cleanInterceptResponse(resp, bypassRisk, disableIso);
                } else if (virusDoneCls != null && virusDoneCls.isInstance(stage)) {
                    Object resp = Hooks.invokeOrNull(stage, "getInterceptServiceResponse");
                    cleanInterceptResponse(resp, bypassRisk, disableIso);
                    Object virusInfo = Hooks.invokeOrNull(stage, "getVirusInfo");
                    if (virusInfo == null && bypassRisk && virusInfoCtor != null) {
                        virusInfo = virusInfoCtor.newInstance();
                        Hooks.invokeVoid(stage, "setVirusInfo", virusInfoCls, virusInfo);
                    }
                    if (bypassRisk) {
                        cleanVirusInfo(virusInfo);
                    }
                }
            } catch (Throwable t) {
                Logx.w("onStrategyResult sanitize failed", t);
            }
            return chain.proceed();
        }, viewStageCls);
    }

    private static void cleanInterceptResponse(Object resp, boolean bypassRisk, boolean disableIso) {
        if (resp == null) {
            return;
        }
        if (bypassRisk) {
            Hooks.invokeVoid(resp, "setSafeLevel", int.class, Integer.valueOf(1));
            Hooks.invokeVoid(resp, "setInterceptModel", int.class, Integer.valueOf(0));
            Hooks.invokeVoid(resp, "setInterceptModelSubType", int.class, Integer.valueOf(0));
            Hooks.invokeVoid(resp, "setServerType", int.class, Integer.valueOf(0));
            Hooks.invokeVoid(resp, "setAuthenticationRequired", boolean.class, Boolean.FALSE);
            Hooks.invokeVoid(resp, "setAppNamePopup", boolean.class, Boolean.FALSE);
            Hooks.invokeVoid(resp, "setShowUnderstandRisk", boolean.class, Boolean.FALSE);
            Hooks.invokeVoid(resp, "setShowUnderstandRiskForFraud", boolean.class, Boolean.FALSE);
            Hooks.invokeVoid(resp, "setShowUnderstandRiskForManageRisk", boolean.class, Boolean.FALSE);
        }
        if (disableIso) {
            Class<?> isoCls = Hooks.findClassOrNull(
                    "com.android.packageinstaller.vivo.model.IsolationBoxInfo",
                    resp.getClass().getClassLoader());
            if (isoCls != null) {
                Method m = Hooks.findMethodOrNull(resp.getClass(), "setIsolationBoxInfo", isoCls);
                if (m != null) {
                    try {
                        m.invoke(resp, new Object[]{null});
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private static void cleanVirusInfo(Object virusInfo) {
        if (virusInfo == null) {
            return;
        }
        Hooks.invokeVoid(virusInfo, "setVirusScanStatus", int.class, Integer.valueOf(1));
        Hooks.invokeVoid(virusInfo, "setVirusType", int.class, Integer.valueOf(0));
        Hooks.invokeVoid(virusInfo, "setInstallationForbidden", boolean.class, Boolean.FALSE);
        Hooks.invokeVoid(virusInfo, "setFraudLevel", String.class, "0");
        Hooks.invokeVoid(virusInfo, "setFraudType", int.class, Integer.valueOf(0));
        Hooks.invokeVoid(virusInfo, "setVirusDes", String.class, "");
        Hooks.invokeVoid(virusInfo, "setVirusRiskType", int.class, Integer.valueOf(0));
        Hooks.invokeVoid(virusInfo, "setDangerousName", String.class, "");
        Hooks.invokeVoid(virusInfo, "setRiskCode", String.class, "");
    }

    private static int installRiskScanWaitHooks(XposedModule module, ClassLoader cl) {
        Class<?> calcCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.vivo.view.RiskScanAnimatorCalculator", cl);
        if (calcCls == null) {
            return 0;
        }
        int count = 0;

        count += Hooks.hookMethod(module, calcCls, "calculateIntervalByVirusScanDuration", chain -> {
            if (FeatureSwitches.isBypassRisk(null)) {
                return Long.valueOf(0L);
            }
            return chain.proceed();
        });

        count += Hooks.hookMethod(module, calcCls, "tryStartScan", chain -> {
            if (FeatureSwitches.isBypassRisk(null)) {
                return null;
            }
            return chain.proceed();
        });

        count += Hooks.hookMethod(module, calcCls, "delayExecution", chain -> {
            Object arg = chain.getArg(0);
            if (arg instanceof Runnable && FeatureSwitches.isBypassRisk(null)) {
                ((Runnable) arg).run();
                return null;
            }
            return chain.proceed();
        }, Runnable.class);

        return count;
    }

    private static int installAuthSkipHook(XposedModule module, ClassLoader cl) {
        Class<?> interceptActCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.PackageInterceptActivity", cl);
        if (interceptActCls == null) {
            return 0;
        }
        Class<?> superCls = interceptActCls.getSuperclass();
        if (superCls == null) {
            return 0;
        }
        return Hooks.hookMethod(module, superCls, "o", chain -> {
            if (FeatureSwitches.isBypassRisk(null)) {
                return Boolean.FALSE;
            }
            return chain.proceed();
        });
    }

    private static int installQuarantineHooks(XposedModule module, ClassLoader cl) {
        int count = 0;
        Class<?> qViewCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.vivo.view.QuarantineView", cl);
        if (qViewCls != null) {
            count += Hooks.hookAllByName(module, qViewCls, "isSupportIsolationBox", chain -> {
                if (FeatureSwitches.isDisableQuarantine(null)) {
                    return Boolean.FALSE;
                }
                return chain.proceed();
            });
            count += Hooks.hookAllByName(module, qViewCls, "isShowIsoBox", chain -> {
                if (FeatureSwitches.isDisableQuarantine(null)) {
                    return Boolean.FALSE;
                }
                return chain.proceed();
            });
            count += Hooks.hookAllByName(module, qViewCls, "shoDialogStyle", chain -> {
                if (FeatureSwitches.isDisableQuarantine(null)) {
                    return Integer.valueOf(0);
                }
                return chain.proceed();
            });
            // 返回 0 (DEFAULT_MOVE_QUARANTINE) 可同时屏蔽 NewInstallInstalling 的隔离横幅引导
            count += Hooks.hookAllByName(module, qViewCls, "moveToIso", chain -> {
                if (FeatureSwitches.isDisableQuarantine(null)) {
                    return Integer.valueOf(0);
                }
                return chain.proceed();
            });
        }

        Class<?> installVmCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.vivo.viewmodel.InstallViewModel", cl);
        if (installVmCls != null) {
            count += Hooks.hookMethod(module, installVmCls, "setAppToIsolationBox", chain -> {
                if (FeatureSwitches.isDisableQuarantine(null)) {
                    Logx.i("Blocked InstallViewModel.setAppToIsolationBox pkg=" + chain.getArg(0));
                    return null;
                }
                return chain.proceed();
            }, String.class);
        }

        Class<?> installingCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.NewInstallInstalling", cl);
        Class<?> installedIsoInfoCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.vivo.model.InstalledIsolationInfo", cl);
        if (installingCls != null && installedIsoInfoCls != null) {
            count += Hooks.hookMethod(module, installingCls, "v", chain -> {
                if (FeatureSwitches.isDisableQuarantine(null)) {
                    return null;
                }
                return chain.proceed();
            }, installedIsoInfoCls, boolean.class, int.class);
        }

        return count;
    }

    private static int installRiskBroadcastSuppressHook(XposedModule module) {
        return Hooks.hookAllByName(module, ContextWrapper.class, "sendBroadcast", chain -> {
            if (!chain.getArgs().isEmpty() && chain.getArg(0) instanceof Intent) {
                Intent intent = (Intent) chain.getArg(0);
                if (ACTION_RISK_APK.equals(intent.getAction()) && FeatureSwitches.isBypassRisk(null)) {
                    Logx.i("Suppressed broadcast: " + ACTION_RISK_APK);
                    return null;
                }
            }
            return chain.proceed();
        });
    }

    private static int installOptionalFallbackHooks(XposedModule module, ClassLoader cl) {
        int count = 0;

        Class<?> switchUtilsCls = Hooks.findClassOrNull("x1.p0", cl);
        if (switchUtilsCls != null) {
            count += Hooks.hookMethod(module, switchUtilsCls, "d", chain -> {
                if (FeatureSwitches.isBypassRisk(null)) {
                    return Boolean.FALSE;
                }
                return chain.proceed();
            });
        }

        Class<?> virusStrategyCls = Hooks.findClassOrNull("r1.C0856k", cl);
        Class<?> virusInfoCls = Hooks.findClassOrNull(
                "com.android.packageinstaller.vivo.model.VirusInfo", cl);
        if (virusStrategyCls != null && virusInfoCls != null) {
            count += Hooks.hookMethod(module, virusStrategyCls, "e", chain -> {
                if (FeatureSwitches.isBypassRisk(null)) {
                    cleanVirusInfo(chain.getArg(0));
                }
                return chain.proceed();
            }, virusInfoCls);
        }

        return count;
    }
}
