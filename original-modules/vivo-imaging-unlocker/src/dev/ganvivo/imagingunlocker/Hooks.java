package dev.ganvivo.imagingunlocker;

import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * libxposed API 102 安全反射与 PROTECTIVE Hook 封装。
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
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Class<?> loadClassOrNull(String name, ClassLoader cl) {
        try {
            return Class.forName(name, true, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Method findMethodOrNull(Class<?> clazz, String name, Class<?>... types) {
        Class<?> c = clazz;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    static Field findFieldOrNull(Class<?> clazz, String name) {
        Class<?> c = clazz;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    static Object getStaticFieldOrNull(Class<?> clazz, String name) {
        if (clazz == null) {
            return null;
        }
        try {
            Field f = findFieldOrNull(clazz, name);
            return f == null ? null : f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String getSystemProperty(String key, String def) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getDeclaredMethod("get", String.class, String.class);
            Object v = get.invoke(null, key, def);
            return v instanceof String ? (String) v : def;
        } catch (Throwable ignored) {
            return def;
        }
    }
}
