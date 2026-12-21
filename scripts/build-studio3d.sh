#!/bin/bash
# Rebuilds app/src/main/assets/studio/three-bundle.js from tools/studio3d/entry.js.
# The bundle is checked in so the app and CI never need the network. Bump THREE_VERSION on purpose.
set -euo pipefail
cd "$(dirname "$0")/.."
THREE_VERSION=0.187.0
ESBUILD_VERSION=0.28.2
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp tools/studio3d/entry.js "$work/entry.js"
(cd "$work" && npm init -y >/dev/null && npm install --no-audit --no-fund "three@$THREE_VERSION" "esbuild@$ESBUILD_VERSION" >/dev/null)
"$work/node_modules/.bin/esbuild" "$work/entry.js" --bundle --minify --format=iife --target=chrome90 \
  --legal-comments=none --outfile=app/src/main/assets/studio/three-bundle.js
cp "$work/node_modules/three/LICENSE" app/src/main/assets/licenses/three.js-MIT.txt
ls -lh app/src/main/assets/studio/three-bundle.js
