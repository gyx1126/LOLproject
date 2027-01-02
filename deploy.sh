#!/bin/sh
set -eu
cd "$(dirname "$0")"
mode=${1:-lite}
action=${2:-up}
prefix=${REPLAY_STACK:-league-replay}
case "$mode" in
  lite) set -- -p "$prefix-lite" -f compose.yaml ;;
  full)
    credentials=${REPLAY_ENV_FILE:-.env.full}
    if [ ! -f "$credentials" ]; then
      [ "$action" = up ] || { echo 'Missing .env.full' >&2; exit 1; }
      umask 077
      (set -C; for key in DB_PASS ROOT_PASS CACHE_PASS QUEUE_PASS; do
        value=$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')
        [ "${#value}" = 48 ] || exit 1
        printf '%s=%s\n' "$key" "$value"
      done >"$credentials")
    fi
    set -- -p "$prefix-full" --env-file "$credentials" -f compose.yaml -f compose.full.yaml ;;
  *) echo 'Use lite or full' >&2; exit 1 ;;
esac
case "$action" in
  up) docker compose "$@" up --build -d --wait --wait-timeout 240 ;;
  down|ps|logs) docker compose "$@" "$action" ;;
  *) echo 'Use up, down, ps or logs' >&2; exit 1 ;;
esac
