#!/bin/sh
# Lightweight process manager for explicitly requested local dev-server commands.
set -eu
action=${1:-}
port=${2:-}
base="${HOME:-/tmp}/.nexadev/servers"
mkdir -p "$base"
valid_port() { case "$1" in ''|*[!0-9]*) return 1;; esac; [ "$1" -ge 1024 ] && [ "$1" -le 65535 ]; }
case "$action" in
  start)
    command=${3:-}
    valid_port "$port" || { echo "Port must be an integer from 1024 to 65535" >&2; exit 2; }
    [ -n "$command" ] || { echo "Start command is empty" >&2; exit 2; }
    pidfile="$base/$port.pid"
    logfile="$base/$port.log"
    if [ -f "$pidfile" ] && kill -0 "$(cat "$pidfile")" 2>/dev/null; then
      echo "A process is already registered for port $port (PID $(cat "$pidfile"))."
      exit 3
    fi
    rm -f "$pidfile"
    if command -v setsid >/dev/null 2>&1; then
      nohup setsid sh -c "$command" >"$logfile" 2>&1 </dev/null &
      printf '1\n' > "$base/$port.group"
    else
      nohup sh -c "$command" >"$logfile" 2>&1 </dev/null &
      printf '0\n' > "$base/$port.group"
    fi
    pid=$!
    printf '%s\n' "$pid" > "$pidfile"
    sleep 2
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "Server process exited during startup. Recent log:"
      tail -n 40 "$logfile" 2>/dev/null || true
      rm -f "$pidfile"
      exit 4
    fi
    echo "Started PID $pid. Expected preview address: http://127.0.0.1:$port"
    echo "Logs: $logfile"
    ;;
  status)
    found=0
    for pidfile in "$base"/*.pid; do
      [ -f "$pidfile" ] || continue
      p=$(basename "$pidfile" .pid)
      pid=$(cat "$pidfile")
      if kill -0 "$pid" 2>/dev/null; then
        printf 'port=%s pid=%s state=running url=http://127.0.0.1:%s\n' "$p" "$pid" "$p"
      else
        printf 'port=%s pid=%s state=stopped\n' "$p" "$pid"
        rm -f "$pidfile"
      fi
      found=1
    done
    [ "$found" = 1 ] || echo "No managed preview servers."
    ;;
  stop)
    valid_port "$port" || { echo "Invalid port" >&2; exit 2; }
    pidfile="$base/$port.pid"
    [ -f "$pidfile" ] || { echo "No managed server for port $port"; exit 0; }
    pid=$(cat "$pidfile")
    if kill -0 "$pid" 2>/dev/null; then
      if [ -f "$base/$port.group" ] && [ "$(cat "$base/$port.group")" = 1 ]; then
        kill -TERM "-$pid" 2>/dev/null || kill -TERM "$pid"
      else
        kill -TERM "$pid"
      fi
    fi
    rm -f "$pidfile" "$base/$port.group"
    echo "Stop signal sent to managed process $pid for port $port."
    ;;
  logs)
    valid_port "$port" || { echo "Invalid port" >&2; exit 2; }
    logfile="$base/$port.log"
    [ -f "$logfile" ] || { echo "No log for port $port"; exit 1; }
    tail -n 120 "$logfile"
    ;;
  *) echo "Usage: server.sh start PORT COMMAND | status | stop PORT | logs PORT" >&2; exit 2 ;;
esac
