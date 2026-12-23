#!/bin/sh
# Install a staged release from ~/karavany/releases on Helios.
set -eu
umask 077

base=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
export PATH="$base/tools/usr/local/bin:$base/tools/usr/local/sbin:$PATH"
export LD_LIBRARY_PATH="$base/tools/usr/local/lib"

usage() {
    echo "Usage: $0 RELEASE | --dry-run RELEASE | --check"
}

check_services() {
    python "$base/update-check.py" || return 1
    for service in backend mock nginx mongod; do
        pid=$(cat "$base/run/$service.pid") || return 1
        case "$pid" in ''|*[!0-9]*) return 1;; esac
        kill -0 "$pid" || return 1
    done
    pg_ctl -D "$base/data/pg" status >/dev/null || return 1
    migrations=$(PGPASSWORD=$(cat "$base/config/pg.password") psql \
        -X -w -h 127.0.0.1 -p 45121 -U karavany -d karavany -At \
        -v ON_ERROR_STOP=1 -c 'SELECT count(*) FILTER (WHERE success), count(*) FILTER (WHERE NOT success) FROM public.flyway_schema_history') || return 1
    case "$migrations" in [1-9]*\|0) ;; *) echo "Flyway check failed: $migrations" >&2; return 1;; esac
    echo "Flyway successful|failed: $migrations"
}

validate_release() {
    case "$1" in ''|.|..|*[!A-Za-z0-9._-]*) echo 'Invalid release identifier' >&2; return 1;; esac
    candidate="$base/releases/$1"
    test -d "$candidate" && test ! -L "$candidate"
    test -s "$candidate/backend/build/libs/karavany-0.1.0.jar"
    test -s "$candidate/frontend/dist/index.html"
    test -s "$candidate/mock-integrations/server.js"
    unzip -tq "$candidate/backend/build/libs/karavany-0.1.0.jar" >/dev/null
}

if [ "${1:-}" = '--check' ] && [ "$#" -eq 1 ]; then
    check_services
    exit 0
fi
dry_run=0
if [ "${1:-}" = '--dry-run' ]; then dry_run=1; shift; fi
if [ "$#" -ne 1 ]; then usage >&2; exit 2; fi
validate_release "$1"
test -L "$base/current"
old=$(realpath "$base/current")
new=$(realpath "$candidate")
case "$old" in "$base/releases/"*) ;; *) echo 'Current release is outside releases/' >&2; exit 1;; esac
test "$old" != "$new" || { echo 'This release is already active.'; exit 0; }
test -x "$base/backup.sh"
test -x "$base/start.sh"
test -x "$base/stop.sh"
test -f "$base/update-check.py"
test -d "$base/data/pg"
test -d "$base/data/mongo"
if [ -n "$(find "$base/data" -type l -print -quit)" ]; then
    echo 'Data contains symbolic links; the rollback snapshot would be incomplete.' >&2
    exit 1
fi
echo "Current: $old"
echo "Candidate: $new"
if [ "$dry_run" -eq 1 ]; then
    echo 'Dry run: candidate validated; no changes made.'
    exit 0
fi

lock="$base/run/update.lock"
mkdir "$lock" || { echo 'Another update is running or requires recovery.' >&2; exit 1; }
stamp=$(date -u '+%Y%m%dT%H%M%SZ')
tx="$base/backups/update-$stamp-$$"
phase=preflight
recover=0
switched=0
finished=0

mark() {
    phase="$1"
    printf '%s %s\n' "$(date -u '+%FT%TZ')" "$phase" | tee -a "$tx/timeline.txt"
}

rollback() {
    mark rollback-started
    if ! "$base/stop.sh"; then
        echo 'Rollback blocked: the new processes could not be stopped.' >&2
        return 1
    fi
    test -d "$tx/data-before/pg" && test -d "$tx/data-before/mongo" || return 1
    mv "$base/data" "$tx/data-failed" || return 1
    if ! mv "$tx/data-before" "$base/data"; then
        mv "$tx/data-failed" "$base/data" || true
        return 1
    fi
    ln -sfn "$old" "$base/current" || return 1
    "$base/start.sh" || return 1
    check_services || return 1
    mark rollback-verified
}

cleanup() {
    status=$?
    trap - EXIT HUP INT TERM
    if [ "$finished" -eq 0 ] && [ "$recover" -eq 1 ]; then
        if [ "$switched" -eq 1 ]; then
            if ! rollback; then
                echo "Automatic rollback failed. Keep the lock and inspect $tx." >&2
                exit 1
            fi
        else
            if ! "$base/start.sh" || ! check_services; then
                echo "Failed to restart the original release. Inspect $tx; update lock retained." >&2
                exit 1
            fi
            mark original-release-restored
        fi
        echo "Update failed; original release recovered. See $tx." >&2
    fi
    rmdir "$lock" || true
    exit "$status"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
mkdir -p "$tx"
printf 'old=%s\nnew=%s\n' "$old" "$new" > "$tx/releases.txt"

mark preflight
check_services
recover=1
mark stopping-application
# Keep databases running during the logical backup, without application writers.
"$base/stop.sh" --app-only
mark logical-backup
"$base/backup.sh" > "$tx/backup.log" 2>&1 || { cat "$tx/backup.log" >&2; exit 1; }
tail -n 1 "$tx/backup.log"
mark stopping-databases
"$base/stop.sh"

mark rollback-snapshot
# Cleanly stopped database files form the exact pre-migration recovery point.
cp -Rp "$base/data" "$tx/data-before"
test -d "$tx/data-before/pg" && test -d "$tx/data-before/mongo"
mark snapshot-ready
switched=1
ln -sfn "$new" "$base/current"
mark starting-new-release
"$base/start.sh"
mark verifying-new-release
check_services
mark completed
finished=1
echo "Update successful. Backups and transaction log: $tx"
