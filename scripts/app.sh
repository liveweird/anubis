#!/usr/bin/env bash
# The report app's container (DESIGN.md §4.3, M3-2b; `.claude/docs/app.md`): the service of `ops/app/compose.yaml`, https on
# 127.0.0.1:8491, joined to the store's network.
#
#   scripts/app.sh cert                make the https keystore in the Docker volume <project>_tls: a self-signed certificate for
#                                      anubis.localhost only, made by keytool in a one-off container of the app's own image (no JDK on
#                                      the host, no certificate authority anywhere; trusting it is the user's optional command)
#   scripts/app.sh certificate         print the public certificate (PEM) on stdout and nothing else, for the trust command
#   scripts/app.sh up                  give the store's SELECT-only role its fixed password, build the image, make the keystore when
#                                      the volume has none, start the app and wait until it is healthy
#   scripts/app.sh status              the container's state, the release and commit of its image, and whether the keystore volume exists
#   scripts/app.sh down                stop and remove the container (the store, its data and the keystore volume stay)
#
# The image carries the release and the commit it was built from and whether the tree had changes, as labels
# (`org.opencontainers.image.version`, `org.opencontainers.image.revision`, `ch.nokillswit.anubis.dirty`): `cert` and `up`, which build,
# read the release from build.gradle.kts and the commit from git (`unknown` when git cannot say), and `status` prints the release and
# the commit of the image the running container uses.
#
# The store must be running (`scripts/store.sh up`). The passwords are fixed local values, the family's way (Toadie, Flow, Lettuce,
# Hammurabi): the report role's is `anubis_report` (the same literal as ops/app/compose.yaml's), the sign-in is admin@anubis.local
# with `changeme`. No password file is made or read, and NO FILE of Anubis's is made on the host: the keystore lives in the volume.
# The boundary is that the app and the store are published on this machine's loopback only (.claude/docs/app.md, "The boundary").
# ANUBIS_APP_PASSWORD (at least 8 characters) sets a password of your own: compose reads it from the environment, so it is NOT
# remembered: give it at every `up` (the script never prints its value). The database sees a password only on the stdin of
# `docker exec -i`. The keystore's password is the fixed `changeit`: it guards a file inside a volume, no secret of the app.
# Overrides: ANUBIS_APP_PROJECT (the compose project, default anubis-app; the volume and the image follow it), ANUBIS_APP_PORT (8491),
# ANUBIS_STORE_PROJECT (the store's project, default anubis), ANUBIS_APP_EMAIL (the sign-in email, default admin@anubis.local) and
# ANUBIS_APP_PASSWORD (a throwaway of a live check uses its own project, port and store project).
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
project="${ANUBIS_APP_PROJECT:-anubis-app}"
store_project="${ANUBIS_STORE_PROJECT:-anubis}"
port="${ANUBIS_APP_PORT:-8491}"
email="${ANUBIS_APP_EMAIL:-admin@anubis.local}"
# Compose's name for the service's image (<project>-<service>), and the keystore's volume: external to compose, so `down` can never
# remove a certificate the user trusted.
image="$project-app"
tls_volume="${project}_tls"
keystore=/run/tls/anubis.localhost.p12
# The keystore's fixed password (also in ops/app/compose.yaml): it guards a file inside a volume, no secret of the app.
keystore_password=changeit
compose_file="$root/ops/app/compose.yaml"
role_sql="$root/ops/postgres/report-role.sql"
# What the image is built from, for its labels (`source_state`); `unknown` for every command that does not build.
revision=unknown
dirty=unknown
hash_pattern='^[0-9a-f]{40,64}$'
# The release (`read_version`), for the image's version label; a release is `x.y.z`, with a pre-release suffix at most.
version=unknown
version_pattern='^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]{1,30})?$'
# The shortest app password the server accepts (AppConfig.MIN_APP_PASSWORD_CHARS).
min_app_password_chars=8
# The fixed password of the store's SELECT-only role: the literal of ops/app/compose.yaml (ComposeAppTest holds the two together).
report_role_password=anubis_report

die() {
  echo "app: $*" >&2
  exit 1
}

usage() {
  echo "usage: scripts/app.sh cert | certificate | up | status | down" >&2
  exit 2
}

need_docker() {
  command -v docker > /dev/null 2>&1 || die "docker is not on the PATH"
}

# The values that reach compose are checked once, before anything is made: a port is digits, and a password of your own is long
# enough (its value is never shown).
check_settings() {
  case "$port" in
    '' | *[!0-9]*) die "ANUBIS_APP_PORT must be a port number" ;;
  esac
  [ "$port" -ge 1 ] && [ "$port" -le 65535 ] || die "ANUBIS_APP_PORT must be a port from 1 to 65535"
  [ -n "$email" ] || die "ANUBIS_APP_EMAIL is empty"
  local own_password="${ANUBIS_APP_PASSWORD:-}"
  # Unset or empty is no override; a value of only whitespace is a blank password, which the app refuses as missing (AppConfig).
  [ "${#own_password}" -eq 0 ] || [ -n "${own_password//[[:space:]]/}" ] || die "ANUBIS_APP_PASSWORD must not be blank"
  [ "${#own_password}" -eq 0 ] || [ "${#own_password}" -ge "$min_app_password_chars" ] \
    || die "ANUBIS_APP_PASSWORD must be at least $min_app_password_chars characters"
}

# Runs compose for the project. Every variable the compose file interpolates without a default is set here (a port, an email and the
# keystore volume's name, no secret), so `status` and `down` need nothing to exist. ANUBIS_APP_PASSWORD, when the caller exported one,
# reaches compose through the environment as it is and is never named here.
compose() {
  ANUBIS_APP_PORT="$port" \
    ANUBIS_APP_EMAIL="$email" \
    ANUBIS_STORE_PROJECT="$store_project" \
    ANUBIS_APP_TLS_VOLUME="$tls_volume" \
    ANUBIS_APP_VERSION="$version" \
    ANUBIS_APP_REVISION="$revision" \
    ANUBIS_APP_DIRTY="$dirty" \
    docker compose -p "$project" -f "$compose_file" "$@"
}

# The release this checkout is, for the image's `org.opencontainers.image.version` label (the Dockerfile's `ANUBIS_VERSION`): the root
# `build.gradle.kts`'s `version = "x.y.z"` line, the one source of the version. Read for every command (a file, no git, no docker), so a
# `status` or `down` passes the real one too; `unknown` when the file or the line is not there or is no version.
read_version() {
  local line
  version=unknown
  [ -r "$root/build.gradle.kts" ] || return 0
  # Plain bash (no sed or head): the first `version = "…"` line decides.
  while IFS= read -r line || [ -n "$line" ]; do
    if [[ "$line" =~ ^version\ =\ \"([^\"]+)\"$ ]]; then
      line="${BASH_REMATCH[1]}"
      if [[ "$line" =~ $version_pattern ]]; then version="$line"; fi
      return 0
    fi
  done < "$root/build.gradle.kts"
  return 0
}
read_version

# The commit of this checkout and whether its tree has changes, for the image's labels (the Dockerfile's `ANUBIS_REVISION` and
# `ANUBIS_DIRTY`): `revision` is the full hash and `dirty` is true when `git status --porcelain` prints anything (an untracked file
# counts), false when it prints nothing. Anything git does not answer plainly (no git, no checkout, a hash that is no hash) is `unknown`.
source_state() {
  local head changes
  revision=unknown
  dirty=unknown
  command -v git > /dev/null 2>&1 || return 0
  head="$(git -C "$root" rev-parse HEAD 2> /dev/null)" || return 0
  [[ "$head" =~ $hash_pattern ]] || return 0
  revision="$head"
  changes="$(GIT_OPTIONAL_LOCKS=0 git -C "$root" status --porcelain --untracked-files=normal 2> /dev/null)" || return 0
  if [ -n "$changes" ]; then dirty=true; else dirty=false; fi
}

# Runs keytool in a one-off container of the app's own image (the pinned JRE has keytool), on the keystore volume: no network, a
# read-only root, no capability, the image's user 10001 (who owns the volume's root). <ro> mounts the volume read-only.
keytool_in() { # <rw|ro> <keytool arguments…>
  local access=""
  [ "$1" = rw ] || access=",readonly"
  shift
  docker run --rm --network none --read-only --cap-drop ALL --security-opt no-new-privileges --tmpfs /tmp:size=16m \
    --mount "type=volume,source=$tls_volume,target=/run/tls$access" --entrypoint keytool "$image" "$@"
}

# The path of this script as the user would type it, for the trust lines.
self="$root/scripts/app.sh"

# A self-signed leaf certificate for anubis.localhost ONLY (CA:false, server authentication, 825 days: macOS's limit for a TLS
# certificate), its key in the keystore of the volume. No certificate authority is made or trusted: a trusted leaf vouches for this
# one name and nothing else, whoever reads its key. A keystore the volume already has is kept, so a trust the user already gave stays
# valid; a new one is made by removing the volume (`docker volume rm $tls_volume`, after `down`) and running `up` again.
ensure_keystore() {
  if ! docker volume inspect "$tls_volume" > /dev/null 2>&1; then
    docker volume create "$tls_volume" > /dev/null
  elif keytool_in ro -list -alias anubis -keystore "$keystore" -storepass "$keystore_password" > /dev/null 2>&1; then
    echo "app: the keystore in the volume $tls_volume exists; kept"
    return 0
  fi
  local said
  # keytool's chatter is shown only when it fails.
  said="$(
    keytool_in rw -genkeypair -alias anubis -keyalg EC -groupname secp256r1 -sigalg SHA256withECDSA -validity 825 \
      -storetype PKCS12 -keystore "$keystore" -storepass "$keystore_password" -keypass "$keystore_password" \
      -dname "CN=anubis.localhost, O=Anubis report app (this machine only)" \
      -ext "SAN=dns:anubis.localhost" -ext "BC:c=ca:false" -ext "KU:c=digitalSignature" -ext "EKU=serverAuth" 2>&1
  )" || {
    [ -z "$said" ] || echo "$said" >&2
    die "keytool could not make the keystore in the volume $tls_volume"
  }
  echo "app: made the keystore in the volume $tls_volume (anubis.localhost only, self-signed, no CA)"
  echo "app: to have this Mac's browsers trust it, run once yourself in zsh (it asks for your password; trusts it for https to anubis.localhost only):"
  echo "  security add-trusted-cert -r trustRoot -p ssl -s anubis.localhost -k ~/Library/Keychains/login.keychain-db =($self certificate)"
  echo "app: to undo: security remove-trusted-cert =($self certificate) && security delete-certificate -c anubis.localhost ~/Library/Keychains/login.keychain-db"
}

cert() {
  need_docker
  source_state
  compose build
  ensure_keystore
}

# The public certificate, PEM, on stdout and nothing else (`=(…)` is zsh's temporary file; `security` cannot read a pipe).
certificate() {
  need_docker
  docker image inspect "$image" > /dev/null 2>&1 || die "the image $image does not exist: run scripts/app.sh up"
  docker volume inspect "$tls_volume" > /dev/null 2>&1 || die "the keystore volume $tls_volume does not exist: run scripts/app.sh up"
  keytool_in ro -exportcert -rfc -alias anubis -keystore "$keystore" -storepass "$keystore_password"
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
  apply_role "$container"
  source_state
  compose build
  ensure_keystore
  compose up -d --wait
  echo "app: up on https://anubis.localhost:$port (project $project)"
  if [ -n "${ANUBIS_APP_PASSWORD:-}" ]; then
    echo "app: sign in as $email with the password you gave in ANUBIS_APP_PASSWORD (not remembered: give it at every up)"
  else
    echo "app: sign in as $email with the default password, changeme (a password of your own: ANUBIS_APP_PASSWORD, given at every up)"
  fi
  echo "app: the keystore is in the volume $tls_volume"
}

# `app: image [<version> ]<short revision>[ (dirty)]`: the release (when the image has a version label that is one) and the commit the
# running container's image was built from, from the labels of the image it runs (`docker image inspect`). What cannot be read is
# `unknown`; a label's raw value is never shown, and nothing here fails `status`.
image_line() {
  local container image="" labels="" short=unknown note="" vnote="" label_revision label_dirty label_version
  container="$(compose ps --status running -q app 2> /dev/null)" || container=""
  container="${container%%$'\n'*}"
  if [ -n "$container" ]; then
    image="$(docker inspect --format '{{.Image}}' "$container" 2> /dev/null)" || image=""
  fi
  if [ -n "$image" ]; then
    labels="$(docker image inspect --format \
      '{{index .Config.Labels "org.opencontainers.image.revision"}}|{{index .Config.Labels "ch.nokillswit.anubis.dirty"}}|{{index .Config.Labels "org.opencontainers.image.version"}}' "$image" 2> /dev/null)" || labels=""
  fi
  label_revision="${labels%%|*}"
  label_dirty="${labels#*|}"
  label_version=""
  # The version is the third field; a value with two fields only (an image built before the label) has none.
  if [[ "$label_dirty" == *"|"* ]]; then
    label_version="${label_dirty#*|}"
    label_dirty="${label_dirty%%|*}"
  fi
  if [[ "$label_version" =~ $version_pattern ]]; then vnote="$label_version "; fi
  if [[ "$label_revision" =~ $hash_pattern ]]; then
    short="${label_revision:0:12}"
    case "$label_dirty" in
      true) note=" (dirty)" ;;
      false) ;;
      *) note=" (dirty unknown)" ;;
    esac
  fi
  echo "app: image $vnote$short$note"
}

status() {
  need_docker
  local state=0
  compose ps || state=$?
  image_line
  if docker volume inspect "$tls_volume" > /dev/null 2>&1; then
    echo "volume: $tls_volume (present)"
  else
    echo "volume: $tls_volume (missing)"
  fi
  return "$state"
}

down() {
  need_docker
  compose down
  echo "app: down (project $project); the store and the keystore volume $tls_volume are kept"
}

[ "$#" -ge 1 ] || usage
check_settings
case "$1" in
  cert | certificate | up | status | down)
    [ "$#" -eq 1 ] || usage
    "$1"
    ;;
  *) usage ;;
esac
