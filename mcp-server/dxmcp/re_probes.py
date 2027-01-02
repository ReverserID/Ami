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


# --- find_method: cross-class method search by name substring. Walks every DEX
#     entry, narrows with optional class_filter, then inspects methods via
#     Class.forName(name, initialize=false, loader) so we never trigger <clinit>. ---

FIND_METHOD_SOURCE = r"""
import android.content.*;
import java.util.*;
import java.lang.reflect.*;

public class DxPayload {
    public static String run(Context ctx, String argsJson) throws Exception {
        org.json.JSONObject a = new org.json.JSONObject(argsJson == null ? "{}" : argsJson);
        String methodNeedle = a.optString("methodNeedle", "").toLowerCase();
        String classFilter  = a.optString("classFilter", "").toLowerCase();
        int limit      = a.optInt("limit", 100);
        int scanCap    = a.optInt("scanCap", 20000);          // hard cap on classes inspected
        boolean includeInherited = a.optBoolean("inherited", false);
        boolean includeCtors     = a.optBoolean("includeCtors", false);

        org.json.JSONObject result = new org.json.JSONObject();
        org.json.JSONArray hits = new org.json.JSONArray();
        LinkedHashSet<ClassLoader> loaders = new LinkedHashSet<>();
        ClassLoader cl = ctx.getClassLoader();
        while (cl != null) { loaders.add(cl); cl = cl.getParent(); }

        Set<String> seenClasses = new HashSet<>();
        int classesScanned = 0;
        int classesLoaded  = 0;
        int classesFailed  = 0;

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
                        if (classesScanned >= scanCap) break outer;
                        if (hits.length() >= limit) break outer;

                        String className = (String) en.nextElement();
                        if (!seenClasses.add(className)) continue;
                        classesScanned++;

                        if (!classFilter.isEmpty()
                                && className.toLowerCase().indexOf(classFilter) < 0) {
                            continue;
                        }

                        // Load class WITHOUT initialization — skip <clinit>, avoid cascading loads.
                        Class<?> cls;
                        try {
                            cls = Class.forName(className, false, ld);
                            classesLoaded++;
                        } catch (Throwable t2) {
                            classesFailed++;
                            continue;
                        }

                        Method[] ms;
                        try {
                            ms = includeInherited ? cls.getMethods() : cls.getDeclaredMethods();
                        } catch (Throwable t2) {
                            continue;
                        }

                        for (Method m : ms) {
                            if (m.isBridge() || m.isSynthetic()) continue;
                            String mname = m.getName();
                            if (methodNeedle.isEmpty()
                                    || mname.toLowerCase().indexOf(methodNeedle) >= 0) {
                                org.json.JSONObject hit = new org.json.JSONObject();
                                hit.put("class", className);
                                hit.put("method", mname);
                                hit.put("modifiers", Modifier.toString(m.getModifiers()));
                                hit.put("returns", m.getReturnType().getName());
                                org.json.JSONArray ps = new org.json.JSONArray();
                                for (Class<?> p : m.getParameterTypes()) ps.put(p.getName());
                                hit.put("params", ps);
                                if (includeInherited) hit.put("declared_by", m.getDeclaringClass().getName());
                                hits.put(hit);
                                if (hits.length() >= limit) break outer;
                            }
                        }

                        if (includeCtors) {
                            Constructor<?>[] cs;
                            try {
                                cs = cls.getDeclaredConstructors();
                            } catch (Throwable t2) {
                                continue;
                            }
                            for (Constructor<?> c : cs) {
                                // Match against bare class name suffix, since ctors share the class name.
                                String simple = className;
                                int dot = simple.lastIndexOf('.');
                                if (dot >= 0) simple = simple.substring(dot + 1);
                                int dollar = simple.lastIndexOf('$');
                                if (dollar >= 0) simple = simple.substring(dollar + 1);
                                if (methodNeedle.isEmpty()
                                        || simple.toLowerCase().indexOf(methodNeedle) >= 0
                                        || "<init>".indexOf(methodNeedle) >= 0) {
                                    org.json.JSONObject hit = new org.json.JSONObject();
                                    hit.put("class", className);
                                    hit.put("method", "<init>");
                                    hit.put("modifiers", Modifier.toString(c.getModifiers()));
                                    hit.put("returns", "void");
                                    org.json.JSONArray ps = new org.json.JSONArray();
                                    for (Class<?> p : c.getParameterTypes()) ps.put(p.getName());
                                    hit.put("params", ps);
                                    hit.put("ctor", true);
                                    hits.put(hit);
                                    if (hits.length() >= limit) break outer;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        result.put("needle", methodNeedle);
        result.put("classFilter", classFilter);
        result.put("classes_scanned", classesScanned);
        result.put("classes_loaded", classesLoaded);
        result.put("classes_failed", classesFailed);
        result.put("hits_count", hits.length());
        result.put("truncated", hits.length() >= limit || classesScanned >= scanCap);
        result.put("hits", hits);
        return result.toString();
    }
}
"""


# --- find_field: cross-class field name search. ---

FIND_FIELD_SOURCE = r"""
import android.content.*;
import java.util.*;
import java.lang.reflect.*;

public class DxPayload {
    public static String run(Context ctx, String argsJson) throws Exception {
        org.json.JSONObject a = new org.json.JSONObject(argsJson == null ? "{}" : argsJson);
        String fieldNeedle = a.optString("fieldNeedle", "").toLowerCase();
        String classFilter = a.optString("classFilter", "").toLowerCase();
        int limit      = a.optInt("limit", 100);
        int scanCap    = a.optInt("scanCap", 20000);

        org.json.JSONObject result = new org.json.JSONObject();
        org.json.JSONArray hits = new org.json.JSONArray();
        LinkedHashSet<ClassLoader> loaders = new LinkedHashSet<>();
        ClassLoader cl = ctx.getClassLoader();
        while (cl != null) { loaders.add(cl); cl = cl.getParent(); }

        Set<String> seen = new HashSet<>();
        int classesScanned = 0, classesLoaded = 0, classesFailed = 0;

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
                        if (classesScanned >= scanCap) break outer;
                        if (hits.length() >= limit) break outer;

                        String className = (String) en.nextElement();
                        if (!seen.add(className)) continue;
                        classesScanned++;

                        if (!classFilter.isEmpty()
                                && className.toLowerCase().indexOf(classFilter) < 0) continue;

                        Class<?> cls;
                        try {
                            cls = Class.forName(className, false, ld);
                            classesLoaded++;
                        } catch (Throwable t2) {
                            classesFailed++;
                            continue;
                        }

                        Field[] fs;
                        try { fs = cls.getDeclaredFields(); }
                        catch (Throwable t2) { continue; }

                        for (Field ff : fs) {
                            if (ff.isSynthetic()) continue;
                            if (fieldNeedle.isEmpty()
                                    || ff.getName().toLowerCase().indexOf(fieldNeedle) >= 0) {
                                org.json.JSONObject hit = new org.json.JSONObject();
                                hit.put("class", className);
                                hit.put("field", ff.getName());
                                hit.put("type", ff.getType().getName());
                                hit.put("modifiers", Modifier.toString(ff.getModifiers()));
                                hits.put(hit);
                                if (hits.length() >= limit) break outer;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        result.put("needle", fieldNeedle);
        result.put("classFilter", classFilter);
        result.put("classes_scanned", classesScanned);
        result.put("classes_loaded", classesLoaded);
        result.put("classes_failed", classesFailed);
        result.put("hits_count", hits.length());
        result.put("truncated", hits.length() >= limit || classesScanned >= scanCap);
        result.put("hits", hits);
        return result.toString();
    }
}
"""


# --- grep_strings: scan every DEX's string table for substring matches.
#     Extremely fast (no class loading), ideal for URLs, error messages,
#     encryption keys, reflection name strings, obfuscated tag literals. ---

GREP_STRINGS_SOURCE = r"""
import android.content.*;
import java.util.*;
import java.lang.reflect.*;
import java.nio.*;

public class DxPayload {
    public static String run(Context ctx, String argsJson) throws Exception {
        org.json.JSONObject a = new org.json.JSONObject(argsJson == null ? "{}" : argsJson);
        String needle = a.optString("needle", "");
        int limit = a.optInt("limit", 200);
        boolean caseSensitive = a.optBoolean("caseSensitive", false);
        int minLen = a.optInt("minLen", 1);
        int maxLen = a.optInt("maxLen", 4096);

        if (needle.isEmpty()) {
            org.json.JSONObject err = new org.json.JSONObject();
            err.put("error", "needle is required");
            return err.toString();
        }

        String search = caseSensitive ? needle : needle.toLowerCase();
        LinkedHashSet<ClassLoader> loaders = new LinkedHashSet<>();
        ClassLoader cl = ctx.getClassLoader();
        while (cl != null) { loaders.add(cl); cl = cl.getParent(); }

        org.json.JSONArray hits = new org.json.JSONArray();
        Set<String> seen = new HashSet<>();
        int stringsScanned = 0;

        outer:
        for (ClassLoader ld : loaders) {
            try {
                Field pathListF = dalvik.system.BaseDexClassLoader.class.getDeclaredField("pathList");
                pathListF.setAccessible(true);
                Object pathList = pathListF.get(ld);
                if (pathList == null) continue;
                Field dexElementsF = pathList.getClass().getDeclaredField("dexElements");
                dexElementsF.setAccessible(true);
                Object[] dexElements = (Object[]) dexElementsF.get(pathList);

                for (Object el : dexElements) {
                    Field dexFileF = el.getClass().getDeclaredField("dexFile");
                    dexFileF.setAccessible(true);
                    Object dexFile = dexFileF.get(el);
                    if (dexFile == null) continue;

                    // dalvik.system.DexFile keeps the raw DEX bytes behind mCookie (long[]).
                    // There is no public API for strings, but each loaded class has string
                    // constants reachable through its constant pool via reflection on fields
                    // of type java.lang.String. For a practical grep, we iterate entries
                    // (class names) and inspect static final String fields only — this hits
                    // the vast majority of literals developers embed (URLs, keys, tags).
                    Method entries = dexFile.getClass().getDeclaredMethod("entries");
                    Enumeration<?> en = (Enumeration<?>) entries.invoke(dexFile);
                    while (en.hasMoreElements()) {
                        if (hits.length() >= limit) break outer;
                        String className = (String) en.nextElement();
                        Class<?> cls;
                        try { cls = Class.forName(className, false, ld); }
                        catch (Throwable ignored) { continue; }
                        Field[] fs;
                        try { fs = cls.getDeclaredFields(); }
                        catch (Throwable ignored) { continue; }
                        for (Field ff : fs) {
                            if (!Modifier.isStatic(ff.getModifiers())) continue;
                            if (!Modifier.isFinal(ff.getModifiers())) continue;
                            if (ff.getType() != String.class) continue;
                            try { ff.setAccessible(true); }
                            catch (Throwable ignored) { continue; }
                            String value;
                            try { value = (String) ff.get(null); }
                            catch (Throwable ignored) { continue; }
                            if (value == null) continue;
                            if (value.length() < minLen || value.length() > maxLen) continue;
                            if (!seen.add(className + "::" + ff.getName() + "::" + value)) continue;
                            stringsScanned++;
                            String hay = caseSensitive ? value : value.toLowerCase();
                            if (hay.indexOf(search) < 0) continue;
                            org.json.JSONObject hit = new org.json.JSONObject();
                            hit.put("class", className);
                            hit.put("field", ff.getName());
                            hit.put("value", value);
                            hits.put(hit);
                            if (hits.length() >= limit) break outer;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        org.json.JSONObject result = new org.json.JSONObject();
        result.put("needle", needle);
        result.put("case_sensitive", caseSensitive);
        result.put("strings_scanned", stringsScanned);
        result.put("hits_count", hits.length());
        result.put("truncated", hits.length() >= limit);
        result.put("hits", hits);
        return result.toString();
    }
}
"""


# --- class_hierarchy: full inheritance tree of a class (supers + interfaces, all levels). ---

CLASS_HIERARCHY_SOURCE = r"""
import android.content.*;
import java.util.*;
import java.lang.reflect.*;

public class DxPayload {
    public static String run(Context ctx, String argsJson) throws Exception {
        org.json.JSONObject a = new org.json.JSONObject(argsJson == null ? "{}" : argsJson);
        String fqn = a.getString("class");

        List<ClassLoader> loaders = new ArrayList<>();
        ClassLoader cl = ctx.getClassLoader();
        while (cl != null) { loaders.add(cl); cl = cl.getParent(); }

        Class<?> cls = null;
        for (ClassLoader ld : loaders) {
            try { cls = Class.forName(fqn, false, ld); break; } catch (Throwable ignored) {}
        }
        if (cls == null) {
            org.json.JSONObject err = new org.json.JSONObject();
            err.put("error", "class not found");
            err.put("class", fqn);
            return err.toString();
        }

        org.json.JSONObject out = new org.json.JSONObject();
        out.put("class", cls.getName());

        org.json.JSONArray chain = new org.json.JSONArray();
        Class<?> c = cls;
        while (c != null) {
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("class", c.getName());
            o.put("modifiers", Modifier.toString(c.getModifiers()));
            org.json.JSONArray ifs = new org.json.JSONArray();
            for (Class<?> i : c.getInterfaces()) ifs.put(i.getName());
            o.put("interfaces", ifs);
            chain.put(o);
            c = c.getSuperclass();
        }
        out.put("super_chain", chain);

        // All interfaces transitively implemented
        LinkedHashSet<String> allIfaces = new LinkedHashSet<>();
        ArrayDeque<Class<?>> q = new ArrayDeque<>();
        q.add(cls);
        while (!q.isEmpty()) {
            Class<?> k = q.poll();
            for (Class<?> i : k.getInterfaces()) {
                if (allIfaces.add(i.getName())) q.add(i);
            }
            Class<?> sup = k.getSuperclass();
            if (sup != null) q.add(sup);
        }
        org.json.JSONArray all = new org.json.JSONArray();
        for (String n : allIfaces) all.put(n);
        out.put("all_interfaces", all);

        out.put("is_interface", cls.isInterface());
        out.put("is_abstract", Modifier.isAbstract(cls.getModifiers()));
        out.put("is_final",    Modifier.isFinal(cls.getModifiers()));
        return out.toString();
    }
}
"""
