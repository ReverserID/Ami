# ami-setup

One-command installer for [Ami](https://github.com/ReverserID/Ami) — mounts the `dynamicxposed-mcp` MCP server and installs the Ami skill so AI agents (Claude Code, Codex, opencode, omp) can drive your Android device's hook engine.

```
npx ami-setup
```

That single command:
1. Installs the `dynamicxposed-mcp` Python package (via `pipx` if available, else `pip --user`).
2. Writes an `dynamicxposed` MCP entry into every AI-agent config it finds on your machine (Claude Code, Codex, opencode, omp).
3. Drops the Ami `SKILL.md` + references into each agent's skill directory so the AI knows exactly how to use `dx_status`, `dx_hook`, `dx_eval`, `dx_load`, `dx_hot_reload`, `dx_events`, `dx_scope`, `dx_targets`, `dx_unhook`, `dx_hooks` — no guessing.

## After install

1. Sideload the Ami APK from the [latest release](https://github.com/ReverserID/Ami/releases).
2. Enable the Ami module in LSPosed Manager.
3. Open Ami → **Settings** → copy `DX_TOKEN`.
4. Re-run `npx ami-setup --token <DX_TOKEN> --host <device-IP>` so the MCP entry carries your token + host.
5. Restart your AI agent — it now has the `dx_*` tools and the Ami skill.

## Flags

```
--host <ip>         bridge host, default 127.0.0.1
--token <tok>       DX_TOKEN from the Ami Settings page
--adb <path>        adb binary path, default: auto (PATH)
--agents <list>     comma-separated: claude,codex,opencode,omp (default all)
--ref <git-ref>     skill revision to fetch (default master)
--skip-pip          reuse existing dxmcp on PATH
--skip-skill        do not install the SKILL.md
--skip-mcp          do not touch MCP configs
--non-interactive   accept defaults + flags, no prompts
```

## Homepage

https://github.com/ReverserID/Ami
