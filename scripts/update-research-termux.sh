#!/usr/bin/env bash
# Explicit, fixed-branch update; no shell arguments from Telegram messages.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
BRANCH=research-lab/remote-server
[[ "$(git branch --show-current)" == "$BRANCH" ]] || { echo "Wrong branch"; exit 1; }
[[ -z "$(git status --porcelain)" ]] || { echo "Working tree has changes; refusing update"; exit 1; }
git fetch origin "$BRANCH"
next="$(git rev-parse FETCH_HEAD)"
git merge-base --is-ancestor HEAD "$next" || { echo "Update is not fast-forward"; exit 1; }
PYTHON="${TFT_RESEARCH_PYTHON:-$HOME/.local/share/tft-research-venv/bin/python}"
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
git archive "$next" research_lab | tar -x -C "$stage"
# Existing dependencies must pass before any source is advanced. Dependency upgrades
# require explicitly running the installer in a maintenance window.
(cd "$stage" && "$PYTHON" -m unittest discover -s research_lab/tests -v)
git merge --ff-only "$next"
echo "Tests passed. Stop/restart the research backend explicitly to load new code; model data is outside Git."
if [[ -n "${TFT_TELEGRAM_BOT_TOKEN_FILE:-}" && -n "${TFT_TELEGRAM_CHAT_ID:-}" ]]; then
  "$PYTHON" -m research_lab.remote.notify || echo "Update succeeded; Telegram notice failed."
fi
