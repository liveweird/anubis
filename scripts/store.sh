#!/usr/bin/env bash
# The history store's container (DESIGN.md §10.2, M3-1; `.claude/docs/persistence.md` "Running the store"): the Postgres of
# `ops/postgres/compose.yaml`, on 127.0.0.1:5441.
#
#   scripts/store.sh up                  start the container and wait until it is healthy
#   scripts/store.sh status              the container's state
#   scripts/store.sh down                stop and remove the container; the data volume AND the backups volume stay (no subcommand
#                                        removes either)
#   scripts/store.sh backup              pg_dump -Fc of the store into `<project>-<UTC stamp>.dump` in the Docker volume
#                                        `<project>_backups`, keeping the newest ANUBIS_STORE_BACKUPS (14) dumps of the project
#   scripts/store.sh backups             the dumps in the volume: name, size, time, newest first
#   scripts/store.sh verify NAME         restores a dump into a scratch database (verify_<stamp>) on the same server, prints its
#                                        Flyway version and row counts, and drops the scratch database again, even on failure
#   scripts/store.sh restore NAME [--yes]
#                                        replaces the store's database with a dump: pg_restore --clean --if-exists
#                                        --single-transaction. Without --yes it only says what it would replace (exit 64). It refuses
#                                        while any other container runs on the store's network (the runner, the report app): stopping
#                                        and starting those is yours to do, never this script's
#
# Every process runs in a container, and nothing is written on the host: the dumps are made by a one-off container of the store's own
# image (by the digest the compose file pins) on the store project's network, into the backups volume. The password is the family's
# committed literal (`POSTGRES_PASSWORD: anubis` in the compose file, `PostgresStore.LOCAL_PASSWORD` in the CLI): the loopback publishing
# of the port is the boundary. Overrides: ANUBIS_STORE_PROJECT (the compose project, default anubis; a throwaway of a live check uses its
# own project and port), ANUBIS_STORE_PORT (5441) and ANUBIS_STORE_BACKUPS (how many dumps `backup` keeps: a whole number from 1 to 9999).
# Exit codes: 0 done, 1 refused or failed, 2 a wrong command line, 64 a refusal about what was asked (a bad setting or name, a restore
# without --yes).
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
project="${ANUBIS_STORE_PROJECT:-anubis}"
compose_file="$root/ops/postgres/compose.yaml"
export ANUBIS_STORE_PORT="${ANUBIS_STORE_PORT:-5441}"
keep="${ANUBIS_STORE_BACKUPS:-14}"
# The store as a container on its own network reaches it: the compose file's alias, and the committed password and user.
store_host=anubis-store
store_db=anubis
store_user=anubis
store_password=anubis
backups_volume="${project}_backups"
network="${project}_default"

die() {
  echo "store: $*" >&2
  exit 1
}

# A refusal about what was asked, not a failure of the engine: EX_USAGE.
refuse() {
  echo "store: $*" >&2
  exit 64
}

usage() {
  echo "usage: scripts/store.sh up | status | down | backup | backups | verify NAME | restore NAME [--yes]" >&2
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

# No -v: the data volume is the history and the backups volume is its copies, and nothing here removes either.
down() {
  need_docker
  compose down
  echo "store: down (project $project); the data volume and the backups volume are kept"
}

# The id of the running store container (the Postgres service of the store's compose project), or nothing.
store_container() {
  local ids
  ids="$(docker ps -q \
    --filter "label=com.docker.compose.project=$project" \
    --filter "label=com.docker.compose.service=postgres" \
    --filter "status=running")"
  echo "${ids%%$'\n'*}"
}

# The image of the one-off containers is the store's own, as the compose file pins it (this needs no running store).
image=""
need_image() {
  image="$(compose config --images | head -n 1)"
  [ -n "$image" ] || die "could not tell the store's image (project $project)"
}

# The store must be running, and its network there.
need_store() {
  need_docker
  [ -n "$(store_container)" ] || die "the store is not running (project $project): scripts/store.sh up"
  docker network inspect "$network" > /dev/null 2>&1 || die "the store's network $network does not exist: scripts/store.sh up"
  need_image
}

# The network of the one-off containers: the store's, except for a command that only reads the volume (`backups`: `none`).
run_network="$network"

# One one-off container of the store's image on the store's network: read-only root, no capability, no new privilege. The first
# argument is its entrypoint, then docker options (a volume), then `--`, then the entrypoint's arguments. Its stdout and exit code are ours.
pg_run() { # <entrypoint> [docker options…] -- <arguments…>
  local entrypoint="$1"
  shift
  local -a options=()
  while [ "$1" != -- ]; do
    options+=("$1")
    shift
  done
  shift
  docker run --rm \
    --network "$run_network" \
    --read-only --tmpfs /tmp:size=64m \
    --cap-drop ALL --security-opt no-new-privileges:true \
    --memory 512m --pids-limit 128 \
    --env "PGPASSWORD=$store_password" --env PGCONNECT_TIMEOUT=10 \
    ${options[@]+"${options[@]}"} \
    --entrypoint "$entrypoint" \
    "$image" "$@"
}

# `psql` against a database of the store, quiet and unaligned.
psql_run() { # <database> <sql>
  pg_run psql -- -X -q -v ON_ERROR_STOP=1 -h "$store_host" -U "$store_user" -d "$1" -At -F '|' -c "$2"
}

# What a dump or a store holds, as `<Flyway version>|<runs>|<results>`; fails when the database has no schema.
facts_row() { # <database>
  psql_run "$1" "SELECT coalesce((SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1), 'none'), (SELECT count(*) FROM runs), (SELECT count(*) FROM results)"
}

# A facts row as a person reads it.
say_facts() { # <row>
  local version runs results
  IFS='|' read -r version runs results <<< "$1"
  echo "Flyway version $version, $runs runs, $results results"
}

# The Anubis release a Flyway version belongs to (`core/src/main/resources/db/migration`, by the release that added each file; a new
# migration adds a line here, which `StoreBackupScriptTest` holds).
release_of() { # <Flyway version>
  case "$1" in
    1) echo "0.15.0" ;;
    2) echo "0.16.0" ;;
    3) echo "0.21.0" ;;
    4) echo "0.22.0" ;;
    5) echo "0.26.0, before its V6" ;;
    6) echo "0.26.0" ;;
    *) echo "a release that has migration V$1" ;;
  esac
}

# What a dump of this project is called: `<project>-<UTC stamp>.dump` (the stamp sorts as the time does).
dump_pattern="[0-9]{8}T[0-9]{6}Z\\.dump"

# The shell scripts that run INSIDE a one-off container, over the volume at /backups (busybox sh: nothing but sh, ls, grep, sort, tail,
# wc, tr, sed). `$project` is the project, so only that project's dumps are ever listed or deleted.
list_script='ls -1 /backups | grep -E "^$project-'"$dump_pattern"'\$" | sort -r || true'

backup_script='
set -e
name="$1"; project="$2"; keep="$3"; volume="$4"
trap '"'"'rm -f "/backups/$name.partial"'"'"' EXIT
pg_dump -Fc -h "$5" -U "$6" -d "$7" -f "/backups/$name.partial"
mv "/backups/$name.partial" "/backups/$name"
echo "store: backup $name ($(wc -c < "/backups/$name" | tr -d " ") bytes) in volume $volume"
('"$list_script"') | tail -n +$((keep + 1)) | while IFS= read -r old; do
  rm -f "/backups/$old"
  echo "store: removed the older dump $old (keeping the newest $keep)"
done
'

backups_script='
project="$1"; volume="$2"
list="$('"$list_script"')"
[ -n "$list" ] || { echo "store: no dumps of project $project in volume $volume"; exit 0; }
echo "$list" | while IFS= read -r f; do
  size="$(wc -c < "/backups/$f" | tr -d " ")"
  at="$(echo "$f" | sed -E "s/^.*-([0-9]{4})([0-9]{2})([0-9]{2})T([0-9]{2})([0-9]{2})([0-9]{2})Z\\.dump\$/\\1-\\2-\\3T\\4:\\5:\\6Z/")"
  echo "$f  $size bytes  $at"
done
'

backup() {
  case "$keep" in
    '' | *[!0-9]* | 0* | ?????*) refuse "ANUBIS_STORE_BACKUPS must be a whole number from 1 to 9999 (how many dumps to keep)" ;;
  esac
  need_store
  local name
  name="$project-$(date -u +%Y%m%dT%H%M%SZ).dump"
  pg_run sh -v "$backups_volume:/backups" -- -c "$backup_script" sh "$name" "$project" "$keep" "$backups_volume" "$store_host" "$store_user" "$store_db"
}

backups() {
  need_docker
  if ! docker volume inspect "$backups_volume" > /dev/null 2>&1; then
    echo "store: no backups volume $backups_volume yet: scripts/store.sh backup makes it"
    return 0
  fi
  # Only the volume is read: no store, no network.
  need_image
  run_network=none
  pg_run sh -v "$backups_volume:/backups:ro" -- -c "$backups_script" sh "$project" "$backups_volume"
}

# A dump's name as the script writes it: exactly this project's `<project>-<UTC stamp>.dump`, and nothing that is a path.
valid_name() { # <name>
  local pattern="^$project-[0-9]{8}T[0-9]{6}Z\\.dump\$"
  [[ "$1" =~ $pattern ]]
}

# Refuses a name that is no dump of this project (a path, `..`, another project's) or that the volume does not hold.
need_dump() { # <name>
  valid_name "$1" || refuse "'$1' is not a dump of project $project: its name is $project-<UTC stamp>.dump, with no path (scripts/store.sh backups lists them)"
  need_store
  docker volume inspect "$backups_volume" > /dev/null 2>&1 || die "there is no backups volume $backups_volume: scripts/store.sh backup makes it"
  pg_run sh -v "$backups_volume:/backups:ro" -- -c '[ -f "/backups/$1" ]' sh "$1" || die "$1 is not in the volume $backups_volume (scripts/store.sh backups lists the dumps)"
}

# pg_restore --list of the dump into nothing: whether the file is a readable archive at all.
check_dump() { # <name>
  pg_run pg_restore -v "$backups_volume:/backups:ro" -- --list "/backups/$1" > /dev/null || die "$1 is not a readable dump: nothing was changed"
}

# The scratch database of a `verify` or a `restore`, dropped on every way out: success, failure, a signal. Set only once CREATE
# succeeded, so a database that was already there is never dropped.
scratch=""
drop_scratch() {
  [ -n "$scratch" ] || return 0
  local doomed="$scratch"
  scratch=""
  psql_run "$store_db" "DROP DATABASE IF EXISTS $doomed WITH (FORCE)" > /dev/null ||
    echo "store: could not drop the scratch database $doomed: drop it by hand" >&2
}

# Restores a dump into a scratch database of the server, reads what it holds (`dump_row`, a facts row) and drops it again.
scratch_name=""
dump_row=""
scratch_restore() { # <name>
  local candidate
  candidate="verify_$(date -u +%Y%m%d%H%M%S)_$$"
  trap drop_scratch EXIT
  trap 'exit 130' INT TERM
  psql_run "$store_db" "CREATE DATABASE $candidate" > /dev/null
  scratch="$candidate"
  scratch_name="$candidate"
  pg_run pg_restore -v "$backups_volume:/backups:ro" -- --exit-on-error --no-acl -h "$store_host" -U "$store_user" -d "$scratch" "/backups/$1"
  dump_row="$(facts_row "$scratch")"
  drop_scratch
}

verify() {
  local name="$1"
  need_dump "$name"
  check_dump "$name"
  scratch_restore "$name"
  echo "store: verified $name: it restored into $scratch_name (dropped again): $(say_facts "$dump_row")"
}

# Any container on the store's network but the store: the runner, the report app, a one-off (`docker ps` lists the running and the
# restarting ones). Their names, one a line.
others_on_network() {
  local store line
  store="$(store_container)"
  docker ps --filter "network=$network" --format '{{.ID}} {{.Names}}' | while IFS= read -r line; do
    [ "${line%% *}" = "$store" ] || echo "${line#* }"
  done
}

# Why a dump may not replace the store, or nothing: `--clean` only drops what the dump holds, so a dump of an older schema would leave the
# objects a later migration made and the next migrate would fail; only a dump of the store's own Flyway version is restored. A store with
# no schema yet (a fresh data volume, which the server positively reports) takes any.
version_refusal() { # <name> <dump row> <store row, empty when the store has no schema>
  local dump_version="${2%%|*}" store_version="${3%%|*}"
  [ -n "$3" ] && [ "$dump_version" != "$store_version" ] || return 0
  echo "$1 holds Flyway version $dump_version but the store is at $store_version: only a dump of the store's own version restores cleanly (the release that wrote version $dump_version is Anubis $(release_of "$dump_version"); the store's is $(release_of "$store_version")): take a new backup, or restore with that release"
}

restore() {
  local name="$1" yes="$2" others store_row="" refusal now fresh
  need_dump "$name"
  if [ "$yes" = 1 ]; then
    others="$(others_on_network)"
    [ -z "$others" ] || die "restore refused: these containers run on $network: $(echo "$others" | paste -sd ' ' -). Stop them (scripts/schedule.sh down, scripts/app.sh down), restore, then start them again"
  fi
  check_dump "$name"
  scratch_restore "$name"
  # Fail closed: the store counts as fresh only when the server POSITIVELY says it has no Flyway history table. Any query that fails
  # (a store that cannot answer, a role that cannot read) refuses the restore, so `--clean` never runs unguarded over a populated store.
  fresh="$(psql_run "$store_db" "SELECT to_regclass('public.flyway_schema_history') IS NULL")" ||
    die "restore refused: could not tell whether the store has a schema (its answer failed): nothing was changed"
  if [ "$fresh" != t ]; then
    store_row="$(facts_row "$store_db")" ||
      die "restore refused: could not read the store's Flyway version (its answer failed): nothing was changed"
  fi
  refusal="$(version_refusal "$name" "$dump_row" "$store_row")"
  if [ "$yes" != 1 ]; then
    now="no schema (an empty database)"
    [ -z "$store_row" ] || now="$(say_facts "$store_row")"
    {
      echo "store: restore $name would REPLACE the contents of the database $store_db of project $project with that dump:"
      echo "  now:  $now"
      echo "  dump: $(say_facts "$dump_row")"
      if [ -n "$refusal" ]; then
        echo "  it would be REFUSED: $refusal"
      elif [ -z "$store_row" ]; then
        echo "  the store has no schema yet: the version check passes"
      else
        echo "  the Flyway versions agree: the version check passes"
      fi
      echo "  pg_restore --clean --if-exists --single-transaction drops every object the dump holds and recreates it from the dump: whatever was kept after the dump is lost, and an object the dump does not hold is left as it is"
      echo "  it refuses while another container runs on $network (the runner, the report app): stop them first; this script never stops or starts one"
      echo "store: nothing was changed: scripts/store.sh restore $name --yes does it"
    } >&2
    exit 64
  fi
  [ -z "$refusal" ] || die "restore refused: $refusal"
  pg_run pg_restore -v "$backups_volume:/backups:ro" -- --clean --if-exists --single-transaction --no-acl \
    -h "$store_host" -U "$store_user" -d "$store_db" "/backups/$name"
  echo "store: restored $name into $store_db (project $project): $(say_facts "$(facts_row "$store_db")")"
}

[ "$#" -ge 1 ] || usage
command="$1"
shift
case "$command" in
  up | status | down | backup | backups)
    [ "$#" -eq 0 ] || usage
    "$command"
    ;;
  verify)
    [ "$#" -eq 1 ] || usage
    verify "$1"
    ;;
  restore)
    name=""
    yes=0
    for argument in "$@"; do
      case "$argument" in
        --yes) yes=1 ;;
        -*) usage ;;
        *) [ -z "$name" ] || usage; name="$argument" ;;
      esac
    done
    [ -n "$name" ] || usage
    restore "$name" "$yes"
    ;;
  *) usage ;;
esac
