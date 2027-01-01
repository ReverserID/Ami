"""Java-to-DEX payload compiler for DynamicXposed eval (PROTOCOL.md section 4)."""

from __future__ import annotations

import base64
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path


class CompileError(RuntimeError):
    """Raised when toolchain lookup, javac compilation, or d8 DEX conversion fails."""


def has_dx_payload_class(source: str, class_name: str = "DxPayload") -> bool:
    """Return True if ``source`` already declares ``class <class_name>``."""
    return bool(re.search(rf"\bclass\s+{re.escape(class_name)}\b", source))


def wrap_source(source: str) -> str:
    """Wrap a Java body snippet into the PROTOCOL.md section 4 DxPayload class.

    If ``source`` already contains ``class DxPayload``, it is returned unchanged.
    Leading ``import ...;`` lines in a snippet without ``class DxPayload`` are hoisted
    above the class declaration so common snippets compile cleanly.
    """
    if has_dx_payload_class(source, "DxPayload"):
        return source

    lines = source.splitlines()
    extra_imports: list[str] = []
    idx = 0
    while idx < len(lines):
        stripped = lines[idx].strip()
        if not stripped:
            idx += 1
            continue
        if re.match(r"^import\s+(?:static\s+)?[\w.*]+\s*;$", stripped):
            if stripped != "import android.content.Context;":
                extra_imports.append(stripped)
            idx += 1
            continue
        break

    body = "\n".join(lines[idx:]) if extra_imports else source
    import_lines = ["import android.content.Context;", *extra_imports]
    import_block = "\n".join(import_lines)

    return (
        f"{import_block}\n\n"
        "public class DxPayload {\n"
        "    public static String run(Context ctx, String argsJson) throws Exception {\n"
        f"{body}\n"
        "    }\n"
        "}\n"
    )


def _version_key(name: str, prefix: str) -> tuple[int, tuple[tuple[int, int | str], ...]]:
    rest = name[len(prefix):] if prefix and name.startswith(prefix) else name
    parts = [p for p in re.split(r"[.\-]", rest) if p != ""]
    if not parts:
        return (0, ())
    is_numeric = 1 if all(p.isdigit() for p in parts) else 0
    parsed = tuple((0, int(p)) if p.isdigit() else (1, p) for p in parts)
    return (is_numeric, parsed)


def _sdk_root() -> Path | None:
    raw = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if raw and raw.strip():
        return Path(raw.strip()).expanduser()
    return None


def find_android_jar(android_jar: str | Path | None = None) -> Path:
    """Locate android.jar from explicit arg, DX_ANDROID_JAR, or newest $ANDROID_HOME platform."""
    explicit = android_jar if android_jar is not None else os.environ.get("DX_ANDROID_JAR")
    if isinstance(explicit, Path) or (isinstance(explicit, str) and explicit.strip()):
        path = Path(explicit).expanduser()
        if path.is_file():
            return path.resolve()
        raise CompileError(
            f"Configured android.jar not found at {str(path)!r}. "
            "Set DX_ANDROID_JAR to an existing android.jar path."
        )

    sdk_root = _sdk_root()
    if sdk_root is not None:
        platforms_dir = sdk_root / "platforms"
        if platforms_dir.is_dir():
            candidates = [
                (entry, entry / "android.jar")
                for entry in platforms_dir.iterdir()
                if entry.is_dir() and entry.name.startswith("android-") and (entry / "android.jar").is_file()
            ]
            if candidates:
                candidates.sort(key=lambda item: _version_key(item[0].name, "android-"), reverse=True)
                return candidates[0][1].resolve()

    raise CompileError(
        "Android android.jar not found. Set env DX_ANDROID_JAR to the full path of android.jar "
        "(e.g. $ANDROID_HOME/platforms/android-35/android.jar), or install an Android SDK platform "
        "and set ANDROID_HOME."
    )


def find_d8(d8_path: str | Path | None = None) -> Path:
    """Locate d8 from explicit arg, DX_D8, or newest $ANDROID_HOME build-tools."""
    explicit = d8_path if d8_path is not None else os.environ.get("DX_D8")
    if isinstance(explicit, Path) or (isinstance(explicit, str) and explicit.strip()):
        path = Path(explicit).expanduser()
        if path.is_file():
            return path.resolve()
        raise CompileError(
            f"Configured d8 not found at {str(path)!r}. "
            "Set DX_D8 to an existing d8 executable path."
        )

    sdk_root = _sdk_root()
    if sdk_root is not None:
        build_tools_dir = sdk_root / "build-tools"
        if build_tools_dir.is_dir():
            candidates: list[tuple[Path, Path]] = []
            for entry in build_tools_dir.iterdir():
                d8_candidate = entry / "d8"
                if entry.is_dir() and d8_candidate.is_file():
                    candidates.append((entry, d8_candidate))
            if candidates:
                candidates.sort(key=lambda item: _version_key(item[0].name, ""), reverse=True)
                return candidates[0][1].resolve()

    raise CompileError(
        "Android d8 compiler not found. Set env DX_D8 to the full path of the d8 executable "
        "(e.g. $ANDROID_HOME/build-tools/35.0.0/d8), or install Android build-tools and set ANDROID_HOME."
    )


def _format_proc_output(proc: subprocess.CompletedProcess[str]) -> str:
    text = proc.stderr.strip() or proc.stdout.strip()
    return text or "no compiler output"


def _run_javac(
    javac_bin: str,
    jar_path: Path,
    classes_dir: Path,
    src_file: Path,
) -> subprocess.CompletedProcess[str]:
    """Compile Java source to Java 11 classes using android.jar.

    Prefers ``--release 11 -classpath <android.jar>`` (works cleanly on JDK 11-25+,
    where JDK 20+ forbids ``-bootclasspath`` with ``-target 11``) and falls back to
    ``-source 11 -target 11 -bootclasspath <android.jar>`` on older JDKs (e.g. JDK 8).
    """
    primary_cmd = [
        javac_bin,
        "--release",
        "11",
        "-classpath",
        str(jar_path),
        "-d",
        str(classes_dir),
        str(src_file),
    ]
    proc = subprocess.run(
        primary_cmd,
        capture_output=True,
        text=True,
        timeout=60,
        check=False,
    )
    if proc.returncode == 0:
        return proc

    combined_err = f"{proc.stderr}\n{proc.stdout}".lower()
    if "invalid flag: --release" in combined_err or "unrecognized" in combined_err:
        fallback_cmd = [
            javac_bin,
            "-source",
            "11",
            "-target",
            "11",
            "-bootclasspath",
            str(jar_path),
            "-d",
            str(classes_dir),
            str(src_file),
        ]
        return subprocess.run(
            fallback_cmd,
            capture_output=True,
            text=True,
            timeout=60,
            check=False,
        )
    return proc


def compile_source_to_dex(
    source: str,
    android_jar: str | Path | None = None,
    d8_path: str | Path | None = None,
    workdir: str | Path | None = None,
    class_name: str = "DxPayload",
) -> str:
    """Compile a Java snippet or DxPayload class to base64-encoded classes.dex."""
    if not isinstance(source, str) or not source.strip():
        raise CompileError("Java source cannot be empty.")

    jar_path = find_android_jar(android_jar)
    d8_bin = find_d8(d8_path)

    javac_bin = (os.environ.get("DX_JAVAC") or "javac").strip()
    if shutil.which(javac_bin) is None:
        raise CompileError(
            f"javac executable not found ({javac_bin!r}). "
            "Install JDK 11+ and ensure javac is on PATH (or set DX_JAVAC)."
        )

    if class_name == "DxPayload":
        java_code = wrap_source(source)
    else:
        if not has_dx_payload_class(source, class_name):
            raise CompileError(
                f"source does not define 'class {class_name}'; "
                "provide a full class definition matching class_name or use class_name='DxPayload'."
            )
        java_code = source

    parent_dir: str | None = None
    if workdir is not None:
        wd = Path(workdir).expanduser()
        wd.mkdir(parents=True, exist_ok=True)
        parent_dir = str(wd)

    with tempfile.TemporaryDirectory(prefix="dx_eval_", dir=parent_dir) as tmp_str:
        tmp = Path(tmp_str)
        src_file = tmp / f"{class_name}.java"
        classes_dir = tmp / "classes"
        dex_dir = tmp / "dex"
        classes_dir.mkdir()
        dex_dir.mkdir()

        src_file.write_text(java_code, encoding="utf-8")

        try:
            javac_proc = _run_javac(javac_bin, jar_path, classes_dir, src_file)
        except FileNotFoundError as exc:
            raise CompileError(
                f"javac executable not found ({javac_bin!r}). Install JDK 11+ or set DX_JAVAC."
            ) from exc
        except subprocess.TimeoutExpired as exc:
            raise CompileError("javac compilation timed out.") from exc
        except OSError as exc:
            raise CompileError(f"Failed to execute javac ({javac_bin!r}): {exc}") from exc

        if javac_proc.returncode != 0:
            raise CompileError(
                f"javac compilation failed (exit {javac_proc.returncode}):\n{_format_proc_output(javac_proc)}"
            )

        class_files = sorted(str(p) for p in classes_dir.rglob("*.class"))
        if not class_files:
            raise CompileError("javac succeeded but produced no .class files.")

        d8_cmd = [
            str(d8_bin),
            "--release",
            "--lib",
            str(jar_path),
            "--output",
            str(dex_dir),
            *class_files,
        ]
        try:
            d8_proc = subprocess.run(
                d8_cmd,
                capture_output=True,
                text=True,
                timeout=60,
                check=False,
            )
        except OSError as exc:
            raise CompileError(f"Failed to execute d8 ({d8_bin}): {exc}. Check DX_D8.") from exc
        except subprocess.TimeoutExpired as exc:
            raise CompileError("d8 DEX conversion timed out.") from exc

        if d8_proc.returncode != 0:
            raise CompileError(
                f"d8 DEX conversion failed (exit {d8_proc.returncode}):\n{_format_proc_output(d8_proc)}"
            )

        dex_file = dex_dir / "classes.dex"
        if not dex_file.is_file():
            raise CompileError(f"d8 completed but classes.dex was not produced in {dex_dir}.")

        return base64.b64encode(dex_file.read_bytes()).decode("ascii")
