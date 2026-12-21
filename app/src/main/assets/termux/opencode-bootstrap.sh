#!/data/data/com.termux/files/usr/bin/bash
# Max OS local gateway bootstrap. Fixed script, shipped with the app; no model or network
# content is ever appended to it. Provider keys stay in OpenCode's own configuration.
set -e
if ! command -v opencode >/dev/null 2>&1; then
  echo "OpenCode is not installed in Termux. Install it in Termux, then start the gateway again."
  exit 2
fi
if [ -z "${OPENCODE_SERVER_PASSWORD:-}" ]; then
  echo "Missing server password."
  exit 3
fi
pkill -f "opencode serve" >/dev/null 2>&1 || true
exec opencode serve --hostname 127.0.0.1 --port 4096
