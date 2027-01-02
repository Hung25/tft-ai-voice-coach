#!/usr/bin/env bash
set -euo pipefail
umask 077
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PYTHON="${TFT_RESEARCH_PYTHON:-$HOME/.local/share/tft-research-venv/bin/python}"
CONFIG="$HOME/.config/tft-research"
cd "$ROOT"
exec "$PYTHON" -m research_lab.remote --data-dir "${TFT_RESEARCH_DATA:-$HOME/.local/share/tft-research}"   --token-file "${TFT_RESEARCH_TOKENS:-$CONFIG/tokens}" "$@"
