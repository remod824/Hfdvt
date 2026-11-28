#!/bin/sh
set -eu
action=${1:-show}
state_dir="${HOME:-/tmp}/.nexadev"
[ ! -L "$state_dir" ] || { echo "Refusing to use a symlinked NexaDev state directory." >&2; exit 2; }
file="$state_dir/api-history.tsv"
case "$action" in
  show)
    if [ ! -s "$file" ]; then echo "No API request history yet."; exit 0; fi
    echo "Recent requests (query values, headers and bodies are never stored):"
    tail -n 50 "$file" | while IFS="$(printf '\t')" read -r timestamp method url status elapsed; do
      printf '%s  %-6s  HTTP %s  %ss  %s\n' "$timestamp" "$method" "$status" "$elapsed" "$url"
    done
    ;;
  clear)
    [ "${2:-}" = "CLEAR API HISTORY" ] || { echo "Confirmation phrase did not match; history was not changed." >&2; exit 2; }
    rm -f "$file"
    echo "API request history cleared."
    ;;
  *) echo "Usage: history.sh show | clear 'CLEAR API HISTORY'" >&2; exit 2 ;;
esac
