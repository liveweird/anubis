#!/usr/bin/env bash
# The history store's container (DESIGN.md §10.2, M3-1; `.claude/docs/persistence.md` "Running the store"): the Postgres of
# `ops/postgres/compose.yaml`, on 127.0.0.1:5441.
#
#   scripts/store.sh up        make the password file when absent, start the container and wait until it is healthy
#   scripts/store.sh status    the container's state, and whether the password file exists
#   scripts/store.sh down      stop and remove the container; the data volume stays (no subcommand removes it)
#
# The password is read from a 0600 file, made by `up` (`openssl rand -hex 24`) and never printed; the container gets it as a
# read-only mounted FILE (POSTGRES_PASSWORD_FILE), so it is in no environment, no command line and no `docker inspect`. Overrides: ANUBIS_STORE_PROJECT (the compose project, default anubis; a throwaway
# of a live check uses its own project, port and password file), ANUBIS_STORE_PORT (5441), ANUBIS_STORE_PASSWORD_FILE
# (~/.config/anubis/store.password).
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
project="${ANUBIS_STORE_PROJECT:-anubis}"
password_file="${ANUBIS_STORE_PASSWORD_FILE:-$HOME/.config/anubis/store.password}"
compose_file="$root/ops/postgres/compose.yaml"
export ANUBIS_STORE_PORT="${ANUBIS_STORE_PORT:-5441}"

die() {
  echo "store: $*" >&2
  exit 1
}

# The compose file mounts the password file by path: a relative one would be read against the compose file's directory.
case "$password_file" in
  /*) ;;
  *) die "ANUBIS_STORE_PASSWORD_FILE must be an absolute path" ;;
esac

usage() {
  echo "usage: scripts/store.sh up | status | down" >&2
  exit 2
}

need_docker() {
  command -v docker > /dev/null 2>&1 || die "docker is not on the PATH"
}

# Makes the password file when it is absent: mode 0600 from the first byte (umask 077), the value never echoed.
# Published with ln, which refuses an existing target, so two `up` at once never swap the password under a starting container.
ensure_password_file() {
  [ ! -e "$password_file" ] || return 0
  command -v openssl > /dev/null 2>&1 || die "openssl is needed to make $password_file"
  local dir
  dir="$(dirname "$password_file")"
  if [ ! -d "$dir" ]; then
    (
      umask 077
      mkdir -p "$dir"
    ) || die "could not make $dir"
    chmod 700 "$dir"
  fi
  local fresh="$password_file.new.$$"
  (
    umask 077
    openssl rand -hex 24 > "$fresh"
  ) || die "could not make $password_file"
  if ln "$fresh" "$password_file" 2> /dev/null; then
    echo "store: made the password file $password_file"
  fi
  rm -f "$fresh"
}

# Runs compose for the project, the password file mounted into the container (an absolute path: a relative one would be read against
# the compose file's directory). The path is no secret, so `status` and `down` need no password file to exist.
compose() {
  if [ -e "$password_file" ]; then
    [ -f "$password_file" ] || die "$password_file is not a regular file"
    # A new password would not open a volume made with the old one, so removing the file is only for a store never started.
    [ -n "$(< "$password_file")" ] || die "$password_file is empty: put the store's password back (no volume yet: remove it, then up)"
  fi
  ANUBIS_STORE_PASSWORD_HOST_FILE="$password_file" docker compose -p "$project" -f "$compose_file" "$@"
}

up() {
  need_docker
  ensure_password_file
  compose up -d --wait
  echo "store: up on 127.0.0.1:$ANUBIS_STORE_PORT (project $project)"
}

status() {
  need_docker
  local state=0
  compose ps || state=$?
  if [ -f "$password_file" ]; then
    echo "password file: $password_file (present)"
  else
    echo "password file: $password_file (missing: scripts/store.sh up)"
  fi
  return "$state"
}

# No -v: the data volume is the history, and nothing here removes it.
down() {
  need_docker
  compose down
  echo "store: down (project $project); the data volume is kept"
}

[ "$#" -eq 1 ] || usage
case "$1" in
  up) up ;;
  status) status ;;
  down) down ;;
  *) usage ;;
esac
