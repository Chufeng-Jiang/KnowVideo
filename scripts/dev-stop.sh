#!/usr/bin/env bash
# Stop this checkout's development servers; --all also stops Docker services.
set -euo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
all=false
dry_run=false
for arg in "$@"; do
  case "$arg" in
    --all) all=true ;;
    --dry-run) dry_run=true ;;
    -h|--help)
      echo "Usage: bash scripts/dev-stop.sh [--all] [--dry-run]"
      echo "Default: stop frontend/backend/local Whisper. --all: also stop Docker (keep data)."
      exit 0 ;;
    *) echo "Unknown option: $arg" >&2; exit 2 ;;
  esac
done
for tool in python3 flock; do
  command -v "$tool" >/dev/null || { echo "Missing command: $tool" >&2; exit 1; }
done
mkdir -p .dev
exec 9>".dev/start.lock"
flock -n 9 || { echo "Another start/stop operation is running." >&2; exit 1; }
trap 'flock -u 9' EXIT

python3 - "$ROOT_DIR" "$dry_run" <<'PY'
import os
from pathlib import Path
import signal
import sys
import time

root = Path(sys.argv[1]).resolve()
dry_run = sys.argv[2] == "true"

def inspect(pid):
    try:
        proc = Path("/proc") / str(pid)
        cwd = (proc / "cwd").resolve(strict=True)
        args = (proc / "cmdline").read_bytes().decode(errors="replace").split("\0")
        # The comm field can contain spaces and parentheses.
        stat = (proc / "stat").read_text().rsplit(")", 1)[1].split()
        if stat[0] == "Z":
            return None
        return cwd, args, stat[19]
    except (OSError, ValueError):
        return None

def classify(info):
    cwd, args, _ = info
    if cwd != root and root not in cwd.parents:
        return None
    executable = Path(args[0]).name
    command = " ".join(args)
    if executable.startswith("python") and any(a.endswith("scripts/whisper/server.py") for a in args[1:]):
        return "whisper"
    if executable == "java" and (
        "com.example.server.ServerApplication" in args
        or ("-jar" in args and any("server-0.0.1-SNAPSHOT.jar" in a for a in args))
        or (cwd == root / "server" and "spring-boot:run" in command
            and "org.codehaus.plexus.classworlds.launcher.Launcher" in args)
    ):
        return "backend"
    if cwd == root / "client" and (
        (executable in ("node", "nodejs") and any(
            a.endswith("/vite") or a.endswith("/vite.js") for a in args[1:]))
        or command.startswith("npm run dev")
        or (executable in ("sh", "bash") and len(args) > 2
            and args[1] == "-c" and args[2].split()[:1] == ["vite"])
    ):
        return "frontend"
    return None

targets = {}
for entry in Path("/proc").iterdir():
    if not entry.name.isdigit():
        continue
    pid = int(entry.name)
    info = inspect(pid)
    kind = classify(info) if info else None
    if kind:
        targets[pid] = (info[2], kind)
        print(f'{"Would stop" if dry_run else "Stopping"} {kind}: PID {pid}', flush=True)

if not targets:
    print("No matching frontend/backend processes are running.")

def same_process(pid, identity):
    info = inspect(pid)
    return info is not None and info[2] == identity[0] and classify(info) == identity[1]

if not dry_run:
    for pid, identity in targets.items():
        if same_process(pid, identity):
            try:
                os.kill(pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
    deadline = time.monotonic() + 40
    while any(same_process(pid, identity) for pid, identity in targets.items()):
        if time.monotonic() >= deadline:
            remaining = [str(pid) for pid, identity in targets.items()
                         if same_process(pid, identity)]
            sys.exit("Still stopping: " + ", ".join(remaining)
                     + ". Inspect logs and retry; no force kill was used.")
        time.sleep(0.5)
    # Remove only stale metadata, never trust it as authority to kill a process.
    for name in ("backend", "frontend", "whisper"):
        path = root / ".dev" / (name + ".pid")
        if path.exists():
            try:
                pid = int(path.read_text().strip())
                if inspect(pid) is None:
                    path.unlink()
            except ValueError:
                pass
    print("Frontend/backend/Whisper stopped.")
PY

if "$all"; then
  if "$dry_run"; then
    echo "Would run: docker compose --profile vector stop"
  else
    command -v docker >/dev/null || { echo "Missing command: docker" >&2; exit 1; }
    docker compose --profile vector stop 9>&-
    echo "Docker services stopped; data retained."
  fi
fi
