#!/usr/bin/env bash
set -euxo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
API="$ROOT/extensions/nexadev.api-workbench/bin/request.sh"
HISTORY="$ROOT/extensions/nexadev.api-workbench/bin/history.sh"
PREVIEW="$ROOT/extensions/nexadev.preview-manager/bin/server.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
sh -n "$API"
sh -n "$HISTORY"
sh -n "$PREVIEW"
python3 - "$ROOT/extensions/nexadev.api-workbench/package.json" <<'PYMANIFEST'
import json, sys
p=json.load(open(sys.argv[1], encoding="utf-8"))
steps=p["easyide"]["actions"]["nexadev.api.send"]["steps"]
assert steps[0]["id"] == "method"
assert steps[1]["id"] == "url"
assert steps[2]["id"] == "headers"
assert steps[3]["id"] == "query"
assert steps[4]["id"] == "body"
assert "command" not in steps[4], "input box must not execute a shell command"
run=steps[5]
assert run["type"] == "sandboxExec"
assert run["command"][-1] == "${input:query}", "query parameters must reach request.sh"
assert run["command"][-2] == "${input:body}", "request body must reach request.sh"
PYMANIFEST
mkdir -p "$TMP/fakebin" "$TMP/home"
cat > "$TMP/fakebin/curl" <<'SH'
#!/bin/sh
[ "${FAKE_CURL_FAIL:-0}" = 1 ] && exit 7
headers=
body=
args_file=${FAKE_ARGS:-/dev/null}
printf '%s\\n' "$@" > "$args_file"
while [ "$#" -gt 0 ]; do
  case "$1" in
    --dump-header) headers=$2; shift 2 ;;
    --config) grep '^header = ' "$2" >> "$FAKE_CAPTURE"; grep '^url-query = ' "$2" >> "$FAKE_QUERY"; shift 2 ;;
    --header) printf '%s\n' "$2" >> "$FAKE_CAPTURE"; shift 2 ;;
    --url-query) printf '%s\n' "$2" >> "$FAKE_QUERY"; shift 2 ;;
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
FAKE_ARGS="$TMP/fake-args" FAKE_CAPTURE="$TMP/captured-headers" FAKE_QUERY="$TMP/captured-query" PATH="$TMP/fakebin:$PATH" sh "$API" GET 'https://example.com?token=do-not-store' $'Accept: application/json\nX-Test: yes' "" $'page=2\nfilter=hello world' > "$TMP/response"
grep -q 'HTTP_STATUS=200' "$TMP/response"
if grep -q -- '--location' "$TMP/fake-args"; then echo "HTTP client follows redirects and may forward custom credentials" >&2; exit 1; fi
grep -q 'Content-Type: application/json' "$TMP/response"
grep -q 'Set-Cookie: \[REDACTED\]' "$TMP/response"
grep -Fq 'Authorization: [REDACTED]' "$TMP/response"
grep -Fq 'X-API-Token: [REDACTED]' "$TMP/response"
grep -q '"ok": true' "$TMP/response"
[ "$(wc -l < "$TMP/captured-headers")" -eq 2 ] || { echo "multiple request headers were not passed" >&2; exit 1; }
[ "$(wc -l < "$TMP/captured-query")" -eq 2 ] || { echo "query parameters were not passed" >&2; exit 1; }
grep -q 'https://example.com' "$HOME/.nexadev/api-history.tsv"
if grep -q 'do-not-store\|hello world\|filter=' "$HOME/.nexadev/api-history.tsv"; then echo "query secrets leaked into history" >&2; exit 1; fi
sh "$HISTORY" show > "$TMP/history"
grep -q 'Recent requests' "$TMP/history"
if sh "$HISTORY" clear WRONG >/dev/null 2>&1; then echo "history clear accepted wrong confirmation" >&2; exit 1; fi
sh "$HISTORY" clear "CLEAR API HISTORY" >/dev/null
[ ! -s "$HOME/.nexadev/api-history.tsv" ] || { echo "history clear failed" >&2; exit 1; }
if PATH="$TMP/fakebin:$REAL_PATH" sh "$API" TRACE https://example.com "" "" >/dev/null 2>&1; then
  echo "unsupported HTTP method was accepted" >&2
  exit 1
fi
if sh "$API" GET https://user:password@example.com "" "" >/dev/null 2>&1; then
  echo "credentials embedded in URL were accepted" >&2
  exit 1
fi
if PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET file:///etc/passwd "" "" >/dev/null 2>&1; then
  echo "non-HTTP URL was accepted" >&2
  exit 1
fi
if PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET https://example.com "" "" if FAKE_CURL_FAIL=1 PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET https://example.com "" "" >/dev/null 2>&1; then
  echo "curl network failure was reported as success" >&2
  exit 1
else
  code=$?
  [ "$code" = 7 ] || { echo "curl exit code was not propagated: $code" >&2; exit 1; }
fi
if sh "$PREVIEW" start 80 'echo unsafe' >/dev/null 2>&1; then
  echo "privileged/invalid preview port was accepted" >&2
  exit 1
fi
PATH="$REAL_PATH"
export PATH
if sh "$PREVIEW" start 18764 'sleep 30' >/dev/null 2>&1; then
  echo "non-listening preview process was incorrectly marked ready" >&2
  exit 1
fi
sh "$PREVIEW" start 18765 'python3 -m http.server 18765 --bind 127.0.0.1' > "$TMP/server-start"
grep -q 'verified port 18765' "$TMP/server-start"
[ -s "$HOME/.nexadev/servers/18765.start" ] || { echo "preview process identity fingerprint missing" >&2; exit 1; }
sh "$PREVIEW" status | grep -q 'state=running'
curl --fail --silent http://127.0.0.1:18765/ >/dev/null
if sh "$PREVIEW" start 18765 'python3 -m http.server 18765 --bind 127.0.0.1' >/dev/null 2>&1; then
  echo "port collision was not detected" >&2
  exit 1
fi
sh "$PREVIEW" stop 18765 >/dev/null
[ ! -e "$HOME/.nexadev/servers/18765.start" ] || { echo "preview identity fingerprint was not cleaned" >&2; exit 1; }
i=0
while curl --fail --silent http://127.0.0.1:18765/ >/dev/null 2>&1 && [ "$i" -lt 8 ]; do
  sleep 1
  i=$((i + 1))
done
if curl --fail --silent http://127.0.0.1:18765/ >/dev/null 2>&1; then
  echo "preview server still responds after stop" >&2
  exit 1
fi
echo "API request/history/query and preview-manager smoke tests passed."
page=1\rX-Injected: yes' >/dev/null 2>&1; then
  echo "control characters in query parameters were accepted" >&2
  exit 1
fi
if FAKE_CURL_FAIL=1 PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET https://example.com "" "" >/dev/null 2>&1; then
  echo "curl network failure was reported as success" >&2
  exit 1
else
  code=$?
  [ "$code" = 7 ] || { echo "curl exit code was not propagated: $code" >&2; exit 1; }
fi
if sh "$PREVIEW" start 80 'echo unsafe' >/dev/null 2>&1; then
  echo "privileged/invalid preview port was accepted" >&2
  exit 1
fi
PATH="$REAL_PATH"
export PATH
if sh "$PREVIEW" start 18764 'sleep 30' >/dev/null 2>&1; then
  echo "non-listening preview process was incorrectly marked ready" >&2
  exit 1
fi
sh "$PREVIEW" start 18765 'python3 -m http.server 18765 --bind 127.0.0.1' > "$TMP/server-start"
grep -q 'verified port 18765' "$TMP/server-start"
[ -s "$HOME/.nexadev/servers/18765.start" ] || { echo "preview process identity fingerprint missing" >&2; exit 1; }
sh "$PREVIEW" status | grep -q 'state=running'
curl --fail --silent http://127.0.0.1:18765/ >/dev/null
if sh "$PREVIEW" start 18765 'python3 -m http.server 18765 --bind 127.0.0.1' >/dev/null 2>&1; then
  echo "port collision was not detected" >&2
  exit 1
fi
sh "$PREVIEW" stop 18765 >/dev/null
[ ! -e "$HOME/.nexadev/servers/18765.start" ] || { echo "preview identity fingerprint was not cleaned" >&2; exit 1; }
i=0
while curl --fail --silent http://127.0.0.1:18765/ >/dev/null 2>&1 && [ "$i" -lt 8 ]; do
  sleep 1
  i=$((i + 1))
done
if curl --fail --silent http://127.0.0.1:18765/ >/dev/null 2>&1; then
  echo "preview server still responds after stop" >&2
  exit 1
fi
echo "API request/history/query and preview-manager smoke tests passed."
