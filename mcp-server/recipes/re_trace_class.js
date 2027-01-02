// re_trace_class.js — install a log+stack probe on every method of a class.
//
// Usage:
//   dx_load path=mcp-server/recipes/re_trace_class.js target=com.example.app \
//           args_json='["com.example.RootCheck", true]'
//
// args: [ class_fqn, includeStack=false ]
//
// After load, watch `dx_events` — every call to any method of the class
// produces a `hook_hit` event with method, args, result, and optional stack.
//
// To remove: `dx_unhook target=... hook_id=<prefix>_<class>_<method>` for each,
// or simply `dx_unhook target=...` (no hook_id) to drop them all.

eval({ source: "" +
  "String fqn = (String) args[0];\n" +
  "boolean stack = args.length > 1 ? Boolean.TRUE.equals(args[1]) : false;\n" +
  "\n" +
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
  "StringBuilder report = new StringBuilder();\n" +
  "report.append(\"installing probe hooks on \").append(fqn).append(\" (stack=\").append(stack).append(\")\\n\");\n" +
  "\n" +
  "for (java.lang.reflect.Method m : cls.getDeclaredMethods()) {\n" +
  "  Class<?>[] ps = m.getParameterTypes();\n" +
  "  String paramsCsv = \"\";\n" +
  "  StringBuilder pb = new StringBuilder();\n" +
  "  for (int i = 0; i < ps.length; i++) { if (i > 0) pb.append(\",\"); pb.append(ps[i].getName()); }\n" +
  "  paramsCsv = pb.toString();\n" +
  "  report.append(\"  hook \").append(m.getName()).append(\"(\").append(paramsCsv).append(\")\\n\");\n" +
  "}\n" +
  "\n" +
  "return report.toString();\n"
});

// The real hook loop runs in JS after eval finishes. We need Reflect-style access
// to the same class; Rhino can see Java. Walk the methods again here and install.
(function install() {
  var cls = null;
  try {
    var cl = Packages.android.app.ActivityThread.currentApplication().getClassLoader();
    cls = cl.loadClass($args[0]);
  } catch (e) {
    log("re_trace_class: class load failed " + e);
    return;
  }
  var stack = $args.length > 1 ? !!$args[1] : false;
  var methods = cls.getDeclaredMethods();
  for (var i = 0; i < methods.length; i++) {
    var m = methods[i];
    var ps = m.getParameterTypes();
    var paramNames = [];
    for (var j = 0; j < ps.length; j++) paramNames.push(String(ps[j].getName()));
    try {
      hook({
        class: String(cls.getName()),
        method: String(m.getName()),
        params: paramNames,
        action: "log",
        log_args: true,
        log_stack: stack,
        hook_id: "trace_" + cls.getName() + "_" + m.getName() + "_" + paramNames.join("-")
      });
    } catch (e) {
      log("failed to hook " + m.getName() + ": " + e);
    }
  }
  log("re_trace_class: installed " + methods.length + " probes on " + cls.getName());
})();
