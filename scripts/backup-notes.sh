#!/usr/bin/env bash
# Run from the server with the path to the currently deployed JAR.
# This script never changes MySQL, stops services, or modifies the OSS bucket.
set -euo pipefail
umask 077
if (( $# != 1 )) || [[ ! -f "$1" || ! -s "$1" || "$1" != *.jar ]]; then
    echo 'Usage: bash backup-notes.sh /path/to/backend-VERSION.jar' >&2
    exit 2
fi
jar=$(realpath -- "$1")
for cmd in mysqldump gzip sha256sum; do
    command -v "$cmd" >/dev/null || { echo "Missing $cmd" >&2; exit 1; }
done
base="$HOME/notes-backups"
mkdir -p -- "$base"
dest=$(mktemp -d "$base/notes-$(date +%Y%m%d-%H%M%S)-XXXXXX")
trap 'echo "Backup incomplete. Stop here. Check $dest" >&2' ERR
cd "$dest"
cp -- "$jar" backend.jar
printf '%s\n' "$(basename -- "$jar")" > jar-name.txt
# Use the local MySQL administrator interactively. Never store a password in this file.
mysqldump --user=root --password --single-transaction --quick \
    --no-tablespaces --set-gtid-purged=OFF --skip-add-drop-table \
    --default-character-set=utf8mb4 notes > notes.sql.part
for table in user directory file notes_upload notes_gc notes_revoked; do
    if ! grep -Fq "CREATE TABLE \`$table\`" notes.sql.part; then
        echo "Missing table $table. Backup incomplete at $dest" >&2
        exit 1
    fi
done
gzip -c notes.sql.part > notes.sql.gz
gzip -t notes.sql.gz
rm -- notes.sql.part
sha256sum backend.jar jar-name.txt notes.sql.gz > SHA256SUMS
sha256sum --check SHA256SUMS
touch COMPLETE
trap - ERR
printf 'Backup complete: %s\n' "$dest"
printf '%s\n' 'Includes the notes database and current JAR. Preserve OSS contents separately.'
