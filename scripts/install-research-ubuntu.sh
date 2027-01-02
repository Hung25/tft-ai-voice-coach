#!/usr/bin/env bash
set -euo pipefail
umask 077
if [[ $EUID -ne 0 ]]; then
  echo "Run sudo bash scripts/install-research-ubuntu.sh from the repo." >&2; exit 1
fi
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BASE=/opt/tft-research
DATA=/var/lib/tft-research/data
CONFIG=/etc/tft-research
apt-get update
apt-get install -y python3 python3-venv openssl
if ! id tft-research >/dev/null 2>&1; then
  useradd --system --home-dir /var/lib/tft-research --shell /usr/sbin/nologin tft-research
fi
install -d -m 0755 "$BASE" "$BASE/releases"
install -d -m 0700 -o tft-research -g tft-research /var/lib/tft-research "$DATA" "$CONFIG"
# Never replace an existing server token automatically.
if [[ ! -f "$CONFIG/tokens" ]]; then
  python3 -c 'import secrets; print(secrets.token_urlsafe(32))' > "$CONFIG/tokens"
fi
chown tft-research:tft-research "$CONFIG/tokens"
chmod 0600 "$CONFIG/tokens"
release="$(mktemp -d "$BASE/releases/release-XXXXXXXX")"
chmod 0755 "$release"
# Only source is copied; no local runs, SQLite state, credentials, or artifacts.
python3 - "$ROOT" "$release" <<'PY'
import shutil, sys
from pathlib import Path
src, dst = map(Path,sys.argv[1:])
shutil.copytree(src/"research_lab", dst/"research_lab", ignore=shutil.ignore_patterns("runs","__pycache__","*.pyc"))
PY
python3 -m venv "$release/.venv"
"$release/.venv/bin/pip" install --disable-pip-version-check -r "$release/research_lab/remote/requirements-test.txt"
(
 cd "$release"
 "$release/.venv/bin/python" -m unittest discover -s research_lab/tests -v
)
# Keep staged release readable by unprivileged service; no credentials are here.
chmod -R a+rX "$release"
install -m 0644 "$ROOT/scripts/tft-research.service" /etc/systemd/system/tft-research.service
# Training worker preserves its checkpoint at shutdown; activate only after tests pass.
previous="$(readlink "$BASE/current" || true)"
if systemctl is-active --quiet tft-research.service; then
  systemctl stop tft-research.service
fi
ln -s "$release" "$BASE/.next-$(basename "$release")"
mv -Tf "$BASE/.next-$(basename "$release")" "$BASE/current"
systemctl daemon-reload
systemctl enable --now tft-research.service
if ! python3 - "$CONFIG/tokens" <<'PYHEALTH'
from pathlib import Path
import sys,time,urllib.request
token=Path(sys.argv[1]).read_text().splitlines()[0].strip()
request=urllib.request.Request("http://127.0.0.1:8766/v1/health",headers={"Authorization":"Bearer "+token})
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
for _ in range(30):
    try:
        with opener.open(request,timeout=2) as response:
            if response.status==200:
                raise SystemExit(0)
    except OSError:
        time.sleep(1)
raise SystemExit(1)
PYHEALTH
then
  echo "New service failed health check." >&2
  systemctl stop tft-research.service || true
  if [[ -n "$previous" && -d "$previous" ]]; then
    ln -s "$previous" "$BASE/.rollback-$(basename "$release")"
    mv -Tf "$BASE/.rollback-$(basename "$release")" "$BASE/current"
    systemctl start tft-research.service
    echo "Previous source restored. Inspect systemd journal." >&2
  fi
  exit 1
fi
systemctl status tft-research.service --no-pager
echo "Backend listens on 127.0.0.1:8766. Configure Tailscale Serve (NOT Funnel) separately."
echo "Token file: $CONFIG/tokens (view locally as root; never post in chat or Git)."
