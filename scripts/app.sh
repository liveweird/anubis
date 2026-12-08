#!/usr/bin/env bash
# The report app's container (DESIGN.md §4.3, M3-2b; `.claude/docs/app.md`): the service of `ops/app/compose.yaml`, https on
# 127.0.0.1:8091, joined to the store's network.
#
#   scripts/app.sh cert                make the https keystore with mkcert (never installs a CA: that is the user's command)
#   scripts/app.sh up                  make the two password files when absent, give the store's SELECT-only role its password,
#                                      build the image, start the app and wait until it is healthy
#   scripts/app.sh status              the container's state and which files exist
#   scripts/app.sh down                stop and remove the container (the store, its data and every file stay)
#   scripts/app.sh evidence on|off|status
#                                      write, remove or show the base URL the Toadie rows' evidence links point at (report.url)
#
# The store must be running (`scripts/store.sh up`). Files, in ~/.config/anubis/ by default, all 0600 (the tls directory 0700) and
# NEVER printed: report.password (the SELECT-only role's), app.password (the one account's, 48 hex characters), tls/anubis.localhost.p12
# (the keystore), report.url (evidence links: absent means off). The passwords reach the container as read-only mounted FILES, and the
# database only through `docker exec -i` with the password in the environment, never on a command line, never in a log.
# Overrides: ANUBIS_APP_PROJECT (the compose project, default anubis-app), ANUBIS_APP_PORT (8091), ANUBIS_STORE_PROJECT (the
# store's project, default anubis), ANUBIS_APP_EMAIL (the sign-in email), and the absolute paths ANUBIS_APP_REPORT_PASSWORD_FILE,
# ANUBIS_APP_PASSWORD_FILE, ANUBIS_APP_TLS_DIR, ANUBIS_APP_REPORT_URL_FILE (a throwaway of a live check uses its own project, port,
# store project and files, and never touches ~/.config/anubis).
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
project="${ANUBIS_APP_PROJECT:-anubis-app}"
store_project="${ANUBIS_STORE_PROJECT:-anubis}"
port="${ANUBIS_APP_PORT:-8091}"
email="${ANUBIS_APP_EMAIL:-anubis@anubis.localhost}"
report_password_file="${ANUBIS_APP_REPORT_PASSWORD_FILE:-$HOME/.config/anubis/report.password}"
app_password_file="${ANUBIS_APP_PASSWORD_FILE:-$HOME/.config/anubis/app.password}"
tls_dir="${ANUBIS_APP_TLS_DIR:-$HOME/.config/anubis/tls}"
report_url_file="${ANUBIS_APP_REPORT_URL_FILE:-$HOME/.config/anubis/report.url}"
keystore="$tls_dir/anubis.localhost.p12"
compose_file="$root/ops/app/compose.yaml"
role_sql="$root/ops/postgres/report-role.sql"
# The shortest app password the server accepts (AppConfig.MIN_APP_PASSWORD_CHARS).
min_app_password_chars=24

die() {
  echo "app: $*" >&2
  exit 1
}

usage() {
  echo "usage: scripts/app.sh cert | up | status | down | evidence on|off|status" >&2
  exit 2
}

need_docker() {
  command -v docker > /dev/null 2>&1 || die "docker is not on the PATH"
}

# The values that reach compose and the files are checked once, before anything is made: a bind mount needs an absolute path (a
# relative one would be read against the compose file's directory), and a port is digits.
check_settings() {
  local entry
  case "$port" in
    '' | *[!0-9]*) die "ANUBIS_APP_PORT must be a port number" ;;
  esac
  [ "$port" -ge 1 ] && [ "$port" -le 65535 ] || die "ANUBIS_APP_PORT must be a port from 1 to 65535"
  [ -n "$email" ] || die "ANUBIS_APP_EMAIL is empty"
  for entry in \
    "ANUBIS_APP_REPORT_PASSWORD_FILE=$report_password_file" \
    "ANUBIS_APP_PASSWORD_FILE=$app_password_file" \
    "ANUBIS_APP_TLS_DIR=$tls_dir" \
    "ANUBIS_APP_REPORT_URL_FILE=$report_url_file"; do
    case "${entry#*=}" in
      /*) ;;
      *) die "${entry%%=*} must be an absolute path" ;;
    esac
  done
}

# Runs compose for the project. Every variable the compose file interpolates is set here (none is a secret: paths, a uid:gid, a port
# and an email), so `status` and `down` need no files to exist.
compose() {
  ANUBIS_APP_USER="$(id -u):$(id -g)" \
    ANUBIS_APP_PORT="$port" \
    ANUBIS_APP_EMAIL="$email" \
    ANUBIS_STORE_PROJECT="$store_project" \
    ANUBIS_APP_HOST_REPORT_PASSWORD="$report_password_file" \
    ANUBIS_APP_HOST_PASSWORD="$app_password_file" \
    ANUBIS_APP_HOST_TLS_DIR="$tls_dir" \
    docker compose -p "$project" -f "$compose_file" "$@"
}

cert() {
  if ! command -v mkcert > /dev/null 2>&1; then
    echo "app: mkcert is not on the PATH. This script never installs a certificate authority; run these two commands yourself" >&2
    echo "(once), then scripts/app.sh cert again:" >&2
    echo "  brew install mkcert" >&2
    echo "  mkcert -install" >&2
    exit 1
  fi
  (
    umask 077
    mkdir -p "$tls_dir"
    mkcert -pkcs12 -p12-file "$keystore" anubis.localhost
  ) || die "mkcert could not make $keystore"
  chmod 600 "$keystore"
  echo "app: made the keystore $keystore (https://anubis.localhost:$port once the app is up)"
  echo "app: the browser trusts it only after your one-time \`mkcert -install\`"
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

# Makes <file> when it is absent, holding 48 hex characters: mode 0600 from the first byte (umask 077), the value never echoed.
# Published with ln, which refuses an existing target, so two `up` at once never swap a password under a starting container.
ensure_secret() { # <file>
  local file="$1"
  [ ! -e "$file" ] || return 0
  command -v openssl > /dev/null 2>&1 || die "openssl is needed to make $file"
  mkdir -p "$(dirname "$file")"
  local fresh="$file.new.$$"
  (
    umask 077
    openssl rand -hex 24 > "$fresh"
  ) || die "could not make $file"
  if ln "$fresh" "$file" 2> /dev/null; then
    echo "app: made $file"
  fi
  rm -f "$fresh"
}

# A file that holds a password: a regular file, not empty. The content is never shown.
check_secret() { # <file> <minimum characters>
  local file="$1" min="$2" value
  [ -f "$file" ] || die "$file is not a regular file"
  value="$(< "$file")"
  [ -n "$value" ] || die "$file is empty: remove it and run up again"
  [ "${#value}" -ge "$min" ] || die "$file holds fewer than $min characters: remove it and run up again"
}

# Gives the store's SELECT-only role its login and the password of report.password. The SQL file, then the password, go over
# stdin to psql in the store's container (as the store's owner, a superuser, over the container's own socket):
# the password travels in the environment of that one `docker exec` (-e NAME, no value on the command line) and psql reads it with
# \getenv, so it is on no argv, no stdout and, with log_min_error_statement at panic, in no server log. -1 and ON_ERROR_STOP: all or
# nothing. Whatever psql says on a failure is shown with the password blanked out.
apply_role() { # <container>
  local container="$1" password message
  password="$(< "$report_password_file")"
  if ! message="$(
    {
      printf 'SET log_min_error_statement = panic;\n'
      cat "$role_sql"
      printf '\\getenv pw ANUBIS_REPORT_PASSWORD\n'
      printf "ALTER ROLE anubis_report LOGIN PASSWORD :'pw';\n"
    } | ANUBIS_REPORT_PASSWORD="$password" docker exec -i -e ANUBIS_REPORT_PASSWORD "$container" \
      psql -X -q -v ON_ERROR_STOP=1 -1 -U anubis -d anubis -f - 2>&1 > /dev/null
  )"; then
    echo "app: could not set up the store's report role:" >&2
    echo "${message//"$password"/***}" >&2
    exit 1
  fi
}

up() {
  need_docker
  local container
  container="$(store_container)"
  [ -n "$container" ] || die "the store is not running (project $store_project): scripts/store.sh up"
  [ -f "$keystore" ] || die "no keystore at $keystore: run scripts/app.sh cert"
  ensure_secret "$report_password_file"
  ensure_secret "$app_password_file"
  check_secret "$report_password_file" 1
  check_secret "$app_password_file" "$min_app_password_chars"
  apply_role "$container"
  compose up -d --build --wait
  echo "app: up on https://anubis.localhost:$port (project $project)"
  echo "app: sign in as $email; the password is in $app_password_file"
  echo "app: the report role's password is in $report_password_file; the keystore is $keystore"
}

status() {
  need_docker
  local state=0 file
  compose ps || state=$?
  for file in "$report_password_file" "$app_password_file" "$keystore"; do
    if [ -f "$file" ]; then
      echo "file: $file (present)"
    else
      echo "file: $file (missing)"
    fi
  done
  evidence_status
  return "$state"
}

down() {
  need_docker
  compose down
  echo "app: down (project $project); the store and the files are kept"
}

evidence_status() {
  if [ -f "$report_url_file" ]; then
    echo "evidence links: on ($(< "$report_url_file"); $report_url_file)"
  else
    echo "evidence links: off (no $report_url_file)"
  fi
}

evidence() { # on | off | status
  case "$1" in
    on)
      [ ! -e "$report_url_file" ] || [ -f "$report_url_file" ] || die "$report_url_file is not a regular file"
      mkdir -p "$(dirname "$report_url_file")"
      local fresh="$report_url_file.new.$$"
      printf 'https://anubis.localhost:%s\n' "$port" > "$fresh"
      mv -f "$fresh" "$report_url_file"
      echo "evidence links: on (https://anubis.localhost:$port); the next run that reports to Toadie links its rows to the app"
      ;;
    off)
      [ ! -e "$report_url_file" ] || [ -f "$report_url_file" ] || die "$report_url_file is not a regular file"
      rm -f "$report_url_file"
      echo "evidence links: off"
      ;;
    status) evidence_status ;;
    *) usage ;;
  esac
}

[ "$#" -ge 1 ] || usage
check_settings
case "$1" in
  cert | up | status | down)
    [ "$#" -eq 1 ] || usage
    "$1"
    ;;
  evidence)
    [ "$#" -eq 2 ] || usage
    evidence "$2"
    ;;
  *) usage ;;
esac
