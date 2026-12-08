#!/usr/bin/env bash
# Sent on stdin by load_data.ps1. This is deliberately NOT a managed-server restore tool.
set -Eeuo pipefail
umask 077
export TZ=Asia/Seoul LC_ALL=C

mode=${1:?missing restore operation}
remote_dir=${2:?missing server directory}
run_id=${3:?missing restore ID}
overwrite=${4:?missing overwrite setting}
fail() { printf '%s\n' "$*" >&2; exit 1; }
[[ "$remote_dir" =~ ^[A-Za-z0-9_-]+$ && "$run_id" =~ ^[a-f0-9]{32}$ && "$overwrite" =~ ^[01]$ ]] || fail 'Invalid restore arguments.'
root="$HOME/$remote_dir"
upload_dir="$root/.restore-upload-$run_id"
archive="$upload_dir/source.dump"
cleanup_upload() {
  if [[ -d "$upload_dir" && ! -L "$upload_dir" ]]; then
    rm -f -- "$archive" && rmdir -- "$upload_dir"
  fi
}
reject_managed() {
  [[ ! -e "$root/current" && ! -L "$root/current" ]] || fail 'Managed release detected. load_data.ps1 is disabled on this server, including with -ConfirmOverwrite.'
}
case "$mode" in
  prepare)
    cd -- "$root" || fail 'Server directory missing.'
    exec 8> "$root/.release.lock"
    flock -n 8 || fail 'Another release or restore is in progress.'
    reject_managed
    mkdir -m 700 -- "$upload_dir"
    exit 0
    ;;
  cleanup) cleanup_upload; exit 0 ;;
  restore) ;;
  *) fail 'Invalid restore operation.' ;;
esac
paused=0
backup_partial=''
finish() {
  local rc=$?
  trap - EXIT HUP INT TERM
  if (( rc != 0 && paused )); then
    echo 'Restore did not complete. Do not restart the app until you verify the DB and the pre-restore backup, if one was taken.' >&2
  fi
  if [[ -n "$backup_partial" ]]; then rm -f -- "$backup_partial" || true; fi
  cleanup_upload || true
  exit "$rc"
}
trap finish EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

cd -- "$root" || fail 'Server directory missing.'
exec 8> "$root/.release.lock"
flock -n 8 || fail 'Another release or restore is in progress.'
reject_managed
[[ -f "$root/.env" && -r "$root/.env" ]] || fail 'Server .env is missing or unreadable.'
[[ -d "$upload_dir" && ! -L "$upload_dir" && -f "$archive" && ! -L "$archive" && $(head -c 5 -- "$archive") == PGDMP ]] || fail 'Expected a PostgreSQL custom-format dump.'

project_dir=$root
if [[ -e "$root/.bootstrap" || -L "$root/.bootstrap" ]]; then
  [[ -d "$root/.bootstrap" && ! -L "$root/.bootstrap" && -s "$root/.bootstrap/.stage-token" ]] || fail 'Invalid bootstrap directory.'
  project_dir="$root/.bootstrap"
fi
[[ -s "$project_dir/app.jar" && -s "$project_dir/frontend/dist/index.html" && -s "$project_dir/Caddyfile" && -s "$project_dir/docker-compose.serve.yml" ]] || fail 'Run StageOnly before initial data load.'
compose() {
  docker compose -p sss --project-directory "$project_dir" --env-file "$root/.env" -f "$project_dir/docker-compose.serve.yml" "$@" </dev/null
}
# Never start or recreate a DB here. Use the already running one that will be restored.
id=$(compose ps -q db)
[[ "$id" =~ ^[a-f0-9]{12,64}$ ]] || fail 'Expected exactly one running sss DB; finish StageOnly first.'

has_rows() {
  docker exec -i "$id" sh -ec 'export PGPASSWORD="$POSTGRES_PASSWORD"; exec psql -XqAt --no-password -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
BEGIN READ ONLY;
DO $check$
DECLARE
    item record;
    found_rows boolean;
BEGIN
    PERFORM set_config('sss.restore_has_rows', 'no', true);
    FOR item IN
        SELECT n.nspname, c.relname, c.relkind
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE c.relkind IN ('r','p','m','f')
          AND n.nspname <> 'information_schema' AND n.nspname !~ '^pg_'
          AND NOT EXISTS (
              SELECT FROM pg_depend d
              WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid
                AND d.refclassid = 'pg_extension'::regclass AND d.deptype = 'e'
          )
    LOOP
        -- Fail closed without querying an external data source.
        IF item.relkind = 'f' THEN
            RAISE EXCEPTION 'Cannot classify a target containing foreign tables';
        END IF;
        EXECUTE format('SELECT EXISTS (SELECT FROM %I.%I LIMIT 1)', item.nspname, item.relname) INTO found_rows;
        IF found_rows THEN
            PERFORM set_config('sss.restore_has_rows', 'yes', true);
            EXIT;
        END IF;
    END LOOP;
END
$check$;
SELECT current_setting('sss.restore_has_rows');
COMMIT;
SQL
}
check_target() {
  target_state=$(has_rows) || fail 'Cannot verify whether the target DB is empty.'
  [[ "$target_state" == yes || "$target_state" == no ]] || fail 'Unexpected target DB check result.'
  if [[ "$target_state" == yes && "$overwrite" == 0 ]]; then
    fail 'Target has data. Restore refused. An unmanaged target requires explicit -ConfirmOverwrite and a successful pre-restore backup.'
  fi
}
check_target
mkdir -p -m 700 -- "$root/backups"
exec 9> "$root/backups/.backup.lock"
flock -n 9 || fail 'A DB backup is running. Retry after it completes.'
paused=1
compose stop app caddy
# Recheck after stopping the normal application writer; do not run ad-hoc writes during maintenance.
check_target
if [[ "$target_state" == yes ]]; then
  backup_dir="$root/backups/restore"
  mkdir -p -m 700 -- "$backup_dir"
  backup_partial=$(mktemp -- "$backup_dir/.dump.XXXXXXXX")
  docker exec "$id" sh -ec '
    export PGPASSWORD="$POSTGRES_PASSWORD"
    exec nice -n 10 ionice -c 3 pg_dump -Fc --no-password -U "$POSTGRES_USER" -d "$POSTGRES_DB"
  ' > "$backup_partial" || fail 'Pre-restore DB backup failed; no restore performed.'
  [[ $(head -c 5 -- "$backup_partial") == PGDMP ]] || fail 'Pre-restore backup is not a valid custom dump; no restore performed.'
  backup="$(date '+%Y%m%dT%H%M%S%N')-$run_id.dump"
  mv -T -- "$backup_partial" "$backup_dir/sss-pre-restore-$backup"
  backup_partial=''
  printf 'Pre-restore backup saved: backups/restore/sss-pre-restore-%s\n' "$backup"
fi

docker exec -i "$id" sh -ec '
  export PGPASSWORD="$POSTGRES_PASSWORD"
  exec pg_restore --no-password -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists --no-owner --no-acl --exit-on-error --single-transaction
' < "$archive"
compose up -d --no-deps --wait --wait-timeout 300 app
compose up -d --no-deps --wait --wait-timeout 60 caddy
paused=0
echo 'Restore complete. Verify the public home and DB health before opening service.'
