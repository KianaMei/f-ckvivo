package dev.ganvivo.bgguard.installer;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.Bundle;

import dev.ganvivo.bgguard.Hooks;
import dev.ganvivo.bgguard.Logx;
import io.github.libxposed.api.XposedModule;

/**
 * 安全中心（com.vivo.safecenter）隔离箱拦截 Hook。
 * 阻断自动/安装移入隔离箱，保留用户在安全中心手动移出已有隔离应用的能力。
 */
public final class SafeCenterHooks {

    private static final String CLS_SECURE_PROVIDER = "com.vivo.safecenter.provider.SecureProvider";
    private static final String CLS_SHOW_ISOLATION_ACT =
            "com.vivo.safecenter.isolation.ShowIsolationDialogActivity";

    private static final String METHOD_IS_INSTALLER_SUPPORT = "isInstallerIsolationSupport";
    private static final String KEY_INSTALLER_SUPPORT =
            "com.vivo.safecenter.isolation_support_installer";

    private static final String METHOD_SET_APP_TO_ISO = "method_set_app_to_isolationBox";
    private static final String METHOD_BATCH_MOVE_IN = "method_batch_move_in_isolation_box";
    private static final String KEY_SET_PER_RESULT = "set_per_state_result";

    private SafeCenterHooks() {
    }

    public static int install(XposedModule module, ClassLoader cl) {
        int count = 0;
        count += installProviderHook(module, cl);
        count += installIsolationDialogHook(module, cl);
        count += installStartActivityFilterHook(module);
        return count;
    }

    private static int installProviderHook(XposedModule module, ClassLoader cl) {
        Class<?> providerCls = Hooks.findClassOrNull(CLS_SECURE_PROVIDER, cl);
        if (providerCls == null) {
            return 0;
        }
        return Hooks.hookMethod(module, providerCls, "call", chain -> {
            Object methodObj = chain.getArg(0);
            if (methodObj instanceof String && InstallerSwitches.isDisableQuarantine(null)) {
                String method = (String) methodObj;
                if (METHOD_IS_INSTALLER_SUPPORT.equals(method)) {
                    Bundle res = new Bundle();
                    res.putBoolean(KEY_INSTALLER_SUPPORT, false);
                    return res;
                }
                if (METHOD_SET_APP_TO_ISO.equals(method) || METHOD_BATCH_MOVE_IN.equals(method)) {
                    Logx.i("installer: blocked SecureProvider.call method=" + method);
                    Bundle res = new Bundle();
                    res.putBoolean(KEY_SET_PER_RESULT, false);
                    return res;
                }
            }
            return chain.proceed();
        }, String.class, String.class, Bundle.class);
    }

    private static int installIsolationDialogHook(XposedModule module, ClassLoader cl) {
        Class<?> dialogCls = Hooks.findClassOrNull(CLS_SHOW_ISOLATION_ACT, cl);
        if (dialogCls == null) {
            return 0;
        }
        return Hooks.hookMethod(module, dialogCls, "onCreate", chain -> {
            Object result = chain.proceed();
            Object self = chain.getThisObject();
            if (self instanceof Activity) {
                Activity act = (Activity) self;
                if (InstallerSwitches.isDisableQuarantine(act) && !act.isFinishing()) {
                    Logx.i("installer: auto-finished ShowIsolationDialogActivity");
                    act.finish();
                }
            }
            return result;
        }, Bundle.class);
    }

    private static int installStartActivityFilterHook(XposedModule module) {
        return Hooks.hookAllByName(module, ContextWrapper.class, "startActivity", chain -> {
            if (!chain.getArgs().isEmpty() && chain.getArg(0) instanceof Intent) {
                Intent intent = (Intent) chain.getArg(0);
                ComponentName comp = intent.getComponent();
                if (comp != null && CLS_SHOW_ISOLATION_ACT.equals(comp.getClassName())) {
                    Object self = chain.getThisObject();
                    Context ctx = self instanceof Context ? (Context) self : null;
                    if (InstallerSwitches.isDisableQuarantine(ctx)) {
                        Logx.i("installer: suppressed startActivity -> ShowIsolationDialogActivity");
                        return null;
                    }
                }
            }
            return chain.proceed();
        });
    }
}
