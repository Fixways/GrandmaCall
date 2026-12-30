#!/usr/bin/env bash
# Creates the release key used for every version of both apps, plus signing.properties.
# Run once, from the project folder. Needs Java's keytool. Back up both files afterwards.
set -euo pipefail
cd "$(dirname "$0")/.."
if [ -e grandmacall-release.jks ] || [ -e signing.properties ]; then
  echo "A key already exists. Refusing to replace it: apps signed with a new key cannot update the old ones." >&2
  exit 1
fi
umask 077
password=$(openssl rand -hex 20)
keytool -genkeypair -keystore grandmacall-release.jks -storetype PKCS12 -alias grandmacall \
  -keyalg RSA -keysize 3072 -validity 18250 -dname "CN=GrandmaCall" -storepass "$password" -keypass "$password"
cat > signing.properties <<PROPS
storeFile=grandmacall-release.jks
storePassword=$password
keyAlias=grandmacall
keyPassword=$password
PROPS
echo "Created grandmacall-release.jks and signing.properties. Copy both to a safe place."
