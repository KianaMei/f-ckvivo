package dev.ganvivo.installerunlocker;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

import io.github.libxposed.api.XposedModule;

/**
 * i管家（com.iqoo.secure）安装查杀与事后弹窗拦截 Hook。
 *
 * 1. VirusScanService：保留内部客户端校验链，仅在扫描引擎调度层及回传打包阶段返回零风险（virusType=0），
 *    避免触发多引擎（TMS/AVL/QVS/Vivo云引擎/本地AI模型）耗时扫描与警告；
 * 2. ScanActionReceiver：屏蔽 com.vivo.packageinstaller.riskapk、virusWarning 与 PACKAGE_ADDED 事后查毒；
 * 3. ShowVirusDialogActivity：兜底立即 finish 病毒提示弹窗。
 */
final class IqooSecureHooks {

    private static final String ACTION_RISK_APK = "com.vivo.packageinstaller.riskapk";
    private static final String ACTION_VIRUS_WARNING = "com.iqoo.secure.virusWarning";
    private static final String ACTION_VIRUS_ADDED_1 = "android.intent.action.VIRUS_PACKAGE_ADDED";
    private static final String ACTION_VIRUS_ADDED_2 = "vivo.intent.action.VIRUS_PACKAGE_ADDED";

    private IqooSecureHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        int count = 0;
        count += installVirusScanServiceHooks(module, cl);
        count += installFastEngineBypassHook(module, cl);
        count += installScanReceiverHook(module, cl);
        count += installVirusDialogFinishHook(module, cl);
        return count;
    }

    private static int installVirusScanServiceHooks(XposedModule module, ClassLoader cl) {
        Class<?> serviceCls = Hooks.findClassOrNull("com.iqoo.secure.service.VirusScanService", cl);
        if (serviceCls == null) {
            return 0;
        }
        int count = 0;
        for (Class<?> inner : serviceCls.getDeclaredClasses()) {
            if (!Handler.class.isAssignableFrom(inner)) {
                continue;
            }
            count += Hooks.hookMethod(module, inner, "handleMessage", chain -> {
                Object msgObj = chain.getArg(0);
                if (msgObj instanceof Message) {
                    Message msg = (Message) msgObj;
                    // what == 2 为扫描完毕汇总列表后回传给客户端的分支，清空列表即走官方安全分支 (virusType=0)
                    if (msg.what == 2 && (msg.obj instanceof List) && FeatureSwitches.isBypassRisk(null)) {
                        if (!((List<?>) msg.obj).isEmpty()) {
                            Logx.i("Sanitized VirusScanService reply list -> empty (safe)");
                            msg.obj = Collections.emptyList();
                        }
                    }
                }
                return chain.proceed();
            }, Message.class);
        }
        return count;
    }

    private static int installFastEngineBypassHook(XposedModule module, ClassLoader cl) {
        Class<?> engineMgrCls = Hooks.findClassOrNull("po.y", cl);
        Class<?> entityCls = Hooks.findClassOrNull(
                "com.iqoo.secure.virusscan.virusengine.data.VivoVirusEntity", cl);
        Class<?> callbackCls = Hooks.findClassOrNull("com.iqoo.secure.service.VirusScanService$e", cl);
        if (engineMgrCls == null || entityCls == null || callbackCls == null) {
            return 0;
        }
        final Method onResultMethod = Hooks.findMethodOrNull(callbackCls, "a", entityCls);
        if (onResultMethod == null) {
            return 0;
        }

        return Hooks.hookAllByName(module, engineMgrCls, "p", chain -> {
            List<Object> args = chain.getArgs();
            if (args.size() == 4 && args.get(3) != null
                    && callbackCls.isInstance(args.get(3))
                    && FeatureSwitches.isBypassRisk(null)) {
                try {
                    Logx.i("Short-circuited VirusEngineManager.p -> clean");
                    onResultMethod.invoke(args.get(3), new Object[]{null});
                    return null;
                } catch (Throwable t) {
                    Logx.w("VirusEngineManager.p shortcut failed, fallback to reply filter", t);
                }
            }
            return chain.proceed();
        });
    }

    private static int installScanReceiverHook(XposedModule module, ClassLoader cl) {
        Class<?> receiverCls = Hooks.findClassOrNull(
                "com.iqoo.secure.virusscan.receiver.ScanActionReceiver", cl);
        if (receiverCls == null) {
            return 0;
        }
        return Hooks.hookMethod(module, receiverCls, "onReceive", chain -> {
            Object ctxObj = chain.getArg(0);
            Object intentObj = chain.getArg(1);
            Context ctx = ctxObj instanceof Context ? (Context) ctxObj : null;
            if (intentObj instanceof Intent && FeatureSwitches.isBypassRisk(ctx)) {
                String action = ((Intent) intentObj).getAction();
                if (ACTION_RISK_APK.equals(action)
                        || ACTION_VIRUS_WARNING.equals(action)
                        || ACTION_VIRUS_ADDED_1.equals(action)
                        || ACTION_VIRUS_ADDED_2.equals(action)
                        || Intent.ACTION_PACKAGE_ADDED.equals(action)) {
                    Logx.i("Blocked ScanActionReceiver action=" + action);
                    return null;
                }
            }
            return chain.proceed();
        }, Context.class, Intent.class);
    }

    private static int installVirusDialogFinishHook(XposedModule module, ClassLoader cl) {
        Class<?> dialogCls = Hooks.findClassOrNull(
                "com.iqoo.secure.ui.virusscan.ShowVirusDialogActivity", cl);
        if (dialogCls == null) {
            return 0;
        }
        return Hooks.hookMethod(module, dialogCls, "onCreate", chain -> {
            Object result = chain.proceed();
            Object self = chain.getThisObject();
            if (self instanceof Activity) {
                Activity act = (Activity) self;
                if (FeatureSwitches.isBypassRisk(act) && !act.isFinishing()) {
                    Logx.i("Auto-finished ShowVirusDialogActivity");
                    act.finish();
                }
            }
            return result;
        }, Bundle.class);
    }
}
