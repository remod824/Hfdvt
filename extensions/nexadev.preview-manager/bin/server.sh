#!/bin/sh
# Lightweight process manager for explicitly requested local dev-server commands.
set -eu
action=${1:-}
port=${2:-}
state_dir="${HOME:-/tmp}/.nexadev"
base="$state_dir/servers"
[ ! -L "$state_dir" ] && [ ! -L "$base" ] || { echo "Refusing to use a symlinked NexaDev server state directory." >&2; exit 2; }
mkdir -p "$base"
valid_port() { case "$1" in ''|*[!0-9]*) return 1;; esac; [ "$1" -ge 1024 ] && [ "$1" -le 65535 ]; }
process_start() {
  [ -r "/proc/$1/stat" ] || return 1
  sed 's/^.*) //' "/proc/$1/stat" | awk '{print $20}'
}
is_managed() {
  pid=$1
  marker=$2
  [ -f "$base/$marker.start" ] || return 1
  current=$(process_start "$pid") || return 1
  [ "$current" = "$(cat "$base/$marker.start")" ]
}
port_open() {
  python3 - "$1" <<'PYPORT'
import socket, sys
s = socket.socket()
s.settimeout(0.35)
try:
    s.connect(("127.0.0.1", int(sys.argv[1])))
except OSError:
    raise SystemExit(1)
else:
    raise SystemExit(0)
finally:
    s.close()
PYPORT
}
stop_group() {
  pid=$1
  group=$2
  if [ "$group" = 1 ]; then
    kill -TERM "-$pid" 2>/dev/null || kill -TERM "$pid" 2>/dev/null || true
  else
    kill -TERM "$pid" 2>/dev/null || true
  fi
  i=0
  while [ "$i" -lt 5 ]; do
    if [ "$group" = 1 ]; then
      kill -0 "-$pid" 2>/dev/null || return 0
    else
      kill -0 "$pid" 2>/dev/null || return 0
    fi
    sleep 1
    i=$((i + 1))
  done
  if [ "$group" = 1 ]; then
    kill -KILL "-$pid" 2>/dev/null || true
  else
    kill -KILL "$pid" 2>/dev/null || true
  fi
}
case "$action" in
  start-auto)
    command=${2:-}
    [ -n "$command" ] || { echo "Start command is empty" >&2; exit 2; }
    candidates=${NEXADEV_PREVIEW_PORTS:-"5173 4173 3000 3001 8080 8000 5000 4200 4321"}
    selected=
    for candidate in $candidates; do
      valid_port "$candidate" || continue
      if ! port_open "$candidate"; then selected=$candidate; break; fi
    done
    [ -n "$selected" ] || { echo "No free port found in the NexaDev preview candidate list." >&2; exit 6; }
    echo "Selected available preview port $selected."
    NEXADEV_PREVIEW_PORT="$selected"
    export NEXADEV_PREVIEW_PORT
    exec sh "$0" start "$selected" "$command"
    ;;
  discover)
    candidates=${NEXADEV_PREVIEW_PORTS:-"5173 4173 3000 3001 8080 8000 5000 4200 4321"}
    for candidate in $candidates; do
      valid_port "$candidate" || continue
      if port_open "$candidate"; then
        printf 'port=%s state=accepting-connections url=http://127.0.0.1:%s\n' "$candidate" "$candidate"
      else
        printf 'port=%s state=available\n' "$candidate"
      fi
    done
    ;;
  start)
    command=${3:-}
    valid_port "$port" || { echo "Port must be an integer from 1024 to 65535" >&2; exit 2; }
    [ -n "$command" ] || { echo "Start command is empty" >&2; exit 2; }
    pidfile="$base/$port.pid"
    logfile="$base/$port.log"
    if port_open "$port"; then
      echo "Port $port is already accepting connections; refusing to start another server." >&2
      exit 3
    fi
    if [ -f "$pidfile" ]; then
      old_pid=$(cat "$pidfile")
      case "$old_pid" in ''|*[!0-9]*) rm -f "$pidfile" "$base/$port.group" ;;
        *) if is_managed "$old_pid" "$port"; then
             echo "A process is already registered for port $port (PID $old_pid)." >&2
             exit 3
           fi
           rm -f "$pidfile" "$base/$port.group" "$base/$port.start"
           ;;
      esac
    fi
    if command -v setsid >/dev/null 2>&1; then
      nohup setsid sh -c "$command" >"$logfile" 2>&1 </dev/null &
      printf '1\n' > "$base/$port.group"
    else
      nohup sh -c "$command" >"$logfile" 2>&1 </dev/null &
      printf '0\n' > "$base/$port.group"
    fi
    pid=$!
    started=$(process_start "$pid" 2>/dev/null || true)
    if [ -z "$started" ]; then
      kill "$pid" 2>/dev/null || true
      rm -f "$base/$port.group"
      echo "Could not verify the preview process identity." >&2
      exit 5
    fi
    printf '%s\n' "$pid" > "$pidfile"
    printf '%s\n' "$started" > "$base/$port.start"
    ready=0
    i=0
    while [ "$i" -lt 10 ]; do
      if port_open "$port"; then ready=1; break; fi
      if ! kill -0 "$pid" 2>/dev/null; then break; fi
      sleep 1
      i=$((i + 1))
    done
    if [ "$ready" != 1 ]; then
      group=$(cat "$base/$port.group" 2>/dev/null || echo 0)
      stop_group "$pid" "$group"
      echo "Server did not listen on 127.0.0.1:$port within 10 seconds. Recent log:" >&2
      tail -n 40 "$logfile" 2>/dev/null || true
      rm -f "$pidfile" "$base/$port.group" "$base/$port.start"
      exit 4
    fi
    echo "Started PID $pid and verified port $port. Preview: http://127.0.0.1:$port"
    echo "Logs: $logfile"
    ;;
  status)
    found=0
    for pidfile in "$base"/*.pid; do
      [ -f "$pidfile" ] || continue
      p=$(basename "$pidfile" .pid)
      pid=$(cat "$pidfile")
      case "$p:$pid" in *[!0-9:]*|:*) printf 'port=%s state=invalid-record\n' "$p"; rm -f "$pidfile" "$base/$p.group" "$base/$p.start"; continue ;; esac
      if is_managed "$pid" "$p" && port_open "$p"; then
        printf 'port=%s pid=%s state=running url=http://127.0.0.1:%s\n' "$p" "$pid" "$p"
      else
        printf 'port=%s pid=%s state=stopped\n' "$p" "$pid"
        rm -f "$pidfile" "$base/$p.group"
      fi
      found=1
    done
    [ "$found" = 1 ] || echo "No managed preview servers."
    ;;
  stop-all)
    confirm=${2:-}
    [ "$confirm" = "STOP ALL PREVIEWS" ] || { echo "Type STOP ALL PREVIEWS to stop every managed preview process." >&2; exit 3; }
    stopped=0
    for pidfile in "$base"/*.pid; do
      [ -f "$pidfile" ] || continue
      p=$(basename "$pidfile" .pid)
      pid=$(cat "$pidfile" 2>/dev/null || true)
      group=$(cat "$base/$p.group" 2>/dev/null || echo 0)
      valid=1
      valid_port "$p" || valid=0
      case "$pid" in ''|*[!0-9]*) valid=0 ;; esac
      case "$group" in 0|1) ;; *) valid=0 ;; esac
      if [ "$valid" = 1 ] && is_managed "$pid" "$p"; then
        stop_group "$pid" "$group"
        stopped=$((stopped + 1))
      fi
      rm -f "$pidfile" "$base/$p.group" "$base/$p.start"
    done
    echo "Stopped $stopped verified managed preview server(s)."
    ;;
  stop)
    valid_port "$port" || { echo "Invalid port" >&2; exit 2; }
    pidfile="$base/$port.pid"
    [ -f "$pidfile" ] || { echo "No managed server for port $port"; exit 0; }
    pid=$(cat "$pidfile")
    case "$pid" in ''|*[!0-9]*) echo "Invalid PID record; refusing to signal a process." >&2; exit 5 ;; esac
    group=$(cat "$base/$port.group" 2>/dev/null || echo 0)
    case "$group" in 0|1) ;; *) echo "Invalid process-group record; refusing to signal a process." >&2; exit 5 ;; esac
    if is_managed "$pid" "$port"; then stop_group "$pid" "$group"; else echo "Stored PID no longer identifies the managed preview process; refusing to signal it." >&2; fi
    rm -f "$pidfile" "$base/$port.group" "$base/$port.start"
    echo "Stopped managed process $pid for port $port."
    ;;
  logs)
    valid_port "$port" || { echo "Invalid port" >&2; exit 2; }
    logfile="$base/$port.log"
    [ -f "$logfile" ] || { echo "No log for port $port"; exit 1; }
    tail -n 120 "$logfile"
    ;;
  *) echo "Usage: server.sh start PORT COMMAND | start-auto COMMAND | discover | status | stop PORT | stop-all CONFIRM | logs PORT" >&2; exit 2 ;;
esac
