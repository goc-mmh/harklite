#!/usr/bin/env bash
# HarkLite launcher: starts the local Whisper engine, waits for it, then starts the web app.
# Usage: ./start.sh          (development)
#        ./start.sh prod     (production build + start)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODE="${1:-dev}"
ENGINE_PORT="${HARKLITE_ENGINE_PORT:-8178}"
WEB_PORT="${HARKLITE_WEB_PORT:-3000}"
PY_BIN="${PYTHON:-python3}"

if [ -f "$ROOT/.env.local" ]; then
  set -a
  # shellcheck disable=SC1091
  . "$ROOT/.env.local"
  set +a
fi

command -v ffmpeg >/dev/null 2>&1 || echo "⚠  ffmpeg not found on PATH — install it so audio can be decoded."
command -v pnpm >/dev/null 2>&1 || { echo "✗ pnpm is required: npm i -g pnpm"; exit 1; }

# 1. Python engine environment
if [ ! -x "$ROOT/engine/.venv/bin/python" ]; then
  echo "→ Creating Python virtual environment in engine/.venv …"
  "$PY_BIN" -m venv "$ROOT/engine/.venv"
  "$ROOT/engine/.venv/bin/python" -m pip install --quiet --upgrade pip
  "$ROOT/engine/.venv/bin/python" -m pip install --quiet -r "$ROOT/engine/requirements.txt"
fi

echo "→ Starting transcription engine on http://127.0.0.1:${ENGINE_PORT} …"
(cd "$ROOT/engine" && "$ROOT/engine/.venv/bin/python" -m uvicorn app:app --host 127.0.0.1 --port "$ENGINE_PORT") &
ENGINE_PID=$!
trap 'echo "→ Stopping engine (pid $ENGINE_PID)"; kill "$ENGINE_PID" 2>/dev/null || true' EXIT INT TERM

for i in $(seq 1 60); do
  if curl -fsS "http://127.0.0.1:${ENGINE_PORT}/health" >/dev/null 2>&1; then
    echo "✓ Engine is ready"
    break
  fi
  if [ "$i" = "60" ]; then
    echo "✗ Engine did not become ready in time"; exit 1
  fi
  sleep 0.5
done

# 2. Web app
cd "$ROOT"
[ -d node_modules ] || { echo "→ Installing web dependencies…"; pnpm install; }

if [ "$MODE" = "prod" ]; then
  [ -d .next ] || pnpm build
  echo "→ Starting HarkLite (production) on http://localhost:${WEB_PORT}"
  HARKLITE_ENGINE_URL="http://127.0.0.1:${ENGINE_PORT}" pnpm exec next start -p "$WEB_PORT"
else
  echo "→ Starting HarkLite (dev) on http://localhost:${WEB_PORT}"
  HARKLITE_ENGINE_URL="http://127.0.0.1:${ENGINE_PORT}" pnpm exec next dev -p "$WEB_PORT"
fi
