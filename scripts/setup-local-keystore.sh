#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KEYSTORE_DIR="$ROOT_DIR/keystore"
KEYSTORE_FILE="$KEYSTORE_DIR/tft-coach-release.jks"
PROPS_FILE="$ROOT_DIR/keystore.properties"
ALIAS="tftcoach_release"

if [[ -f "$KEYSTORE_FILE" || -f "$PROPS_FILE" ]]; then
  echo "Local release keystore already exists:"
  [[ -f "$KEYSTORE_FILE" ]] && echo "  - $KEYSTORE_FILE"
  [[ -f "$PROPS_FILE" ]] && echo "  - $PROPS_FILE"
  echo "Refusing to overwrite so your existing signing identity stays intact."
  exit 0
fi

mkdir -p "$KEYSTORE_DIR"
chmod 700 "$KEYSTORE_DIR"

PASS="$(openssl rand -base64 32 | tr -dc 'A-Za-z0-9' | head -c 28)"

keytool -genkeypair \
  -storetype PKCS12 \
  -keystore "$KEYSTORE_FILE" \
  -alias "$ALIAS" \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -storepass "$PASS" \
  -keypass "$PASS" \
  -dname "CN=TFT AI Voice Coach, OU=Mobile, O=Hung25, L=Ho Chi Minh, ST=HCM, C=VN"

chmod 600 "$KEYSTORE_FILE"

cat > "$PROPS_FILE" <<EOF
storeFile=keystore/tft-coach-release.jks
storePassword=$PASS
keyAlias=$ALIAS
keyPassword=$PASS
EOF
chmod 600 "$PROPS_FILE"

echo ""
echo "Created local Release Keystore successfully (gitignored):"
echo "  Keystore : $KEYSTORE_FILE"
echo "  Config   : $PROPS_FILE"
echo "  Keep a private backup of these 2 files — NEVER commit them to Git!"
