package dev.ganvivo.bgguard;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

public final class Hooks {
    private static final Set<Executable> INSTALLED = new HashSet<>();

    private Hooks() {
    }

    public static synchronized void hook(
            XposedModule module,
            Executable executable,
            XposedInterface.Hooker hooker) {
        if (INSTALLED.contains(executable)) return;
        module.hook(executable)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(hooker);
        INSTALLED.add(executable);
    }

    public static Class<?> findClassOrNull(String name, ClassLoader cl) {
        if (name == null || cl == null) {
            return null;
        }
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Constructor<?> findConstructorOrNull(Class<?> clazz, Class<?>... paramTypes) {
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

    public static int hookMethod(
            XposedModule module,
            Class<?> clazz,
            String name,
            XposedInterface.Hooker hooker,
            Class<?>... paramTypes) {
        Method m = findMethod(clazz, name, paramTypes);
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

    public static int hookAllByName(
            XposedModule module,
            Class<?> clazz,
            String methodName,
            XposedInterface.Hooker hooker) {
        if (clazz == null || methodName == null) {
            return 0;
        }
        int count = 0;
        Method[] methods;
        try {
            methods = clazz.getDeclaredMethods();
        } catch (LinkageError | SecurityException e) {
            Logx.w("Cannot resolve methods of " + clazz.getName(), e);
            return 0;
        }
        for (Method m : methods) {
            if (!m.getName().equals(methodName)) {
                continue;
            }
            try {
                m.setAccessible(true);
                hook(module, m, hooker);
                count++;
            } catch (Throwable t) {
                Logx.w("hook fail " + clazz.getName() + "." + methodName, t);
            }
        }
        return count;
    }

    public static Method findMethod(Class<?> clazz, String name, Class<?>... params) {
        Class<?> cur = clazz;
        while (cur != null) {
            try {
                Method m = cur.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    public static Field findField(Class<?> clazz, String name) {
        Class<?> cur = clazz;
        while (cur != null) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    public static Object getFieldValue(Object target, String name) {
        if (target == null || name == null) {
            return null;
        }
        try {
            Field f = findField(target.getClass(), name);
            return f != null ? f.get(target) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object invokeOrNull(Object target, String methodName) {
        if (target == null) {
            return null;
        }
        Method m = findMethod(target.getClass(), methodName);
        if (m == null) {
            return null;
        }
        try {
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void invokeVoid(Object target, String methodName, Class<?> argType, Object arg) {
        if (target == null) {
            return;
        }
        Method m = findMethod(target.getClass(), methodName, argType);
        if (m == null) {
            return;
        }
        try {
            m.invoke(target, arg);
        } catch (Throwable ignored) {
        }
    }
}
