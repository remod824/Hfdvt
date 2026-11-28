#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
API="$ROOT/extensions/nexadev.api-workbench/bin/request.sh"
PREVIEW="$ROOT/extensions/nexadev.preview-manager/bin/server.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
sh -n "$API"
sh -n "$PREVIEW"
mkdir -p "$TMP/fakebin"
cat > "$TMP/fakebin/curl" <<'SH'
#!/bin/sh
[ "${FAKE_CURL_FAIL:-0}" = 1 ] && exit 7
headers=
body=
while [ "$#" -gt 0 ]; do
  case "$1" in
    --dump-header) headers=$2; shift 2 ;;
    --header) printf '%s\n' "$2" >> "$FAKE_CAPTURE"; shift 2 ;;
    --output) body=$2; shift 2 ;;
    *) shift ;;
  esac
done
printf 'HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nSet-Cookie: secret=hidden\r\n\r\n' > "$headers"
printf '{"ok":true}' > "$body"
printf 'HTTP_STATUS=200\nTOTAL_TIME_SECONDS=0.012\n'
SH
chmod +x "$TMP/fakebin/curl"
REAL_PATH="$PATH"
FAKE_CAPTURE="$TMP/captured-headers" PATH="$TMP/fakebin:$PATH" sh "$API" GET https://example.com 
grep -q 'HTTP_STATUS=200' "$TMP/response"
grep -q 'Content-Type: application/json' "$TMP/response"
grep -q 'Set-Cookie: \[REDACTED\]' "$TMP/response"
grep -q '"ok": true' "$TMP/response"
[ "$(wc -l < "$TMP/captured-headers")" -eq 2 ] || { echo "multiple request headers were not passed" >&2; exit 1; }
if PATH="$TMP/fakebin:$REAL_PATH" sh "$API" TRACE https://example.com "" "" >/dev/null 2>&1; then
  echo "unsupported HTTP method was accepted" >&2
  exit 1
fi
if PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET file:///etc/passwd "" "" >/dev/null 2>&1; then
  echo "non-HTTP URL was accepted" >&2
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
export HOME="$TMP/home"
mkdir -p "$HOME"
# A process that does not actually bind its declared port must not be reported as ready.
if sh "$PREVIEW" start 18764 'sleep 30' >/dev/null 2>&1; then
  echo "non-listening preview process was incorrectly marked ready" >&2
  exit 1
fi
# A working local server must be reachable and its process group must be stopped.
sh "$PREVIEW" start 18765 'python3 -m http.server 18765 --bind 127.0.0.1' > "$TMP/server-start"
grep -q 'verified port 18765' "$TMP/server-start"
curl --fail --silent http://127.0.0.1:18765/ >/dev/null
if sh "$PREVIEW" start 18765 'python3 -m http.server 18765 --bind 127.0.0.1' >/dev/null 2>&1; then
  echo "port collision was not detected" >&2
  exit 1
fi
sh "$PREVIEW" stop 18765 >/dev/null
i=0
while curl --fail --silent http://127.0.0.1:18765/ >/dev/null 2>&1 && [ "$i" -lt 8 ]; do
  sleep 1
  i=$((i + 1))
done
if curl --fail --silent http://127.0.0.1:18765/ >/dev/null 2>&1; then
  echo "preview server still responds after stop" >&2
  exit 1
fi
echo "API request and preview-manager smoke tests passed."
Accept: application/json\nX-Test: yes' "" > "$TMP/response"
grep -q 'HTTP_STATUS=200' "$TMP/response"
grep -q 'Content-Type: application/json' "$TMP/response"
grep -q 'Set-Cookie: \[REDACTED\]' "$TMP/response"
grep -q '{"ok":true}' "$TMP/response"
if PATH="$TMP/fakebin:$REAL_PATH" sh "$API" TRACE https://example.com "" "" >/dev/null 2>&1; then
  echo "unsupported HTTP method was accepted" >&2
  exit 1
fi
if PATH="$TMP/fakebin:$REAL_PATH" sh "$API" GET file:///etc/passwd "" "" >/dev/null 2>&1; then
  echo "non-HTTP URL was accepted" >&2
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
export HOME="$TMP/home"
mkdir -p "$HOME"
# A process that does not actually bind its declared port must not be reported as ready.
if sh "$PREVIEW" start 18764 'sleep 30' >/dev/null 2>&1; then
  echo "non-listening preview process was incorrectly marked ready" >&2
  exit 1
fi
# A working local server must be reachable and its process group must be stopped.
sh "$PREVIEW" start 18765 'python3 -m http.server 18765 --bind 127.0.0.1' > "$TMP/server-start"
grep -q 'verified port 18765' "$TMP/server-start"
curl --fail --silent http://127.0.0.1:18765/ >/dev/null
if sh "$PREVIEW" start 18765 'python3 -m http.server 18765 --bind 127.0.0.1' >/dev/null 2>&1; then
  echo "port collision was not detected" >&2
  exit 1
fi
sh "$PREVIEW" stop 18765 >/dev/null
i=0
while curl --fail --silent http://127.0.0.1:18765/ >/dev/null 2>&1 && [ "$i" -lt 8 ]; do
  sleep 1
  i=$((i + 1))
done
if curl --fail --silent http://127.0.0.1:18765/ >/dev/null 2>&1; then
  echo "preview server still responds after stop" >&2
  exit 1
fi
echo "API request and preview-manager smoke tests passed."
