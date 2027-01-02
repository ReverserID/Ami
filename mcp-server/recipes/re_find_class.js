// re_find_class.js — locate Java classes by name substring inside a live target.
//
// Usage:
//   dx_eval target=com.example.app source='
//     java.util.Map args = new java.util.HashMap();
//     args.put("needle", "RootCheck");       // substring match on FQN, case-insensitive
//     args.put("limit",  20);                // max classes to return
//     args.put("dex",    true);              // also scan application DEX (slow but thorough)
//     return com.xpos.re.FindClass.run(ctx, args);
//   '
//
// Or load this file once and call via recipe:
//   dx_load path=mcp-server/recipes/re_find_class.js target=com.example.app args_json='["RootCheck", 20, true]'
//
// The `eval` section below is the lightweight variant that reuses the app's own
// ClassLoader graph. If you want to scan DEX directly, pass `dex=true`.
//
// The recipe installs NO hooks; it runs one short eval and logs the result.

eval({ source: "" +
  "String needle = (String) args[0];\n" +
  "int limit = args.length > 1 ? ((Number) args[1]).intValue() : 20;\n" +
  "boolean scanDex = args.length > 2 ? Boolean.TRUE.equals(args[2]) : false;\n" +
  "\n" +
  "java.util.List<String> out = new java.util.ArrayList<>();\n" +
  "java.util.LinkedHashSet<ClassLoader> loaders = new java.util.LinkedHashSet<>();\n" +
  "\n" +
  "// walk the app's ClassLoader graph.\n" +
  "ClassLoader cl = ctx.getClassLoader();\n" +
  "while (cl != null) { loaders.add(cl); cl = cl.getParent(); }\n" +
  "\n" +
  "String lower = needle.toLowerCase();\n" +
  "java.util.Set<String> seen = new java.util.HashSet<>();\n" +
  "\n" +
  "if (scanDex) {\n" +
  "  for (ClassLoader ld : loaders) {\n" +
  "    try {\n" +
  "      java.lang.reflect.Field f = dalvik.system.BaseDexClassLoader.class.getDeclaredField(\"pathList\");\n" +
  "      f.setAccessible(true);\n" +
  "      Object pathList = f.get(ld);\n" +
  "      if (pathList == null) continue;\n" +
  "      java.lang.reflect.Field dexElementsF = pathList.getClass().getDeclaredField(\"dexElements\");\n" +
  "      dexElementsF.setAccessible(true);\n" +
  "      Object[] dexElements = (Object[]) dexElementsF.get(pathList);\n" +
  "      for (Object el : dexElements) {\n" +
  "        java.lang.reflect.Field dexFileF = el.getClass().getDeclaredField(\"dexFile\");\n" +
  "        dexFileF.setAccessible(true);\n" +
  "        Object dexFile = dexFileF.get(el);\n" +
  "        if (dexFile == null) continue;\n" +
  "        java.lang.reflect.Method entries = dexFile.getClass().getDeclaredMethod(\"entries\");\n" +
  "        java.util.Enumeration en = (java.util.Enumeration) entries.invoke(dexFile);\n" +
  "        while (en.hasMoreElements() && out.size() < limit) {\n" +
  "          String name = (String) en.nextElement();\n" +
  "          if (!seen.add(name)) continue;\n" +
  "          if (name.toLowerCase().indexOf(lower) >= 0) out.add(name);\n" +
  "        }\n" +
  "        if (out.size() >= limit) break;\n" +
  "      }\n" +
  "      if (out.size() >= limit) break;\n" +
  "    } catch (Throwable t) { /* skip non-dex loader */ }\n" +
  "  }\n" +
  "}\n" +
  "\n" +
  "java.util.Collections.sort(out);\n" +
  "\n" +
  "StringBuilder sb = new StringBuilder();\n" +
  "sb.append(\"found \").append(out.size()).append(\" classes matching \\\"\").append(needle).append(\"\\\":\\n\");\n" +
  "for (String n : out) sb.append(\"  \").append(n).append(\"\\n\");\n" +
  "return sb.toString();\n"
});
