#!/usr/bin/env bash
set -euo pipefail
umask 077
export LC_ALL=C

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
exec 9>.healthcheck.lock
flock -n 9 || exit 0
log=healthcheck.log
if [[ -f "$log" && $(wc -c < "$log") -gt 1048576 ]]; then
  rotated=$(mktemp .healthcheck-log.XXXXXX)
  trap 'rm -f -- "$rotated"' EXIT
  tail -n 1000 -- "$log" > "$rotated"
  mv -- "$rotated" "$log"
fi
note() { printf '%s %s\n' "$(date -Is)" "$1" >> "$log"; }

if ! app=$(timeout 10s docker compose -p sss -f docker-compose.serve.yml ps -q app 2>/dev/null) || [[ -z "$app" ]]; then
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
