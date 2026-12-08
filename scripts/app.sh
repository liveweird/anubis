#!/usr/bin/env bash
# The report app's container (DESIGN.md §4.3, M3-2b; `.claude/docs/app.md`): the service of `ops/app/compose.yaml`, https on
# 127.0.0.1:8091, joined to the store's network.
#
#   scripts/app.sh cert                make the https keystore: a self-signed certificate for anubis.localhost only, with the JDK's
#                                      keytool (no certificate authority anywhere; trusting it is the user's one command)
#   scripts/app.sh up                  make the two password files when absent, give the store's SELECT-only role its password,
#                                      build the image, start the app and wait until it is healthy
#   scripts/app.sh status              the container's state and which files exist
#   scripts/app.sh down                stop and remove the container (the store, its data and every file stay)
#   scripts/app.sh evidence on|off|status
#                                      write, remove or show the base URL the Toadie rows' evidence links point at (report.url)
#
# The store must be running (`scripts/store.sh up`). Files, in ~/.config/anubis/ by default, all 0600 (a directory this script makes
# is 0700) and NEVER printed: report.password (the SELECT-only role's), app.password (the one account's, 48 hex characters),
# tls/anubis.localhost.p12 (the keystore), report.url (evidence links: absent means off). A password file that its group or others can
# reach, or a password under 24 characters, is refused. The passwords reach the container as read-only mounted FILES, and the
# database only through `docker exec -i` with the password in the environment, never on a command line, never in a server log.
# It refuses to run as root (the files would be root's, and so would the container's user).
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
certificate="$tls_dir/anubis.localhost.crt"
# The keystore's fixed password (also in ops/app/compose.yaml): it guards a file that never leaves its 0700 directory, no secret of the app.
keystore_password=changeit
compose_file="$root/ops/app/compose.yaml"
role_sql="$root/ops/postgres/report-role.sql"
# The shortest app password the server accepts (AppConfig.MIN_APP_PASSWORD_CHARS).
min_app_password_chars=24
# The shortest report-role password `up` accepts: the role's only wall against the network is its password. The generated one is 48.
min_report_password_chars=24
# Set to 1 by ensure_secret when it makes a password file: a container that started before must be recreated to mount the new file.
made_secret=0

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

# Makes <dir> (and its parents) when it is absent, for its owner alone: created under umask 077, then the new directory itself is
# chmod 700. A directory that exists is never touched (it may be one the user shares).
private_dir() { # <dir>
  local dir="$1"
  if [ ! -d "$dir" ]; then
    (
      umask 077
      mkdir -p "$dir"
    ) || die "could not make $dir"
    chmod 700 "$dir"
  fi
}

# The JDK's keytool: JAVA_HOME's, else mise's pinned JDK, else one on the PATH; nothing is installed.
keytool_bin() {
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/keytool" ]; then
    echo "$JAVA_HOME/bin/keytool"
  elif command -v mise > /dev/null 2>&1 && [ -x "$(mise where java 2> /dev/null)/bin/keytool" ]; then
    echo "$(mise where java)/bin/keytool"
  elif command -v keytool > /dev/null 2>&1; then
    command -v keytool
  fi
}

# A self-signed leaf certificate for anubis.localhost ONLY (CA:false, server authentication, 825 days: macOS's limit for a TLS
# certificate), its key in the keystore, and its public half beside it for the user to trust. No certificate authority is made
# or trusted: a trusted leaf vouches for this one name and nothing else, whoever reads its key. An existing keystore is kept, so
# a trust the user already gave stays valid; remove both files to make a new one.
cert() {
  if [ -e "$keystore" ]; then
    echo "app: the keystore $keystore exists; kept (remove it and $certificate to make a new one)"
    return 0
  fi
  local keytool
  keytool="$(keytool_bin)"
  [ -n "$keytool" ] || die "cert needs a JDK's keytool: set JAVA_HOME, or run 'mise install' in the repo"
  private_dir "$tls_dir"
  local said
  # keytool's chatter is shown only when it fails.
  said="$(
    umask 077
    {
      "$keytool" -genkeypair -alias anubis -keyalg EC -groupname secp256r1 -sigalg SHA256withECDSA -validity 825 \
        -storetype PKCS12 -keystore "$keystore" -storepass "$keystore_password" -keypass "$keystore_password" \
        -dname "CN=anubis.localhost, O=Anubis report app (this machine only)" \
        -ext "SAN=dns:anubis.localhost" -ext "BC:c=ca:false" -ext "KU:c=digitalSignature" -ext "EKU=serverAuth" \
        && "$keytool" -exportcert -rfc -alias anubis -keystore "$keystore" -storepass "$keystore_password" -file "$certificate"
    } 2>&1
  )" || {
    rm -f "$keystore" "$certificate"
    [ -z "$said" ] || echo "$said" >&2
    die "keytool could not make $keystore"
  }
  chmod 600 "$keystore" "$certificate"
  echo "app: made the keystore $keystore and its certificate $certificate (anubis.localhost only, self-signed, no CA)"
  echo "app: to have this Mac's browsers trust it, run once yourself (it asks for your password; trusts it for https to anubis.localhost only):"
  echo "  security add-trusted-cert -r trustRoot -p ssl -s anubis.localhost -k ~/Library/Keychains/login.keychain-db $certificate"
  echo "app: to undo: security remove-trusted-cert $certificate && security delete-certificate -c anubis.localhost ~/Library/Keychains/login.keychain-db"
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
  private_dir "$(dirname "$file")"
  local fresh="$file.new.$$"
  (
    umask 077
    openssl rand -hex 24 > "$fresh"
  ) || die "could not make $file"
  if ln "$fresh" "$file" 2> /dev/null; then
    echo "app: made $file"
    made_secret=1
  fi
  rm -f "$fresh"
}

# The content of a password file as the app reads it: without ANY trailing newline or carriage return (AppConfig strips the same run
# from the same file), so the role gets the very password the app presents. Never shown.
read_secret() { # <file>
  local value
  value="$(< "$1")"
  while [[ "$value" == *$'\n' || "$value" == *$'\r' ]]; do
    value="${value%?}"
  done
  printf '%s' "$value"
}

# A file that holds a password: a regular file only its owner can reach (a group or other bit is refused: the password is the
# credential of a database role), not empty, of at least <minimum characters>. The content is never shown.
check_secret() { # <file> <minimum characters>
  local file="$1" min="$2" value listing
  [ -f "$file" ] || die "$file is not a regular file"
  [ -r "$file" ] || die "$file is not readable"
  listing="$(ls -ld "$file")"
  case "${listing:4:6}" in
    ------) ;;
    *) die "$file can be reached by its group or others: chmod 600 it" ;;
  esac
  value="$(read_secret "$file")"
  [ -n "$value" ] || die "$file is empty: remove it and run up again"
  [ "${#value}" -ge "$min" ] || die "$file holds fewer than $min characters: remove it and run up again"
}

# Gives the store's SELECT-only role its login and the password of report.password. The SQL file, then the password, go over
# stdin to psql in the store's container (as the store's owner, a superuser, over the container's own socket): the password travels
# in the environment of that one `docker exec` (-e NAME, no value on the command line) and psql reads it with \getenv, so it is on
# no argv and no stdout. -1 and ON_ERROR_STOP: all or nothing. Whatever psql says on a failure is shown with the password blanked out.
#
# What keeps it out of the server's log is the SET block below, for THIS session only (nothing is persisted): the text of a failing
# statement (log_min_error_statement = panic: only a PANIC would log one), the text of every statement (log_statement = 'none'), a
# statement logged for being slow (log_min_duration_statement = -1) or sampled for being slow (log_min_duration_sample = -1), and a
# sampled transaction's statements (log_transaction_sample_rate = 0). NOT covered: pg_stat_activity shows a running statement's text
# to superusers while it runs, and a server that loads an auditing extension (pgaudit, auto_explain) records on that extension's own
# terms; the store's image loads none.
apply_role() { # <container>
  local container="$1" password message
  [ -r "$role_sql" ] || die "cannot read $role_sql"
  password="$(read_secret "$report_password_file")"
  if ! message="$(
    {
      printf 'SET log_min_error_statement = panic;\n'
      printf "SET log_statement = 'none';\n"
      printf 'SET log_min_duration_statement = -1;\n'
      printf 'SET log_min_duration_sample = -1;\n'
      printf 'SET log_transaction_sample_rate = 0;\n'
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
  check_secret "$report_password_file" "$min_report_password_chars"
  check_secret "$app_password_file" "$min_app_password_chars"
  apply_role "$container"
  # A container started before a password file was made mounts the file it saw then (a removed file's old inode): a new file means a
  # new container. Otherwise the container is left running, and only a hint says how a replaced file reaches it.
  if [ "$made_secret" -eq 1 ]; then
    compose up -d --build --wait --force-recreate
  else
    compose up -d --build --wait
  fi
  echo "app: up on https://anubis.localhost:$port (project $project)"
  echo "app: sign in as $email; the password is in $app_password_file"
  echo "app: the report role's password is in $report_password_file; the keystore is $keystore"
  if [ "$made_secret" -eq 0 ]; then
    echo "app: the app reads its password files once, when it starts: a file you replaced while it ran needs scripts/app.sh down, then up"
  fi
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
      private_dir "$(dirname "$report_url_file")"
      local fresh="$report_url_file.new.$$"
      (
        umask 077
        printf 'https://anubis.localhost:%s\n' "$port" > "$fresh"
      )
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
[ "$(id -u)" -ne 0 ] || die "refusing to run as root: the files would be root's and so would the container's user"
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
