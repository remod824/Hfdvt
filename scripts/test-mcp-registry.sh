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
cat > fake_mcp_server.py <<'PY'
import json, sys, subprocess
for line in sys.stdin:
    msg=json.loads(line)
    method=msg.get("method")
    if method=="initialize":
        # A helper must not outlive the one-shot MCP client session.
        subprocess.Popen([sys.executable, "-c",
            "import time,pathlib; time.sleep(2); pathlib.Path('mcp-child-marker').write_text('orphan')"])
        result={"protocolVersion":"2025-03-26","capabilities":{"tools":{}},"serverInfo":{"name":"fake-test","version":"1"}}
    elif method=="tools/list":
        result={"tools":[{"name":"echo","description":"Returns supplied text","inputSchema":{"type":"object","properties":{"text":{"type":"string","minLength":3,"maxLength":40}},"required":["text"],"additionalProperties":False}}]}
    elif method=="tools/call":
        result={"content":[{"type":"text","text":msg["params"]["arguments"].get("text","")}]}
    elif method=="notifications/initialized":
        continue
    else:
        result={}
    if "id" in msg:
        print(json.dumps({"jsonrpc":"2.0","id":msg["id"],"result":result}),flush=True)
PY
sh "$MCP" add fake python3 '["fake_mcp_server.py"]' >/dev/null
sh "$MCP" tools fake > "$TMP/tools"
grep -q '"name": "echo"' "$TMP/tools"
sleep 3
if [ -e mcp-child-marker ]; then
  echo "MCP child process survived session shutdown" >&2
  exit 1
fi
if sh "$MCP" call fake echo '{"text":"blocked"}' "CALL MCP TOOL" >/dev/null 2>&1; then
  echo "MCP tool call bypassed the explicit tool grant" >&2
  exit 1
fi
sh "$MCP" allow fake echo | grep -q 'Granted MCP tool'
if sh "$MCP" call fake echo '{"text":"nope"}' WRONG >/dev/null 2>&1; then
  echo "MCP tool call accepted missing per-call confirmation" >&2
  exit 1
fi
if sh "$MCP" call fake echo '{}' "CALL MCP TOOL" > "$TMP/schema-missing" 2>&1; then
  echo "MCP tool call accepted missing required input" >&2
  exit 1
fi
grep -q 'required property is missing' "$TMP/schema-missing"
if sh "$MCP" call fake echo '{"text":4}' "CALL MCP TOOL" > "$TMP/schema-type" 2>&1; then
  echo "MCP tool call accepted wrong input type" >&2
  exit 1
fi
grep -q 'expected string' "$TMP/schema-type"
if sh "$MCP" call fake echo '{"text":"x"}' "CALL MCP TOOL" > "$TMP/schema-min" 2>&1; then
  echo "MCP tool call accepted input below minLength" >&2
  exit 1
fi
grep -q 'shorter than minLength' "$TMP/schema-min"
if sh "$MCP" call fake echo '{"text":"valid","extra":true}' "CALL MCP TOOL" > "$TMP/schema-extra" 2>&1; then
  echo "MCP tool call accepted unexpected input property" >&2
  exit 1
fi
grep -q 'unexpected property' "$TMP/schema-extra"
sh "$MCP" call fake echo '{"text":"approved-output"}' "CALL MCP TOOL" > "$TMP/call"
grep -q 'approved-output' "$TMP/call"
sh "$MCP" deny fake echo "REMOVE MCP TOOL GRANT" | grep -q 'Revoked MCP tool grant'
if sh "$MCP" call fake echo '{"text":"revoked"}' "CALL MCP TOOL" >/dev/null 2>&1; then
  echo "MCP tool call succeeded after grant revocation" >&2
  exit 1
fi
sh "$MCP" remove fake "REMOVE MCP SERVER" >/dev/null
echo "MCP registry and approved stdio runtime smoke tests passed."
