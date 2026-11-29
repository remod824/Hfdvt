#!/usr/bin/env python3
"""Explicit one-shot MCP stdio client; configured servers are never launched automatically."""
import json, os, selectors, signal, subprocess, sys, time, tempfile
from pathlib import Path

MAX_LINE = 1024 * 1024
MAX_TOOLS = 100
MAX_SCHEMA_BYTES = 32 * 1024
MAX_ARGUMENT_BYTES = 64 * 1024
TIMEOUT = 15
PROTOCOL = "2025-03-26"

def fail(message, code=2):
    print(message, file=sys.stderr)
    raise SystemExit(code)

def load_server(config_path, name):
    try:
        entry = json.loads(Path(config_path).read_text(encoding="utf-8"))["mcpServers"][name]
    except Exception as exc:
        fail(f"Cannot load MCP server {name!r}: {exc}")
    if not isinstance(entry, dict) or entry.get("type", "stdio") != "stdio":
        fail("Selected entry is not a stdio MCP server")
    command, args = entry.get("command"), entry.get("args", [])
    if not isinstance(command, str) or not command.strip():
        fail("MCP command must be a non-empty string")
    if not isinstance(args, list) or len(args) > 64 or not all(isinstance(x, str) for x in args):
        fail("MCP args must be an array of at most 64 strings")
    if sum(map(len, args)) > 8192:
        fail("MCP args exceed the size limit")
    allowed = entry.get("allowedTools", [])
    if not isinstance(allowed, list) or len(allowed) > MAX_TOOLS or not all(isinstance(x, str) for x in allowed):
        fail("MCP allowedTools must be an array of tool names")
    return [command, *args]

class StdioSession:
    def __init__(self, argv, cwd):
        env = {k: v for k, v in os.environ.items()
               if k in {"PATH", "HOME", "TMPDIR", "LANG", "LC_ALL", "TERM"}}
        self.process = subprocess.Popen(argv, cwd=str(cwd), env=env, stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, shell=False, bufsize=0,
            start_new_session=True)
        self.selector = selectors.DefaultSelector()
        self.selector.register(self.process.stdout, selectors.EVENT_READ)
        os.set_blocking(self.process.stdout.fileno(), False)
        self.buffer = bytearray()
        self.next_id = 1

    def send(self, message):
        if self.process.poll() is not None:
            fail("MCP server exited before replying")
        raw = (json.dumps(message, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8")
        if len(raw) > MAX_LINE:
            fail("MCP request exceeds the size limit")
        try:
            self.process.stdin.write(raw)
            self.process.stdin.flush()
        except (BrokenPipeError, OSError):
            fail("Could not write to MCP server stdin")

    def read_message(self):
        deadline = time.monotonic() + TIMEOUT
        while time.monotonic() < deadline:
            newline = self.buffer.find(b"\n")
            if newline >= 0:
                raw = bytes(self.buffer[:newline]).strip()
                del self.buffer[:newline + 1]
                if not raw:
                    continue
                try:
                    value = json.loads(raw.decode("utf-8"))
                except Exception:
                    fail("MCP server returned invalid JSON-RPC")
                if not isinstance(value, dict):
                    fail("MCP server returned a non-object JSON-RPC message")
                return value
            if len(self.buffer) > MAX_LINE:
                fail("MCP server response line exceeds the size limit")
            if not self.selector.select(max(0, deadline - time.monotonic())):
                break
            try:
                chunk = os.read(self.process.stdout.fileno(), 65536)
            except BlockingIOError:
                continue
            if not chunk:
                fail("MCP server closed stdout before replying")
            self.buffer.extend(chunk)
        fail("Timed out waiting for MCP server response", 6)

    def request(self, method, params=None):
        request_id = self.next_id
        self.next_id += 1
        message = {"jsonrpc": "2.0", "id": request_id, "method": method}
        if params is not None:
            message["params"] = params
        self.send(message)
        while True:
            response = self.read_message()
            if response.get("id") != request_id:
                continue
            if "error" in response:
                fail(f"MCP {method} failed: {json.dumps(response['error'], ensure_ascii=False)[:1000]}")
            if "result" not in response:
                fail(f"MCP {method} returned no result")
            return response["result"]

    def notify(self, method):
        self.send({"jsonrpc": "2.0", "method": method})

    def initialize(self):
        result = self.request("initialize", {
            "protocolVersion": PROTOCOL, "capabilities": {},
            "clientInfo": {"name": "NexaDev Studio", "version": "0.1.0"}})
        if not isinstance(result, dict) or not isinstance(result.get("protocolVersion"), str):
            fail("MCP server returned an invalid initialize result")
        self.notify("notifications/initialized")
        return result

    def close(self):
        self.selector.close()
        try:
            self.process.stdin.close()
        except OSError:
            pass
        self._terminate_group()

    def _terminate_group(self):
        # Always clean the group: the MCP parent may exit while helpers survive.
        try:
            os.killpg(self.process.pid, signal.SIGTERM)
        except ProcessLookupError:
            pass
        try:
            self.process.wait(timeout=1)
        except subprocess.TimeoutExpired:
            pass
        # Kill remaining descendants even when the direct MCP process already exited.
        try:
            os.killpg(self.process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        if self.process.poll() is None:
            self.process.wait()

def with_server(config, name, action):
    session = StdioSession(load_server(config, name), Path.cwd())
    try:
        info = session.initialize()
        return action(session, info)
    finally:
        session.close()

def tools_action(session, info):
    result = session.request("tools/list", {})
    tools = result.get("tools") if isinstance(result, dict) else None
    if not isinstance(tools, list) or len(tools) > MAX_TOOLS:
        fail("MCP server returned an invalid or oversized tools list")
    safe, seen = [], set()
    for item in tools:
        if not isinstance(item, dict):
            continue
        name = item.get("name")
        schema = item.get("inputSchema", {})
        if not isinstance(name, str) or not name or len(name) > 128 or name in seen:
            fail("MCP server returned an invalid or duplicate tool name")
        if not isinstance(schema, dict) or schema.get("type") != "object":
            fail(f"MCP tool {name!r} must declare an object input schema")
        try:
            schema_size = len(json.dumps(schema, ensure_ascii=False).encode("utf-8"))
        except (TypeError, ValueError):
            fail(f"MCP tool {name!r} has an invalid input schema")
        if schema_size > MAX_SCHEMA_BYTES:
            fail(f"MCP tool {name!r} input schema exceeds the size limit")
        description = item.get("description", "")
        if not isinstance(description, str):
            description = ""
        seen.add(name)
        safe.append({"name": name, "description": description[:1000],
                     "inputSchema": schema})
    print(json.dumps({"server": info.get("serverInfo", {}), "tools": safe},
                     ensure_ascii=False, indent=2))

def validate_schema(value, schema, path="$", depth=0):
    """Validate the bounded JSON Schema subset used by MCP tool input objects."""
    if depth > 16:
        return [f"{path}: schema nesting exceeds 16 levels"]
    if not isinstance(schema, dict):
        return [f"{path}: invalid schema object"]
    supported = {"type", "properties", "required", "additionalProperties", "enum",
                 "minLength", "maxLength", "minItems", "maxItems", "minimum",
                 "maximum", "description", "title", "default", "$schema", "$id"}
    unknown = set(schema) - supported
    if unknown:
        return [f"{path}: unsupported schema keyword(s): {', '.join(sorted(unknown))}"]
    errors = []
    expected = schema.get("type")
    types = expected if isinstance(expected, list) else [expected]
    if expected is not None:
        if not types or any(t not in {"object", "array", "string", "integer", "number", "boolean", "null"} for t in types):
            return [f"{path}: unsupported schema type"]
        def matches(t):
            if t == "object": return isinstance(value, dict)
            if t == "array": return isinstance(value, list)
            if t == "string": return isinstance(value, str)
            if t == "integer": return isinstance(value, int) and not isinstance(value, bool)
            if t == "number": return isinstance(value, (int, float)) and not isinstance(value, bool)
            if t == "boolean": return isinstance(value, bool)
            return value is None
        if not any(matches(t) for t in types):
            return [f"{path}: expected {' or '.join(types)}"]
    if "enum" in schema:
        choices = schema["enum"]
        if not isinstance(choices, list) or len(choices) > 100:
            return [f"{path}: invalid enum definition"]
        if value not in choices:
            errors.append(f"{path}: value is not one of the allowed choices")
    if isinstance(value, dict):
        properties = schema.get("properties", {})
        required = schema.get("required", [])
        additional = schema.get("additionalProperties", True)
        if not isinstance(properties, dict) or len(properties) > 100:
            return [f"{path}: invalid properties definition"]
        if not isinstance(required, list) or len(required) > 100 or not all(isinstance(k, str) for k in required):
            return [f"{path}: invalid required definition"]
        if not isinstance(additional, bool):
            return [f"{path}: additionalProperties must be boolean"]
        for key in required:
            if key not in value:
                errors.append(f"{path}.{key}: required property is missing")
        for key, child in value.items():
            if key in properties:
                errors.extend(validate_schema(child, properties[key], f"{path}.{key}", depth + 1))
            elif not additional:
                errors.append(f"{path}.{key}: unexpected property")
    if isinstance(value, str):
        if "minLength" in schema and (not isinstance(schema["minLength"], int) or len(value) < schema["minLength"]):
            errors.append(f"{path}: string is shorter than minLength")
        if "maxLength" in schema and (not isinstance(schema["maxLength"], int) or len(value) > schema["maxLength"]):
            errors.append(f"{path}: string exceeds maxLength")
    if isinstance(value, list):
        if "minItems" in schema and (not isinstance(schema["minItems"], int) or len(value) < schema["minItems"]):
            errors.append(f"{path}: array has fewer than minItems")
        if "maxItems" in schema and (not isinstance(schema["maxItems"], int) or len(value) > schema["maxItems"]):
            errors.append(f"{path}: array exceeds maxItems")
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        if "minimum" in schema and (not isinstance(schema["minimum"], (int, float)) or value < schema["minimum"]):
            errors.append(f"{path}: number is below minimum")
        if "maximum" in schema and (not isinstance(schema["maximum"], (int, float)) or value > schema["maximum"]):
            errors.append(f"{path}: number exceeds maximum")
    return errors

def call_action(session, info, tool_name, raw_arguments):
    if not tool_name or len(tool_name) > 128:
        fail("Invalid MCP tool name")
    if len(raw_arguments.encode("utf-8")) > MAX_ARGUMENT_BYTES:
        fail("MCP tool arguments exceed the 64 KiB limit")
    try:
        arguments = json.loads(raw_arguments)
    except Exception as exc:
        fail(f"Tool arguments must be JSON: {exc}")
    if not isinstance(arguments, dict):
        fail("Tool arguments must be a JSON object")
    listed = session.request("tools/list", {})
    tools = listed.get("tools", []) if isinstance(listed, dict) else []
    if not isinstance(tools, list) or len(tools) > MAX_TOOLS:
        fail("MCP server returned an invalid or oversized tools list")
    selected = next((item for item in tools if isinstance(item, dict) and item.get("name") == tool_name), None)
    if selected is None:
        fail("Selected tool is not exposed by this server")
    schema = selected.get("inputSchema")
    if not isinstance(schema, dict) or schema.get("type") != "object":
        fail("Selected MCP tool has no valid object input schema")
    schema_errors = validate_schema(arguments, schema)
    if schema_errors:
        fail("MCP tool arguments failed input schema validation: " + "; ".join(schema_errors[:8]))
    result = session.request("tools/call", {"name": tool_name, "arguments": arguments})
    output = json.dumps(result, ensure_ascii=False, indent=2)
    if len(output.encode("utf-8")) > MAX_LINE:
        fail("MCP tool response exceeds the size limit")
    print(output)

def update_tool_grants(config_path, name, tool_name, allow):
    path = Path(config_path)
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        entry = data["mcpServers"][name]
    except Exception as exc:
        fail(f"Cannot update MCP tool grants: {exc}")
    if not isinstance(entry, dict) or entry.get("type", "stdio") != "stdio":
        fail("Selected entry is not a stdio MCP server")
    current = entry.get("allowedTools", [])
    if not isinstance(current, list) or not all(isinstance(x, str) for x in current):
        fail("MCP allowedTools configuration is invalid")
    grants = set(current)
    if allow:
        grants.add(tool_name)
    else:
        grants.discard(tool_name)
    entry["allowedTools"] = sorted(grants)
    fd, temp_name = tempfile.mkstemp(prefix=".mcp-grants-", dir=str(path.parent))
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            json.dump(data, stream, ensure_ascii=False, indent=2)
            stream.write("\n")
        os.chmod(temp_name, 0o600)
        os.replace(temp_name, path)
    except Exception:
        try: os.unlink(temp_name)
        except OSError: pass
        raise

def verify_tool_exists(session, tool_name):
    result = session.request("tools/list", {})
    tools = result.get("tools", []) if isinstance(result, dict) else []
    if not any(isinstance(item, dict) and item.get("name") == tool_name for item in tools):
        fail("Selected tool is not exposed by this server")

def main():
    if len(sys.argv) < 4:
        fail("Usage: mcp_stdio.py tools CONFIG SERVER | call CONFIG SERVER TOOL JSON_ARGS")
    action, config, name = sys.argv[1:4]
    if action == "tools":
        with_server(config, name, tools_action)
    elif action == "allow" and len(sys.argv) == 5:
        tool = sys.argv[4]
        with_server(config, name, lambda s, i: verify_tool_exists(s, tool))
        update_tool_grants(config, name, tool, True)
        print(f"Granted MCP tool '{tool}' for explicit per-call approval.")
    elif action == "deny" and len(sys.argv) == 5:
        tool = sys.argv[4]
        update_tool_grants(config, name, tool, False)
        print(f"Revoked MCP tool grant '{tool}'.")
    elif action == "call" and len(sys.argv) == 6:
        tool = sys.argv[4]
        try:
            entry = json.loads(Path(config).read_text(encoding="utf-8"))["mcpServers"][name]
            allowed = entry.get("allowedTools", [])
        except Exception as exc:
            fail(f"Cannot read MCP tool grants: {exc}")
        if tool not in allowed:
            fail("Tool is not allowlisted. Grant it explicitly before calling.")
        with_server(config, name, lambda s, i: call_action(s, i, tool, sys.argv[5]))
    else:
        fail("Invalid MCP runtime arguments")

if __name__ == "__main__":
    main()
