package dev.ganvivo.installerunlocker;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * libxposed API 102 反射与 Hook 辅助。
 */
final class Hooks {

    private Hooks() {
    }

    static XposedInterface.HookHandle hook(
            XposedModule module,
            Executable executable,
            XposedInterface.Hooker hooker) {
        return module.hook(executable)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(hooker);
    }

    static Class<?> findClassOrNull(String name, ClassLoader cl) {
        if (name == null || cl == null) {
            return null;
        }
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Method findMethodOrNull(Class<?> clazz, String name, Class<?>... paramTypes) {
        Class<?> c = clazz;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(name, paramTypes);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    static Constructor<?> findConstructorOrNull(Class<?> clazz, Class<?>... paramTypes) {
        if (clazz == null) {
            return null;
        }
        try {
            Constructor<?> c = clazz.getDeclaredConstructor(paramTypes);
            c.setAccessible(true);
            return c;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static int hookMethod(
            XposedModule module,
            Class<?> clazz,
            String name,
            XposedInterface.Hooker hooker,
            Class<?>... paramTypes) {
        Method m = findMethodOrNull(clazz, name, paramTypes);
        if (m == null) {
            return 0;
        }
        try {
            hook(module, m, hooker);
            return 1;
        } catch (Throwable t) {
            Logx.w("hook fail " + clazz.getSimpleName() + "." + name, t);
            return 0;
        }
    }

    static int hookAllByName(
            XposedModule module,
            Class<?> clazz,
            String methodName,
            XposedInterface.Hooker hooker) {
        if (clazz == null || methodName == null) {
            return 0;
        }
        int count = 0;
        for (Method m : clazz.getDeclaredMethods()) {
            if (!m.getName().equals(methodName)) {
                continue;
            }
            try {
                m.setAccessible(true);
                hook(module, m, hooker);
                count++;
            } catch (Throwable t) {
                Logx.w("hookAll fail " + clazz.getSimpleName() + "." + methodName, t);
            }
        }
        return count;
    }

    static Object invokeOrNull(Object target, String methodName) {
        if (target == null) {
            return null;
        }
        Method m = findMethodOrNull(target.getClass(), methodName);
        if (m == null) {
            return null;
        }
        try {
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void invokeVoid(Object target, String methodName, Class<?> argType, Object arg) {
        if (target == null) {
            return;
        }
        Method m = findMethodOrNull(target.getClass(), methodName, argType);
        if (m == null) {
            return;
        }
        try {
            m.invoke(target, arg);
        } catch (Throwable ignored) {
        }
    }

    static boolean invokeBoolean(Object target, String methodName, boolean fallback) {
        Object res = invokeOrNull(target, methodName);
        return res instanceof Boolean ? ((Boolean) res).booleanValue() : fallback;
    }
}
