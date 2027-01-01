#!/usr/bin/env bash
set -euo pipefail

# Minimal fake adb stub for DynamicXposed MCP server tests.
# Supports:
#   fake_adb.sh devices [-l]
#   fake_adb.sh forward --list
#   fake_adb.sh [-s SERIAL] forward tcp:HOST tcp:DEVICE
#   fake_adb.sh [-s SERIAL] forward --remove tcp:HOST

if [ -n "${FAKE_ADB_LOG:-}" ]; then
    printf '%s\n' "$*" >> "$FAKE_ADB_LOG"
fi

serial="${FAKE_ADB_SERIAL:-FAKE123456}"
state_file="${FAKE_ADB_STATE:-}"

if [ -n "${FAKE_ADB_FAIL:-}" ]; then
    echo "${FAKE_ADB_FAIL}" >&2
    exit 1
fi

args=()
while [ $# -gt 0 ]; do
    case "$1" in
        -s)
            serial="$2"
            shift 2
            ;;
        *)
            args+=("$1")
            shift
            ;;
    esac
done

if [ ${#args[@]} -eq 0 ]; then
    echo "Android Debug Bridge version 1.0.41 (fake)"
    exit 0
fi

case "${args[0]}" in
    devices)
        echo "List of devices attached"
        printf '%s\tdevice product:fake_model model:FakeDevice device:fake\n' "$serial"
        exit 0
        ;;
    forward)
        if [ ${#args[@]} -lt 2 ]; then
            echo "adb forward: missing arguments" >&2
            exit 1
        fi
        if [ "${args[1]}" = "--list" ]; then
            if [ -n "$state_file" ] && [ -f "$state_file" ]; then
                cat "$state_file"
            fi
            exit 0
        elif [ "${args[1]}" = "--remove" ]; then
            local_spec="${args[2]:-}"
            if [ -n "$state_file" ] && [ -f "$state_file" ]; then
                grep -v " ${local_spec} " "$state_file" > "${state_file}.tmp" || true
                mv "${state_file}.tmp" "$state_file"
            fi
            exit 0
        else
            local_spec="${args[1]}"
            remote_spec="${args[2]:-}"
            if [ -z "$remote_spec" ]; then
                echo "adb forward: missing remote spec" >&2
                exit 1
            fi
            if [ -n "$state_file" ]; then
                printf '%s %s %s\n' "$serial" "$local_spec" "$remote_spec" >> "$state_file"
            fi
            exit 0
        fi
        ;;
    *)
        echo "fake_adb: unsupported command: ${args[*]}" >&2
        exit 1
        ;;
esac
