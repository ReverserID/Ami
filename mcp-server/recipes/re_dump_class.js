// re_dump_class.js — dump all methods, constructors, fields of a class.
//
// Usage:
//   dx_load path=mcp-server/recipes/re_dump_class.js target=com.example.app \
//           args_json='["com.example.Clazz"]'
//
// Prints the public surface the target uses: every method (with param types),
// every declared field, every constructor. Gives you the exact `class_name`,
// `method`, `params` you'll need for subsequent `dx_hook` calls.

eval({ source: "" +
  "String fqn = (String) args[0];\n" +
  "java.util.List<ClassLoader> loaders = new java.util.ArrayList<>();\n" +
  "ClassLoader cl = ctx.getClassLoader();\n" +
  "while (cl != null) { loaders.add(cl); cl = cl.getParent(); }\n" +
  "\n" +
  "Class<?> cls = null;\n" +
  "for (ClassLoader ld : loaders) {\n" +
  "  try { cls = ld.loadClass(fqn); break; } catch (Throwable ignored) {}\n" +
  "}\n" +
  "if (cls == null) return \"class not found: \" + fqn;\n" +
  "\n" +
  "StringBuilder sb = new StringBuilder();\n" +
  "sb.append(cls.toGenericString()).append(\"\\n\");\n" +
  "sb.append(\"  loader: \").append(cls.getClassLoader()).append(\"\\n\");\n" +
  "if (cls.getSuperclass() != null) sb.append(\"  extends: \").append(cls.getSuperclass().getName()).append(\"\\n\");\n" +
  "Class<?>[] ifaces = cls.getInterfaces();\n" +
  "if (ifaces.length > 0) {\n" +
  "  sb.append(\"  implements:\");\n" +
  "  for (Class<?> i : ifaces) sb.append(\" \").append(i.getName());\n" +
  "  sb.append(\"\\n\");\n" +
  "}\n" +
  "\n" +
  "sb.append(\"\\nconstructors:\\n\");\n" +
  "for (java.lang.reflect.Constructor<?> c : cls.getDeclaredConstructors()) {\n" +
  "  sb.append(\"  \").append(java.lang.reflect.Modifier.toString(c.getModifiers())).append(\" (\");\n" +
  "  Class<?>[] ps = c.getParameterTypes();\n" +
  "  for (int i = 0; i < ps.length; i++) { if (i > 0) sb.append(\", \"); sb.append(ps[i].getName()); }\n" +
  "  sb.append(\")\\n\");\n" +
  "}\n" +
  "\n" +
  "sb.append(\"\\nmethods:\\n\");\n" +
  "java.lang.reflect.Method[] ms = cls.getDeclaredMethods();\n" +
  "java.util.Arrays.sort(ms, new java.util.Comparator<java.lang.reflect.Method>() {\n" +
  "  public int compare(java.lang.reflect.Method a, java.lang.reflect.Method b) {\n" +
  "    int c = a.getName().compareTo(b.getName());\n" +
  "    return c != 0 ? c : a.getParameterCount() - b.getParameterCount();\n" +
  "  }\n" +
  "});\n" +
  "for (java.lang.reflect.Method m : ms) {\n" +
  "  sb.append(\"  \").append(java.lang.reflect.Modifier.toString(m.getModifiers())).append(\" \");\n" +
  "  sb.append(m.getReturnType().getName()).append(\" \").append(m.getName()).append(\"(\");\n" +
  "  Class<?>[] ps = m.getParameterTypes();\n" +
  "  for (int i = 0; i < ps.length; i++) { if (i > 0) sb.append(\", \"); sb.append(ps[i].getName()); }\n" +
  "  sb.append(\")\\n\");\n" +
  "}\n" +
  "\n" +
  "sb.append(\"\\nfields:\\n\");\n" +
  "java.lang.reflect.Field[] fs = cls.getDeclaredFields();\n" +
  "java.util.Arrays.sort(fs, new java.util.Comparator<java.lang.reflect.Field>() {\n" +
  "  public int compare(java.lang.reflect.Field a, java.lang.reflect.Field b) { return a.getName().compareTo(b.getName()); }\n" +
  "});\n" +
  "for (java.lang.reflect.Field f : fs) {\n" +
  "  sb.append(\"  \").append(java.lang.reflect.Modifier.toString(f.getModifiers())).append(\" \");\n" +
  "  sb.append(f.getType().getName()).append(\" \").append(f.getName()).append(\"\\n\");\n" +
  "}\n" +
  "\n" +
  "return sb.toString();\n"
});
