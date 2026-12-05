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
  printf '%s\n' '30 4 * * * /bin/bash "$HOME/sss/backup_server.sh" # sss-db-backup'
} | crontab -
crontab -l
