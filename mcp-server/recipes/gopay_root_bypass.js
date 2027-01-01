// gopay_root_bypass.js
// Root-hiding tuned for GoPay (com.gojek.gopay).
// Load with:  dx_load path=mcp-server/recipes/gopay_root_bypass.js target=com.gojek.gopay
//
// Covers the detection layers GoPay (observed on v2.26.1) reaches through:
//
//   1. Runtime.exec(String|String[])                    — su / magisk / busybox
//   2. File.exists() on su / magisk / frida paths
//   3. android.os.SystemProperties.get                  — ro.debuggable etc.
//   4. android.os.Build.TAGS / Build.TYPE               — static field rewrite
//   5. PackageManager.getPackageInfo / getInstalled     — strip root managers
//   6. com.gopay.webkit.definitions.gpsystem.GetRootedDeviceInfoResponse
//        .getIsRooted() / .setIsRooted(boolean)         — the gopay WebKit protobuf payload
//   7. com.gopay.webkit.definitions.gpsystem.GetRootedDeviceInfoResponse$Builder
//        .setIsRooted(boolean)                          — builder forced to false
//   8. com.gopay.webkit.handler.system.DeviceInfoUtils
//        checkEmulator*, checkQEmuDrivers, isRunningOnEmulator  — emulator flag
//
// Missing classes are logged and skipped so the recipe stays resilient across GoPay releases.

log("gopay_root_bypass.js: loading into pid=" + $pid + " pkg=" + $pkg);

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
  params: [],
  before: function (inv) {
    var self = inv.self;
    if (self == null) return;
    var p = String(self);
    for (var i = 0; i < SU_SUBSTRINGS.length; i++) {
      if (p.indexOf(SU_SUBSTRINGS[i]) >= 0) {
        inv.replace(false);
        return;
      }
    }
  }
});

// ------------------------------------------------------------ 3. SystemProperties
function spoofProps(key) {
  if (key == null) return null;
  var k = String(key);
  if (k === "ro.build.tags") return "release-keys";
  if (k === "ro.build.type") return "user";
  if (k === "ro.debuggable") return "0";
  if (k === "ro.secure") return "1";
  if (k === "ro.adb.secure") return "1";
  if (k === "init.svc.adbd") return "stopped";
  return null;
}

hook({
  id: "sysprops_get1",
  class: "android.os.SystemProperties",
  method: "get",
  params: ["java.lang.String"],
  before: function (inv) {
    var v = spoofProps(inv.args[0]);
    if (v !== null) inv.replace(v);
  }
});

hook({
  id: "sysprops_get2",
  class: "android.os.SystemProperties",
  method: "get",
  params: ["java.lang.String", "java.lang.String"],
  before: function (inv) {
    var v = spoofProps(inv.args[0]);
    if (v !== null) inv.replace(v);
  }
});

// ------------------------------------------------------------ 4. Build static fields
try {
  var BuildClass = loadClass("android.os.Build");
  var tagsF = BuildClass.getField("TAGS");
  var typeF = BuildClass.getField("TYPE");
  var modifiers = loadClass("java.lang.reflect.Field").getDeclaredField("modifiers");
  modifiers.setAccessible(true);
  var FINAL = loadClass("java.lang.reflect.Modifier").getField("FINAL").getInt(null);
  tagsF.setAccessible(true); typeF.setAccessible(true);
  try { modifiers.setInt(tagsF, tagsF.getModifiers() & ~FINAL); } catch (e) {}
  try { modifiers.setInt(typeF, typeF.getModifiers() & ~FINAL); } catch (e) {}
  tagsF.set(null, "release-keys");
  typeF.set(null, "user");
  log("Build.TAGS/TYPE overwritten");
} catch (e) { log("Build static overwrite skipped: " + e); }

// ------------------------------------------------------------ 5. PackageManager filter
var ROOT_PKG_HINTS = [
  "io.github.reverserid.ami", "com.topjohnwu.magisk", "com.sukisu",
  "me.weishu.kernelsu", "org.lsposed", "org.matrix.vector",
  "eu.chainfire.supersu", "com.kingroot", "com.koushikdutta.superuser",
  "com.noshufou.android.su", "com.thirdparty.superuser",
  "io.github.qauxv", "io.github.vvb2060"
];
function isRootPkg(pname) {
  if (pname == null) return false;
  var lc = String(pname).toLowerCase();
  for (var i = 0; i < ROOT_PKG_HINTS.length; i++) {
    if (lc.indexOf(ROOT_PKG_HINTS[i]) >= 0) return true;
  }
  return lc.indexOf("magisk") >= 0 || lc.indexOf("kernelsu") >= 0 ||
         lc.indexOf("superuser") >= 0 || lc.indexOf("xposed") >= 0;
}

hook({
  id: "pm_getPackageInfo",
  class: "android.app.ApplicationPackageManager",
  method: "getPackageInfo",
  params: ["java.lang.String", "int"],
  before: function (inv) {
    if (isRootPkg(inv.args[0])) {
      inv.throwAs("android.content.pm.PackageManager$NameNotFoundException",
                  String(inv.args[0]));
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

// ------------------------------------------------------------ 6+7. GoPay WebKit protobuf
// GetRootedDeviceInfoResponse.getIsRooted() and setIsRooted(boolean)
// The WebKit bridges this to Mini-Program / internal webviews — we flip both sides.
try {
  loadClass("com.gopay.webkit.definitions.gpsystem.GetRootedDeviceInfoResponse");
  hook({
    id: "gopay_resp_getIsRooted",
    class: "com.gopay.webkit.definitions.gpsystem.GetRootedDeviceInfoResponse",
    method: "getIsRooted",
    params: [],
    before: function (inv) { inv.replace(false); }
  });
  hook({
    id: "gopay_resp_setIsRooted",
    class: "com.gopay.webkit.definitions.gpsystem.GetRootedDeviceInfoResponse",
    method: "setIsRooted",
    params: ["boolean"],
    before: function (inv) { inv.args[0] = false; }
  });
  log("GetRootedDeviceInfoResponse hooked");
} catch (e) { log("GetRootedDeviceInfoResponse not present: skip"); }

try {
  loadClass("com.gopay.webkit.definitions.gpsystem.GetRootedDeviceInfoResponse$Builder");
  hook({
    id: "gopay_builder_setIsRooted",
    class: "com.gopay.webkit.definitions.gpsystem.GetRootedDeviceInfoResponse$Builder",
    method: "setIsRooted",
    params: ["boolean"],
    before: function (inv) { inv.args[0] = false; }
  });
  hook({
    id: "gopay_builder_getIsRooted",
    class: "com.gopay.webkit.definitions.gpsystem.GetRootedDeviceInfoResponse$Builder",
    method: "getIsRooted",
    params: [],
    before: function (inv) { inv.replace(false); }
  });
  log("GetRootedDeviceInfoResponse.Builder hooked");
} catch (e) { log("GetRootedDeviceInfoResponse.Builder not present: skip"); }

// ------------------------------------------------------------ 8. DeviceInfoUtils emulator checks
try {
  loadClass("com.gopay.webkit.handler.system.DeviceInfoUtils");
  var DEVINFO_EMU = [
    "checkEmulatorBuild", "checkEmulatorFiles", "checkEmulatorGenymotion",
    "checkEmulatorOperatorNameAndroid", "checkEmulatorPhoneNumber",
    "checkQEmuDrivers", "isRunningOnEmulator"
  ];
  for (var i = 0; i < DEVINFO_EMU.length; i++) {
    (function (mname, idx) {
      try {
        // Some take Context, some no-arg — let the resolver pick by name
        hook({
          id: "gopay_devinfo_" + mname,
          class: "com.gopay.webkit.handler.system.DeviceInfoUtils",
          method: mname,
          before: function (inv) { inv.replace(false); }
        });
      } catch (e) { log("DeviceInfoUtils." + mname + " skip: " + e); }
    })(DEVINFO_EMU[i], i);
  }
  log("DeviceInfoUtils emulator-checks hooked");
} catch (e) { log("DeviceInfoUtils not present: skip"); }

log("gopay_root_bypass.js: all hooks installed");
