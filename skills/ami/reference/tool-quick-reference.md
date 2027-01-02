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


## `dx_find_class` — search every DEX for classes by substring

```
dx_find_class
  target=<selector>
  needle="root"          # case-insensitive substring of the FQN
  limit=50               # max classes to return
  dex=true               # scan every app DEX (default, complete)
```

Returns per engine `{loaders_seen, classes:[...], truncated}`. Use FIRST when the user says "hook the root check" but the class name is unknown.

## `dx_dump_class` — reflective dump

```
dx_dump_class
  target=<selector>
  class_name="com.pkg.Clazz"
  inherited=false        # true uses getMethods() (includes supers)
```

Returns per engine `{class, loader, extends, implements, constructors:[...], methods:[...], fields:[...]}`. Every method entry has `returns`, `name`, `params[]` — the exact arguments `dx_hook` needs.

## `dx_list_classloaders` — the loader graph

```
dx_list_classloaders target=<selector>
```

Every ClassLoader from `ctx.getClassLoader()` up to bootstrap, with its class, repr, DEX count, and dex paths (for BaseDexClassLoader subclasses). Debug plugin/split-APK loading.

## `dx_resolve_class` — which loader has it?

```
dx_resolve_class target=<selector> class_name="com.pkg.Clazz"
```

Walks the parent chain; returns the first loader that can resolve the class, plus the class's own `actual_loader`. Call before a `dx_hook` that is failing with `ClassNotFoundException`.

## `dx_trace_class` — probe-hook every method

```
dx_trace_class
  target=<selector>
  class_name="com.pkg.Clazz"
  inherited=false         # true also hooks inherited methods
  include_constructors=true
  log_stack=false         # true attaches Java stack per hit
  id_prefix="trace"
```

Installs `action=log, log_args=true` on every method + constructor. Hook ids follow `<id_prefix>_<class>_<method>_<param_sig>`. Returns per engine `{class, installed:[...], failed:[...]}`. Remove all later with `dx_unhook target=<same> hook_id=None` (no id = wipe).


## `dx_find_method` — cross-class method search

```
dx_find_method
  target=<selector>
  needle="isRooted"       # case-insensitive method-name substring
  class_filter=""         # optional class-FQN substring; narrow when needle is common
  limit=100
  inherited=false         # true also includes inherited methods
  include_ctors=false     # true also reports ctors of classes matching the needle
  scan_cap=20000          # max classes inspected; raise for monsters
```

Returns per engine `{classes_scanned, classes_loaded, classes_failed, hits_count, truncated, hits:[{class, method, returns, params, modifiers, ...}, ...]}`. Classes are loaded with `Class.forName(…, initialize=false)` so static-init never runs.


## `dx_find_field` — cross-class field name search

```
dx_find_field
  target=<selector>
  needle="token"          # case-insensitive field-name substring
  class_filter=""         # optional FQN substring (narrow when needle common)
  limit=100
  scan_cap=20000
```

Returns per engine `{classes_scanned, classes_loaded, classes_failed, hits_count, truncated, hits:[{class, field, type, modifiers}, ...]}`.

## `dx_find_caller` — who calls X?

```
dx_find_caller
  target=<selector>
  class_name="com.pkg.Clazz"
  method="methodName"
  params=null             # null hooks all overloads
  wait_ms=5000            # sleep while user triggers the flow
  keep_hook=false         # true leaves the probe in place
  max_callers=50
```

Installs a `logStack=true` probe, waits, reads events for that `hook_id`, dedupes top-of-stack frames (ignoring Ami/reflection/target internals), returns the unique callers with hit counts.

## `dx_grep_strings` — `static final String` grep

```
dx_grep_strings
  target=<selector>
  needle="api.example.com"
  case_sensitive=false
  limit=200
  min_len=1               # constrain to realistic string lengths
  max_len=4096
```

Returns per engine `{needle, case_sensitive, strings_scanned, hits_count, truncated, hits:[{class, field, value}, ...]}`.

## `dx_class_hierarchy` — inheritance tree

```
dx_class_hierarchy
  target=<selector>
  class_name="com.pkg.Clazz"
```

Returns per engine `{class, super_chain:[{class, modifiers, interfaces[]}, ...], all_interfaces:[...], is_interface, is_abstract, is_final}`.
