#!/bin/sh
set -eu
base=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
export PATH="$base/tools/usr/local/bin:$base/tools/usr/local/sbin:$PATH"
export LD_LIBRARY_PATH="$base/tools/usr/local/lib"

app_only=0
if [ "${1:-}" = '--app-only' ] && [ "$#" -eq 1 ]; then
    app_only=1
elif [ "$#" -ne 0 ]; then
    echo "Usage: $0 [--app-only]" >&2
    exit 2
fi

wait_dead() {
    pid="$1"
    n=0
    while kill -0 "$pid" 2>/dev/null && [ "$n" -lt 75 ]; do
        case "$(ps -p "$pid" -o state= 2>/dev/null)" in Z*) return 0;; esac
        sleep 1
        n=$((n+1))
    done
    ! kill -0 "$pid" 2>/dev/null
}
stop_process() {
    pidfile="$base/run/$1.pid"
    [ -s "$pidfile" ] || return 0
    pid=$(cat "$pidfile")
    case "$pid" in *[!0-9]*|'') echo "Invalid pid in $pidfile" >&2; return 1;; esac
    if kill -0 "$pid" 2>/dev/null; then
        if ! ps -ww -p "$pid" -o command= | grep -F "$base/" >/dev/null; then
            echo "Refusing to stop unrelated or unverified pid $pid" >&2
            return 1
        fi
        kill -TERM "$pid"
        wait_dead "$pid" || { echo "Pid $pid did not stop" >&2; return 1; }
    fi
    rm -f "$pidfile"
}
if [ -s "$base/run/nginx.pid" ]; then
    nginx_pid=$(cat "$base/run/nginx.pid")
    if kill -0 "$nginx_pid" 2>/dev/null; then
        nginx -e "$base/logs/nginx-error.log" -p "$base/nginx/" -c "$base/config/nginx.conf" -s quit
        wait_dead "$nginx_pid"
    fi
    rm -f "$base/run/nginx.pid"
fi
stop_process backend
stop_process mock
if [ "$app_only" -eq 1 ]; then
    echo "Application stopped; databases remain running."
    exit 0
fi
stop_process mongod
if pg_ctl -D "$base/data/pg" status >/dev/null 2>&1; then
    pg_ctl -D "$base/data/pg" -m fast -w stop
fi
echo "All project services stopped."
