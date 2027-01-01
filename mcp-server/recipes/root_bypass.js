// root_bypass.js — Frida-style JS recipe for DynamicXposed.
// Load with:   dx_load path=mcp-server/recipes/root_bypass.js target=id.dana
//
// The JS runtime is embedded Mozilla Rhino (interpreted mode) inside the target
// process. `hook(...)` takes a spec; declarative actions (spoof/throw/log) still
// work, and a `before(inv)` / `after(inv)` callback pair lets you do anything.
// Inside a callback: inv.args, inv.self, inv.result, inv.error, inv.skip(v),
// inv.replace(v), inv.throw(msg), plus the global log(...).

log("root_bypass.js loaded at pid=" + $pid + " pkg=" + $pkg);

// 1. File.exists() — block root-indicator paths with a callback.
hook({
  class: "java.io.File",
  method: "exists",
  before: function (inv) {
    var s = inv.self && inv.self.toString ? inv.self.toString() : "";
    if (s.indexOf("/su") >= 0 ||
        s.indexOf("magisk") >= 0 ||
        s.indexOf("Superuser.apk") >= 0 ||
        s.indexOf("busybox") >= 0) {
      inv.replace(false); // skip original; return false.
    }
  }
});

// 2. Runtime.exec(String) — throw ENOENT on su / magisk, pass the rest.
hook({
  class: "java.lang.Runtime",
  method: "exec",
  params: ["java.lang.String"],
  before: function (inv) {
    var cmd = inv.args[0];
    if (cmd && (cmd.indexOf("su") === 0 ||
                cmd.indexOf("magisk") >= 0 ||
                cmd.indexOf("which su") >= 0)) {
      log("blocked exec: " + cmd);
      inv.throw("java.io.IOException: " + cmd + ": not found");
    }
  }
});

// 3. SystemProperties.get(String) — pretend we're on a release-keys build.
hook({
  class: "android.os.SystemProperties",
  method: "get",
  params: ["java.lang.String"],
  before: function (inv) {
    var key = inv.args[0];
    if (key === "ro.build.tags" ||
        key === "ro.build.type" ||
        key === "ro.debuggable" ||
        key === "ro.secure") {
      inv.replace(key === "ro.build.tags" ? "release-keys" :
                  key === "ro.build.type" ? "user" :
                  key === "ro.secure"     ? "1" : "0");
    }
  }
});

// 4. Pure logging hook — mark every Activity.onCreate for debugging.
hook({
  class: "android.app.Activity",
  method: "onCreate",
  params: ["android.os.Bundle"],
  after: function (inv) {
    var cls = inv.self ? inv.self.getClass().getName() : "?";
    log("Activity.onCreate: " + cls);
  }
});

log("root_bypass.js: 4 hooks installed");
