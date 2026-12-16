package com.nsgmod.networkid;

import android.app.Activity;
import android.view.Menu;
import android.view.View;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Resolve only NSG's header callback and its JNI data API. No R8 class names. */
final class HostBindings {
    final Method update, getProperty, printDetail;
    final Constructor<?> iterator;
    final Method reverse, prev, end, key, value;
    private final Method getView;
    private final Field root;
    private Field singleton, source, radio;

    static Method menuCallback(ClassLoader loader, String activityName)
            throws ReflectiveOperationException {
        Class<?> activity = Class.forName(activityName, false, loader).asSubclass(Activity.class);
        // Never hook a framework method inherited by other screens.
        Method callback = activity.getDeclaredMethod("onPrepareOptionsMenu", Menu.class);
        if (callback.getReturnType() != boolean.class || Modifier.isStatic(callback.getModifiers()))
            throw new NoSuchMethodException(activityName + ".onPrepareOptionsMenu");
        return callback;
    }

    static HostBindings resolve(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> header = Class.forName("com.qtrun.udv.header.HeaderCGIFragment", false, loader);
        Class<?> data = Class.forName("com.qtrun.sys.DataSource", false, loader);
        Class<?> property = Class.forName("com.qtrun.sys.Property", false, loader);
        Class<?> iter = Class.forName("com.qtrun.sys.Property$Iterator", false, loader);
        HostBindings bindings = new HostBindings(header, data, property, iter);
        try {
            Class<?> workspace = Class.forName("com.qtrun.sys.Workspace", false, loader);
            bindings.singleton = uniqueField(workspace, workspace, true);
            bindings.source = uniqueField(workspace, data, false);
            bindings.radio = findRadio(workspace, data);
        } catch (ReflectiveOperationException | LinkageError | SecurityException ignored) {
            // The header itself provides the selected data source and module.
        }
        return bindings;
    }

    HostBindings(Class<?> header, Class<?> data, Class<?> property, Class<?> iter)
            throws ReflectiveOperationException {
        update = findUpdate(header, data);
        getProperty = instanceMethod(data, "getProperty", property, String.class, int.class);
        printDetail = instanceMethod(data, "printDetail", String.class, long.class, int.class);
        iterator = iter.getDeclaredConstructor(property);
        iterator.setAccessible(true);
        reverse = instanceMethod(iter, "reverse", void.class, long.class);
        prev = instanceMethod(iter, "prev", void.class);
        end = instanceMethod(iter, "end", boolean.class);
        key = instanceMethod(iter, "key", long.class);
        value = instanceMethod(iter, "value", Object.class);

        Method getter = null;
        try {
            getter = instanceMethod(header, "getView", View.class);
        } catch (NoSuchMethodException ignored) {
            // Optimized AndroidX fragments usually retain only the root View field.
        }
        getView = getter;
        root = getter == null ? uniqueField(header, View.class, false) : null;
        if (getter == null && root == null) throw new NoSuchFieldException("CGI fragment root");
    }

    static Method findUpdate(Class<?> header, Class<?> data) throws NoSuchMethodException {
        Method found = null;
        for (Method m : header.getDeclaredMethods()) {
            int flags = m.getModifiers();
            if (Modifier.isStatic(flags) || Modifier.isAbstract(flags) || m.getReturnType() != void.class)
                continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length != 4 || p[0] != data || p[1] != long.class || p[3] != Object.class
                    || (p[2] != short.class && p[2] != int.class)) continue;
            if (found != null) throw new NoSuchMethodException("Ambiguous CGI update");
            found = m;
        }
        if (found == null) throw new NoSuchMethodException("CGI update");
        found.setAccessible(true);
        return found;
    }

    private static Method instanceMethod(Class<?> owner, String name, Class<?> result,
                                         Class<?>... params) throws NoSuchMethodException {
        Method m = owner.getMethod(name, params);
        if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != result)
            throw new NoSuchMethodException(owner.getName() + "." + name);
        m.setAccessible(true);
        return m;
    }

    static Field uniqueField(Class<?> owner, Class<?> type, boolean wantStatic) {
        Field found = null;
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) != wantStatic || field.getType() != type)
                    continue;
                if (found != null) return null;
                found = field;
            }
        }
        if (found != null) found.setAccessible(true);
        return found;
    }

    static Field findRadio(Class<?> workspace, Class<?> data) {
        Field found = null;
        for (Field field : workspace.getDeclaredFields()) {
            Class<?> type = field.getType();
            if (Modifier.isStatic(field.getModifiers()) || type.isPrimitive()
                    || type.getClassLoader() == null || type == data) continue;
            try {
                type.getDeclaredMethod("toString");
            } catch (NoSuchMethodException ignored) {
                continue;
            }
            for (Method m : type.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 3 && p[0] == long.class && p[1] == data
                        && (p[2] == short.class || p[2] == int.class)) {
                    if (found != null) return null;
                    found = field;
                    break;
                }
            }
        }
        if (found != null) found.setAccessible(true);
        return found;
    }

    View rootView(Object fragment) throws ReflectiveOperationException {
        return (View) (getView != null ? getView.invoke(fragment) : root.get(fragment));
    }

    Object activeSource(Object fallback) {
        if (singleton == null || source == null) return fallback;
        try {
            Object ws = singleton.get(null);
            return ws == null ? null : source.get(ws);
        } catch (IllegalAccessException | RuntimeException ignored) {
            return fallback;
        }
    }

    String rat() {
        if (singleton == null || radio == null) return "";
        try {
            Object ws = singleton.get(null);
            Object mode = ws == null ? null : radio.get(ws);
            return mode == null ? "" : mode.toString();
        } catch (IllegalAccessException | RuntimeException ignored) {
            return "";
        }
    }

    Object printDetailLock() {
        return printDetail.getDeclaringClass();
    }

    /** Calls NSG's printDetail; maxLines <= 0 requests full output, > 0 caps output lines. */
    String printDetail(Object data, long key, int maxLines) throws ReflectiveOperationException {
        synchronized (printDetailLock()) {
            return (String) printDetail.invoke(data, key, maxLines);
        }
    }
}
