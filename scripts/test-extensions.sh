#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
API="$ROOT/extensions/nexadev.api-workbench/bin/request.sh"
HISTORY="$ROOT/extensions/nexadev.api-workbench/bin/history.sh"
COLLECTIONS="$ROOT/extensions/nexadev.api-workbench/bin/collections.sh"
PREVIEW="$ROOT/extensions/nexadev.preview-manager/bin/server.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
sh -n "$API"
sh -n "$HISTORY"
sh -n "$COLLECTIONS"
python3 -m py_compile "$ROOT/extensions/nexadev.api-workbench/bin/api_collections.py"
sh -n "$PREVIEW"
python3 - "$ROOT/extensions/nexadev.api-workbench/package.json" <<'PYMANIFEST'
import json, sys
p=json.load(open(sys.argv[1], encoding="utf-8"))
steps=p["easyide"]["actions"]["nexadev.api-workbench.send"]["steps"]
assert [steps[i]["id"] for i in range(5)] == ["method", "url", "headers", "query", "body"]
assert "command" not in steps[4]
run=steps[5]
assert run["type"] == "sandboxExec"
assert run["command"][-1] == "${input:query}"
assert run["command"][-2] == "${input:body}"
PYMANIFEST
mkdir -p "$TMP/fakebin" "$TMP/home"
cat > "$TMP/fakebin/curl" <<'SH'
#!/bin/sh
[ "${FAKE_CURL_FAIL:-0}" = 1 ] && exit 7
headers=
body=
printf '%s\n' "$@" > "$FAKE_ARGS"
while [ "$#" -gt 0 ]; do
  case "$1" in
    --dump-header) headers=$2; shift 2 ;;
    --config) grep '^header = ' "$2" >> "$FAKE_CAPTURE"; grep '^url-query = ' "$2" >> "$FAKE_QUERY"; shift 2 ;;
    --output) body=$2; shift 2 ;;
    *) shift ;;
  esac
done
printf 'HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nSet-Cookie: secret=hidden\r\nAuthorization: Bearer response-secret\r\nX-API-Token: response-token\r\n\r\n' > "$headers"
printf '{"ok":true}' > "$body"
printf 'HTTP_STATUS=200\nTOTAL_TIME_SECONDS=0.012\n'
SH
chmod +x "$TMP/fakebin/curl"
REAL_PATH="$PATH"
export HOME="$TMP/home"
export FAKE_ARGS="$TMP/fake-args"
export FAKE_CAPTURE="$TMP/captured-headers"
export FAKE_QUERY="$TMP/captured-query"
: > "$FAKE_CAPTURE"
: > "$FAKE_QUERY"
PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET 'https://example.com?token=do-not-store' $'Accept: application/json\nX-Test: yes' "" $'page=2\nfilter=hello world' > "$TMP/response"
grep -q 'HTTP_STATUS=200' "$TMP/response"
if grep -q -- '--location' "$FAKE_ARGS"; then echo "HTTP client follows redirects" >&2; exit 1; fi
grep -q 'Content-Type: application/json' "$TMP/response"
grep -Fq 'Set-Cookie: [REDACTED]' "$TMP/response"
grep -Fq 'Authorization: [REDACTED]' "$TMP/response"
grep -Fq 'X-API-Token: [REDACTED]' "$TMP/response"
grep -q '"ok": true' "$TMP/response"
[ "$(wc -l < "$FAKE_CAPTURE")" -eq 2 ]
[ "$(wc -l < "$FAKE_QUERY")" -eq 2 ]
grep -q 'https://example.com' "$HOME/.nexadev/api-history.tsv"
[ "$(stat -c '%a' "$HOME/.nexadev")" = 700 ] || { echo "NexaDev state directory is not private" >&2; exit 1; }
[ "$(stat -c '%a' "$HOME/.nexadev/api-history.tsv")" = 600 ] || { echo "API history file is not private" >&2; exit 1; }
if grep -q 'do-not-store\|hello world\|filter=' "$HOME/.nexadev/api-history.tsv"; then echo "query values leaked into history" >&2; exit 1; fi
sh "$HISTORY" show > "$TMP/history"
grep -q 'Recent requests' "$TMP/history"
if sh "$HISTORY" clear WRONG >/dev/null 2>&1; then echo "history clear accepted wrong confirmation" >&2; exit 1; fi
sh "$HISTORY" clear "CLEAR API HISTORY" >/dev/null
[ ! -s "$HOME/.nexadev/api-history.tsv" ]
if PATH="$TMP/fakebin:$REAL_PATH" sh "$API" TRACE https://example.com "" "" >/dev/null 2>&1; then echo "unsupported HTTP method was accepted" >&2; exit 1; fi
if sh "$API" GET https://user:password@example.com "" "" >/dev/null 2>&1; then echo "credentials embedded in URL were accepted" >&2; exit 1; fi
if PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET file:///etc/passwd "" "" >/dev/null 2>&1; then echo "non-HTTP URL was accepted" >&2; exit 1; fi
query_with_cr="$(printf 'page=1\rX-Injected: yes')"
if PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET https://example.com "" "" "$query_with_cr" >/dev/null 2>&1; then echo "control characters in query parameters were accepted" >&2; exit 1; fi
if FAKE_CURL_FAIL=1 PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET https://example.com "" "" >/dev/null 2>&1; then
  echo "curl network failure was reported as success" >&2
  exit 1
else
  code=$?
  [ "$code" = 7 ] || { echo "curl exit code was not propagated: $code" >&2; exit 1; }
fi
if sh "$PREVIEW" start 80 'echo unsafe' >/dev/null 2>&1; then echo "invalid preview port was accepted" >&2; exit 1; fi
discover_output=$(NEXADEV_PREVIEW_PORTS="18766 18767" sh "$PREVIEW" discover)
case "$discover_output" in *"port=18766 state=available"*) ;; *) echo "preview port discovery did not report an available port" >&2; exit 1 ;; esac
export PATH="$REAL_PATH"
if sh "$PREVIEW" start 18764 'sleep 30' >/dev/null 2>&1; then echo "non-listening process was marked ready" >&2; exit 1; fi
sh "$PREVIEW" start 18765 'python3 -m http.server 18765 --bind 127.0.0.1' > "$TMP/server-start"
grep -q 'verified port 18765' "$TMP/server-start"
[ -s "$HOME/.nexadev/servers/18765.start" ]
sh "$PREVIEW" status | grep -q 'state=running'
curl --fail --silent http://127.0.0.1:18765/ >/dev/null
if sh "$PREVIEW" start 18765 'python3 -m http.server 18765 --bind 127.0.0.1' >/dev/null 2>&1; then echo "port collision was not detected" >&2; exit 1; fi
sh "$PREVIEW" stop 18765 >/dev/null
NEXADEV_PREVIEW_PORTS="18766 18767" sh "$PREVIEW" start-auto 'python3 -m http.server "$NEXADEV_PREVIEW_PORT" --bind 127.0.0.1' > "$TMP/server-auto"
auto_port=$(sed -n 's/.*verified port \([0-9][0-9]*\).*/\1/p' "$TMP/server-auto")
case "$auto_port" in 18766|18767) ;; *) echo "auto-start did not select a candidate port" >&2; exit 1 ;; esac
sh "$PREVIEW" stop "$auto_port" >/dev/null
[ ! -e "$HOME/.nexadev/servers/18765.start" ]
i=0
while curl --fail --silent http://127.0.0.1:18765/ >/dev/null 2>&1 && [ "$i" -lt 8 ]; do sleep 1; i=$((i + 1)); done
if curl --fail --silent http://127.0.0.1:18765/ >/dev/null 2>&1; then echo "preview server still responds after stop" >&2; exit 1; fi

# Saved API request collections store only URL/method/assertions; secrets and payloads are runtime inputs.
sh "$COLLECTIONS" save health GET https://example.com/health 200 ok > "$TMP/collection-save"
sh "$COLLECTIONS" list | grep -q 'health: GET https://example.com/health'
PATH="$TMP/fakebin:$REAL_PATH" sh "$COLLECTIONS" run health "X-API-Token: runtime-secret" "token=runtime-secret" '{"password":"runtime-secret"}' > "$TMP/collection-run"
grep -q "API request assertions passed" "$TMP/collection-run"
sh "$COLLECTIONS" save body-only GET https://example.com/health 200 response-secret >/dev/null
if PATH="$TMP/fakebin:$REAL_PATH" sh "$COLLECTIONS" run body-only "" "" "" > "$TMP/header-only-assertion" 2>&1; then
  echo "API body assertion incorrectly matched a response header" >&2
  exit 1
fi
grep -q "response body text was not found" "$TMP/header-only-assertion"
if grep -R "runtime-secret" "$HOME/.nexadev/api-collections" "$HOME/.nexadev/api-history.tsv"; then
  echo "runtime API secrets were persisted" >&2
  exit 1
fi
if sh "$COLLECTIONS" save auth GET 'https://example.com/?token=plaintext' 200 '' >/dev/null 2>&1; then
  echo "collection persisted URL query values" >&2
  exit 1
fi
sh "$COLLECTIONS" export "$TMP/collection.json" >/dev/null
mkdir -p "$TMP/other-home"
HOME="$TMP/other-home" sh "$COLLECTIONS" import "$TMP/collection.json" >/dev/null
HOME="$TMP/other-home" sh "$COLLECTIONS" list | grep -q '^health:'
if HOME="$TMP/other-home" sh "$COLLECTIONS" import "$TMP/collection.json" >/dev/null 2>&1; then
  echo "duplicate collection import was accepted" >&2
  exit 1
fi

# Saved request execution must keep runtime secrets out of child argv and clean private inputs.
python3 - "$ROOT/extensions/nexadev.api-workbench/bin/api_collections.py" "$TMP/private-input-home" <<'PYPRIVATE'
import contextlib, importlib.util, io, os, pathlib, sys
spec = importlib.util.spec_from_file_location("api_collections_private", sys.argv[1])
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
module.ROOT = pathlib.Path(sys.argv[2]) / ".nexadev" / "api-collections"
module.write_all({"private-test":{"name":"private-test","method":"POST","url":"https://example.com","expectedStatus":200,"expectedContains":"ok"}}, ["private-test"])
captured = {}
class Result:
    returncode = 0
    stdout = "HTTP_STATUS=200\\n=== BODY (first 200 KB; JSON formatted when possible) ===\\n{\\"ok\\":true}\\n"
    stderr = ""
def fake_run(argv, **kwargs):
    captured["argv"] = argv
    request_dir = pathlib.Path(argv[-1])
    captured["dir"] = request_dir
    captured["files"] = {name:(request_dir/name).read_text() for name in ("headers","query","body")}
    captured["modes"] = {name:oct((request_dir/name).stat().st_mode & 0o777) for name in ("headers","query","body")}
    return Result()
module.subprocess.run = fake_run
secrets = ["X-Api-Key: hidden-token", "user=private-value", '{"password":"hidden-body"}']
with contextlib.redirect_stdout(io.StringIO()):
    module.main(["run","private-test",*secrets])
assert all(secret not in " ".join(captured["argv"]) for secret in secrets)
assert captured["files"] == dict(zip(("headers","query","body"),secrets))
assert set(captured["modes"].values()) == {"0o600"}
assert not captured["dir"].exists(), "private request inputs were not cleaned up"
PYPRIVATE

# Inject a second-file commit failure and verify the collection import rolls back completely.
python3 - "$ROOT/extensions/nexadev.api-workbench/bin/api_collections.py" "$TMP/transaction-home" <<'PYTRANSACTION'
import importlib.util, pathlib, sys
spec = importlib.util.spec_from_file_location("api_collections", sys.argv[1])
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
module.ROOT = pathlib.Path(sys.argv[2]) / ".nexadev" / "api-collections"
items = {
    "first": {"name":"first","method":"GET","url":"https://example.com/1","expectedStatus":200,"expectedContains":""},
    "second": {"name":"second","method":"GET","url":"https://example.com/2","expectedStatus":200,"expectedContains":""},
}
original = module.os.link
calls = 0
def fail_second(source, target):
    global calls
    calls += 1
    if calls == 2:
        raise OSError("injected commit failure")
    return original(source, target)
module.os.link = fail_second
try:
    module.write_all(items, list(items))
except OSError:
    pass
else:
    raise SystemExit("injected collection commit failure was not raised")
if list(module.ROOT.glob("*.json")):
    raise SystemExit("partial API collection import was not rolled back")
PYTRANSACTION
if sh "$COLLECTIONS" delete health WRONG >/dev/null 2>&1; then
  echo "collection delete accepted missing confirmation" >&2
  exit 1
fi
mkdir -p "$TMP/linked-home/outside"
ln -s "$TMP/linked-home/outside" "$TMP/linked-home/.nexadev"
if HOME="$TMP/linked-home" sh "$COLLECTIONS" save escaped GET https://example.com 200 ok >/dev/null 2>&1; then
  echo "API collections followed a symlinked state directory" >&2
  exit 1
fi
if HOME="$TMP/linked-home" PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET https://example.com "" "" >/dev/null 2>&1; then
  echo "API request client followed a symlinked state directory" >&2
  exit 1
fi
if HOME="$TMP/linked-home" sh "$HISTORY" clear "CLEAR API HISTORY" >/dev/null 2>&1; then
  echo "API history followed a symlinked state directory" >&2
  exit 1
fi
if HOME="$TMP/linked-home" sh "$PREVIEW" status >/dev/null 2>&1; then
  echo "Preview manager followed a symlinked state directory" >&2
  exit 1
fi
test ! -e "$TMP/linked-home/outside/api-collections"
test ! -e "$TMP/linked-home/outside/api-history.tsv"
mkdir -p "$TMP/linked-history-home/.nexadev" "$TMP/linked-history-home/outside"
printf 'untouched' > "$TMP/linked-history-home/outside/history"
ln -s "$TMP/linked-history-home/outside/history" "$TMP/linked-history-home/.nexadev/api-history.tsv"
if HOME="$TMP/linked-history-home" PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET https://example.com "" "" >/dev/null 2>&1; then
  echo "API request client followed a symlinked history file" >&2
  exit 1
fi
[ "$(cat "$TMP/linked-history-home/outside/history")" = untouched ] || { echo "API history symlink target was modified" >&2; exit 1; }
test ! -e "$TMP/linked-home/outside/servers"
sh "$PREVIEW" start 18768 'python3 -m http.server 18768 --bind 127.0.0.1' > "$TMP/server-18768"
sh "$PREVIEW" start 18769 'python3 -m http.server 18769 --bind 127.0.0.1' > "$TMP/server-18769"
if sh "$PREVIEW" stop-all WRONG >/dev/null 2>&1; then
  echo "stop-all accepted missing confirmation" >&2
  exit 1
fi
curl --fail --silent http://127.0.0.1:18768/ >/dev/null
curl --fail --silent http://127.0.0.1:18769/ >/dev/null
sh "$PREVIEW" stop-all "STOP ALL PREVIEWS" | grep -q 'Stopped 2 verified'
i=0
while { curl --fail --silent http://127.0.0.1:18768/ >/dev/null 2>&1 || curl --fail --silent http://127.0.0.1:18769/ >/dev/null 2>&1; } && [ "$i" -lt 8 ]; do sleep 1; i=$((i + 1)); done
if curl --fail --silent http://127.0.0.1:18768/ >/dev/null 2>&1 || curl --fail --silent http://127.0.0.1:18769/ >/dev/null 2>&1; then
  echo "stop-all left a managed preview server responding" >&2
  exit 1
fi
bash "$ROOT/scripts/test-git-recovery.sh"
echo "API request/history/collections/query, preview-manager and Git recovery smoke tests passed."
