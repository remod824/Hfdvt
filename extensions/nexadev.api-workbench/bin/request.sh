#!/bin/sh
# One-shot HTTP client. Does not persist request headers, tokens or response bodies.
set -eu
method=${1:-GET}
url=${2:-}
header=${3:-}
body=${4:-}
case "$method" in GET|POST|PUT|PATCH|DELETE|HEAD) ;; *) echo "Unsupported HTTP method" >&2; exit 2 ;; esac
case "$url" in http://*|https://*) ;; *) echo "URL must start with http:// or https://" >&2; exit 2 ;; esac
if printf '%s' "$url$header" | LC_ALL=C grep '[[:cntrl:]]' >/dev/null 2>&1; then
  echo "Control characters are not allowed in URL or header" >&2
  exit 2
fi
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT HUP INT TERM
set -- --disable --silent --show-error --location --proto '=http,https' --proto-redir '=http,https' --max-time 60 --max-filesize 1048576 --request "$method" --dump-header "$tmp/headers" --output "$tmp/body" --write-out 'HTTP_STATUS=%{http_code}\nTOTAL_TIME_SECONDS=%{time_total}\n' "$url"
if [ -n "$header" ]; then set -- "$@" --header "$header"; fi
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
echo "=== BODY (first 200 KB) ==="
head -c 204800 "$tmp/body"
printf '\n'
