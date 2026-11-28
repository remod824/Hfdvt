#!/bin/sh
# One-shot HTTP client. Request headers and response bodies are never persisted.
set -eu
method=${1:-GET}
url=${2:-}
headers=${3:-}
body=${4:-}
case "$method" in GET|POST|PUT|PATCH|DELETE|HEAD) ;; *) echo "Unsupported HTTP method" >&2; exit 2 ;; esac
case "$url" in http://*|https://*) ;; *) echo "URL must start with http:// or https://" >&2; exit 2 ;; esac
# Reject control characters in URL; LF is the only permitted separator in headers.
if printf '%s' "$url" | LC_ALL=C grep '[[:cntrl:]]' >/dev/null 2>&1; then
  echo "Control characters are not allowed in URL" >&2
  exit 2
fi
if printf '%s' "$headers" | tr -d '\n' | LC_ALL=C grep '[[:cntrl:]]' >/dev/null 2>&1; then
  echo "Control characters are not allowed in headers" >&2
  exit 2
fi
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT HUP INT TERM
set -- --disable --silent --show-error --location --proto '=http,https' --proto-redir '=http,https' --max-time 60 --max-filesize 1048576 --request "$method" --dump-header "$tmp/headers" --output "$tmp/body" --write-out 'HTTP_STATUS=%{http_code}\nTOTAL_TIME_SECONDS=%{time_total}\n' "$url"
# Multiple headers are entered one per line. Validate field names and reject injection.
while IFS= read -r line || [ -n "$line" ]; do
  [ -n "$line" ] || continue
  case "$line" in *:*) ;; *) echo "Each header must use Name: value format" >&2; exit 2 ;; esac
  name=${line%%:*}
  case "$name" in ''|*[!A-Za-z0-9-]*) echo "Invalid HTTP header name" >&2; exit 2 ;; esac
  set -- "$@" --header "$line"
done <<EOF
$headers
EOF
if [ -n "$body" ] && [ "$method" != GET ] && [ "$method" != HEAD ]; then set -- "$@" --data-binary "$body"; fi
if curl "$@" > "$tmp/meta"; then
  :
else
  code=$?
  echo "Request failed (curl exit $code). Check URL, network and TLS settings." >&2
  exit "$code"
fi
echo "=== RESPONSE ==="
cat "$tmp/meta"
echo "=== HEADERS ==="
sed -E 's/^([Ss]et-[Cc]ookie:).*/\1 [REDACTED]/' "$tmp/headers"
echo "=== BODY (first 200 KB; JSON formatted when possible) ==="
if command -v python3 >/dev/null 2>&1; then
  head -c 204800 "$tmp/body" | python3 -c 'import json,sys; data=sys.stdin.read(); print(json.dumps(json.loads(data), ensure_ascii=False, indent=2) if data.lstrip().startswith(("{","[")) else data)' 2>/dev/null || head -c 204800 "$tmp/body"
else
  head -c 204800 "$tmp/body"
fi
printf '\n'
