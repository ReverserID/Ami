---
name: ami
description: Live dynamic hooking on Android via the Ami LSPosed module. Install, replace, or remove Java/Kotlin method hooks at runtime; run in-process Java eval, load Rhino .js recipes, hot-reload the module, stream hook events and errors — all from an MCP host. Use when the user wants to hook a method, spoof a return value, count callsites, dump arguments, bypass root/ssl/integrity checks, modify an Android app's behaviour without rebuilding it, explore a live process's classes and methods, or ship a reusable recipe. Ami is the Android app (LSPosed module, API 102) and `dxmcp` is the Python MCP server that drives it. Paired transports: `dx_hook` install/replace/remove, `dx_unhook` remove, `dx_hooks` list, `dx_eval` run Java, `dx_load` run a recipe file, `dx_hot_reload` reload the module without restarting the target, `dx_events` tail hook hits/logs/errors, `dx_scope` add/remove target packages, `dx_targets` list live engines, `dx_status` inspect the bridge, `dx_find_class` search DEX for a class name, `dx_dump_class` list methods/ctors/fields of a class, `dx_list_classloaders` walk the loader graph, `dx_resolve_class` find which loader has a class, `dx_trace_class` install probe hooks on every method of a class for live RE, `dx_find_method` search cross-class for methods by name substring, `dx_find_field` search cross-class for fields by name, `dx_find_caller` install a log_stack probe to find who calls a method, `dx_grep_strings` scan every static-final String constant for a substring, `dx_class_hierarchy` show the full inheritance tree, `dx_native_hook` install a native C/C++ function hook, `dx_native_unhook` remove a native hook, `dx_native_hooks` list native hooks, `dx_native_libs` list every .so loaded in the target, `dx_native_symbols` enumerate exported symbols of a .so by parsing its ELF dynsym in-process, `dx_native_read` read bytes at an address (resolve a hex arg back to a string).
---

# Ami — live dynamic hooking for LSPosed

Ami (網, "net") is an LSPosed API-102 module with an HTTP bridge and a Python MCP server (`dxmcp`). The AI agent drives the module from the host over MCP — no ADB shell, no script files on the device, no app rebuild.

This skill is the AI's playbook. Read it before using any `dx_*` tool.

## How Ami fits together

```
host (this AI, via MCP) ─┐
                         │ dx_* tools
                         ▼
             Python dxmcp server (stdio MCP)
                         │
                         │ HTTP on port 8791 (configurable)
                         ▼
            Ami bridge service (Android, in the module process)
                         │
                         │ IPC over ContentProvider
                         ▼
          Ami engines (one per target app process, loaded by LSPosed)
                         │
                         │ LSPlant hook install / Rhino eval / libxposed hot-reload
                         ▼
                    Target app process
```

Every `dx_*` call ends up inside the **target app's own process**, running on its ART. The engine is what actually installs the hook or runs the Java snippet.

## 1 — Check the bridge is alive

ALWAYS start a session with `dx_status`. It confirms:
- `framework` — which LSPosed/Vector variant is loaded, API 102.
- `bridge` — host/port, whether the keep-alive service is up.
- `scope` — which target packages Ami is allowed into.
- `engines` — which target processes currently have a live Ami engine.

If `framework` is missing: the module is not enabled in LSPosed Manager (Settings → Modules → Ami → on). Tell the user, stop.

If `bridge.bound = false`: the Ami app was force-killed. Tell the user to re-open the app (the keep-alive service binds on launch).

## 2 — Pick a target process

Use `dx_targets` to list every running process with a live Ami engine. Each entry has:
- `pid` — OS process id.
- `process` — the full process name (`com.app.pkg`, or `com.app.pkg:remote` for a sub-process).
- `package` — the parent package.
- `alive` — whether the engine is still responsive.

All `dx_*` mutation tools take a `target` selector. Pass ONE of:

```json
{"pid": 1234}                      // one specific process
{"process": "com.example.app"}     // one process by name
{"package": "com.example.app"}     // every process of that package
{"process": "*"}                   // every live engine
```

Prefer `process` or `pid` when you can — `package` fans out to every sub-process (`:push`, `:remote`, …) which is usually not what you want.

## 3 — Add a target package to the scope

Ami can only load into packages that are in its LSPosed scope. If `dx_status` shows the package is NOT in `scope.packages`, call:

```
dx_scope action="add" packages=["com.example.app"]
```

After scoping, the user MUST cold-start the target app (force-stop then open). LSPosed only injects at process creation. `dx_targets` will then show the new engine.

Modes:
- `mode="auto"` (default) — tries `root` first, falls back to `request`.
- `mode="root"` — edits the scope via the Vector root CLI (instant, no dialog). Needs a rooted device.
- `mode="request"` — files a scope-change request the user has to approve in the Ami UI.

## 4 — Install a hook

The single most common operation. `dx_hook` installs a Java/Kotlin method hook in a target process.

### Minimum: just log every call

```
dx_hook
  target={"process": "com.example.app"}
  class_name="com.example.login.LoginActivity"
  method="onLogin"
  action="log"
  log_args=true
```

The hook fires on every call. `dx_events` surfaces each hit as a `hook_hit` event with its arguments rendered.

### Spoof a return value

```
dx_hook
  target={"process": "com.example.app"}
  class_name="com.example.security.RootChecker"
  method="isRooted"
  action="spoof"
  return_json="false"
```

`return_json` is JSON. Booleans `true`/`false`, numbers `42`, strings `"text"`, `null`. No native-object return types — use a `.js` recipe for that.

### Throw from the hook

```
dx_hook
  target={"process": "com.example.app"}
  class_name="com.example.api.ApiClient"
  method="checkIntegrity"
  action="throw"
```

Throws `java.lang.SecurityException("Ami: blocked")` at every call.

### Count hits without side effects

```
dx_hook
  target={"process": "com.example.app"}
  class_name="com.example.Util"
  method="anyCall"
  action="count"
```

No logging, no side effects — the hook just bumps the `dx_hooks` hit counter. Use to confirm a method is reached.

### Hook a constructor

```
dx_hook
  target={"process": "com.example.app"}
  class_name="com.example.db.DbClient"
  kind="ctor"
  action="log"
  log_args=true
```

`method` is ignored when `kind="ctor"`. Matches every constructor of the class.

### Narrow to a specific overload (params)

If the class has multiple overloads of the method, pass `params` to disambiguate:

```
dx_hook
  class_name="com.example.Util"
  method="parse"
  params=["java.lang.String", "int"]
  action="log"
```

Omit `params` to hook **every** overload matching the name.

### Narrow by argument value (when_arg_contains)

Only fire when `arg[0]` contains a substring:

```
dx_hook
  class_name="com.example.net.HttpClient"
  method="get"
  action="log"
  when_arg_contains={"0": "/api/login"}
```

Or only fire when `this` contains a substring (useful for named instances):

```
dx_hook
  class_name="com.example.account.Account"
  method="getEmail"
  action="log"
  when_this_contains=["@example.com"]
```

### Modify one argument in place

```
dx_hook
  class_name="com.example.net.HttpClient"
  method="get"
  action="modify_args"
  arg_mods={"0": "\"/api/login?impersonate=1\""}
```

`arg_mods` keys are arg indexes (as strings). Each value is a JSON literal. Modified args flow into the original method.

### Listen once, then auto-remove

```
dx_hook
  class_name="com.example.Util"
  method="init"
  once=true
  action="log"
```

`once=true` removes the hook the first time it fires.

### Stable hook id

Pass `hook_id` to make the hook reusable and idempotent. Re-installing the same id replaces the existing hook in place:

```
dx_hook
  class_name="com.example.RootChecker"
  method="isRooted"
  hook_id="root_isRooted"
  action="spoof"
  return_json="false"
```


## 4b — Reverse engineer live: find any class, hook anything

User asked "bypass root in <app>" but doesn't name the class? The app is obfuscated? Use these **five discovery tools** inside the live target process — NO decompile, NO static analysis required.

### `dx_find_class` — search every DEX for a name

```
dx_find_class
  target={"process": "com.example.app"}
  needle="root"          # case-insensitive substring of the FQN
  limit=50
  dex=true               # scan every DEX in the app (default, complete)
```

Returns `{loaders_seen, classes:[...], truncated}` per engine. Use this FIRST when you know what a class does but not where it lives: search for `root`, `jailbreak`, `integrity`, `security`, `isRooted`, `hasSu`, `Magisk`, `emulator`, `debugger`, `frida`, `xposed`, ssl anchors, attestation, etc.

### `dx_find_method` — cross-class method search

```
dx_find_method
  target={"process": "com.example.app"}
  needle="isRooted"       # case-insensitive method-name substring
  class_filter=""         # optional class-FQN substring (narrow scope)
  limit=100
  inherited=false
  include_ctors=false
  scan_cap=20000          # max classes inspected
```

Walks every DEX, inspects each class with `Class.forName(…, initialize=false)` (never triggers `<clinit>`), returns every `{class, method, returns, params}` whose method name matches. Ideal when you know the method (e.g. `isRooted`, `checkIntegrity`, `attest`) but not the class. Pair with `class_filter="security"` to narrow a common needle like `check`.

### `dx_find_field` — cross-class field name search

```
dx_find_field
  target={"process": "com.example.app"}
  needle="token"          # case-insensitive field-name substring
  class_filter=""         # optional FQN substring
  limit=100
  scan_cap=20000
```

Same safe pattern as `dx_find_method` (no `<clinit>`). Use when tracing a value through the app: `token`, `sessionId`, `authKey`, `isRooted`, `preferredDeviceId`, `apiBase`, etc.

### `dx_find_caller` — who calls X?

```
dx_find_caller
  target={"process": "com.example.app"}
  class_name="com.example.security.RootCheck"
  method="isRooted"
  params=null             # null = hook every overload
  wait_ms=5000            # how long to let the user trigger the flow
  keep_hook=false         # true leaves the probe installed for later
  max_callers=50
```

Flow: installs a `log_stack=true` probe on the method, sleeps `wait_ms` milliseconds (the user is meant to trigger the flow during this window), reads the event ring buffer, returns every unique top-of-stack caller frame — filtered to strip out Ami's own bridge frames + reflection shim + the invocation of the hooked method itself. Default `keep_hook=False` auto-removes the probe before returning. Use to turn "what method fires the root check" into "what UI action triggers it".

### `dx_grep_strings` — find URLs, keys, tag literals

```
dx_grep_strings
  target={"process": "com.example.app"}
  needle="api.example.com"
  case_sensitive=false
  limit=200
  min_len=1
  max_len=4096
```

Scans every `public static final String` constant in every class. Fast (no `<clinit>`). Ideal for hunting URLs, endpoints, error codes, obfuscated tag literals, hardcoded crypto material, feature flag names. Pair with `dx_find_caller` / `dx_trace_class` on the class that holds a suspicious constant.

### `dx_class_hierarchy` — inheritance tree

```
dx_class_hierarchy
  target={"process": "com.example.app"}
  class_name="com.example.api.DefaultApiClient"
```

Returns `{class, super_chain:[...], all_interfaces:[...], is_interface, is_abstract, is_final}`. Use to pick a base-class hook point (covers every subclass in one hook), or to find an interface the app is really programming against that you should hook on instead.

### `dx_dump_class` — reflective surface

```
dx_dump_class
  target={"process": "com.example.app"}
  class_name="com.example.security.RootChecker"
  inherited=false        # true also includes methods inherited from supers
```

Returns `{class, loader, extends, implements, constructors[], methods[], fields[]}`. Every method entry has `name`, `returns`, `modifiers`, and the exact `params` list you need to pass to `dx_hook` to disambiguate overloads.

### `dx_list_classloaders` — the loader graph

```
dx_list_classloaders target={"process": "com.example.app"}
```

Every ClassLoader from `ctx.getClassLoader()` up to the bootstrap, with its class, repr, DEX count, and DEX paths (for `BaseDexClassLoader` subclasses). Use to debug plugin/split-APK loading or to confirm a dynamically-loaded DEX is live.

### `dx_resolve_class` — which loader has it?

```
dx_resolve_class target={"process": "com.example.app"} class_name="com.example.Plugin"
```

Walks the parent chain and reports the first loader that can resolve the FQN, plus the class's own `actual_loader` (often different — common for plugin systems). Call this BEFORE a `dx_hook` that is failing with `ClassNotFoundException`; the answer tells you whether the class exists yet (maybe it only appears after a user action) and which loader to attach to.

### `dx_trace_class` — probe-hook every method of a class

```
dx_trace_class
  target={"process": "com.example.app"}
  class_name="com.example.security.RootChecker"
  inherited=false         # true also hooks inherited methods
  include_constructors=true
  log_stack=false         # true also records the Java stack on every hit
  id_prefix="trace"
```

Installs `action=log, log_args=True` on EVERY method + constructor of the class. One call, one per-method hook — all sharing a `trace_<class>_<method>_<params>` id scheme. Watch `dx_events` to see what the class actually does at runtime. Remove everything with `dx_unhook target=... hook_id=None` (no id = wipe all hooks on the engine) when done.

**Typical RE workflow for "bypass X":**

```
dx_status                                    # confirm bridge + engine
dx_targets                                   # find the target pid
dx_scope action="add" packages=["com.x.y"]   # if not already scoped
# → have the user cold-start the app, then:

dx_find_class  target="com.x.y" needle="root"           # enumerate classes
dx_find_method target="com.x.y" needle="isRooted"       # or: find any method by name
dx_dump_class target="com.x.y" class_name=<candidate>  # see method names + params
dx_trace_class target="com.x.y" class_name=<candidate> # install probes on all methods
# → have the user trigger the flow that runs the root check, then:

dx_events limit=200                                    # read the hits
# → now you know which method(s) returned "is rooted = true"

dx_hook target="com.x.y" class_name=<candidate>        # spoof the real method
        method="isRooted" action="spoof" return_json="false"
dx_unhook target="com.x.y"                             # remove the trace probes
```

This whole loop is **live** — zero decompile, zero rebuild. When you don't know the class name, start from `dx_find_class`. When you don't know what the class does, `dx_trace_class`. When you know what to spoof, `dx_hook action=spoof`.

## 5 — Remove a hook

```
dx_unhook target={"pid": 1234} hook_id="root_isRooted"
```

Omit `hook_id` to remove EVERY hook on the matching engines.

## 6 — List active hooks + hit counts

```
dx_hooks target={"process": "*"}
```

Returns every live hook across every engine, with per-hook hit counters. Use to confirm a hook is installed and that it fires.

## 7 — Run Java inside the target

For one-shot introspection (class lookups, field reads, reflection) that a hook cannot cover:

```
dx_eval
  target={"pid": 1234}
  source="
    Class<?> c = Class.forName(\"com.example.Config\");
    Object inst = c.getMethod(\"get\").invoke(null);
    return inst.toString();
  "
```

The `source` is wrapped in `public class DxPayload { public static String run(Context ctx, Object... args) { … } }` and executed once. Return a `String` to see the result; anything else is `toString()`'d.

Timeout default 5 s — raise with `timeout_ms=...` for slow work.

## 8 — Load a `.js` recipe (multiple hooks + eval in one file)

For a full bypass (root + ssl + integrity + …), write a single `.js` recipe and load it:

```
dx_load path="/path/to/my_bypass.js" target={"package": "com.example.app"}
```

Recipe shape:

```js
// A recipe exports `hook(...)` calls. The runtime (Rhino) runs top-level code once on load.

hook({
  class_name: "com.example.security.RootChecker",
  method: "isRooted",
  replace: function (inv) { return false; }
});

hook({
  class_name: "okhttp3.CertificatePinner",
  method: "check",
  params: ["java.lang.String", "java.util.List"],
  replace: function (inv) { return null; }  // neuter pin check
});

hook({
  class_name: "com.example.login.LoginActivity",
  method: "onLogin",
  before: function (inv) {
    log("onLogin args: " + inv.args[0]);
  },
  after: function (inv) {
    log("onLogin returned: " + inv.result);
  }
});
```

Inside a recipe callback, `inv` exposes:
- `inv.args[i]` — read/write the i-th argument.
- `inv.this` — the receiver instance (null for statics).
- `inv.result` — in `after`, the return value; assign to change it.
- `inv.replace(v)` — in `before`, skip the original method and return `v`.
- `inv.throw("msg")` — throw RuntimeException from the hook.
- `inv.throwAs("java.lang.SecurityException", "msg")` — throw a specific class.

`.js` recipes also accept:
- `.json` format with a `hooks: [ ... ]` array and an optional `eval: "..."` block for one-shot setup.
- `.java` for a full Java eval payload (`dx_eval` semantics).
- `.dex` for a precompiled payload (base64).

### Shipped recipes

Ami ships reference recipes in its repo under `mcp-server/recipes/`:
- `root_bypass.js` — generic root/Magisk/Zygisk detector neutraliser.
- `gopay_root_bypass.js` — live-tested on GoPay 2.26.1, disables 19 signals.

## 9 — Tail events

```
dx_events limit=50                   # last 50 events
dx_events since_ts=1730000000123     # everything after this server time
dx_events clear=true                 # wipe the buffer
```

Event kinds:
- `hook_hit` — a hook fired. Fields: `hook_id`, `class`, `method`, `args`, `stack`.
- `log` — a `log("...")` call from a recipe or engine internal.
- `error` — a hook/eval threw an uncaught exception.
- `eval` — a `dx_eval` result.
- `system` — engine lifecycle (attach, detach, reload).

## 10 — Hot reload the module

After changing hook behaviour, you can reload a running engine without restarting the target app (saves session state):

```
dx_hot_reload                        # reload every engine
dx_hot_reload pid=1234               # reload one engine only
```

Hot reload reattaches the Ami DEX into the target process and re-runs its init. All hooks installed via `dx_hook` are wiped (they live in the module's state, not the engine's). Hooks installed by a `.js` recipe are re-applied on reload.

Hot reload is a Vector/LSPosed API-102 feature. The returned status is per-pid: `SUCCEEDED`, `FAILED`, `UNSUPPORTED` (framework too old), `NOT_FOUND` (pid has no Ami engine).

## Common patterns

See `reference/recipe-examples.md` for copy-paste recipes for:
- Bypass generic root detection.
- Neuter OkHttp CertificatePinner.
- Dump every HTTP request body.
- Log every SharedPreferences read.
- Spoof device integrity (Play Integrity / SafetyNet).
- Count how many times a method is called.

## Troubleshooting

See `reference/troubleshooting.md` for:
- Engine not alive after scope add.
- `ClassNotFoundException` — class loader must be resolved from the target process.
- Hook not firing — method name/params mismatch, class loaded in a different ClassLoader.
- `dx_status` shows `bridge: null` — keep-alive service died.
- Hot reload returns `UNSUPPORTED` — framework is LSPosed classic, not API 102.

## Reference tables

See `reference/tool-quick-reference.md` for a dense one-page cheat-sheet of every `dx_*` tool, its inputs, and its output shape.

## Do not

- Do NOT run ADB `shell` commands when `dx_*` can do the job — those bypass the engine and miss the target's own ClassLoader.
- Do NOT edit the Ami app's DEX to add hooks — that's what `dx_hook` and `.js` recipes replace.
- Do NOT rely on the target app's class names without checking first — on obfuscated apps, use `dx_eval` to probe `Class.forName`, or read the user's jadx/Ghidra analysis.
- Do NOT install hooks under `process: "*"` unless you mean it — `*` fans out to every live engine, including unrelated background apps.


## 11 — Native (C/C++) hooks

Ami ships a native-hook bridge that installs inline hooks on any exported C symbol in any library loaded inside the target process. The mechanism is LSPosed's `native_init` entrypoint — we register a `hook_func(target, replacement, &backup)` and route every hit back to the same event ring as Java hooks.

```
dx_native_hook
  target={"process": "com.example.app"}
  lib="libc.so"            # library name suffix (resolved via loader cache + RTLD_DEFAULT)
  symbol="fopen"           # exported C symbol
  hook_id="fopen_trace"    # stable id (optional; autogenerated if missing)
  log_args=true            # first 4 args + return logged as hex on every hit
```

Resolved symbols + active slots:

```
dx_native_hooks target={"process": "com.example.app"}
```

Uninstall by slot index:

```
dx_native_unhook target={"process": "com.example.app"} slot=3
```

### When to use native hooks
- **SSL / certificate pinning bypass.** Hook `SSL_CTX_set_verify`, `SSL_set_verify_result`, `X509_verify_cert`, `X509_STORE_CTX_set_error` in `libssl.so` / `libboringssl.so`.
- **Root-indicator file probes.** Hook `fopen`, `open`, `access`, `stat` in `libc.so` — catches native root checks that Java-level `File.exists()` hooks miss.
- **Anti-debug.** Hook `ptrace`, `fork`, `clone`, `kill`, `tgkill` for ptrace/fork anti-debug detection.
- **String obfuscation.** Hook `strstr`, `strcmp`, `memcmp` for anti-tamper string compares the Java layer can't see.
- **JNI method id lookups.** Hook `JNIEnv::GetMethodID` / `GetStaticMethodID` / `RegisterNatives` (via `libart.so` in a `JNI_OnLoad` of your own); great for mapping JNI↔Java boundary.

### Limits
- Up to **64 concurrent native hooks** per process.
- Args logged as **hex pointers** (4 slots). No type inference. Cast manually if you need the real args — reading a `const char *` pointer from hex: send the address to `dx_eval` which can do `new String(Memory.readUtf8(ptr))` via reflection on sun.misc.Unsafe.
- No return-value spoofing yet — the trampoline always calls `backup()` and emits the return verbatim. Coming in a future version.
- Unhook by `slot` (returned by `dx_native_hook`). Losing the slot means you have to wait for the target process to exit.

### Example — catch a native root check

```
dx_native_hook target="com.banking.app" lib="libc.so" symbol="access" hook_id="native_access"
# User triggers login:
dx_events limit=50
# → hook_hit symbol=access args=[0x7fa2b3001200, 0x4, 0x0, 0x0] result=0x0
#   (args[0] is the path pointer — cast via dx_eval if you need the string)
#   result=0x0 means access() succeeded = file exists = root indicator found.
```

Combine: hook `access` to spot detection first, then hook the specific JNI call or Java method that interpreted that result.

### Finding native hook points — no APK unpack

The flow for "I need to hook some C function in this app" but you don't know which lib / symbol:

```
dx_native_libs target="com.banking.app"
# → libs: [{path: "/data/app/~~..../base.apk!/lib/arm64-v8a/libssl.so", start, end, perms}, ...,
#          {path: "/apex/com.android.runtime/lib64/bionic/libc.so", ...},
#          {path: "/data/app/~~.../libcheck.so", ...}]

dx_native_symbols target="com.banking.app" lib="libcheck.so" needle="root"
# → symbols: [{name: "is_rooted", addr: "0x1d00", size: 124}, {name: "check_root_v2", addr: "0x1e80", size: 96}, ...]

dx_native_hook target="com.banking.app" lib="libcheck.so" symbol="is_rooted" hook_id="native_is_rooted"
# User triggers flow:
dx_events limit=20
# → hook_hit symbol=is_rooted args=[0x7fa2b3001200, 0x0, 0x0, 0x0] result=0x1

# The first arg looks like a pointer. Read it:
dx_native_read target="com.banking.app" addr=0x7fa2b3001200 len=128
# → {addr: "0x7fa2b3001200", hex: "2f73792f66732f7365...", as_string: "/sys/fs/selinux/enforce"}
# Now you know: is_rooted() takes a path and returned 1 (rooted).
```

This whole loop stays **inside the live process** — no APK pull, no `objdump`, no decompile. `dx_native_libs` + `dx_native_symbols` replace the "grep `readelf -s libfoo.so | grep FUNC`" workflow.

`dx_native_read` resolves the "pointer as hex in a hook hit" into real data. For a `const char *` arg, `len` of 128..512 is safe (strings are shorter in practice + the read stops at the first null byte for the `as_string` field).

