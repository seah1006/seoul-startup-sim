#!/usr/bin/env bash
# Sent on stdin by the PowerShell entrypoints; also runs unchanged in a local Linux rehearsal.
set -Eeuo pipefail
umask 077
export LC_ALL=C

mode=${1:?missing mode}
remote_dir=${2:?missing server directory}
base_url=${3:?missing public URL}
requested=${4:-}
archive=${5:-}
sha_pattern='^[a-f0-9]{40}$'
id_pattern='^([a-f0-9]{40}|legacy)$'
fail() { printf '%s\n' "$*" >&2; exit 1; }
[[ "$remote_dir" =~ ^[A-Za-z0-9_-]+$ ]] || fail 'Invalid server directory.'
[[ "$base_url" =~ ^https?://[A-Za-z0-9.-]+(:[0-9]{1,5})?$ ]] || fail 'Invalid probe URL.'
case "$mode" in
  deploy|stage)
    [[ "$requested" =~ $sha_pattern && "$archive" =~ ^/tmp/sss-deploy-[a-f0-9]{32}\.tgz$ ]] || fail 'Invalid release or upload path.'
    ;;
  rollback)
    [[ -z "$archive" && ( -z "$requested" || "$requested" =~ $id_pattern ) ]] || fail 'Invalid rollback target.'
    ;;
  *) fail 'Unknown release operation.' ;;
esac

root="$HOME/$remote_dir"
releases="$root/releases"
state="$root/current"
staging=''
active=''
previous=''
installed=''
recover=0
state_tmp=''

compose_at() {
  local dir=$1
  shift
  docker compose -p sss --project-directory "$dir" --env-file "$root/.env" -f "$dir/docker-compose.serve.yml" "$@" </dev/null
}
release_ok() {
  local dir=$1
  [[ -d "$dir" && ! -L "$dir" && -s "$dir/app.jar" && -s "$dir/frontend/dist/index.html" &&
     -s "$dir/docker-compose.serve.yml" && -s "$dir/Caddyfile" ]]
}
probe() {
  local path=$1 attempt status
  for ((attempt=1; attempt<=12; attempt++)); do
    if status=$(curl --silent --show-error --output /dev/null --write-out '%{http_code}' --max-time 5 "$base_url$path") && [[ "$status" == 200 ]]; then
      printf 'HTTP 200: %s%s\n' "$base_url" "$path"
      return 0
    fi
    if (( attempt < 12 )); then sleep 5; fi
  done
  printf 'HTTP probe failed: %s%s (last status=%s)\n' "$base_url" "$path" "${status:-unknown}" >&2
  return 1
}
activate() {
  local id=$1 dir="$releases/$1" logs
  release_ok "$dir" || return 1
  printf 'Starting release %s (DB container and volume unchanged)\n' "$id"
  # No --remove-orphans/down and no dependencies: this never recreates db.
  compose_at "$dir" up -d --no-deps --force-recreate --wait --wait-timeout 300 app || return 1
  compose_at "$dir" up -d --no-deps --force-recreate --wait --wait-timeout 60 caddy || return 1
  logs=$(compose_at "$dir" logs --no-color --tail=300 app) || return 1
  # Do not echo the full production app log or resolved Compose config.
  grep -Eq 'Started StartupSimApplication in ' <<< "$logs" || { echo 'Spring Boot startup log was not found.' >&2; return 1; }
  echo 'Spring Boot startup log confirmed.'
  probe /api/health/db && probe /
}
write_state() {
  state_tmp=$(mktemp -- "$root/.current.XXXXXXXX") || return 1
  printf '%s\n%s\n' "$1" "$2" > "$state_tmp" && mv -fT -- "$state_tmp" "$state"
}
finish() {
  local rc=$?
  trap - EXIT HUP INT TERM
  set +e
  if (( rc != 0 && recover )); then
    echo 'WARNING: Reverting app, frontend and deployment config only. Flyway changes and DB data are NOT reverted.' >&2
    if activate "$active"; then
      echo "Rollback verified: $active. Original operation still failed." >&2
      if [[ -n "$installed" ]]; then rm -rf -- "$releases/$installed"; fi
    else
      echo "CRITICAL: Automatic rollback to $active did not verify. Inspect app/Caddy and DB schema; both releases were retained. The current record is the last verified release, not necessarily what is now running." >&2
    fi
  elif (( rc != 0 )) && [[ -n "$installed" ]]; then
    rm -rf -- "$releases/$installed"
  fi
  if [[ -n "$staging" ]]; then rm -rf -- "$staging"; fi
  if [[ -n "$state_tmp" ]]; then rm -f -- "$state_tmp"; fi
  if [[ -n "$archive" ]]; then rm -f -- "$archive"; fi
  exit "$rc"
}
trap finish EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

cd -- "$root" || fail 'Server directory is missing. Provision it and its .env first.'
[[ -f "$root/.env" && -r "$root/.env" ]] || fail 'Server .env is missing or unreadable.'
exec 8> "$root/.release.lock"
flock -n 8 || fail 'Another release operation is running.'
mkdir -p -- "$releases"
[[ ! -L "$releases" ]] || fail 'The releases directory must not be a symlink.'

if [[ -e "$state" || -L "$state" ]]; then
  [[ -f "$state" && ! -L "$state" ]] || fail 'Invalid current release record.'
  mapfile -t records < "$state"
  (( ${#records[@]} == 2 )) || fail 'Invalid current release record.'
  active=${records[0]}
  previous=${records[1]}
  [[ "$active" =~ $id_pattern && ( -z "$previous" || "$previous" =~ $id_pattern ) ]] || fail 'Invalid current or previous release ID.'
  release_ok "$releases/$active" || fail "Current release files are missing: $active."
fi

if [[ "$mode" == deploy || "$mode" == stage ]]; then
  [[ -f "$archive" && ! -L "$archive" ]] || fail 'Upload is missing or invalid.'
  staging=$(mktemp -d -- "$releases/.incoming.XXXXXXXX")
  tar -xzf "$archive" --no-same-owner -C "$staging"
  release_ok "$staging" || fail 'Release bundle is incomplete.'
  [[ -s "$staging/backup_server.sh" ]] || fail 'Backup script missing from bundle.'
  compose_at "$staging" config --quiet
fi

if [[ "$mode" == stage ]]; then
  # Do not replace a live legacy deployment. The existing load_data.ps1 uses these root paths.
  [[ -z "$active" && ! -e "$root/app.jar" && ! -e "$root/frontend" && ! -e "$root/docker-compose.serve.yml" && ! -e "$root/Caddyfile" ]] ||
    fail 'StageOnly is only for a fresh server. Do not run load_data.ps1 on a live deployment.'
  existing=$(compose_at "$staging" ps --all --quiet)
  [[ -z "$existing" ]] || fail 'StageOnly refuses existing sss containers.'
  for path in app.jar frontend docker-compose.serve.yml Caddyfile; do mv -- "$staging/$path" "$root/$path"; done
  compose_at "$root" up -d --wait --wait-timeout 120 db
  echo 'Fresh installation staged: only DB started. Follow the documented initial data load.'
  exit 0
fi

if [[ -z "$active" ]]; then
  [[ "$mode" == deploy ]] || fail 'No release record yet; run the first managed deployment before rolling back.'
  release_ok "$root" || fail 'Legacy artifacts are incomplete. Start and verify the existing site before switching to managed releases.'
  [[ ! -e "$releases/legacy" && ! -L "$releases/legacy" ]] || fail 'Legacy snapshot already exists without a current record; inspect it before retrying.'
  probe /api/health/db
  probe /
  legacy_tmp="$staging/.legacy"
  mkdir -p -- "$legacy_tmp/frontend"
  cp -aL -- "$root/app.jar" "$root/docker-compose.serve.yml" "$root/Caddyfile" "$legacy_tmp/"
  cp -aL -- "$root/frontend/dist" "$legacy_tmp/frontend/"
  compose_at "$legacy_tmp" config --quiet
  mv -T -- "$legacy_tmp" "$releases/legacy"
  if ! write_state legacy ''; then
    rm -rf -- "$releases/legacy"
    fail 'Could not record legacy release; no services changed.'
  fi
  active=legacy
  echo 'Legacy app/dist/Compose/Caddy snapshot saved; original root files left alone.'
fi

if [[ "$mode" == rollback ]]; then
  target=${requested:-$previous}
  [[ -n "$target" ]] || fail 'No previous release. Supply a retained release ID.'
  release_ok "$releases/$target" || fail "Release is not retained or is incomplete: $target."
  compose_at "$releases/$target" config --quiet
  echo 'WARNING: Manual rollback changes app, frontend and deployment config only. DB schema and data are NOT reverted.' >&2
else
  target=$requested
  [[ ! -e "$releases/$target" && ! -L "$releases/$target" ]] || fail "Release $target already exists. Use rollback_server.ps1 to activate an existing release."
  if ! SSS_DEPLOY_ROOT="$root" bash "$staging/backup_server.sh" --deploy "$target"; then
    fail 'Pre-deploy DB backup failed. Check backups/backup.log; no services changed.'
  fi
  mv -T -- "$staging" "$releases/$target"
  staging=''
  installed=$target
fi

recover=1
activate "$target" || fail "Release verification failed: $target."
if [[ "$active" != "$target" ]]; then
  write_state "$target" "$active"
  previous=$active
fi
recover=0
printf 'Current release: %s; previous: %s\n' "$target" "${previous:-(none)}"

prune() {
  local listing id kept=0
  listing=$(find "$releases" -mindepth 1 -maxdepth 1 -type d -printf '%T@ %f\n' | sort -nr) || return 1
  [[ -z "$previous" ]] && kept=1 || kept=2
  while read -r _ id; do
    [[ "$id" =~ $id_pattern && "$id" != "$target" && "$id" != "$previous" ]] || continue
    if (( kept < 3 )); then
      kept=$((kept+1))
    else
      rm -rf -- "$releases/$id" || return 1
    fi
  done <<< "$listing"
}
prune || echo 'WARNING: Release cleanup failed; inspect disk space and retention.' >&2
