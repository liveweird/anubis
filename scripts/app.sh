#!/usr/bin/env bash
# The report app's container (DESIGN.md §4.3, M3-2b; `.claude/docs/app.md`): the service of `ops/app/compose.yaml`, https on
# 127.0.0.1:8091, joined to the store's network.
#
#   scripts/app.sh cert                make the https keystore: a self-signed certificate for anubis.localhost only, with the JDK's
#                                      keytool (no certificate authority anywhere; trusting it is the user's one command)
#   scripts/app.sh up                  give the store's SELECT-only role its fixed password, build the image, start the app and wait
#                                      until it is healthy
#   scripts/app.sh status              the container's state and whether the keystore exists
#   scripts/app.sh down                stop and remove the container (the store, its data and the keystore stay)
#
# The store must be running (`scripts/store.sh up`). The passwords are fixed local values, the family's way (Toadie, Flow, Lettuce,
# Hammurabi): the report role's is `anubis_report` (the same literal as ops/app/compose.yaml's), the sign-in is admin@anubis.local
# with `changeme`. No password file is made or read. The boundary is that the app and the store are published on this machine's
# loopback only (.claude/docs/app.md, "The boundary"). ANUBIS_APP_PASSWORD (at least 8 characters) sets a password of your own:
# compose reads it from the environment, so it is NOT remembered: give it at every `up` (the script never prints its value).
# The database sees a password only on the stdin of `docker exec -i`. File: ~/.config/anubis/tls/anubis.localhost.p12 (the keystore).
# It refuses to run as root (the keystore would be root's, and so would the container's user).
# Overrides: ANUBIS_APP_PROJECT (the compose project, default anubis-app), ANUBIS_APP_PORT (8091), ANUBIS_STORE_PROJECT (the
# store's project, default anubis), ANUBIS_APP_EMAIL (the sign-in email, default admin@anubis.local), ANUBIS_APP_PASSWORD, and the
# absolute path ANUBIS_APP_TLS_DIR (a throwaway of a live check uses its own project, port, store project and keystore directory, and
# never touches ~/.config/anubis).
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
project="${ANUBIS_APP_PROJECT:-anubis-app}"
store_project="${ANUBIS_STORE_PROJECT:-anubis}"
port="${ANUBIS_APP_PORT:-8091}"
email="${ANUBIS_APP_EMAIL:-admin@anubis.local}"
tls_dir="${ANUBIS_APP_TLS_DIR:-$HOME/.config/anubis/tls}"
keystore="$tls_dir/anubis.localhost.p12"
certificate="$tls_dir/anubis.localhost.crt"
# The keystore's fixed password (also in ops/app/compose.yaml): it guards a file that never leaves its 0700 directory, no secret of the app.
keystore_password=changeit
compose_file="$root/ops/app/compose.yaml"
role_sql="$root/ops/postgres/report-role.sql"
# The shortest app password the server accepts (AppConfig.MIN_APP_PASSWORD_CHARS).
min_app_password_chars=8
# The fixed password of the store's SELECT-only role: the literal of ops/app/compose.yaml (ComposeAppTest holds the two together).
report_role_password=anubis_report

die() {
  echo "app: $*" >&2
  exit 1
}

usage() {
  echo "usage: scripts/app.sh cert | up | status | down" >&2
  exit 2
}

need_docker() {
  command -v docker > /dev/null 2>&1 || die "docker is not on the PATH"
}

# The values that reach compose are checked once, before anything is made: the keystore's bind mount needs an absolute path (a
# relative one would be read against the compose file's directory), a port is digits, and a password of your own is long enough
# (its value is never shown).
check_settings() {
  case "$port" in
    '' | *[!0-9]*) die "ANUBIS_APP_PORT must be a port number" ;;
  esac
  [ "$port" -ge 1 ] && [ "$port" -le 65535 ] || die "ANUBIS_APP_PORT must be a port from 1 to 65535"
  [ -n "$email" ] || die "ANUBIS_APP_EMAIL is empty"
  local own_password="${ANUBIS_APP_PASSWORD:-}"
  [ "${#own_password}" -eq 0 ] || [ "${#own_password}" -ge "$min_app_password_chars" ] \
    || die "ANUBIS_APP_PASSWORD must be at least $min_app_password_chars characters"
  case "$tls_dir" in
    /*) ;;
    *) die "ANUBIS_APP_TLS_DIR must be an absolute path" ;;
  esac
}

# Runs compose for the project. Every variable the compose file interpolates without a default is set here (a uid:gid, a path, a
# port and an email, no secret), so `status` and `down` need no files to exist. ANUBIS_APP_PASSWORD, when the caller exported one,
# reaches compose through the environment as it is and is never named here.
compose() {
  ANUBIS_APP_USER="$(id -u):$(id -g)" \
    ANUBIS_APP_PORT="$port" \
    ANUBIS_APP_EMAIL="$email" \
    ANUBIS_STORE_PROJECT="$store_project" \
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

# Gives the store's SELECT-only role its login and its fixed password. The SQL file, then the ALTER, go over stdin to psql in the
# store's container (as the store's owner, a superuser, over the container's own socket); -1 and ON_ERROR_STOP: all or nothing.
# The password is the committed literal of ops/app/compose.yaml, so nothing here hides it. Whatever psql says on a failure is shown.
apply_role() { # <container>
  local container="$1" message
  [ -r "$role_sql" ] || die "cannot read $role_sql"
  if ! message="$(
    {
      cat "$role_sql"
      printf "ALTER ROLE anubis_report LOGIN PASSWORD '%s';\n" "$report_role_password"
    } | docker exec -i "$container" psql -X -q -v ON_ERROR_STOP=1 -1 -U anubis -d anubis -f - 2>&1 > /dev/null
  )"; then
    echo "app: could not set up the store's report role:" >&2
    echo "$message" >&2
    exit 1
  fi
}

up() {
  need_docker
  local container
  container="$(store_container)"
  [ -n "$container" ] || die "the store is not running (project $store_project): scripts/store.sh up"
  [ -f "$keystore" ] || die "no keystore at $keystore: run scripts/app.sh cert"
  apply_role "$container"
  compose up -d --build --wait
  echo "app: up on https://anubis.localhost:$port (project $project)"
  if [ -n "${ANUBIS_APP_PASSWORD:-}" ]; then
    echo "app: sign in as $email with the password you gave in ANUBIS_APP_PASSWORD (not remembered: give it at every up)"
  else
    echo "app: sign in as $email with the default password, changeme (a password of your own: ANUBIS_APP_PASSWORD, given at every up)"
  fi
  echo "app: the keystore is $keystore"
}

status() {
  need_docker
  local state=0
  compose ps || state=$?
  if [ -f "$keystore" ]; then
    echo "file: $keystore (present)"
  else
    echo "file: $keystore (missing)"
  fi
  return "$state"
}

down() {
  need_docker
  compose down
  echo "app: down (project $project); the store and the keystore are kept"
}

[ "$#" -ge 1 ] || usage
[ "$(id -u)" -ne 0 ] || die "refusing to run as root: the keystore would be root's and so would the container's user"
check_settings
case "$1" in
  cert | up | status | down)
    [ "$#" -eq 1 ] || usage
    "$1"
    ;;
  *) usage ;;
esac
