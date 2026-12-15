#!/usr/bin/env bash
# Run from WSL: bash scripts/dev-start.sh
set -euo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
LOG_DIR="$ROOT_DIR/.dev/logs"
mkdir -p "$LOG_DIR"
fail() { echo "ERROR: $*" >&2; exit 1; }

for tool in curl ss flock python3 setsid; do
  command -v "$tool" >/dev/null || fail "Missing command: $tool"
done
exec 9>"$ROOT_DIR/.dev/start.lock"
flock -n 9 || fail "Another startup is already running."
trap 'flock -u 9' EXIT

# Prefer the locally installed JDK 21 over an old terminal JAVA_HOME.
if [[ -x /usr/lib/jvm/java-21-openjdk-amd64/bin/javac ]]; then
  export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
elif command -v javac >/dev/null; then
  export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
else
  fail "Install JDK 21 first."
fi
export PATH="$JAVA_HOME/bin:$PATH"
# This workstation also has a Node installation outside the login-shell PATH.
if ! command -v node >/dev/null && [[ -x "$HOME/.hermes/node/bin/node" ]]; then
  export PATH="$HOME/.hermes/node/bin:$PATH"
fi
command -v npm >/dev/null || fail "Install Node.js 22.12+ and npm."

echo "[1/4] Checking environment and starting infrastructure..."
bash scripts/dev-up.sh 9>&-
set -a
source .env
set +a
PORT="${SERVER_PORT:-9090}"
[[ "$PORT" =~ ^[0-9]+$ ]] && (( PORT > 0 && PORT < 65536 )) || fail "Invalid SERVER_PORT."
BACKEND="http://127.0.0.1:$PORT"
FRONTEND="http://127.0.0.1:5173"

healthy() {
  curl --noproxy '*' -fsS --max-time 3 "$1/health" 2>/dev/null |
    python3 -c 'import json,sys; d=json.load(sys.stdin); sys.exit(0 if d.get("code")==0 and d.get("data")=="UP" else 1)' 2>/dev/null
}
listening() { [[ -n "$(ss -H -ltn "sport = :$1")" ]]; }
# Only reuse listeners whose working directory belongs to this checkout.
owned_listener() {
  local pid cwd
  local -a pids
  mapfile -t pids < <(ss -H -ltnp "sport = :$1" | grep -oE 'pid=[0-9]+' | cut -d= -f2 | sort -u)
  (( ${#pids[@]} > 0 )) || return 1
  for pid in "${pids[@]}"; do
    cwd="$(readlink "/proc/$pid/cwd")" || return 1
    [[ "$cwd" == "$ROOT_DIR" || "$cwd" == "$ROOT_DIR/"* ]] || return 1
  done
}
wait_backend() {
  local deadline=$((SECONDS + 180))
  until healthy "$BACKEND"; do
    if (( SECONDS >= deadline )) || ! kill -0 "$1" 2>/dev/null; then
      fail "Backend did not become healthy. See $LOG_DIR/backend.log"
    fi
    sleep 2
  done
}


# Local Whisper uses the same HTTP contract as the remote transcription provider.
if [[ "${ASR_BASE_URL:-}" == "http://127.0.0.1:8178/v1" ]]; then
  export WHISPER_MODEL="${WHISPER_MODEL:-${ASR_MODEL:-small}}"
  [[ "${ASR_MODEL:-small}" == "$WHISPER_MODEL" ]] || fail "ASR_MODEL must match WHISPER_MODEL."
  [[ -x .dev/whisper-venv/bin/python ]] || fail "Run bash scripts/setup-whisper.sh first."
  whisper_healthy() {
    curl --noproxy '*' -fsS --max-time 3 http://127.0.0.1:8178/health 2>/dev/null |
      .dev/whisper-venv/bin/python -c 'import json,os,sys; d=json.load(sys.stdin); sys.exit(0 if d.get("status")=="UP" and d.get("service")=="knowvideo-whisper" and d.get("model")==os.environ["WHISPER_MODEL"] else 1)' 2>/dev/null
  }
  if listening 8178; then
    owned_listener 8178 && whisper_healthy || fail "Port 8178 has an unknown or mismatched Whisper service."
    echo "Reusing local Whisper."
  else
    echo "Starting local Whisper; first start downloads the model..."
    nohup setsid .dev/whisper-venv/bin/python scripts/whisper/server.py >"$LOG_DIR/whisper.log" 2>&1 < /dev/null 9>&- &
    whisper_pid=$!
    echo "$whisper_pid" > .dev/whisper.pid
    whisper_deadline=$((SECONDS + 900))
    until whisper_healthy; do
      kill -0 "$whisper_pid" 2>/dev/null && (( SECONDS < whisper_deadline )) ||
        fail "Whisper startup failed. See $LOG_DIR/whisper.log"
      sleep 2
    done
  fi
fi

echo "[2/4] Starting backend..."
if listening "$PORT"; then
  owned_listener "$PORT" || fail "Port $PORT belongs to another or unidentified process; no process was stopped."
  healthy "$BACKEND" || fail "Existing backend on $PORT is unhealthy; inspect its logs."
  echo "Reusing healthy backend on $PORT."
else
  (
    cd server
    # Detach from the terminal and close the startup lock in child processes.
    nohup setsid bash ./mvnw spring-boot:run >"$LOG_DIR/backend.log" 2>&1 < /dev/null 9>&- &
    echo "$!" > "$ROOT_DIR/.dev/backend.pid"
  )
  wait_backend "$(cat .dev/backend.pid)"
fi

echo "[3/4] Starting frontend..."
if listening 5173; then
  owned_listener 5173 || fail "Port 5173 belongs to another or unidentified process; no process was stopped."
  echo "Reusing frontend on 5173."
else
  (
    cd client
    fingerprint="$(sha256sum package.json package-lock.json)"
    if [[ ! -d node_modules || ! -f ../.dev/npm.fingerprint ]] ||
       [[ "$(cat ../.dev/npm.fingerprint)" != "$fingerprint" ]]; then
      npm ci
      printf '%s\n' "$fingerprint" > ../.dev/npm.fingerprint
    fi
    export VITE_DEV_PROXY_TARGET="$BACKEND"
    nohup setsid npm run dev -- --host 127.0.0.1 --port 5173 --strictPort >"$LOG_DIR/frontend.log" 2>&1 < /dev/null 9>&- &
    echo "$!" > "$ROOT_DIR/.dev/frontend.pid"
  )
fi

echo "[4/4] Checking frontend and API proxy..."
deadline=$((SECONDS + 60))
until curl --noproxy '*' -fsS --max-time 3 "$FRONTEND/" >/dev/null 2>&1 && healthy "$FRONTEND"; do
  (( SECONDS < deadline )) || fail "Frontend or API proxy failed. See $LOG_DIR/frontend.log"
  sleep 2
done
echo
echo "KnowVideo is ready: $FRONTEND"
echo "Backend: $BACKEND (UP)"
echo "Logs: $LOG_DIR"
echo "Services run in the background. Running this script again reuses healthy instances."
