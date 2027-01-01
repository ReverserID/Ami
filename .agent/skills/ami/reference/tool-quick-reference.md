# Ami — `dx_*` tool quick reference

Every tool takes a `target` selector (unless noted) and returns a per-engine status map.

## Target selector

```json
{"pid": 1234}
{"process": "com.example.app"}
{"process": "com.example.app:push"}  // sub-process
{"package": "com.example.app"}       // every process of the package
{"process": "*"}                     // every live engine
```

Shorthands also accepted: `1234`, `"1234"`, `"com.example.app"`, `"all"`.

## `dx_status` — bridge/framework/scope snapshot

No target.

```
dx_status
```

Fields:
- `framework.name` — e.g. `Vector 2.2` / `LSPosed`.
- `framework.api_version` — 102 expected.
- `bridge.host`, `bridge.port`, `bridge.bound`.
- `scope.packages` — LSPosed module scope.
- `engines[]` — live Ami engines: `pid`, `process`, `package`, `alive`.

## `dx_targets` — live engines

No target. Same shape as `dx_status.engines`. Cheap, use often.

## `dx_hook` — install / replace a hook

```
dx_hook
  target=<selector>
  class_name="com.pkg.Clazz"
  method="methodName"          # omit when kind="ctor"
  kind="method" | "ctor"       # default "method"
  params=["java.lang.String", "int"]       # optional, for overload disambiguation
  action="log" | "spoof" | "modify_args" | "throw" | "count"
  return_json=<json>           # required for action="spoof"
  arg_mods={"0": "<json>"}     # required for action="modify_args"
  log_args=true                # log each call's args as a hook_hit event
  log_stack=true               # include the Java stack in the event
  once=true                    # auto-remove after first hit
  priority=50                  # LSPosed hook priority (higher wins)
  hook_id="stable_name"        # stable id for replace/remove
  when_this_contains=["..."]   # only fire when this.toString() contains one of
  when_arg_contains={"0": "..."} # only fire when arg[i].toString() contains
```

Reinstalling with the same `hook_id` replaces the existing hook atomically.

## `dx_unhook` — remove a hook

```
dx_unhook target=<selector>
          hook_id="stable_name"     # omit to remove ALL hooks on matching engines
```

## `dx_hooks` — list active hooks + hit counters

```
dx_hooks target=<selector>
```

Returns `{engine_key: {hooks: [{id, class, method, action, hit_count}, ...]}}` per engine.

## `dx_eval` — run Java in the target process

```
dx_eval
  target=<selector>
  source="return android.os.Build.VERSION.RELEASE;"
  # OR:
  dex_base64="<base64 of a compiled .dex>"
  class_name="com.you.Payload"    # entry class in the .dex
  args_json="[\"arg0\", 42]"      # passed as Object[] args
  timeout_ms=5000                 # raise for slow reflection
```

`source` is wrapped into `public class DxPayload { public static String run(Context ctx, Object... args) { <source> } }`.

Returned: per-engine `{result, error, elapsed_ms}`.

## `dx_load` — load a recipe file

```
dx_load
  path="/abs/path/to/recipe.{js|json|java|dex}"
  target=<selector>
  id_prefix="my_"                 # prefix every hook_id the recipe installs
  args_json="[...]"               # forwarded to eval sections
  timeout_ms=5000
```

Extension decides the format — see `SKILL.md §8`.

## `dx_hot_reload` — reload the module in place

```
dx_hot_reload                     # every pid
dx_hot_reload pid=1234            # one pid
```

Returns per-pid `status`: `SUCCEEDED | FAILED | UNSUPPORTED | NOT_FOUND`.

## `dx_scope` — LSPosed scope

```
dx_scope action="add" | "remove" | "list"
         packages=["com.example.app", "com.example.other"]
         mode="auto" | "root" | "request"
```

`list` returns every currently scoped package.

## `dx_events` — tail the event ring buffer

```
dx_events                        # newest up to limit, default 100
dx_events limit=50
dx_events since_ts=<ms>          # exclusive; everything strictly newer
dx_events clear=true             # wipe, then return empty
```

Event shape:

```json
{
  "ts": 1730000000123,
  "kind": "hook_hit" | "log" | "error" | "eval" | "system",
  "engine": "com.example.app:1234",
  "hook_id": "root_isRooted",
  "class": "com.example.RootChecker",
  "method": "isRooted",
  "args": ["arg0repr", "arg1repr"],
  "result": "false",
  "stack": ["com.example.RootChecker.isRooted(...)", "..."],
  "message": "log text (kind=log)",
  "error": "exception repr (kind=error)"
}
```

## Return-value shape (all tools)

Every tool returns either:

```json
{"ok": true,  "result": <tool-specific>}
```

or

```json
{"ok": false, "error": "...", "detail": "..."}
```

For fan-out calls (`process: "*"`, `package: "*"`), `result` is a map `{engine_key: per-engine-result}`.
