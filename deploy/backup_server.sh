#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
export TZ=Asia/Seoul LC_ALL=C

backup_dir="$HOME/sss/backups"
mkdir -p -m 700 -- "$backup_dir"
exec >> "$backup_dir/backup.log" 2>&1
log() { printf '[%s] %s\n' "$(date '+%Y-%m-%d %H:%M:%S %Z')" "$*"; }
partial=''
trap 'rc=$?; if [[ -n "$partial" ]]; then rm -f -- "$partial" || true; fi; if (( rc != 0 )); then log "FAILED (exit=$rc)"; fi' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
exec 9> "$backup_dir/.backup.lock"
flock -n 9

archive="$backup_dir/sss-$(date +%Y%m%d).dump"
if [[ -f "$archive" && ! -L "$archive" && -s "$archive" ]]; then
  log "Already backed up: ${archive##*/}"
else
  partial=$(mktemp -- "$backup_dir/.dump.XXXXXXXX")
  log "Starting: ${archive##*/}"
  # Apply priority inside the container, where pg_dump actually runs.
  docker exec sss-db-1 sh -ec '
    export PGPASSWORD="$POSTGRES_PASSWORD"
    exec nice -n 10 ionice -c 3 pg_dump -Fc -U "$POSTGRES_USER" -d seoul_startup_sim
  ' > "$partial"
  [[ -s "$partial" ]]
  mv -fT -- "$partial" "$archive"
  partial=''
  log "Completed: ${archive##*/} ($(wc -c < "$archive") bytes)"
fi

# Glob order is oldest first under LC_ALL=C. Only completed date-named files count.
shopt -s nullglob
backups=()
for file in "$backup_dir"/sss-[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9].dump; do
  [[ -f "$file" && ! -L "$file" && -s "$file" ]] || continue
  backups+=("$file")
done
for ((i = 0; i < ${#backups[@]} - 7; i++)); do
  rm -- "${backups[i]}"
  log "Removed old backup: ${backups[i]##*/}"
done
