"""Reverse-engineering probe Java snippets for the `dx_*_class`/`dx_find_*` MCP tools.

Each helper builds the Java source for `dx_eval`; the caller handles compilation,
shipping to the device, and JSON-formatting the response. These snippets run in
the target process as `public static String run(Context ctx, String argsJson)`.
"""

from __future__ import annotations

# --- find_class: enumerate every loaded ClassLoader's DEX entries by substring. ---

FIND_CLASS_SOURCE = r"""
import android.content.*;
import java.util.*;
import java.lang.reflect.*;

public class DxPayload {
    public static String run(Context ctx, String argsJson) throws Exception {
        org.json.JSONObject a = new org.json.JSONObject(argsJson == null ? "{}" : argsJson);
        String needle = a.optString("needle", "").toLowerCase();
        int limit = a.optInt("limit", 50);
        boolean dex = a.optBoolean("dex", true);

        org.json.JSONObject result = new org.json.JSONObject();
        org.json.JSONArray found = new org.json.JSONArray();
        LinkedHashSet<ClassLoader> loaders = new LinkedHashSet<>();
        ClassLoader cl = ctx.getClassLoader();
        while (cl != null) { loaders.add(cl); cl = cl.getParent(); }
        result.put("loaders_seen", loaders.size());

        if (dex) {
            Set<String> seen = new HashSet<>();
            outer:
            for (ClassLoader ld : loaders) {
                try {
                    Field f = dalvik.system.BaseDexClassLoader.class.getDeclaredField("pathList");
                    f.setAccessible(true);
                    Object pathList = f.get(ld);
                    if (pathList == null) continue;
                    Field dexElementsF = pathList.getClass().getDeclaredField("dexElements");
                    dexElementsF.setAccessible(true);
                    Object[] dexElements = (Object[]) dexElementsF.get(pathList);
                    for (Object el : dexElements) {
                        Field dexFileF = el.getClass().getDeclaredField("dexFile");
                        dexFileF.setAccessible(true);
                        Object dexFile = dexFileF.get(el);
                        if (dexFile == null) continue;
                        Method entries = dexFile.getClass().getDeclaredMethod("entries");
                        Enumeration<?> en = (Enumeration<?>) entries.invoke(dexFile);
                        while (en.hasMoreElements()) {
                            String name = (String) en.nextElement();
                            if (!seen.add(name)) continue;
                            if (needle.isEmpty() || name.toLowerCase().indexOf(needle) >= 0) {
                                found.put(name);
                                if (found.length() >= limit) break outer;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            result.put("classes", found);
            result.put("truncated", found.length() >= limit);
            return result.toString();
        }

        // Fallback: list only classes already loaded into each loader (no DEX scan).
        List<String> loaded = new ArrayList<>();
        for (ClassLoader ld : loaders) {
            try {
                Field f = ClassLoader.class.getDeclaredField("classes");
                f.setAccessible(true);
                Object v = f.get(ld);
                if (v instanceof Collection) {
                    for (Object c : (Collection<?>) v) {
                        String n = ((Class<?>) c).getName();
                        if (needle.isEmpty() || n.toLowerCase().indexOf(needle) >= 0) {
                            loaded.add(n);
                            if (loaded.size() >= limit) break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            if (loaded.size() >= limit) break;
        }
        for (String n : loaded) found.put(n);
        result.put("classes", found);
        result.put("truncated", loaded.size() >= limit);
        return result.toString();
    }
}
"""


# --- dump_class: reflective dump of methods, ctors, fields, hierarchy. ---

DUMP_CLASS_SOURCE = r"""
import android.content.*;
import java.util.*;
import java.lang.reflect.*;

public class DxPayload {
    public static String run(Context ctx, String argsJson) throws Exception {
        org.json.JSONObject a = new org.json.JSONObject(argsJson == null ? "{}" : argsJson);
        String fqn = a.getString("class");
        boolean inherited = a.optBoolean("inherited", false);

        List<ClassLoader> loaders = new ArrayList<>();
        ClassLoader cl = ctx.getClassLoader();
        while (cl != null) { loaders.add(cl); cl = cl.getParent(); }

        Class<?> cls = null;
        for (ClassLoader ld : loaders) {
            try { cls = ld.loadClass(fqn); break; } catch (Throwable ignored) {}
        }
        if (cls == null) {
            org.json.JSONObject err = new org.json.JSONObject();
            err.put("error", "class not found");
            err.put("class", fqn);
            return err.toString();
        }

        org.json.JSONObject out = new org.json.JSONObject();
        out.put("class", cls.getName());
        out.put("loader", String.valueOf(cls.getClassLoader()));
        out.put("modifiers", Modifier.toString(cls.getModifiers()));
        Class<?> sup = cls.getSuperclass();
        out.put("extends", sup == null ? null : sup.getName());
        org.json.JSONArray ifArr = new org.json.JSONArray();
        for (Class<?> i : cls.getInterfaces()) ifArr.put(i.getName());
        out.put("implements", ifArr);

        org.json.JSONArray ctors = new org.json.JSONArray();
        Constructor<?>[] cs = cls.getDeclaredConstructors();
        Arrays.sort(cs, new Comparator<Constructor<?>>() {
            public int compare(Constructor<?> x, Constructor<?> y) {
                return x.getParameterCount() - y.getParameterCount();
            }
        });
        for (Constructor<?> c : cs) {
            org.json.JSONObject co = new org.json.JSONObject();
            co.put("modifiers", Modifier.toString(c.getModifiers()));
            org.json.JSONArray ps = new org.json.JSONArray();
            for (Class<?> p : c.getParameterTypes()) ps.put(p.getName());
            co.put("params", ps);
            ctors.put(co);
        }
        out.put("constructors", ctors);

        org.json.JSONArray methods = new org.json.JSONArray();
        Method[] ms = inherited ? cls.getMethods() : cls.getDeclaredMethods();
        Arrays.sort(ms, new Comparator<Method>() {
            public int compare(Method x, Method y) {
                int c = x.getName().compareTo(y.getName());
                return c != 0 ? c : x.getParameterCount() - y.getParameterCount();
            }
        });
        for (Method m : ms) {
            org.json.JSONObject mo = new org.json.JSONObject();
            mo.put("modifiers", Modifier.toString(m.getModifiers()));
            mo.put("returns", m.getReturnType().getName());
            mo.put("name", m.getName());
            org.json.JSONArray ps = new org.json.JSONArray();
            for (Class<?> p : m.getParameterTypes()) ps.put(p.getName());
            mo.put("params", ps);
            if (inherited) mo.put("declared_by", m.getDeclaringClass().getName());
            methods.put(mo);
        }
        out.put("methods", methods);

        org.json.JSONArray fields = new org.json.JSONArray();
        Field[] fs = cls.getDeclaredFields();
        Arrays.sort(fs, new Comparator<Field>() {
            public int compare(Field x, Field y) { return x.getName().compareTo(y.getName()); }
        });
        for (Field f : fs) {
            org.json.JSONObject fo = new org.json.JSONObject();
            fo.put("modifiers", Modifier.toString(f.getModifiers()));
            fo.put("type", f.getType().getName());
            fo.put("name", f.getName());
            fields.put(fo);
        }
        out.put("fields", fields);
        return out.toString();
    }
}
"""


# --- list_classloaders: every ClassLoader from ctx + their parents. ---

LIST_LOADERS_SOURCE = r"""
import android.content.*;
import java.util.*;
import java.lang.reflect.*;

public class DxPayload {
    public static String run(Context ctx, String argsJson) throws Exception {
        org.json.JSONArray arr = new org.json.JSONArray();
        ClassLoader cl = ctx.getClassLoader();
        int idx = 0;
        while (cl != null) {
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("index", idx++);
            o.put("class", cl.getClass().getName());
            o.put("repr", String.valueOf(cl));
            if (cl instanceof dalvik.system.BaseDexClassLoader) {
                try {
                    Field f = dalvik.system.BaseDexClassLoader.class.getDeclaredField("pathList");
                    f.setAccessible(true);
                    Object pathList = f.get(cl);
                    Field dexPathF = pathList.getClass().getDeclaredField("dexElements");
                    dexPathF.setAccessible(true);
                    Object[] elements = (Object[]) dexPathF.get(pathList);
                    o.put("dex_count", elements.length);
                    org.json.JSONArray paths = new org.json.JSONArray();
                    for (Object el : elements) {
                        Field dexFileF = el.getClass().getDeclaredField("dexFile");
                        dexFileF.setAccessible(true);
                        Object dexFile = dexFileF.get(el);
                        if (dexFile == null) continue;
                        try {
                            Method m = dexFile.getClass().getDeclaredMethod("getName");
                            Object name = m.invoke(dexFile);
                            if (name != null) paths.put(name.toString());
                        } catch (Throwable ignored) {}
                    }
                    o.put("dex_paths", paths);
                } catch (Throwable ignored) {}
            }
            arr.put(o);
            cl = cl.getParent();
        }
        org.json.JSONObject res = new org.json.JSONObject();
        res.put("count", idx);
        res.put("loaders", arr);
        return res.toString();
    }
}
"""


# --- resolve_class: which loader has the FQN, what's its bytecode source. ---

RESOLVE_CLASS_SOURCE = r"""
import android.content.*;
import java.util.*;

public class DxPayload {
    public static String run(Context ctx, String argsJson) throws Exception {
        org.json.JSONObject a = new org.json.JSONObject(argsJson == null ? "{}" : argsJson);
        String fqn = a.getString("class");

        org.json.JSONObject out = new org.json.JSONObject();
        out.put("class", fqn);
        ClassLoader cl = ctx.getClassLoader();
        int idx = 0;
        while (cl != null) {
            try {
                Class<?> c = cl.loadClass(fqn);
                out.put("found", true);
                out.put("loader_index", idx);
                out.put("loader_class", cl.getClass().getName());
                out.put("loader_repr", String.valueOf(cl));
                out.put("actual_loader", String.valueOf(c.getClassLoader()));
                out.put("modifiers", java.lang.reflect.Modifier.toString(c.getModifiers()));
                Class<?> sup = c.getSuperclass();
                out.put("extends", sup == null ? null : sup.getName());
                out.put("method_count", c.getDeclaredMethods().length);
                out.put("constructor_count", c.getDeclaredConstructors().length);
                return out.toString();
            } catch (Throwable ignored) {}
            idx++;
            cl = cl.getParent();
        }
        out.put("found", false);
        out.put("loaders_tried", idx);
        return out.toString();
    }
}
"""


# --- list_methods_for_trace: return the exact (method, params) tuples so the
#     MCP layer can install a probe hook on each (one dx_hook per method). ---

LIST_METHODS_SOURCE = r"""
import android.content.*;
import java.util.*;
import java.lang.reflect.*;

public class DxPayload {
    public static String run(Context ctx, String argsJson) throws Exception {
        org.json.JSONObject a = new org.json.JSONObject(argsJson == null ? "{}" : argsJson);
        String fqn = a.getString("class");
        boolean includeInherited = a.optBoolean("inherited", false);
        boolean skipBridge = a.optBoolean("skipBridge", true);

        List<ClassLoader> loaders = new ArrayList<>();
        ClassLoader cl = ctx.getClassLoader();
        while (cl != null) { loaders.add(cl); cl = cl.getParent(); }

        Class<?> cls = null;
        for (ClassLoader ld : loaders) {
            try { cls = ld.loadClass(fqn); break; } catch (Throwable ignored) {}
        }
        if (cls == null) {
            org.json.JSONObject err = new org.json.JSONObject();
            err.put("error", "class not found");
            err.put("class", fqn);
            return err.toString();
        }

        org.json.JSONObject out = new org.json.JSONObject();
        out.put("class", cls.getName());
        org.json.JSONArray methods = new org.json.JSONArray();
        Method[] ms = includeInherited ? cls.getMethods() : cls.getDeclaredMethods();
        for (Method m : ms) {
            if (skipBridge && (m.isBridge() || m.isSynthetic())) continue;
            org.json.JSONObject mo = new org.json.JSONObject();
            mo.put("name", m.getName());
            org.json.JSONArray ps = new org.json.JSONArray();
            for (Class<?> p : m.getParameterTypes()) ps.put(p.getName());
            mo.put("params", ps);
            methods.put(mo);
        }
        out.put("methods", methods);
        org.json.JSONArray ctors = new org.json.JSONArray();
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            org.json.JSONArray ps = new org.json.JSONArray();
            for (Class<?> p : c.getParameterTypes()) ps.put(p.getName());
            ctors.put(ps);
        }
        out.put("constructors", ctors);
        return out.toString();
    }
}
"""
