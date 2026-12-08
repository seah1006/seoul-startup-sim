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
[[ "$base_url" =~ ^(https?)://([A-Za-z0-9.-]+)(:([0-9]{1,5}))?$ ]] || fail 'Invalid probe URL.'
probe_scheme=${BASH_REMATCH[1]}
probe_host=${BASH_REMATCH[2]}
probe_port=${BASH_REMATCH[4]}
if [[ -z "$probe_port" ]]; then
  if [[ "$probe_scheme" == https ]]; then probe_port=443; else probe_port=80; fi
else
  probe_port=$((10#$probe_port))
  (( probe_port >= 1 && probe_port <= 65535 )) || fail 'Invalid probe port.'
fi
# 루프백 주소는 임의 지정. URL의 Host와 TLS SNI는 유지하고 이 서버의 Caddy에 연결한다.
probe_curl=(curl -q --silent --show-error --noproxy '*' --resolve "$probe_host:$probe_port:127.0.0.1" --max-time 5)
extra_urls=("${@:6}")
extra_resolves=()
extra_was_healthy=()
# SSH 셸과 curl에서 안전한 호스트·포트·경로만 허용한다. URL 쿼리와 인증 정보는 받지 않는다.
extra_pattern='^(https?)://([A-Za-z0-9][A-Za-z0-9.-]*)(:([0-9]{1,5}))?(/[A-Za-z0-9._~/%+-]*)?$'
for url in "${extra_urls[@]}"; do
  [[ "$url" =~ $extra_pattern ]] || fail '추가 헬스 확인 URL 형식이 올바르지 않습니다.'
  scheme=${BASH_REMATCH[1]} host=${BASH_REMATCH[2]} port=${BASH_REMATCH[4]}
  if [[ -z "$port" ]]; then
    if [[ "$scheme" == https ]]; then port=443; else port=80; fi
  else
    port=$((10#$port))
    (( port >= 1 && port <= 65535 )) || fail '추가 헬스 확인 URL 포트는 1~65535여야 합니다.'
  fi
  extra_resolves+=("$host:$port:127.0.0.1")
done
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
target=''
running_release=''
paused_app=''
paused_release=''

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
# HTTP 확인 횟수와 재시도 간격은 임의 지정. 전환 전 추가 URL은 짧게 확인한다.
probe_attempts=12
probe_retry_delay=5
extra_baseline_attempts=3
probe() {
  local path=$1 expected=${2:-} attempt status
  for ((attempt=1; attempt<=probe_attempts; attempt++)); do
    if [[ -n "$expected" ]]; then
      # 상태 코드를 본문 뒤에 붙여 한 번에 바이트 단위로 비교한다. SPA 폴백의 200도 거부한다.
      if "${probe_curl[@]}" --write-out '%{http_code}' "$base_url$path" | cmp -s -- - <(printf '%s200' "$expected"); then
        printf 'HTTP 200: %s%s (릴리스 %s 일치)\n' "$base_url" "$path" "$expected"
        return 0
      fi
    elif status=$("${probe_curl[@]}" --output /dev/null --write-out '%{http_code}' "$base_url$path") && [[ "$status" == 200 ]]; then
      printf 'HTTP 200: %s%s\n' "$base_url" "$path"
      return 0
    fi
    if (( attempt < probe_attempts )); then sleep "$probe_retry_delay"; fi
  done
  if [[ -n "$expected" ]]; then
    printf '릴리스 확인 실패: %s%s에서 HTTP 200과 릴리스 %s의 정확한 본문이 필요합니다.\n' "$base_url" "$path" "$expected" >&2
  else
    printf 'HTTP probe failed: %s%s (last status=%s)\n' "$base_url" "$path" "${status:-unknown}" >&2
  fi
  return 1
}
verify_site() {
  # Caddy의 /srv에 마운트되는 dist 안의 파일명은 임의 지정.
  local id=$1 marker="$2/frontend/dist/release-id.txt" expected=$1
  probe /api/health/db && probe / || return 1
  if [[ ! -e "$marker" && ! -L "$marker" ]]; then
    printf '경고: 릴리스 %s에는 식별자 파일이 없어 프런트 릴리스 대조만 생략합니다.\n' "$id" >&2
    return 0
  fi
  [[ -f "$marker" && ! -L "$marker" && -r "$marker" ]] || return 1
  # 최초 설치 번들의 사본도 legacy로 보관하므로, 이 경우 실제 SHA는 사본의 표식을 따른다.
  if [[ "$id" == legacy ]]; then expected=$(<"$marker"); fi
  [[ "$expected" =~ $sha_pattern ]] && cmp -s -- "$marker" <(printf '%s' "$expected") || return 1
  probe /release-id.txt "$expected"
}
extra_status() {
  local i=$1 attempts=$2 attempt status
  for ((attempt=1; attempt<=attempts; attempt++)); do
    if status=$(curl -q --silent --noproxy '*' --resolve "${extra_resolves[$i]}" --max-time 5 \
      --output /dev/null --write-out '%{http_code}' "${extra_urls[$i]}") && [[ "$status" == 200 ]]; then
      return 0
    fi
    if (( attempt < attempts )); then sleep "$probe_retry_delay"; fi
  done
  printf '%s' "$status"
  return 1
}
record_extra_probes() {
  local i status
  for i in "${!extra_urls[@]}"; do
    if status=$(extra_status "$i" "$extra_baseline_attempts"); then
      extra_was_healthy[$i]=1
      printf '전환 전 공유 프록시 HTTP 200: %s\n' "${extra_urls[$i]}"
    else
      extra_was_healthy[$i]=0
      printf '경고: 전환 전부터 공유 프록시 응답이 HTTP 200이 아닙니다: %s (%s)\n' "${extra_urls[$i]}" "${status:-확인 실패}" >&2
    fi
  done
}
verify_extra_probes() {
  local i status failed=0
  for i in "${!extra_urls[@]}"; do
    if status=$(extra_status "$i" "$probe_attempts"); then
      printf '전환 후 공유 프록시 HTTP 200: %s\n' "${extra_urls[$i]}"
    elif [[ "${extra_was_healthy[$i]}" == 1 ]]; then
      printf '공유 프록시 검증 실패: %s (%s, 전환 전 HTTP 200)\n' "${extra_urls[$i]}" "${status:-확인 실패}" >&2
      failed=1
    else
      printf '경고: 전환 전후 모두 공유 프록시 응답이 HTTP 200이 아닙니다: %s (%s)\n' "${extra_urls[$i]}" "${status:-확인 실패}" >&2
    fi
  done
  return "$failed"
}
rollback_count() {
  # 비밀번호 등은 컨테이너 안에 둔다. 접속·쿼리 제한 각 5초는 임의 지정.
  compose_at "$1" exec -T db sh -ec '
    PGCONNECT_TIMEOUT=5 PGOPTIONS="-c default_transaction_read_only=on -c statement_timeout=5000" \
      exec psql -X -w -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -tAc "$1"
  ' sh "$2" 2>/dev/null
}
rollback_allowed() {
  local id=$1 dir="$releases/$1" has_column count
  if has_column=$(rollback_count "$dir" "SELECT count(*) FROM pg_catalog.pg_attribute WHERE attrelid = 'public.users'::regclass AND attname = 'kakao_id' AND attnum > 0 AND NOT attisdropped"); then
    if [[ "$has_column" == 0 ]]; then return 0; fi
    if [[ "$has_column" == 1 ]] && count=$(rollback_count "$dir" "SELECT count(*) FROM public.users WHERE kakao_id IS NOT NULL AND deleted_at IS NULL AND role = 'MEMBER'"); then
      if [[ "$count" == 0 ]]; then return 0; fi
      if [[ "$count" =~ ^[1-9][0-9]*$ ]]; then
        printf '롤백 거부: 활성 카카오 연결 회원 %s명이 있습니다. 릴리스 %s에서 탈퇴하면 카카오 ID가 남아 재가입이 막힐 수 있습니다. 카카오 로그인 호환 패치로 전진 복구하세요.\n' "$count" "$id" >&2
        return 1
      fi
    fi
  fi
  printf '롤백 거부: 릴리스 %s의 카카오 로그인 DB 호환성을 확인하지 못했습니다. DB를 점검하고 카카오 로그인 호환 패치로 전진 복구하세요.\n' "$id" >&2
  return 1
}
prepare_rollback() {
  local id=$1 dir="$releases/$1" app previous_dir
  # 기능 표식 파일명과 값은 임의 지정. 지원 릴리스로 돌아갈 때는 앱을 미리 멈추지 않는다.
  if [[ -f "$dir/release-features" ]] && grep -Fxq kakao-login "$dir/release-features"; then return 0; fi
  # 앱을 먼저 멈춰 검사 이후 신규 연결·가입을 막는다. stop은 app에만 적용된다.
  if ! app=$(compose_at "$dir" ps --status running --status restarting -q app) || [[ -n "$app" && ! "$app" =~ ^[a-f0-9]+$ ]]; then
    echo '롤백 거부: 실행 중인 앱 컨테이너를 하나로 특정하지 못했습니다.' >&2
    return 1
  fi
  if [[ -n "$app" ]]; then
    paused_release=$running_release
    # 자동 복구에서는 대상 앱 기동이 실패해 전환 전 앱이 남았을 수 있다.
    previous_dir=$(docker inspect --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' "$app") || return 1
    if [[ "$previous_dir" == "$releases/$active" ||
          ( "$active" == legacy && ( "$previous_dir" == "$root" || "$previous_dir" == "$bootstrap" ) ) ]]; then
      paused_release=$active
    fi
    paused_app=$app
    compose_at "$dir" stop app || { echo '롤백 거부: 앱을 멈추지 못했습니다.' >&2; return 1; }
  fi
  rollback_allowed "$id"
}
resume_paused_app() {
  [[ -n "$paused_app" ]] || return 0
  # 중지했던 동일 컨테이너만 시작한다. 이미지나 DB·Caddy는 바꾸지 않는다.
  if ! docker inspect --type container "$paused_app" >/dev/null 2>&1; then
    printf '경고: 중지했던 앱(%s) 컨테이너가 없거나 확인할 수 없어 재시작하지 못했습니다.\n' "$paused_release" >&2
  elif docker start "$paused_app" >/dev/null; then
    running_release=$paused_release
    if verify_site "$paused_release" "$releases/$paused_release"; then
      printf '경고: 전환 전 앱 상태를 복원하고 확인했습니다: %s\n' "$paused_release" >&2
    else
      printf 'CRITICAL: 중지했던 앱(%s)은 다시 시작했지만 기존 사이트를 확인하지 못했습니다. 앱과 Caddy 상태를 점검하세요.\n' "$paused_release" >&2
    fi
  else
    printf 'CRITICAL: 중지했던 앱(%s)을 다시 시작하지 못했습니다. 앱과 Caddy 상태를 점검하세요.\n' "$paused_release" >&2
  fi
}
activate() {
  local id=$1 dir="$releases/$1" logs failed=0
  running_release=$id
  release_ok "$dir" || return 1
  printf 'Starting release %s (DB container and volume unchanged)\n' "$id"
  # No --remove-orphans/down and no dependencies: this never recreates db.
  compose_at "$dir" up -d --no-deps --force-recreate --wait --wait-timeout 300 app || return 1
  compose_at "$dir" up -d --no-deps --force-recreate --wait --wait-timeout 60 caddy || return 1
  logs=$(compose_at "$dir" logs --no-color --tail=300 app) || return 1
  # Do not echo the full production app log or resolved Compose config.
  grep -Eq 'Started StartupSimApplication in ' <<< "$logs" || { echo 'Spring Boot startup log was not found.' >&2; return 1; }
  echo 'Spring Boot startup log confirmed.'
  verify_site "$id" "$dir" || failed=1
  verify_extra_probes || failed=1
  if (( failed == 0 )); then paused_app=''; fi
  return "$failed"
}
write_state() {
  state_tmp=$(mktemp -- "$root/.current.XXXXXXXX") || return 1
  printf '%s\n%s\n' "$1" "$2" > "$state_tmp" && mv -fT -- "$state_tmp" "$state"
}
finish() {
  local rc=$? recorded=''
  trap - EXIT HUP INT TERM
  set +e
  if (( rc != 0 )) && [[ -n "$target" && "$target" != "$active" && -f "$state" && ! -L "$state" ]]; then
    IFS= read -r recorded < "$state"
  fi
  if (( rc != 0 )) && [[ -n "$recorded" && "$recorded" == "$target" ]]; then
    printf '경고: 릴리스 %s 전환이 이미 current에 기록되어 자동 복구와 삭제를 생략합니다.\n' "$target" >&2
  elif (( rc != 0 && recover )); then
    # 수동 전환에서 멈춘 앱은 자동 복구의 새 가드가 ID를 갱신하기 전에 먼저 살린다.
    resume_paused_app
    echo '경고: 자동 복구는 호환성을 확인한 뒤 앱·프런트·배포 설정만 되돌립니다. Flyway 변경과 DB 데이터는 되돌리지 않습니다.' >&2
    if prepare_rollback "$active"; then
      if activate "$active"; then
        echo "Rollback verified: $active. Original operation still failed." >&2
        if [[ -n "$installed" ]]; then rm -rf -- "$releases/$installed"; fi
      else
        resume_paused_app
        echo "CRITICAL: $active 자동 복구 검증 실패. 양쪽 릴리스를 보존했습니다. current는 마지막 검증 기록이므로 실제 앱·Caddy와 DB 스키마를 점검하세요." >&2
      fi
    else
      resume_paused_app
      echo "긴급: $active 자동 복구 거부. 양쪽 릴리스를 보존했습니다. current는 실제 실행 릴리스와 다를 수 있습니다." >&2
    fi
  elif (( rc != 0 )); then
    resume_paused_app
    if [[ -n "$installed" ]]; then rm -rf -- "$releases/$installed"; fi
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
  marker="$staging/frontend/dist/release-id.txt"
  [[ -f "$marker" && ! -L "$marker" ]] && cmp -s -- "$marker" <(printf '%s' "$requested") || fail '릴리스 번들의 프런트 식별자가 요청한 커밋과 일치하지 않습니다.'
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
  verify_site legacy "$legacy_source" || fail '기존 사이트가 이 서버의 Caddy 확인을 통과하지 못했습니다.'
  if [[ -e "$releases/legacy" || -L "$releases/legacy" ]]; then
    release_ok "$releases/legacy" || fail 'Orphan legacy snapshot is invalid; inspect before retrying.'
    for path in app.jar docker-compose.serve.yml Caddyfile; do
      cmp -s -- "$legacy_source/$path" "$releases/legacy/$path" || fail 'Orphan legacy snapshot differs from the live files; inspect before retrying.'
    done
    diff -qr -- "$legacy_source/frontend/dist" "$releases/legacy/frontend/dist" > /dev/null || fail 'Orphan legacy frontend differs from the live files; inspect before retrying.'
    if [[ -e "$legacy_source/release-features" || -e "$releases/legacy/release-features" ]]; then
      cmp -s -- "$legacy_source/release-features" "$releases/legacy/release-features" || fail '남은 레거시 사본의 기능 표식이 기존 배포와 다릅니다.'
    fi
    echo 'Reusing the verified matching legacy snapshot from the previous attempt.'
  else
    legacy_tmp="$staging/.legacy"
    mkdir -p -- "$legacy_tmp/frontend"
    cp -aL -- "$legacy_source/app.jar" "$legacy_source/docker-compose.serve.yml" "$legacy_source/Caddyfile" "$legacy_tmp/"
    cp -aL -- "$legacy_source/frontend/dist" "$legacy_tmp/frontend/"
    if [[ -f "$legacy_source/release-features" ]]; then cp -aL -- "$legacy_source/release-features" "$legacy_tmp/"; fi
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
  record_extra_probes
  running_release=$active
  prepare_rollback "$target" || exit 1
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
  record_extra_probes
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
