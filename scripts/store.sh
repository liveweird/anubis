#!/usr/bin/env bash
# The history store's container (DESIGN.md §10.2, M3-1; `.claude/docs/persistence.md` "Running the store"): the Postgres of
# `ops/postgres/compose.yaml`, on 127.0.0.1:5441.
#
#   scripts/store.sh up        start the container and wait until it is healthy
#   scripts/store.sh status    the container's state
#   scripts/store.sh down      stop and remove the container; the data volume stays (no subcommand removes it)
#
# The password is the family's committed literal (`POSTGRES_PASSWORD: anubis` in the compose file, `PostgresStore.LOCAL_PASSWORD` in
# the CLI): the loopback publishing of the port is the boundary. This script makes no file and reads none. Overrides:
# ANUBIS_STORE_PROJECT (the compose project, default anubis; a throwaway of a live check uses its own project and port) and
# ANUBIS_STORE_PORT (5441).
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
project="${ANUBIS_STORE_PROJECT:-anubis}"
compose_file="$root/ops/postgres/compose.yaml"
export ANUBIS_STORE_PORT="${ANUBIS_STORE_PORT:-5441}"

die() {
  echo "store: $*" >&2
  exit 1
}

usage() {
  echo "usage: scripts/store.sh up | status | down" >&2
  exit 2
}

need_docker() {
  command -v docker > /dev/null 2>&1 || die "docker is not on the PATH"
}

compose() {
  docker compose -p "$project" -f "$compose_file" "$@"
}

up() {
  need_docker
  compose up -d --wait
  echo "store: up on 127.0.0.1:$ANUBIS_STORE_PORT (project $project)"
}

status() {
  need_docker
  compose ps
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
