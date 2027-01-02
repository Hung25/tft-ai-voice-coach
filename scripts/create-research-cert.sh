#!/usr/bin/env bash
# Generate a pinned self-signed certificate for direct A90 Tailnet HTTPS.
set -euo pipefail
umask 077
if [[ $# -ne 1 ]]; then echo "Usage: bash scripts/create-research-cert.sh TAILSCALE_IPV4" >&2; exit 1; fi
ip="$1"
python3 - "$ip" <<'PY'
from ipaddress import ip_address, ip_network
import sys
if ip_address(sys.argv[1]) not in ip_network("100.64.0.0/10"):
    raise SystemExit("Expected a numeric Tailscale IPv4")
PY
dir="$HOME/.config/tft-research"
mkdir -p "$dir"; chmod 0700 "$dir"
if [[ -e "$dir/server.pem" || -e "$dir/server.key" ]]; then
  echo "Certificate exists. Back it up and explicitly rotate; not overwriting." >&2; exit 1
fi
openssl req -x509 -newkey rsa:2048 -sha256 -days 365 -nodes   -keyout "$dir/server.key" -out "$dir/server.pem" -subj "/CN=tft-research-a90"   -addext "subjectAltName=IP:$ip,IP:127.0.0.1,DNS:localhost"   -addext "basicConstraints=critical,CA:TRUE"   -addext "keyUsage=critical,digitalSignature,keyEncipherment,keyCertSign"   -addext "extendedKeyUsage=serverAuth"
chmod 0600 "$dir/server.key" "$dir/server.pem"
openssl x509 -in "$dir/server.pem" -noout -fingerprint -sha256
echo "Enter only the SHA-256 fingerprint into the app, never the key."
