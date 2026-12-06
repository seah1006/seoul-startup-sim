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
bootstrap="$root/.bootstrap"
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

# Under the release lock, any exact-pattern scratch from a dead invocation is orphaned.
find "$releases" -mindepth 1 -maxdepth 1 -type d -name '.incoming.????????' -exec rm -rf -- {} +
find "$root" -mindepth 1 -maxdepth 1 -type f -name '.current.????????' -delete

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
  [[ -z "$active" ]] || fail 'StageOnly is not allowed on a managed server.'
  for path in app.jar frontend docker-compose.serve.yml Caddyfile; do
    [[ ! -e "$root/$path" && ! -L "$root/$path" ]] || fail 'StageOnly refuses an existing root deployment.'
  done
  if [[ -e "$bootstrap" || -L "$bootstrap" ]]; then
    release_ok "$bootstrap" || fail 'Invalid bootstrap directory; inspect before retrying.'
    [[ -f "$bootstrap/.stage-token" && -f "$bootstrap/.stage-commit" && -f "$bootstrap/.stage-volume.yml" &&
       $(<"$bootstrap/.stage-commit") == "$requested" ]] || fail 'Resume StageOnly with the original commit.'
    token=$(<"$bootstrap/.stage-token")
    [[ "$token" =~ ^[a-f0-9]{32}$ ]] || fail 'Invalid bootstrap token.'
    stage_dir=$bootstrap
    extra=(-f "$bootstrap/.stage-volume.yml")
  else
    token=${archive##*/sss-deploy-}
    token=${token%.tgz}
    stage_dir=$staging
    extra=()
  fi

  # Take the real name from the resolved service mount, not a project/name concatenation.
  volume_spec=$(compose_at "$stage_dir" "${extra[@]}" config --format json | python3 -c '
import json, re, sys
config = json.load(sys.stdin)
mounts = [m for m in config["services"]["db"]["volumes"] if m["target"] == "/var/lib/postgresql/data"]
if len(mounts) != 1 or mounts[0]["type"] != "volume":
    sys.exit("Expected one named volume for the db data mount.")
key = mounts[0]["source"]
volume = config["volumes"][key]
if volume.get("external") or not all(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", x) for x in (key, volume["name"])):
    sys.exit("Refusing external or invalid DB volume configuration.")
print(key, volume["name"])
') || fail 'Cannot resolve the Compose DB volume; no files moved.'
  read -r volume_key volume_name <<< "$volume_spec"
  volumes=$(docker volume ls --format '{{.Name}}') || fail 'Cannot verify existing Docker volumes; no files moved.'
  existing=$(compose_at "$stage_dir" "${extra[@]}" ps --all --services)
  if [[ "$stage_dir" == "$bootstrap" ]]; then
    [[ -z "$existing" || "$existing" == db ]] || fail 'Bootstrap already has app/proxy containers; StageOnly is no longer needed.'
    if grep -Fxq -- "$volume_name" <<< "$volumes"; then
      owner=$(docker volume inspect --format '{{index .Labels "io.sss.bootstrap"}}' "$volume_name")
      [[ "$owner" == "$token" ]] || fail "DB volume already exists and does not belong to this bootstrap: $volume_name."
    elif [[ -n "$existing" ]]; then
      fail 'A DB container exists but its expected bootstrap volume is missing.'
    fi
    echo 'Resuming the original bootstrap without replacing files or deleting a DB volume.'
  else
    [[ -z "$existing" ]] || fail 'StageOnly refuses existing sss containers.'
    if grep -Fxq -- "$volume_name" <<< "$volumes"; then
      fail "DB volume already exists: $volume_name. StageOnly did not move deployment files."
    fi
    printf '%s\n' "$token" > "$staging/.stage-token"
    printf '%s\n' "$requested" > "$staging/.stage-commit"
    printf 'volumes:\n  %s:\n    labels:\n      io.sss.bootstrap: "%s"\n' "$volume_key" "$token" > "$staging/.stage-volume.yml"
    mv -T -- "$staging" "$bootstrap"
    staging=''
  fi
  compose_at "$bootstrap" -f "$bootstrap/.stage-volume.yml" up -d --wait --wait-timeout 120 db
  echo 'Fresh installation staged: only DB started. Follow the documented initial data load.'
  exit 0
fi

if [[ -z "$active" ]]; then
  [[ "$mode" == deploy ]] || fail 'No release record yet; run the first managed deployment before rolling back.'
  legacy_source=$root
  if ! release_ok "$legacy_source"; then legacy_source=$bootstrap; fi
  release_ok "$legacy_source" || fail 'Legacy artifacts are incomplete. Start and verify the existing site before switching to managed releases.'
  probe /api/health/db
  probe /
  if [[ -e "$releases/legacy" || -L "$releases/legacy" ]]; then
    release_ok "$releases/legacy" || fail 'Orphan legacy snapshot is invalid; inspect before retrying.'
    for path in app.jar docker-compose.serve.yml Caddyfile; do
      cmp -s -- "$legacy_source/$path" "$releases/legacy/$path" || fail 'Orphan legacy snapshot differs from the live files; inspect before retrying.'
    done
    diff -qr -- "$legacy_source/frontend/dist" "$releases/legacy/frontend/dist" > /dev/null || fail 'Orphan legacy frontend differs from the live files; inspect before retrying.'
    echo 'Reusing the verified matching legacy snapshot from the previous attempt.'
  else
    legacy_tmp="$staging/.legacy"
    mkdir -p -- "$legacy_tmp/frontend"
    cp -aL -- "$legacy_source/app.jar" "$legacy_source/docker-compose.serve.yml" "$legacy_source/Caddyfile" "$legacy_tmp/"
    cp -aL -- "$legacy_source/frontend/dist" "$legacy_tmp/frontend/"
    compose_at "$legacy_tmp" config --quiet
    mv -T -- "$legacy_tmp" "$releases/legacy"
  fi
  write_state legacy '' || fail 'Could not record legacy release; no services changed. Retry after fixing the record write.'
  active=legacy
  echo 'Legacy app/dist/Compose/Caddy snapshot saved; original files left alone.'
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
  installed=$target
  mv -T -- "$staging" "$releases/$target"
  staging=''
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
