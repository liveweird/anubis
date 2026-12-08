#!/usr/bin/env bash
# The hourly schedule (DESIGN.md §4.2, M1-2b; `.claude/docs/schedule.md`): ONE container, the service of `ops/schedule/compose.yaml`,
# that runs `anubis run --due` against Toadie every hour. Nothing of Anubis's runs or is kept on the host: the only host files are the
# user's own two, mounted read-only into the container.
#
#   scripts/schedule.sh up [--evidence]   build the runner image and (re)start the runner; --evidence puts links to the report app in
#                                         the rows reported to Toadie (the setting lives in the runner's environment, so give it at
#                                         every `up`)
#   scripts/schedule.sh status            the runner's state, the CLI's version, the evidence setting, the end of its log, and whether
#                                         the two files exist
#   scripts/schedule.sh run-now [ARGS…]   one run now inside the runner: `anubis run --due ARGS…`; its exit code is this script's
#   scripts/schedule.sh down              remove the runner, its image and its workspace volume (the store and Toadie are untouched)
#
# Needs the store (`scripts/store.sh up`) and Toadie's stack on its Docker network (`toadie_default`); the runner joins both
# networks and publishes nothing. `up` always recreates the runner: run it again after a replaced key or token file, a changed
# setting, or a re-created Toadie or store stack (the runner holds the old network until then).
#
# THE FUSE: only the project `anubis-schedule` may use Toadie's real network, the real report key file or the real store project; a
# project of any other name (a live check's throwaway) is refused all three, so it can never report to the user's Toadie or write
# the real history.
#
# Settings (environment): ANUBIS_SCHEDULE_PROJECT (compose project, default anubis-schedule), ANUBIS_SCHEDULE_TOADIE_NETWORK
# (toadie_default), ANUBIS_SCHEDULE_TOADIE_URL (http://toadie-app:8081), ANUBIS_SCHEDULE_TOADIE_KEY_FILE
# (~/.config/anubis/toadie-report.key), ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE (~/.config/anubis/github.token),
# ANUBIS_SCHEDULE_FIRST_DELAY (300) and ANUBIS_SCHEDULE_INTERVAL (3600, at least 60) in seconds, ANUBIS_SCHEDULE_REPORT_URL (the
# evidence links' base, used with --evidence only: https://anubis.localhost:$ANUBIS_APP_PORT, 8091) and ANUBIS_STORE_PROJECT (anubis).
set -euo pipefail
# Character ranges below mean ASCII ranges, whatever the user's locale.
LC_COLLATE=C

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
project="${ANUBIS_SCHEDULE_PROJECT:-anubis-schedule}"
store_project="${ANUBIS_STORE_PROJECT:-anubis}"
toadie_network="${ANUBIS_SCHEDULE_TOADIE_NETWORK:-toadie_default}"
toadie_url="${ANUBIS_SCHEDULE_TOADIE_URL:-http://toadie-app:8081}"
key_file="${ANUBIS_SCHEDULE_TOADIE_KEY_FILE:-${HOME:-/nonexistent}/.config/anubis/toadie-report.key}"
token_file="${ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE:-${HOME:-/nonexistent}/.config/anubis/github.token}"
first_delay="${ANUBIS_SCHEDULE_FIRST_DELAY:-300}"
interval="${ANUBIS_SCHEDULE_INTERVAL:-3600}"
app_port="${ANUBIS_APP_PORT:-8091}"
report_url="${ANUBIS_SCHEDULE_REPORT_URL:-https://anubis.localhost:$app_port}"
compose_file="$root/ops/schedule/compose.yaml"
# What the real user's stack is called, for the fuse.
default_project=anubis-schedule
real_toadie_network=toadie_default
real_store_project=anubis
real_key_file="${HOME:-/nonexistent}/.config/anubis/toadie-report.key"
# The evidence setting compose gets: set by `up --evidence` only (set and empty is off).
evidence_url=""

die() {
  echo "schedule: $*" >&2
  exit 1
}

usage() {
  echo "usage: scripts/schedule.sh up [--evidence] | status | run-now [ARGS...] | down" >&2
  exit 2
}

need_docker() {
  command -v docker > /dev/null 2>&1 || die "docker is not on the PATH"
}

# A number of seconds: digits only (at most nine).
check_seconds() { # <variable name> <value> <minimum>
  case "$2" in
    '' | *[!0-9]* | ??????????*) die "$1 must be a whole number of seconds" ;;
  esac
  [ "$2" -ge "$3" ] || die "$1 must be at least $3 seconds"
}

# A path the user gave is absolute (compose would otherwise read it as a volume name).
check_absolute() { # <variable name> <value>
  case "$2" in
    /*) ;;
    *) die "$1 must be an absolute path" ;;
  esac
}

# Where a file really is: its directory resolved, so a symlinked HOME or directory cannot hide the real key from the fuse.
resolved() { # <file>
  local dir
  if dir="$(cd "$(dirname "$1")" 2> /dev/null && pwd -P)"; then
    echo "$dir/$(basename "$1")"
  else
    echo "$1"
  fi
}

# The checks that need no docker and no file: root, the project's name, the settings' shape.
check_settings() {
  [ "$(id -u)" -ne 0 ] || die "do not run as root: the runner takes your own user, to read your two 0600 files"
  [ "$project" != "$store_project" ] || die "the schedule's project ($project) must not be the store's project"
  case "$project" in
    '' | *[!a-z0-9_-]* | [!a-z0-9]*) die "ANUBIS_SCHEDULE_PROJECT must be a compose project name (lowercase letters, digits, - and _)" ;;
  esac
  check_seconds ANUBIS_SCHEDULE_FIRST_DELAY "$first_delay" 0
  check_seconds ANUBIS_SCHEDULE_INTERVAL "$interval" 60
  check_absolute ANUBIS_SCHEDULE_TOADIE_KEY_FILE "$key_file"
  check_absolute ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE "$token_file"
  [ -n "$toadie_url" ] || die "ANUBIS_SCHEDULE_TOADIE_URL is empty"
  [ -n "$toadie_network" ] || die "ANUBIS_SCHEDULE_TOADIE_NETWORK is empty"
}

# A file that holds a credential: a regular file only its owner can reach (a group or other bit is refused, as the CLI would), not
# empty. The content is never read here and never shown.
check_secret() { # <variable name> <file>
  local file="$2" listing
  [ -f "$file" ] || die "$1: $file is not a regular file"
  [ -r "$file" ] || die "$1: $file is not readable"
  listing="$(ls -ld "$file")"
  case "${listing:4:6}" in
    ------) ;;
    *) die "$1: $file can be reached by its group or others: chmod 600 it" ;;
  esac
  [ -s "$file" ] || die "$1: $file is empty"
}

# Only the real project may use what is the user's own (see THE FUSE above).
check_fuse() {
  [ "$project" != "$default_project" ] || return 0
  [ "$toadie_network" != "$real_toadie_network" ] || die "project $project may not use Toadie's network $real_toadie_network: only $default_project does"
  [ "$(resolved "$key_file")" != "$(resolved "$real_key_file")" ] || die "project $project may not use the real Toadie report key: only $default_project does"
  [ "$store_project" != "$real_store_project" ] || die "project $project may not use the real store (project $real_store_project): only $default_project does"
}

# Runs compose for the project. Every variable the compose file interpolates without a default is set here (paths, names, numbers and
# the evidence URL: no secret; the key and the token are only mounted), so `status`, `run-now` and `down` need nothing else to exist.
compose() {
  ANUBIS_SCHEDULE_USER="$(id -u):$(id -g)" \
    ANUBIS_SCHEDULE_TOADIE_URL="$toadie_url" \
    ANUBIS_SCHEDULE_TOADIE_NETWORK="$toadie_network" \
    ANUBIS_SCHEDULE_EVIDENCE_URL="$evidence_url" \
    ANUBIS_SCHEDULE_FIRST_DELAY="$first_delay" \
    ANUBIS_SCHEDULE_INTERVAL="$interval" \
    ANUBIS_SCHEDULE_HOST_TOADIE_KEY="$key_file" \
    ANUBIS_SCHEDULE_HOST_GITHUB_TOKEN="$token_file" \
    ANUBIS_STORE_PROJECT="$store_project" \
    docker compose -p "$project" -f "$compose_file" "$@"
}

# The id of the running store container (the Postgres service of the store's compose project), or nothing.
store_container() {
  local ids
  ids="$(docker ps -q \
    --filter "label=com.docker.compose.project=$store_project" \
    --filter "label=com.docker.compose.service=postgres" \
    --filter "status=running")"
  echo "${ids%%$'\n'*}"
}

# Whether the runner is running (compose knows it by its service name).
runner_running() {
  [ -n "$(compose ps --status running -q anubis-runner)" ]
}

up() {
  local evidence=""
  case "$#" in
    0) ;;
    1) [ "$1" = --evidence ] && evidence=1 || usage ;;
    *) usage ;;
  esac
  if [ -n "$evidence" ]; then
    case "$report_url" in
      https://?*) ;;
      *) die "ANUBIS_SCHEDULE_REPORT_URL must start with https://" ;;
    esac
    case "$app_port" in
      '' | *[!0-9]*) die "ANUBIS_APP_PORT must be a port number" ;;
    esac
    evidence_url="$report_url"
  fi
  check_fuse
  check_secret ANUBIS_SCHEDULE_TOADIE_KEY_FILE "$key_file"
  check_secret ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE "$token_file"
  need_docker
  [ -n "$(store_container)" ] || die "the store is not running (project $store_project): scripts/store.sh up"
  docker network inspect "$toadie_network" > /dev/null 2>&1 || die "Toadie's network $toadie_network does not exist: is Toadie's stack up?"
  compose up -d --build --wait --force-recreate
  echo "schedule: up (project $project): the first run in ${first_delay}s, then every ${interval}s"
  if [ -n "$evidence" ]; then
    echo "schedule: evidence links: on ($evidence_url)"
  else
    echo "schedule: evidence links: off (scripts/schedule.sh up --evidence turns them on)"
  fi
}

status() {
  need_docker
  local state=0
  compose ps --all || state=$?
  if runner_running; then
    compose exec -T anubis-runner /app/bin/anubis --version || state=$?
    local links
    links="$(compose exec -T anubis-runner printenv ANUBIS_REPORT_URL || true)"
    if [ -n "$links" ]; then
      echo "evidence links: on ($links)"
    else
      echo "evidence links: off"
    fi
    compose logs --no-log-prefix --tail 40 anubis-runner || state=$?
  fi
  local label file
  for label in "Toadie report key:$key_file" "GitHub token:$token_file"; do
    file="${label#*:}"
    if [ -f "$file" ]; then
      echo "${label%%:*}: $file (present)"
    else
      echo "${label%%:*}: $file (missing)"
    fi
  done
  return "$state"
}

run_now() {
  need_docker
  runner_running || die "the runner is not running (project $project): scripts/schedule.sh up"
  local code=0
  compose exec -T anubis-runner /app/anubis-due once "$@" || code=$?
  return "$code"
}

down() {
  need_docker
  compose down --volumes --rmi local
  echo "schedule: down (project $project); the runner, its image and its workspace volume are removed; the store and Toadie are untouched"
}

[ "$#" -ge 1 ] || usage
command="$1"
shift
case "$command" in
  up | status | run-now | down) ;;
  *) usage ;;
esac
case "$command" in
  status | down) [ "$#" -eq 0 ] || usage ;;
  up) [ "$#" -le 1 ] || usage ;;
esac
check_settings
case "$command" in
  up) up "$@" ;;
  status) status ;;
  run-now) run_now "$@" ;;
  down) down ;;
esac
