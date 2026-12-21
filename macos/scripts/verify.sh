#!/usr/bin/env bash
# Full local verification in the same order CI should run it.
set -euo pipefail
cd "$(dirname "$0")/.."

python3 scripts/generate_tool_manifest.py --check
swift build
swift run MaxOSTests
