# Ami — recipe cookbook

Copy-paste patterns for common tasks. Assume target = `com.example.app` and the package is already in scope.

## Bypass generic root detection

Most root checks are a boolean-returning method on a static helper or per-class guard.

```
dx_hook
  target={"process": "com.example.app"}
  class_name="com.example.security.RootChecker"
  method="isRooted"
  hook_id="root_isRooted"
  action="spoof"
  return_json="false"
```

For libraries that bundle multiple checks (RootBeer, SafetyNet, …), use a recipe:

```js
// recipes/root_bypass.js
var bool_false = function (inv) { return false; };

hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "isRooted", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "isRootedWithoutBusyBoxCheck", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "detectRootManagementApps", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "detectPotentiallyDangerousApps", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "checkForBinary", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "checkForSuBinary", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "checkSuExists", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "checkForRWPaths", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "checkForDangerousProps", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "checkForBusyBoxBinary", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "checkForMagiskBinary", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "checkForNativeLibraryReadAccess", replace: bool_false });
hook({ class_name: "com.scottyab.rootbeer.RootBeer", method: "canLoadNativeLibrary", replace: bool_false });
```

Load it:

```
dx_load path="recipes/root_bypass.js" target={"package": "com.example.app"}
```

## Neuter OkHttp CertificatePinner (SSL unpin)

```
dx_hook
  target={"package": "com.example.app"}
  class_name="okhttp3.CertificatePinner"
  method="check"
  params=["java.lang.String", "java.util.List"]
  action="spoof"
  return_json="null"
```

Or in a recipe, for every `check` overload at once:

```js
hook({
  class_name: "okhttp3.CertificatePinner",
  method: "check",
  replace: function (inv) { return null; }
});
```

## Dump every HTTP request body

```js
hook({
  class_name: "okhttp3.RealCall",
  method: "execute",
  before: function (inv) {
    var req = inv.this.request();
    var url = req.url().toString();
    var body = req.body();
    var bodyStr = "<empty>";
    if (body != null) {
      var buf = new Packages.okio.Buffer();
      body.writeTo(buf);
      bodyStr = buf.readUtf8();
    }
    log("HTTP " + req.method() + " " + url + " body=" + bodyStr);
  }
});
```

## Log every SharedPreferences read

```js
hook({
  class_name: "android.content.SharedPreferences",
  method: "getString",
  before: function (inv) {
    log("SP.getString key=" + inv.args[0] + " default=" + inv.args[1]);
  },
  after: function (inv) {
    log("SP.getString -> " + inv.result);
  }
});
```

## Spoof Play Integrity verdict

```
dx_hook
  target={"package": "com.example.app"}
  class_name="com.google.android.play.core.integrity.IntegrityTokenResponse"
  method="token"
  action="spoof"
  return_json="\"ok_spoofed_token\""
```

Or, more practically, hook the verifier that reads it:

```js
hook({
  class_name: "com.example.integrity.IntegrityVerifier",
  method: "isTrustworthy",
  replace: function (inv) { return true; }
});
```

## Count how many times a method is called

```
dx_hook
  target={"process": "com.example.app"}
  class_name="com.example.Util"
  method="parse"
  action="count"
  hook_id="parse_counter"
```

Then any time:

```
dx_hooks target={"process": "com.example.app"}
```

See `hit_count` for `parse_counter`.

## Trigger a code path by injecting arguments

Force `LoginActivity.onLogin` to always receive a specific username:

```
dx_hook
  target={"process": "com.example.app"}
  class_name="com.example.login.LoginActivity"
  method="onLogin"
  action="modify_args"
  arg_mods={"0": "\"spoofed_user\""}
```

## One-shot: run Java, return a value

Read a static field from `Config`:

```
dx_eval
  target={"pid": 1234}
  source="return String.valueOf(com.example.Config.ENDPOINT);"
```

Reflectively call a private method:

```
dx_eval
  target={"pid": 1234}
  source="
    Class<?> c = Class.forName(\"com.example.net.Api\");
    java.lang.reflect.Method m = c.getDeclaredMethod(\"sign\", String.class);
    m.setAccessible(true);
    Object inst = c.getMethod(\"get\").invoke(null);
    return (String) m.invoke(inst, \"probe\");
  "
```

## Get the target's ClassLoader for a plugin class

`Class.forName("com.plugin.X")` fails if `X` is in a plugin ClassLoader, not the app's. Walk it:

```
dx_eval
  target={"pid": 1234}
  source="
    Object app = ctx.getApplicationContext();
    ClassLoader cl = app.getClassLoader();
    try { return cl.loadClass(\"com.plugin.X\").getName(); }
    catch (ClassNotFoundException e) { return \"not in primary CL: \" + e.getMessage(); }
  "
```

## Tail hook hits live

After installing hooks, poll events:

```
dx_events                  # first call: returns last 100
// … do stuff …
dx_events since_ts=<ts of last event>   # incremental
```

Record the last event's `ts` and use it as `since_ts` next call — no duplicates.
