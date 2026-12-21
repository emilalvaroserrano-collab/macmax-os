#!/usr/bin/env bash
# Build Max.app from the SwiftPM executable.
#
#   macos/scripts/build_app.sh [debug|release]
#
# Set MAXOS_CODESIGN_IDENTITY to a Developer ID to sign with the Apple Events
# entitlement; otherwise the app is ad-hoc signed and intended for local use.
set -euo pipefail
cd "$(dirname "$0")/.."

CONFIG="${1:-release}"
swift build -c "$CONFIG" --product MaxOS
BIN_DIR="$(swift build -c "$CONFIG" --show-bin-path)"
APP="$PWD/.build/Max.app"

rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN_DIR/MaxOS" "$APP/Contents/MacOS/MaxOS"
cp Resources/Info.plist "$APP/Contents/Info.plist"
cp Resources/AppIcon.icns "$APP/Contents/Resources/AppIcon.icns"

if [[ -n "${MAXOS_CODESIGN_IDENTITY:-}" ]]; then
  codesign --force --options runtime \
    --entitlements Resources/MaxOS.entitlements \
    --sign "$MAXOS_CODESIGN_IDENTITY" "$APP"
  echo "Signed with $MAXOS_CODESIGN_IDENTITY"
else
  codesign --force --sign - "$APP"
  echo "Ad-hoc signed (set MAXOS_CODESIGN_IDENTITY to sign for distribution)"
fi

echo "Built $APP"
echo "Launch with: open \"$APP\""
