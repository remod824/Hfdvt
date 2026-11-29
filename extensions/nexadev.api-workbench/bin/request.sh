#!/bin/sh
# One-shot HTTP client. Never persist request headers, query values or bodies.
set -eu
method=${1:-GET}
url=${2:-}
headers=${3:-}
body=${4:-}
query=${5:-}
if [ "${6:-}" = "--input-files" ]; then
  input_dir=${7:-}
  [ -d "$input_dir" ] && [ ! -L "$input_dir" ] || { echo "Invalid private request input directory." >&2; exit 2; }
  for input_name in headers query body; do
    input_path="$input_dir/$input_name"
    [ -f "$input_path" ] && [ ! -L "$input_path" ] || { echo "Missing private request input." >&2; exit 2; }
    chmod 600 "$input_path"
  done
  headers=$(cat "$input_dir/headers")
  query=$(cat "$input_dir/query")
  body=$(cat "$input_dir/body")
fi
state_dir="${HOME:-/tmp}/.nexadev"
history_file="$state_dir/api-history.tsv"
umask 077
[ ! -L "$state_dir" ] || { echo "Refusing to use a symlinked NexaDev state directory." >&2; exit 2; }
mkdir -p "$state_dir"
chmod 700 "$state_dir"
[ ! -L "$history_file" ] || { echo "Refusing to append to a symlinked API history file." >&2; exit 2; }
if [ -e "$history_file" ] && [ ! -f "$history_file" ]; then
  echo "API history path is not a regular file." >&2
  exit 2
fi
: >> "$history_file"
chmod 600 "$history_file"
case "$method" in GET|POST|PUT|PATCH|DELETE|HEAD) ;; *) echo "Unsupported HTTP method" >&2; exit 2 ;; esac
case "$url" in http://*|https://*) ;; *) echo "URL must start with http:// or https://" >&2; exit 2 ;; esac
authority=$(printf "%s" "$url" | sed -E 's#^https?://([^/?]*).*#\1#')
case "$authority" in *@*) echo "Do not embed credentials in URLs; use a request header instead." >&2; exit 2 ;; esac
if printf '%s' "$url" | LC_ALL=C grep '[[:cntrl:]]' >/dev/null 2>&1; then
  echo "Control characters are not allowed in URL" >&2
  exit 2
fi
if printf '%s' "$headers" | tr -d '\n' | LC_ALL=C grep '[[:cntrl:]]' >/dev/null 2>&1; then
  echo "Control characters are not allowed in headers" >&2
  exit 2
fi
if printf '%s' "$query" | tr -d '\n' | LC_ALL=C grep '[[:cntrl:]]' >/dev/null 2>&1; then
  echo "Control characters are not allowed in query parameters" >&2
  exit 2
fi
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT HUP INT TERM
config="$tmp/request.conf"
: > "$config"
escape_config() { printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g'; }
# Config file lives in a mode-700 temporary directory and is deleted on every exit path.
# This keeps secrets out of curl's command-line arguments and all history/log output. Redirects are not followed to prevent forwarding credentials to another host.
while IFS= read -r line || [ -n "$line" ]; do
  [ -n "$line" ] || continue
  case "$line" in *:*) ;; *) echo "Each header must use Name: value format" >&2; exit 2 ;; esac
  name=${line%%:*}
  case "$name" in ''|*[!A-Za-z0-9-]*) echo "Invalid HTTP header name" >&2; exit 2 ;; esac
  printf 'header = "%s"\n' "$(escape_config "$line")" >> "$config"
done <<EOF
$headers
EOF
while IFS= read -r line || [ -n "$line" ]; do
  [ -n "$line" ] || continue
  case "$line" in *=*) ;; *) echo "Query parameters must use name=value, one per line" >&2; exit 2 ;; esac
  qname=${line%%=*}
  [ -n "$qname" ] || { echo "Query parameter name cannot be empty" >&2; exit 2; }
  case "$qname" in *[!A-Za-z0-9_.~-]*) echo "Invalid query parameter name" >&2; exit 2 ;; esac
  printf 'url-query = "%s"\n' "$(escape_config "$line")" >> "$config"
done <<EOF
$query
EOF
if [ -n "$body" ] && [ "$method" != GET ] && [ "$method" != HEAD ]; then
  printf '%s' "$body" > "$tmp/request-body"
  printf 'data-binary = "@%s"\n' "$tmp/request-body" >> "$config"
fi
if curl --disable --config "$config" --silent --show-error --proto '=http,https' --proto-redir '=http,https' --max-time 60 --max-filesize 1048576 --request "$method" --dump-header "$tmp/headers" --output "$tmp/body" --write-out 'HTTP_STATUS=%{http_code}\nTOTAL_TIME_SECONDS=%{time_total}\n' "$url" > "$tmp/meta"; then
  :
else
  code=$?
  echo "Request failed (curl exit $code). Check URL, network and TLS settings." >&2
  exit "$code"
fi
# Keep only method, query-free URL, status and duration; never save headers/body/query values.
safe_url=$(printf '%s' "$url" | sed -E 's#^(https?://)[^/@]*@#\1#; s/[?#].*$//')
status=$(sed -n 's/^HTTP_STATUS=//p' "$tmp/meta" | tail -n 1)
elapsed=$(sed -n 's/^TOTAL_TIME_SECONDS=//p' "$tmp/meta" | tail -n 1)
printf '%s\t%s\t%s\t%s\t%s\n' "$(date -u '+%Y-%m-%dT%H:%M:%SZ')" "$method" "$safe_url" "$status" "$elapsed" >> "$history_file"
echo "=== RESPONSE ==="
cat "$tmp/meta"
echo "=== HEADERS ==="
sed -E 's/^([Ss]et-[Cc]ookie2?|[Cc]ookie2?|[Ww][Ww][Ww]-[Aa]uthenticate|[Pp]roxy-[Aa]uthenticate|[Aa]uthorization|[Pp]roxy-[Aa]uthorization|[Xx]-([Aa][Pp][Ii]|[Aa][Uu][Tt][Hh]|[Aa][Cc][Cc][Ee][Ss][Ss])-[Tt]oken):.*/\1: [REDACTED]/' "$tmp/headers"
echo "=== BODY (first 200 KB; JSON formatted when possible) ==="
if command -v python3 >/dev/null 2>&1; then
  head -c 204800 "$tmp/body" | python3 -c 'import json,sys; data=sys.stdin.read(); print(json.dumps(json.loads(data), ensure_ascii=False, indent=2) if data.lstrip().startswith(("{","[")) else data)' 2>/dev/null || head -c 204800 "$tmp/body"
else
  head -c 204800 "$tmp/body"
fi
printf '\n'
