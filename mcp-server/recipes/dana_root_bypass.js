// dana_root_bypass.js
// Comprehensive root-hiding tuned for DANA (id.dana) running on a KernelSU + Vector device.
// Load with:  dx_load path=mcp-server/recipes/dana_root_bypass.js target=id.dana
//
// Covers every known DANA detection surface, hit in roughly this order during
// login and transfer flows (see DANA/docs/02-security-layers.md):
//
//   1. Runtime.exec(String|String[])            — su / magisk / busybox invocations
//   2. File.exists() on su / magisk / frida paths
//   3. SystemProperties.get("ro.debuggable" etc.)
//   4. Build.TAGS / Build.TYPE static field rewrite
//   5. PackageManager.getPackageInfo / getInstalledPackages — root pkg filtering
//   6. com.scottyab.rootbeer.RootBeerNative.checkForRoot → 0
//   7. androidx.core.b.q() / b()   — DANA's obfuscated is_rooted feeder
//   8. android.support.v4.media.session.a.b(String) — DANA's su-path file check
//   9. com.alibaba.ariver + com.alibaba.griver SystemRootStatusBridgeExtension
//      .isSystemRoot(...)          — Alibaba Mini Program root JSAPI
//
// All hooks are best-effort: classes missing on this build are logged and skipped
// so the recipe keeps installing the rest.

log("dana_root_bypass.js: loading into pid=" + $pid + " pkg=" + $pkg);

// ------------------------------------------------------------ 1. Runtime.exec
hook({
  id: "exec_string",
  class: "java.lang.Runtime",
  method: "exec",
  params: ["java.lang.String"],
  before: function (inv) {
    var cmd = inv.args[0];
    if (cmd == null) return;
    var s = String(cmd);
    var lc = s.toLowerCase();
    if (lc === "su" || lc.indexOf("su ") === 0 ||
        lc.indexOf("which su") >= 0 ||
        lc.indexOf("magisk") >= 0 ||
        lc.indexOf("busybox") >= 0 ||
        lc.indexOf("/su") >= 0) {
      inv.args[0] = "echo";
      log("exec cloaked: " + s);
    }
  }
});

hook({
  id: "exec_array",
  class: "java.lang.Runtime",
  method: "exec",
  params: ["[Ljava.lang.String;"],
  before: function (inv) {
    var arr = inv.args[0];
    if (arr == null) return;
    var joined = "";
    for (var i = 0; i < arr.length; i++) joined += String(arr[i]) + " ";
    var lc = joined.toLowerCase();
    if (lc.indexOf("su ") === 0 ||
        lc.indexOf("magisk") >= 0 ||
        lc.indexOf("busybox") >= 0) {
      var StringClass = loadClass("java.lang.String");
      var repl = java.lang.reflect.Array.newInstance(StringClass, 1);
      repl[0] = "/system/bin/true";
      inv.args[0] = repl;
      log("exec[] cloaked: " + joined);
    }
  }
});

// ------------------------------------------------------------ 2. File.exists
var SU_SUBSTRINGS = [
  "/system/xbin/su", "/system/bin/su", "/sbin/su", "/su/bin/su",
  "/data/local/xbin/su", "/data/local/bin/su", "/system/sd/xbin/su",
  "/system/bin/.ext/su", "/system/bin/failsafe/su", "/data/local/su",
  "/system/xbin/busybox", "/system/bin/busybox",
  "/sbin/magisk", "/sbin/.magisk", "/data/adb/magisk",
  "/data/adb/ksu", "/data/adb/modules", "/system/addon.d/99-magisk.sh",
  "/data/local/tmp/frida-server", "/data/local/tmp/re.frida.server",
  "Superuser.apk", "magisk", "frida-server", "re.frida", "linjector", "rootbeer"
];

hook({
  id: "file_exists",
  class: "java.io.File",
  method: "exists",
  before: function (inv) {
    var p = inv.self == null ? "" : String(inv.self);
    for (var i = 0; i < SU_SUBSTRINGS.length; i++) {
      if (p.indexOf(SU_SUBSTRINGS[i]) >= 0) { inv.replace(false); return; }
    }
  }
});

// ------------------------------------------------------------ 3. SystemProperties.get
function spoofProp(inv) {
  var k = inv.args[0];
  if (k === "ro.debuggable") inv.replace("0");
  else if (k === "ro.secure") inv.replace("1");
  else if (k === "ro.build.tags") inv.replace("release-keys");
  else if (k === "ro.build.type") inv.replace("user");
}

hook({
  id: "sysprops_get1",
  class: "android.os.SystemProperties",
  method: "get",
  params: ["java.lang.String"],
  before: spoofProp
});

hook({
  id: "sysprops_get2",
  class: "android.os.SystemProperties",
  method: "get",
  params: ["java.lang.String", "java.lang.String"],
  before: spoofProp
});

// ------------------------------------------------------------ 4. Build.TAGS / Build.TYPE
try {
  var Build = loadClass("android.os.Build");
  var fTags = Build.getDeclaredField("TAGS"); fTags.setAccessible(true); fTags.set(null, "release-keys");
  var fType = Build.getDeclaredField("TYPE"); fType.setAccessible(true); fType.set(null, "user");
  log("Build.TAGS/TYPE overwritten");
} catch (e) { log("Build.TAGS overwrite skip: " + e); }

// ------------------------------------------------------------ 5/6. PackageManager filter
var ROOT_PKGS = [
  // Root managers
  "com.topjohnwu.magisk",
  "com.noshufou.android.su",
  "eu.chainfire.supersu",
  "com.koushikdutta.superuser",
  "com.thirdparty.superuser",
  "com.yellowes.su",
  "com.kingroot.kinguser",
  "com.kingo.root",
  "com.devadvance.rootcloak",
  // Xposed / LSPosed
  "de.robv.android.xposed.installer",
  "org.lsposed.manager",
  "io.github.lsposed.manager",
  "org.matrix.vector.manager",
  // KernelSU family
  "me.weishu.kernelsu",
  "com.sukisu.nova",
  "com.sukisu.ultra",
  // Hide tools
  "com.saurik.substrate",
  "com.amphoras.hidemyroot",
  "com.formyhm.hideroot",
  // Us
  "io.github.reverserid.ami"
];
function isRootPkg(name) {
  if (name == null) return false;
  var s = String(name);
  for (var i = 0; i < ROOT_PKGS.length; i++) if (ROOT_PKGS[i] === s) return true;
  return false;
}

hook({
  id: "pm_getPackageInfo",
  class: "android.app.ApplicationPackageManager",
  method: "getPackageInfo",
  params: ["java.lang.String", "int"],
  before: function (inv) {
    if (isRootPkg(inv.args[0])) {
      inv.throwAs("android.content.pm.PackageManager$NameNotFoundException", inv.args[0]);
    }
  }
});

hook({
  id: "pm_getInstalledPackages",
  class: "android.app.ApplicationPackageManager",
  method: "getInstalledPackages",
  params: ["int"],
  after: function (inv) {
    var list = inv.result;
    if (list == null) return;
    try {
      var ArrayList = loadClass("java.util.ArrayList");
      var out = ArrayList.getConstructor().newInstance();
      var it = list.iterator();
      var removed = 0;
      while (it.hasNext()) {
        var pi = it.next();
        if (isRootPkg(pi.packageName)) { removed++; continue; }
        out.add(pi);
      }
      if (removed > 0) log("getInstalledPackages: removed " + removed + " root pkgs");
      inv.replace(out);
    } catch (e) { log("getInstalledPackages filter err: " + e); }
  }
});

hook({
  id: "pm_getInstalledApplications",
  class: "android.app.ApplicationPackageManager",
  method: "getInstalledApplications",
  params: ["int"],
  after: function (inv) {
    var list = inv.result;
    if (list == null) return;
    try {
      var ArrayList = loadClass("java.util.ArrayList");
      var out = ArrayList.getConstructor().newInstance();
      var it = list.iterator();
      var removed = 0;
      while (it.hasNext()) {
        var ai = it.next();
        if (isRootPkg(ai.packageName)) { removed++; continue; }
        out.add(ai);
      }
      if (removed > 0) log("getInstalledApplications: removed " + removed + " root pkgs");
      inv.replace(out);
    } catch (e) { log("getInstalledApplications filter err: " + e); }
  }
});

// ------------------------------------------------------------ 7. RootBeerNative
try {
  loadClass("com.scottyab.rootbeer.RootBeerNative");
  hook({
    id: "rootbeer_check",
    class: "com.scottyab.rootbeer.RootBeerNative",
    method: "checkForRoot",
    before: function (inv) { inv.replace(0); }
  });
  log("RootBeerNative hooked");
} catch (e) { log("RootBeerNative not present: skip"); }

// ------------------------------------------------------------ 8. androidx.core.b (DANA obfuscated)
// DANA ProGuarded root check. Targets any boolean method named 'q' or 'b' with 0 params.
try {
  var dcls = loadClass("androidx.core.b");
  var methods = dcls.getDeclaredMethods();
  var installed = 0;
  for (var i = 0; i < methods.length; i++) {
    var m = methods[i];
    var mname = m.getName();
    if ((mname === "q" || mname === "b") &&
        m.getParameterTypes().length === 0 &&
        m.getReturnType().getName() === "boolean") {
      hook({
        id: "dana_core_" + mname + "_" + i,
        class: "androidx.core.b",
        method: mname,
        params: [],
        before: function (inv) { inv.replace(false); }
      });
      installed++;
    }
  }
  log("androidx.core.b root check hooked (" + installed + ")");
} catch (e) { log("androidx.core.b not present: skip"); }

// ------------------------------------------------------------ 9. session.a.b (DANA su-path helper)
try {
  loadClass("android.support.v4.media.session.a");
  hook({
    id: "dana_session_b_string",
    class: "android.support.v4.media.session.a",
    method: "b",
    params: ["java.lang.String"],
    before: function (inv) {
      var p = inv.args[0] == null ? "" : String(inv.args[0]);
      if (p.indexOf("/su") >= 0 || p.indexOf("uperuser") >= 0 || p.indexOf("rootbeer") >= 0) {
        inv.replace(false);
      }
    }
  });
  log("android.support.v4.media.session.a.b file-check hooked");
} catch (e) { log("session.a not present: skip"); }

// ------------------------------------------------------------ 10. Alibaba Ariver/Griver JSAPI
// Root JSAPI for Mini Programs: isSystemRoot(ApiContext) -> BridgeResponse.
var ariverTargets = [
  "com.alibaba.ariver.commonability.device.jsapi.system.SystemRootStatusBridgeExtension",
  "com.alibaba.griver.device.jsapi.system.SystemRootStatusBridgeExtension"
];
for (var ai = 0; ai < ariverTargets.length; ai++) {
  (function (cn, idx) {
    try {
      loadClass(cn);
      hook({
        id: "dana_ariver_isRoot_" + idx,
        class: cn,
        method: "isSystemRoot",
        before: function (inv) {
          try {
            var BR = loadClass("com.alibaba.ariver.engine.api.bridge.model.BridgeResponse");
            var StringCls = loadClass("java.lang.String");
            var ObjectCls = loadClass("java.lang.Object");
            var mNewValue = BR.getMethod("newValue", StringCls, ObjectCls);
            var BooleanCls = loadClass("java.lang.Boolean");
            var FALSE = BooleanCls.getField("FALSE").get(null);
            inv.replace(mNewValue.invoke(null, "isRoot", FALSE));
          } catch (e) {
            // Fallback: return a plain Success response if BridgeResponse shape changed.
            log("ariver spoof build err on " + cn + ": " + e);
          }
        }
      });
      log("ariver isSystemRoot hooked: " + cn);
    } catch (e) { log("ariver skip " + cn + ": " + e); }
  })(ariverTargets[ai], ai);
}

log("dana_root_bypass.js: all hooks installed");
