#!/bin/bash
# Builds signed release APKs into dist/. The key file and the keychain password stay on this Mac.
set -euo pipefail
cd "$(dirname "$0")/.."
export MAXOS_KEYSTORE="${MAXOS_KEYSTORE:-$HOME/MaxOS-signing/maxos-release.jks}"
[ -f "$MAXOS_KEYSTORE" ] || { echo "Signing key not found: $MAXOS_KEYSTORE" >&2; exit 1; }
MAXOS_KEYSTORE_PASSWORD="${MAXOS_KEYSTORE_PASSWORD:-$(security find-generic-password -s maxos-release-keystore -w)}"
export MAXOS_KEYSTORE_PASSWORD
version=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
out=app/build/outputs/apk/release/app-release.apk
mkdir -p dist
./gradlew :app:assembleRelease -Pabi=arm64-v8a --no-daemon -q
cp "$out" "dist/MaxOS-$version-arm64.apk"
./gradlew :app:assembleRelease --no-daemon -q
cp "$out" "dist/MaxOS-$version.apk"
ls -lh dist/MaxOS-"$version"*.apk
