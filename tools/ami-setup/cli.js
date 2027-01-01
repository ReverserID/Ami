#!/usr/bin/env node
// ami-setup — one-command installer for Ami.
//
// What this does, in order:
//   1. Makes sure `pipx` (preferred) or `pip` is available.
//   2. Installs / upgrades the `dynamicxposed-mcp` Python package (provides `dxmcp`).
//   3. Finds every known AI-agent MCP config on this machine and adds a `dynamicxposed`
//      entry that runs `dxmcp` with the user's DX_TOKEN + DX_HOST.
//   4. Drops the Ami SKILL.md (plus reference/) into every agent-local skills path
//      (Claude Code, Codex, opencode, omp global).
//   5. Prints a short "next step" note: cold-start the Ami app, add target packages
//      in the UI, then your agent can call `dx_status`.
//
// Supports --non-interactive for CI / automation, --host/--token/--adb flags, and
// --agents=claude,codex,opencode,omp to restrict install targets.

const fs = require("fs");
const path = require("path");
const os = require("os");
const { spawnSync } = require("child_process");
const https = require("https");

const args = parseArgs(process.argv.slice(2));

const HOME = os.homedir();
const SKILL_NAME = "ami";
const SKILL_REPO = "ReverserID/Ami";
const SKILL_REF = args.ref || "master";
const PY_PKG = "dynamicxposed-mcp";

// -------------------------------------------------------------------- helpers

function parseArgs(argv) {
  const out = { _: [] };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "--non-interactive" || a === "-y") out.yes = true;
    else if (a === "--help" || a === "-h") out.help = true;
    else if (a.startsWith("--host=")) out.host = a.slice(7);
    else if (a === "--host") out.host = argv[++i];
    else if (a.startsWith("--token=")) out.token = a.slice(8);
    else if (a === "--token") out.token = argv[++i];
    else if (a.startsWith("--adb=")) out.adb = a.slice(6);
    else if (a === "--adb") out.adb = argv[++i];
    else if (a.startsWith("--agents=")) out.agents = a.slice(9).split(",");
    else if (a === "--agents") out.agents = argv[++i].split(",");
    else if (a.startsWith("--ref=")) out.ref = a.slice(6);
    else if (a === "--ref") out.ref = argv[++i];
    else if (a === "--skip-pip") out.skipPip = true;
    else if (a === "--skip-skill") out.skipSkill = true;
    else if (a === "--skip-mcp") out.skipMcp = true;
    else out._.push(a);
  }
  return out;
}

function help() {
  process.stdout.write(`\
ami-setup — install Ami (MCP + skill) into every AI agent on this machine

usage:
  npx ami-setup [flags]

flags:
  --host <ip>           bridge host, default: 127.0.0.1
  --token <tok>         DX_TOKEN from the Ami Settings page (required at runtime)
  --adb <path>          adb binary path, default: auto (PATH)
  --agents <list>       comma-separated subset of: claude,codex,opencode,omp
                        (default: all detected)
  --ref <git-ref>       skill file revision (default: master)
  --skip-pip            do not touch Python — use existing dxmcp on PATH
  --skip-skill          do not drop the skill file
  --skip-mcp            do not touch MCP configs
  --non-interactive,-y  do not prompt; accept defaults + flags

what gets installed:
  1. python: pipx install ${PY_PKG}  (or pip install --user ${PY_PKG})
  2. mcp:    entry 'dynamicxposed' in ~/.config/claude/mcp.json,
             ~/.codex/mcp.json, ~/.config/opencode/mcp.json, ~/.omp/agent/mcp.json
  3. skill:  SKILL.md + reference/ into ~/.claude/skills/${SKILL_NAME}/,
             ~/.codex/skills/${SKILL_NAME}/, ~/.config/opencode/skills/${SKILL_NAME}/
`);
}

function log(s) { process.stdout.write(s + "\n"); }
function warn(s) { process.stderr.write("! " + s + "\n"); }
function die(s) { process.stderr.write("✗ " + s + "\n"); process.exit(1); }

function run(cmd, argv, opts) {
  const r = spawnSync(cmd, argv, { stdio: "inherit", ...opts });
  return r.status === 0;
}

function which(cmd) {
  const r = spawnSync("which", [cmd], { encoding: "utf8" });
  if (r.status !== 0) return null;
  return r.stdout.trim();
}

function prompt(label, def) {
  if (args.yes) return def;
  return new Promise((resolve) => {
    process.stdout.write(label + (def ? ` [${def}]` : "") + ": ");
    const chunks = [];
    process.stdin.on("data", (b) => {
      chunks.push(b);
      const s = Buffer.concat(chunks).toString("utf8");
      if (s.includes("\n")) {
        const line = s.split("\n")[0].trim();
        process.stdin.pause();
        resolve(line || def || "");
      }
    });
    process.stdin.resume();
  });
}

function writeJson(p, obj) {
  fs.mkdirSync(path.dirname(p), { recursive: true });
  fs.writeFileSync(p, JSON.stringify(obj, null, 2) + "\n");
}

function readJson(p) {
  try { return JSON.parse(fs.readFileSync(p, "utf8")); } catch { return null; }
}

function download(url) {
  return new Promise((resolve, reject) => {
    https.get(url, { headers: { "user-agent": "ami-setup" } }, (res) => {
      if (res.statusCode === 301 || res.statusCode === 302) {
        return download(res.headers.location).then(resolve, reject);
      }
      if (res.statusCode !== 200) return reject(new Error(`HTTP ${res.statusCode} on ${url}`));
      const chunks = [];
      res.on("data", (c) => chunks.push(c));
      res.on("end", () => resolve(Buffer.concat(chunks)));
      res.on("error", reject);
    }).on("error", reject);
  });
}

// ----------------------------------------------------------------- pip install

function installPython() {
  if (args.skipPip) {
    log("• --skip-pip: assuming dxmcp already on PATH");
    if (!which("dxmcp")) warn("dxmcp not on PATH, you will need to install it yourself");
    return;
  }
  if (which("pipx")) {
    log("• pipx detected, installing " + PY_PKG);
    if (!run("pipx", ["install", "--force", PY_PKG])) {
      warn("pipx install failed, falling back to pip");
    } else return;
  }
  const pip = which("pip3") || which("pip");
  if (!pip) die("no pipx/pip/pip3 on PATH — install Python first");
  log("• " + pip + " install --user --upgrade " + PY_PKG);
  if (!run(pip, ["install", "--user", "--upgrade", PY_PKG])) {
    die("pip install failed");
  }
}

// ---------------------------------------------------------- mcp config writers

function mcpEntry(host, token, adb) {
  const env = {};
  if (token) env.DX_TOKEN = token;
  if (host) env.DX_HOST = host;
  if (adb) env.DX_ADB = adb;
  return {
    type: "stdio",
    command: "dxmcp",
    args: [],
    env
  };
}

function patchClaudeMcp(entry) {
  const p = path.join(HOME, ".config", "claude", "mcp.json");
  const cfg = readJson(p) || { mcpServers: {} };
  if (!cfg.mcpServers) cfg.mcpServers = {};
  cfg.mcpServers.dynamicxposed = entry;
  writeJson(p, cfg);
  return p;
}

function patchCodexMcp(entry) {
  // codex uses TOML at ~/.codex/config.toml but also accepts mcp.json
  const p = path.join(HOME, ".codex", "mcp.json");
  const cfg = readJson(p) || { mcpServers: {} };
  if (!cfg.mcpServers) cfg.mcpServers = {};
  cfg.mcpServers.dynamicxposed = entry;
  writeJson(p, cfg);
  return p;
}

function patchOpencodeMcp(entry) {
  const p = path.join(HOME, ".config", "opencode", "mcp.json");
  const cfg = readJson(p) || { mcpServers: {} };
  if (!cfg.mcpServers) cfg.mcpServers = {};
  cfg.mcpServers.dynamicxposed = entry;
  writeJson(p, cfg);
  return p;
}

function patchOmpMcp(entry) {
  const p = path.join(HOME, ".omp", "agent", "mcp.json");
  const cfg = readJson(p) || { mcpServers: {} };
  if (!cfg.mcpServers) cfg.mcpServers = {};
  cfg.mcpServers.dynamicxposed = entry;
  writeJson(p, cfg);
  return p;
}

// -------------------------------------------------------------- skill writers

async function installSkillInto(dir) {
  fs.mkdirSync(dir, { recursive: true });
  fs.mkdirSync(path.join(dir, "reference"), { recursive: true });

  const base = `https://raw.githubusercontent.com/${SKILL_REPO}/${SKILL_REF}/skills/${SKILL_NAME}`;
  const files = [
    "SKILL.md",
    "reference/tool-quick-reference.md",
    "reference/recipe-examples.md",
    "reference/troubleshooting.md"
  ];
  for (const f of files) {
    try {
      const buf = await download(`${base}/${f}`);
      fs.writeFileSync(path.join(dir, f), buf);
    } catch (e) {
      warn(`download ${f} failed: ${e.message}`);
    }
  }
}

// ------------------------------------------------------------------------ main

async function main() {
  if (args.help) { help(); return; }
  log("ami-setup — provisioning Ami for local AI agents");

  const host = args.host
    || (await prompt("DX_HOST (bridge host/IP)", "127.0.0.1"))
    || "127.0.0.1";
  const token = args.token
    || (await prompt("DX_TOKEN (from the Ami app > Settings page)", ""))
    || "";
  const adb = args.adb
    || (await prompt("DX_ADB (adb binary path, blank = auto from PATH)", ""))
    || "";

  if (!token) warn("no DX_TOKEN given — you will need to set it in the MCP config before the bridge accepts calls");

  installPython();

  const entry = mcpEntry(host, token, adb);

  if (!args.skipMcp) {
    const targets = args.agents ||
      ["claude", "codex", "opencode", "omp"].filter((a) => !!a);
    const written = [];
    for (const a of targets) {
      try {
        let p;
        if (a === "claude") p = patchClaudeMcp(entry);
        else if (a === "codex") p = patchCodexMcp(entry);
        else if (a === "opencode") p = patchOpencodeMcp(entry);
        else if (a === "omp") p = patchOmpMcp(entry);
        else { warn("unknown agent: " + a); continue; }
        written.push(p);
      } catch (e) { warn(`${a} mcp: ${e.message}`); }
    }
    if (written.length) {
      log("✓ wrote MCP entry to:");
      for (const p of written) log("  - " + p);
    }
  }

  if (!args.skipSkill) {
    const skillRoots = (args.agents || ["claude", "codex", "opencode"]).map((a) => {
      if (a === "claude") return path.join(HOME, ".claude", "skills", SKILL_NAME);
      if (a === "codex") return path.join(HOME, ".codex", "skills", SKILL_NAME);
      if (a === "opencode") return path.join(HOME, ".config", "opencode", "skills", SKILL_NAME);
      return null;
    }).filter(Boolean);
    for (const r of skillRoots) {
      log("• skill → " + r);
      await installSkillInto(r);
    }
  }

  log("");
  log("done. next steps:");
  log("  1. install the Ami app on your device (see https://github.com/" + SKILL_REPO + "/releases)");
  log("  2. enable the Ami module in LSPosed Manager and scope the apps you want to hook");
  log("  3. open Ami — copy the DX_TOKEN from the Settings page");
  log("  4. tell your agent: \"call dx_status\" — it should print the bridge + engines");
}

main().catch((e) => { process.stderr.write(e.stack + "\n"); process.exit(1); });
