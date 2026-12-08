#!/usr/bin/env bash
set -euo pipefail
umask 077
export LC_ALL=C

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
exec 9>.healthcheck.lock
flock -n 9 || exit 0
# 배포가 의도적으로 멈춘 앱을 점검이 다시 시작하지 않도록 같은 잠금을 사용한다.
exec 8>.release.lock
flock -n 8 || exit 0
log=healthcheck.log
if [[ -f "$log" && $(wc -c < "$log") -gt 1048576 ]]; then
  rotated=$(mktemp .healthcheck-log.XXXXXX)
  trap 'rm -f -- "$rotated"' EXIT
  tail -n 1000 -- "$log" > "$rotated"
  mv -- "$rotated" "$log"
fi
note() { printf '%s %s\n' "$(date -Is)" "$1" >> "$log"; }

if ! app=$(timeout 10s docker ps -q --filter status=running --filter label=com.docker.compose.project=sss --filter label=com.docker.compose.service=app 2>/dev/null) || [[ ! "$app" =~ ^[a-f0-9]+$ ]]; then
  note 'FAILED: app container unavailable'
  exit 1
fi
probe() {
  timeout 10s docker exec "$app" bash -ec '
    exec 3<>"/dev/tcp/127.0.0.1/$1"
    printf "GET %s HTTP/1.0\r\nHost: localhost\r\n\r\n" "$2" >&3
    read -r protocol status rest <&3
    [[ $protocol == HTTP/* && $status == 200 ]]
  ' bash "$1" "$2" >/dev/null 2>&1
}

db_ok=0
if probe 8080 /api/health/db; then
  db_ok=1
else
  note 'FAILED: /api/health/db did not return 200 (no restart on DB probe failure)'
fi
if ! test_command=$(timeout 10s docker inspect --format '{{json .Config.Healthcheck.Test}}' "$app" 2>/dev/null); then
  note '실패: Docker 상태 검사 명령을 읽지 못했습니다. 재시작하지 않습니다.'
  exit 1
fi
if [[ "$test_command" != *liveness* ]]; then
  note '관측: liveness 검사 없는 앱입니다. DB 응답만 확인했고 재시작하지 않습니다.'
  if [[ "$db_ok" == 1 ]]; then exit 0; fi
  exit 1
fi
if probe 8081 /actuator/health/liveness; then
  if [[ "$db_ok" == 1 ]]; then exit 0; fi
  exit 1
fi
note 'FAILED: /actuator/health/liveness did not return 200'
if ! status=$(timeout 10s docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{end}}' "$app" 2>/dev/null); then
  note 'FAILED: could not read Docker health state'
  exit 1
fi
if [[ "$status" == unhealthy ]]; then
  if timeout 45s docker restart "$app" >/dev/null 2>&1; then
    note 'RESTARTED: unhealthy app container'
  else
    note 'FAILED: could not restart unhealthy app container'
  fi
fi
# 이번 점검은 재시작 명령 성공 여부와 관계없이 실패다. 다음 점검이 복구를 검증한다.
exit 1
