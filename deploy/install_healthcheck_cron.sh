#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

if [[ ! -r "$HOME/sss/healthcheck.sh" ]]; then
  echo 'Missing ~/sss/healthcheck.sh.' >&2
  exit 1
fi
current=$(mktemp)
errors=$(mktemp)
trap 'rm -f -- "$current" "$errors"' EXIT
if ! crontab -l > "$current" 2> "$errors" && ! grep -q '^no crontab for ' "$errors"; then
  cat "$errors" >&2
  exit 1
fi
{
  sed '/ # sss-app-healthcheck$/d' "$current"
  printf '%s\n' '*/5 * * * * /bin/bash "$HOME/sss/healthcheck.sh" # sss-app-healthcheck'
} | crontab -
echo 'Installed sss-app-healthcheck in the current user crontab.'
