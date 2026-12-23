#!/bin/sh
# Back up the two project databases on Helios. PostgreSQL and MongoDB must be running.
set -eu
umask 077

base=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
export PATH="$base/tools/usr/local/bin:$base/tools/usr/local/sbin:$PATH"
export LD_LIBRARY_PATH="$base/tools/usr/local/lib"

if [ "$#" -ne 0 ]; then
    echo "Usage: $0" >&2
    exit 2
fi

root="$base/backups"
mkdir -p "$root"
chmod 700 "$root"
stamp=$(date -u '+%Y%m%dT%H%M%SZ')
work=$(mktemp -d "$root/.backup-$stamp.XXXXXX")
final="$root/backup-$stamp-$$"
mongo_config="$work/.mongo.yml"

cleanup() {
    status=$?
    trap - EXIT HUP INT TERM
    rm -f "$mongo_config"
    if [ "$status" -ne 0 ]; then
        rm -f "$work/postgresql.dump" "$work/mongodb.archive.gz" "$work/manifest.txt" "$work/SHA256SUMS"
        rmdir "$work" 2>/dev/null || true
        echo "Backup failed (exit $status). No completed backup was published." >&2
    fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

test -r "$base/config/pg.password"
test -r "$base/config/mongo.password"
test -f "$base/current/backend/build/libs/karavany-0.1.0.jar"

# The password file is temporary and never included in the backup.
python - "$base/config/mongo.password" "$mongo_config" <<'PY'
import json
import pathlib
import sys

password = pathlib.Path(sys.argv[1]).read_text().rstrip('\r\n')
pathlib.Path(sys.argv[2]).write_text('password: ' + json.dumps(password) + '\n')
PY

echo 'Backing up PostgreSQL...'
PGPASSWORD=$(cat "$base/config/pg.password") pg_dump \
    --host=127.0.0.1 --port=45121 --username=karavany --dbname=karavany \
    --no-password --format=custom --file="$work/postgresql.dump"

echo 'Backing up MongoDB...'
mongodump --config="$mongo_config" --host=127.0.0.1 --port=45122 \
    --username=karavany --authenticationDatabase=karavany --db=karavany \
    --archive="$work/mongodb.archive.gz" --gzip

echo 'Checking backup archives...'
pg_restore --list "$work/postgresql.dump" >/dev/null
pg_restore --file=/dev/null "$work/postgresql.dump"
gzip -t "$work/mongodb.archive.gz"
mongorestore --config="$mongo_config" --host=127.0.0.1 --port=45122 \
    --username=karavany --authenticationDatabase=karavany \
    --archive="$work/mongodb.archive.gz" --gzip --dryRun --stopOnError

rm -f "$mongo_config"
{
    printf 'created_utc=%s\n' "$(date -u '+%FT%TZ')"
    printf 'release=%s\n' "$(readlink "$base/current")"
    printf 'jar_sha256=%s\n' "$(sha256 -q "$base/current/backend/build/libs/karavany-0.1.0.jar")"
    printf 'postgres_database=karavany\nmongo_database=karavany\n'
    printf 'consistency=independent database dumps; pause application writes before cross-database recovery point\n'
} > "$work/manifest.txt"
(cd "$work" && sha256 postgresql.dump mongodb.archive.gz manifest.txt > SHA256SUMS)
test ! -e "$final"
mv "$work" "$final"
echo "Backup verified: $final"
