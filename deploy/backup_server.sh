#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
export TZ=Asia/Seoul LC_ALL=C

backup_dir="$HOME/sss/backups"
mkdir -p -m 700 -- "$backup_dir"
exec 9> "$backup_dir/.backup.lock"
flock -n 9 || { echo 'Another SSS backup is running.' >&2; exit 1; }

log_file="$backup_dir/backup.log"
exec >> "$log_file" 2>&1
log() { printf '[%s] %s\n' "$(date '+%Y-%m-%d %H:%M:%S %Z')" "$*"; }
partial=''
rotate_log() {
  local bytes trimmed
  bytes=$(wc -c < "$log_file") || return 1
  if (( bytes > 1048576 )); then
    trimmed=$(mktemp -- "$backup_dir/.log.XXXXXXXX") || return 1
    if ! tail -n 1000 -- "$log_file" > "$trimmed" || ! mv -fT -- "$trimmed" "$log_file"; then
      rm -f -- "$trimmed"
      return 1
    fi
  fi
}
finish() {
  local rc=$?
  if [[ -n "$partial" ]]; then rm -f -- "$partial" || true; fi
  if (( rc != 0 )); then log "FAILED (exit=$rc)"; fi
  if ! rotate_log; then
    log 'Log rotation failed.'
    if (( rc == 0 )); then rc=1; log 'FAILED (exit=1)'; fi
  fi
  exit "$rc"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

mode=${SSS_BACKUP_MODE:-container}
case "$mode" in
  container|sidecar) ;;
  *) log 'Invalid backup mode: use container or sidecar.'; exit 2 ;;
esac

dump_db() {
  if [[ "$mode" == container ]]; then
    docker exec sss-db-1 sh -ec '
      export PGUSER="$POSTGRES_USER" PGPASSWORD="$POSTGRES_PASSWORD"
      exec nice -n 10 ionice -c 3 pg_dump -Fc --no-password -d seoul_startup_sim
    '
  else
    # NUL-delimited credentials travel on stdin, never in Docker argv, config, or a disk file.
    docker exec sss-db-1 sh -ec '
      printf "%s\000%s\000" "${POSTGRES_USER:?missing POSTGRES_USER}" "${POSTGRES_PASSWORD:?missing POSTGRES_PASSWORD}"
    ' | docker run --rm -i --pull=never --network container:sss-db-1 --memory 128m \
      --entrypoint bash postgis/postgis:16-3.5 -ec '
        IFS= read -r -d "" PGUSER
        IFS= read -r -d "" PGPASSWORD
        export PGUSER PGPASSWORD
        exec nice -n 10 ionice -c 3 pg_dump -Fc --no-password -h 127.0.0.1 -d seoul_startup_sim
      '
  fi
}

archive="$backup_dir/sss-$(date +%Y%m%d).dump"
if [[ -f "$archive" && ! -L "$archive" && -s "$archive" ]]; then
  log "Already backed up: ${archive##*/}"
else
  partial=$(mktemp -- "$backup_dir/.dump.XXXXXXXX")
  log "Starting: ${archive##*/} (mode=$mode)"
  dump_db > "$partial"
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
