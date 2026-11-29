#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MCP="$ROOT/extensions/nexadev.mcp-registry/bin/mcp.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
sh -n "$MCP"
python3 -m py_compile "$ROOT/extensions/nexadev.mcp-registry/bin/mcp_stdio.py"
mkdir -p "$TMP/project"
cd "$TMP/project"
printf '{"otherSetting":true}\n' > .mcp.json
sh "$MCP" add filesystem npx '["-y","@modelcontextprotocol/server-filesystem","."]' > "$TMP/add"
python3 - <<'PY'
import json
d=json.load(open(".mcp.json"))
assert d["otherSetting"] is True
assert d["mcpServers"]["filesystem"]["command"] == "npx"
assert d["mcpServers"]["filesystem"]["args"] == ["-y","@modelcontextprotocol/server-filesystem","."]
PY
mode=$(stat -c '%a' .mcp.json)
[ "$mode" = 600 ] || { echo "MCP config permissions are not 0600: $mode" >&2; exit 1; }
sh "$MCP" validate > "$TMP/validate"
grep -q 'Validated 1 MCP' "$TMP/validate"
sh "$MCP" list > "$TMP/list"
grep -q 'filesystem: npx' "$TMP/list"
if sh "$MCP" add filesystem npx '[]' >/dev/null 2>&1; then
  echo "duplicate MCP server was accepted" >&2
  exit 1
fi
if sh "$MCP" add bad/name npx '[]' >/dev/null 2>&1; then
  echo "invalid MCP server name was accepted" >&2
  exit 1
fi
if sh "$MCP" add invalid npx '{"not":"an array"}' >/dev/null 2>&1; then
  echo "non-array MCP args were accepted" >&2
  exit 1
fi
if sh "$MCP" remove filesystem WRONG >/dev/null 2>&1; then
  echo "MCP removal accepted wrong confirmation" >&2
  exit 1
fi
sh "$MCP" remove filesystem "REMOVE MCP SERVER" >/dev/null
python3 - <<'PY'
import json
d=json.load(open(".mcp.json"))
assert d["otherSetting"] is True
assert d["mcpServers"] == {}
PY
echo "MCP registry smoke tests passed."
