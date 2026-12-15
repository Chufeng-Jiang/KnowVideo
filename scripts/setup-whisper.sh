#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .dev
python3 -m venv .dev/whisper-venv
.dev/whisper-venv/bin/pip install -r scripts/whisper/requirements.txt
echo "Whisper installed. Configure ASR_BASE_URL and run scripts/dev-start.sh."
