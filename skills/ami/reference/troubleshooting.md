# Ami — troubleshooting

## `dx_status` shows `framework: null`

LSPosed / Vector is not loaded. Either the device is not rooted, the kernel module is not loaded, or the user's LSPosed build is older than API 102.

Check: `dx_status.framework.api_version` needs `>= 102`. If the user is on classic LSPosed (EdXposed / XposedInstaller), hot-reload and some advanced features will not work — tell them to switch to libxposed API-102 (JingMatrix Vector, ReVanced LSPosed recent, modern LSPosed-mod forks).

## `dx_status.bridge.bound = false`

The keep-alive service is dead. Ami's HTTP bridge only runs while the app process is alive — the foreground service keeps the process alive in the background, but Android has killed it (doze, low memory, user swipe).

Tell the user to open the Ami app once; the bridge rebinds on launch.

## Package added to scope but no engine shows in `dx_targets`

LSPosed injects at process creation. Adding a package to scope does NOT inject the module into already-running processes.

Fix: have the user force-stop the target app (Settings → Apps → <app> → Force stop), then re-open it. `dx_targets` should list it within ~2 s.

## `ClassNotFoundException` when installing a hook

The class is loaded in a ClassLoader other than the app's primary one — common for:
- Plugin classes loaded from a dynamic `.dex` / `.apk` shipped inside the app's files dir.
- Classes in a split-APK that has not yet been opened.
- `com.android.*` internal classes on certain OEM ROMs.

Diagnose with `dx_eval`:

```
source="
  Object app = ctx.getApplicationContext();
  ClassLoader cl = app.getClassLoader();
  try { return cl.loadClass(\"com.target.Clazz\").getClassLoader().toString(); }
  catch (Throwable t) { return t.toString(); }
"
```

If the real ClassLoader is a plugin loader, hook a method that receives/returns an instance of the wanted class first, capture its ClassLoader via `this.getClass().getClassLoader()`, and install the next hook after that callback has fired.

## Hook installed but never fires

1. Check `dx_hooks` — confirm the hook_id is live and `hit_count >= 0`.
2. The method may have been inlined by R8 — hook the caller instead, or hook a static factory upstream.
3. The method may be in a different overload — call without `params` to match ALL overloads, then narrow down when a `hook_hit` fires.
4. The class may exist in multiple ClassLoaders (multidex split); hook in the module's `Zygote` entry to be loader-agnostic.

## `dx_eval` returns `timeout`

Raise `timeout_ms`. Default is 5000 ms. Slow reflection or network calls can exceed it.

For code that never returns (blocking waits, infinite loops), kill the target app and reattach.

## `dx_hot_reload` returns `UNSUPPORTED`

The framework is not libxposed API 102. Classic LSPosed / EdXposed cannot hot-reload — the user has to force-stop the target app and re-open it.

## Hot reload returns `SUCCEEDED` but hooks are gone

Expected. Hot reload wipes in-memory hooks installed via `dx_hook`. Hooks installed by a `.js` recipe via `dx_load` re-apply automatically because the recipe body runs again.

Workaround: persist your hook config by using a recipe file instead of individual `dx_hook` calls.

## Recipe file throws on load

`dx_load` compiles the file and runs it once. Check the `dx_events` error events immediately after for the stack.

Common recipe bugs:
- `class_name` points to an obfuscated/minified name that no longer exists in the shipped APK.
- `params` uses JVM descriptors instead of fully-qualified types. Use `"java.lang.String"`, not `"Ljava/lang/String;"`.
- A `replace` callback returns `undefined` — the runtime returns `null` to Java. If the method returns a primitive `boolean`, `null` becomes `false` — usually fine, but name it explicitly when it matters.

## `dx_scope action="add"` returns `needs_approval`

`mode="request"` was used and the user has not yet tapped the approval button in the Ami UI. Either:
- Ask the user to approve the scope change in Ami's LSPosed Manager screen.
- Retry with `mode="root"` if the device is rooted.

## Hook fires but `inv.this` is null

The method is `static`. There is no receiver. Use `inv.args` / call back through the class.

## `dx_events` buffer never shows the event I expected

The buffer is bounded (default 500 events). Check `dx_events limit=500` to see everything, or call `dx_events clear=true` to start clean and reproduce.

## Ami app keeps stopping in the background

Some OEMs (Xiaomi, Vivo, Oppo) aggressively kill unstarred apps. Tell the user to:
- Disable battery optimisation for Ami.
- Star / lock the app in the recent-apps drawer.
- On MIUI, enable "Autostart" for Ami.
