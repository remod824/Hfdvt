#!/bin/sh
set -eu
action=${1:-list}
file="$PWD/.mcp.json"
valid_name() { case "$1" in ''|*[!A-Za-z0-9_-]*) return 1 ;; esac; [ "${#1}" -le 64 ]; }
python_tool() {
  command -v python3 >/dev/null 2>&1 || { echo "Python 3 is required to manage MCP JSON safely." >&2; exit 127; }
}
case "$action" in
  list|validate)
    python_tool
    python3 - "$file" "$action" <<'PY'
import json, sys
from pathlib import Path
p, action = Path(sys.argv[1]), sys.argv[2]
if not p.exists():
    print("No project .mcp.json found.")
    raise SystemExit(0)
try:
    data = json.loads(p.read_text(encoding="utf-8"))
except Exception as e:
    raise SystemExit(f"Invalid .mcp.json: {e}")
if not isinstance(data, dict):
    raise SystemExit(".mcp.json must contain a JSON object")
servers = data.get("mcpServers", {})
if not isinstance(servers, dict):
    raise SystemExit("mcpServers must be a JSON object")
for name, entry in sorted(servers.items()):
    if not isinstance(name, str) or not isinstance(entry, dict):
        raise SystemExit(f"Invalid server entry: {name!r}")
    command = entry.get("command")
    args = entry.get("args", [])
    if not isinstance(command, str) or not command.strip():
        raise SystemExit(f"{name}: command must be a non-empty string")
    if not isinstance(args, list) or not all(isinstance(x, str) for x in args):
        raise SystemExit(f"{name}: args must be an array of strings")
    if action == "list":
        print(f"{name}: {command} ({len(args)} args)")
    else:
        print(f"OK {name}: command and args valid")
if action == "validate":
    print(f"Validated {len(servers)} MCP server entr(y/ies).")
elif not servers:
    print("No MCP servers configured.")
PY
    ;;
  add)
    name=${2:-}; command=${3:-}; args=${4:-[]}
    valid_name "$name" || { echo "Invalid MCP server name." >&2; exit 2; }
    [ -n "$command" ] || { echo "MCP executable command is required." >&2; exit 2; }
    case "$command" in *[[:cntrl:]]*) echo "Command must be a single line." >&2; exit 2 ;; esac
    python_tool
    python3 - "$file" "$name" "$command" "$args" <<'PY'
import json, os, sys, tempfile
from pathlib import Path
p, name, command, raw_args = Path(sys.argv[1]), sys.argv[2], sys.argv[3], sys.argv[4]
try:
    args = json.loads(raw_args)
except Exception as e:
    raise SystemExit(f"Arguments must be a JSON array: {e}")
if not isinstance(args, list) or not all(isinstance(x, str) for x in args):
    raise SystemExit("Arguments must be a JSON array of strings")
if len(args) > 64 or sum(map(len, args)) > 8192:
    raise SystemExit("MCP arguments exceed the configured size limit")
if any("\n" in x or "\r" in x for x in args):
    raise SystemExit("MCP arguments must not contain line breaks")
data = {}
if p.exists():
    try: data = json.loads(p.read_text(encoding="utf-8"))
    except Exception as e: raise SystemExit(f"Refusing to overwrite invalid .mcp.json: {e}")
if not isinstance(data, dict): raise SystemExit(".mcp.json must contain an object")
servers = data.setdefault("mcpServers", {})
if not isinstance(servers, dict): raise SystemExit("mcpServers must be an object")
if name in servers: raise SystemExit(f"MCP server '{name}' already exists; refusing to overwrite it")
servers[name] = {"command": command, "args": args}
p.parent.mkdir(parents=True, exist_ok=True)
fd, tmp = tempfile.mkstemp(prefix=".mcp.", dir=str(p.parent))
try:
    with os.fdopen(fd, "w", encoding="utf-8") as out:
        json.dump(data, out, ensure_ascii=False, indent=2)
        out.write("\n")
    os.chmod(tmp, 0o600)
    os.replace(tmp, p)
except Exception:
    try: os.unlink(tmp)
    except OSError: pass
    raise
print(f"Added MCP server '{name}' to {p}. It has not been started.")
PY
    ;;
  tools)
    name=${2:-}
    valid_name "$name" || { echo "Invalid MCP server name." >&2; exit 2; }
    python_tool
    python3 "$(dirname "$0")/mcp_stdio.py" tools "$file" "$name"
    ;;
  allow)
    name=${2:-}; tool=${3:-}
    valid_name "$name" && [ -n "$tool" ] || { echo "Server and tool names are required." >&2; exit 2; }
    python_tool
    python3 "$(dirname "$0")/mcp_stdio.py" allow "$file" "$name" "$tool"
    ;;
  deny)
    name=${2:-}; tool=${3:-}; confirm=${4:-}
    valid_name "$name" && [ -n "$tool" ] || { echo "Server and tool names are required." >&2; exit 2; }
    [ "$confirm" = "REMOVE MCP TOOL GRANT" ] || { echo "Grant removal confirmation did not match." >&2; exit 2; }
    python_tool
    python3 "$(dirname "$0")/mcp_stdio.py" deny "$file" "$name" "$tool"
    ;;
  call)
    name=${2:-}; tool=${3:-}; args=${4:-}; confirm=${5:-}
    valid_name "$name" || { echo "Invalid MCP server name." >&2; exit 2; }
    [ -n "$tool" ] && [ -n "$args" ] || { echo "Tool name and JSON arguments are required." >&2; exit 2; }
    [ "$confirm" = "CALL MCP TOOL" ] || { echo "Explicit per-tool confirmation did not match; no call made." >&2; exit 2; }
    python_tool
    python3 "$(dirname "$0")/mcp_stdio.py" call "$file" "$name" "$tool" "$args"
    ;;
  remove)
    name=${2:-}; confirm=${3:-}
    valid_name "$name" || { echo "Invalid MCP server name." >&2; exit 2; }
    [ "$confirm" = "REMOVE MCP SERVER" ] || { echo "Confirmation phrase did not match; no change made." >&2; exit 2; }
    python_tool
    python3 - "$file" "$name" <<'PY'
import json, os, sys, tempfile
from pathlib import Path
p, name = Path(sys.argv[1]), sys.argv[2]
if not p.exists(): raise SystemExit("No .mcp.json found")
data = json.loads(p.read_text(encoding="utf-8"))
servers = data.get("mcpServers") if isinstance(data, dict) else None
if not isinstance(servers, dict) or name not in servers: raise SystemExit(f"MCP server '{name}' not found")
del servers[name]
fd, tmp = tempfile.mkstemp(prefix=".mcp.", dir=str(p.parent))
try:
    with os.fdopen(fd, "w", encoding="utf-8") as out:
        json.dump(data, out, ensure_ascii=False, indent=2); out.write("\n")
    os.chmod(tmp, 0o600); os.replace(tmp, p)
except Exception:
    try: os.unlink(tmp)
    except OSError: pass
    raise
print(f"Removed MCP server '{name}'.")
PY
    ;;
  *) echo "Usage: mcp.sh list|validate|add NAME COMMAND JSON_ARGS|tools NAME|allow NAME TOOL|deny NAME TOOL CONFIRM|call NAME TOOL JSON_ARGS CONFIRM|remove NAME 'REMOVE MCP SERVER'" >&2; exit 2 ;;
esac
