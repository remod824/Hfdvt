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
headers=
body=
while [ "$#" -gt 0 ]; do
  case "$1" in
    --dump-header) headers=$2; shift 2 ;;
    --output) body=$2; shift 2 ;;
    *) shift ;;
  esac
done
printf 'HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nSet-Cookie: secret=hidden\r\n\r\n' > "$headers"
printf '{"ok":true}' > "$body"
printf 'HTTP_STATUS=200\nTOTAL_TIME_SECONDS=0.012\n'
SH
chmod +x "$TMP/fakebin/curl"
PATH="$TMP/fakebin:$PATH" sh "$API" GET https://example.com "" "" > "$TMP/response"
grep -q 'HTTP_STATUS=200' "$TMP/response"
grep -q 'Content-Type: application/json' "$TMP/response"
grep -q 'Set-Cookie: \[REDACTED\]' "$TMP/response"
grep -q '{"ok":true}' "$TMP/response"
if sh "$API" TRACE https://example.com "" "" >/dev/null 2>&1; then
  echo "unsupported HTTP method was accepted" >&2
  exit 1
fi
if sh "$API" GET file:///etc/passwd "" "" >/dev/null 2>&1; then
  echo "non-HTTP URL was accepted" >&2
  exit 1
fi
if sh "$PREVIEW" start 80 'echo unsafe' >/dev/null 2>&1; then
  echo "privileged/invalid preview port was accepted" >&2
  exit 1
fi
echo "API request and preview-manager smoke tests passed."
