#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

if [[ "$(timedatectl show --property=Timezone --value)" != Asia/Seoul ]]; then
  echo 'Expected server timezone Asia/Seoul; see docs/DEPLOY.md.' >&2
  exit 1
fi
if [[ ! -r "$HOME/sss/backup_server.sh" ]]; then
  echo 'Missing ~/sss/backup_server.sh.' >&2
  exit 1
fi

mode=${SSS_BACKUP_MODE:-container}
case "$mode" in
  container|sidecar) ;;
  *) echo 'Invalid backup mode: use container or sidecar.' >&2; exit 2 ;;
esac

current=$(mktemp)
errors=$(mktemp)
trap 'rm -f -- "$current" "$errors"' EXIT
if ! crontab -l > "$current" 2> "$errors"; then
  if ! grep -q '^no crontab for ' "$errors"; then
    cat "$errors" >&2
    exit 1
  fi
fi
# Remove only the job this installer owns, preserving all other entries.
{
  sed '/ # sss-db-backup$/d' "$current"
  printf '30 4 * * * SSS_BACKUP_MODE=%s /bin/bash "$HOME/sss/backup_server.sh" # sss-db-backup\n' "$mode"
} | crontab -
crontab -l
