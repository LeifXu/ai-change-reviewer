#!/bin/sh
# Forward one Codex notify JSON argument to the IDE's loopback turn entry.
# This script does not edit ~/.codex/config.toml.
set -eu

if [ "${1:-}" = "" ]; then
  echo "usage: notify-codex.sh '<json>'" >&2
  exit 2
fi

payload=$1
script_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)

wsl=0
if [ -n "${WSL_DISTRO_NAME:-}" ]; then
  wsl=1
elif [ -r /proc/version ] && grep -qi microsoft /proc/version; then
  wsl=1
fi

if [ "$wsl" -eq 1 ]; then
  if ! command -v powershell.exe >/dev/null 2>&1; then
    echo "WSL detected, but powershell.exe is not on PATH." >&2
    echo "Run scripts/notify-codex.ps1 from Windows, or enable WSL interop." >&2
    exit 1
  fi
  if ! command -v wslpath >/dev/null 2>&1; then
    echo "WSL detected, but wslpath is missing." >&2
    exit 1
  fi
  ps1=$(wslpath -w "$script_dir/notify-codex.ps1")
  exec powershell.exe -NoProfile -ExecutionPolicy Bypass -File "$ps1" "$payload"
fi

if [ -n "${AI_CHANGE_REVIEWER_ENDPOINT:-}" ]; then
  endpoint=$AI_CHANGE_REVIEWER_ENDPOINT
else
  endpoint=$(
    find "$HOME/.cache/JetBrains" "$HOME/Library/Caches/JetBrains" \
      -path '*/ai-change-reviewer/endpoint.json' -type f 2>/dev/null |
      head -n 1 ||
      true
  )
fi

if [ -z "${endpoint:-}" ] || [ ! -f "$endpoint" ]; then
  echo "endpoint.json was not found. Set AI_CHANGE_REVIEWER_ENDPOINT to the file the IDE wrote under its system directory." >&2
  exit 1
fi

if ! command -v python3 >/dev/null 2>&1; then
  echo "python3 is required by notify-codex.sh on Linux and macOS." >&2
  exit 1
fi
if ! command -v curl >/dev/null 2>&1; then
  echo "curl is required by notify-codex.sh." >&2
  exit 1
fi

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

PAYLOAD=$payload ENDPOINT=$endpoint TMP=$tmp python3 - << 'PY'
import json
import os
import pathlib

endpoint = json.loads(pathlib.Path(os.environ["ENDPOINT"]).read_text(encoding="utf-8"))
raw = os.environ["PAYLOAD"]
try:
    data = json.loads(raw)
except json.JSONDecodeError:
    raise SystemExit("notify payload is not json")
if not isinstance(data, dict):
    raise SystemExit("notify payload must be a json object")
cwd = data.get("cwd")
if not isinstance(cwd, str) or not cwd.strip():
    data["cwd"] = os.getcwd()
if not str(data.get("source") or "").strip():
    data["source"] = "codex"
pathlib.Path(os.environ["TMP"], "body.json").write_text(json.dumps(data), encoding="utf-8")
meta = f"{endpoint['port']}\n{endpoint['token']}\n{endpoint['path']}\n"
pathlib.Path(os.environ["TMP"], "meta").write_text(meta, encoding="utf-8")
PY

port=$(sed -n '1p' "$tmp/meta")
token=$(sed -n '2p' "$tmp/meta")
url_path=$(sed -n '3p' "$tmp/meta")

curl --silent --show-error --fail-with-body \
  --max-time 15 \
  -X POST "http://127.0.0.1:${port}${url_path}" \
  -H "X-AI-Change-Reviewer-Token: ${token}" \
  -H "Content-Type: application/json" \
  --data-binary @"$tmp/body.json"
printf '\n'
