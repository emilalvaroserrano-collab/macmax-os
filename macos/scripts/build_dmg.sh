#!/usr/bin/env bash
# Build a distributable Max.dmg from the SwiftPM bundle.
#
#   macos/scripts/build_dmg.sh [debug|release]
#
# The app is ad-hoc signed unless MAXOS_CODESIGN_IDENTITY is set. The disk
# image is not notarized; notarized distribution is deferred to M7.
set -euo pipefail
cd "$(dirname "$0")/.."

CONFIG="${1:-release}"
VERSION="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' Resources/Info.plist)"
ARCH="$(uname -m)"
OUT="$PWD/dist/Max-${VERSION}-${ARCH}.dmg"

scripts/build_app.sh "$CONFIG"

STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
cp -R .build/Max.app "$STAGE/Max.app"
ln -s /Applications "$STAGE/Applications"

mkdir -p "$(dirname "$OUT")"
rm -f "$OUT"
hdiutil create -volname "Max OS" -srcfolder "$STAGE" -ov -format UDZO "$OUT" >/dev/null
echo "Built $OUT"
