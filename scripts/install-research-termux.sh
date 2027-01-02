#!/usr/bin/env bash
set -euo pipefail
umask 077
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CONFIG="$HOME/.config/tft-research"
VENV="$HOME/.local/share/tft-research-venv"
pkg install -y python python-pip openssl tmux
mkdir -p "$CONFIG"
chmod 0700 "$CONFIG"
if [[ ! -f "$CONFIG/tokens" ]]; then
  python -c 'import secrets; print(secrets.token_urlsafe(32))' > "$CONFIG/tokens"
fi
chmod 0600 "$CONFIG/tokens"
python -m venv "$VENV"
if ! "$VENV/bin/pip" install --disable-pip-version-check --only-binary=:all:     -r "$ROOT/research_lab/remote/requirements-test.txt"; then
  echo "A wheel is missing for this Android/Termux ABI (often pydantic-core)." >&2
  echo "Use the documented Ubuntu proot option, or explicitly install Rust/Clang and build wheels." >&2
  exit 2
fi
cd "$ROOT"
"$VENV/bin/python" -m unittest discover -s research_lab/tests -v
echo "Ready. Start scripts/start-research-termux.sh; token is at $CONFIG/tokens."
