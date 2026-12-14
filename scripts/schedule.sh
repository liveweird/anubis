#!/usr/bin/env bash
# The hourly schedule (DESIGN.md §4.2, M1-2b; `.claude/docs/schedule.md`): ONE container, the service of `ops/schedule/compose.yaml`,
# that runs `anubis run --due` against Toadie every hour. Nothing of Anubis's runs or is kept on the host: the only host files are the
# user's own two, mounted read-only into the container.
#
#   scripts/schedule.sh up [--evidence]   build the runner image and (re)start the runner; --evidence puts links to the report app in
#                                         the rows reported to Toadie (the setting lives in the runner's environment, so give it at
#                                         every `up`)
#   scripts/schedule.sh status            leads with one line from the log's `=== exit N` lines (the last K runs ended in an error, or
#                                         how the last one exited), then the runner's state, the CLI's version, `schedule: image
#                                         [<release> ]<revision>[ (dirty)], git <version>` (the release and commit of the image, its labels,
#                                         and the git inside it; `unknown` for what cannot be read), `schedule: sweep every 24 h` or
#                                         `schedule: sweep off` (the container's ANUBIS_SWEEP_HOURS; `unknown` when unreadable), the
#                                         evidence setting, the end of its log, and whether the two files exist. A runner that keeps
#                                         restarting (a setting the loop refuses, exit 64) is said to be, with the end of its log
#   scripts/schedule.sh run-now [ARGS…]   one run now inside the runner: `anubis run --due ARGS…`; its exit code is this script's
#   scripts/schedule.sh baseline list|accept ARGS…
#                                         `anubis baseline list|accept ARGS…` (DESIGN.md Q15: re-accept a ratchet's baseline after a
#                                         justified regression, with a reason, recorded in the store) in a ONE-OFF container of the
#                                         runner's image: on the store's network only (no Toadie network, no report key, no GitHub
#                                         token), a read-only root, no capability, no new privilege, removed when it ends; its output and
#                                         exit code are this script's. It builds the image first (the layer cache makes that quick), so the
#                                         CLI is this checkout's; it needs the store running, not the runner
#   scripts/schedule.sh store-prune ARGS…
#                                         `anubis store prune ARGS…` (retention of old runs: `--older-than DAYS`, at least 30, and `--yes`
#                                         to delete; without it a dry run) in the same kind of one-off container as `baseline`, under the
#                                         same fuse. Never automatic: nothing in the runner calls it
#   scripts/schedule.sh down              remove the runner, its image and its workspace volume (the store and Toadie are untouched)
#
# `up` and `baseline`, which build the image, pass the release (`version = "x.y.z"` in build.gradle.kts), the commit (`git rev-parse HEAD`)
# and whether the tree has changes (`git status --porcelain` prints anything) as the build arguments ANUBIS_VERSION, ANUBIS_REVISION and
# ANUBIS_DIRTY: the image's labels (the Dockerfile).
#
# Needs the store (`scripts/store.sh up`) and Toadie's stack on its Docker network (`toadie_default`); the runner joins both
# networks and publishes nothing. `up` always recreates the runner: run it again after a replaced key or token file, a changed
# setting, or a re-created Toadie or store stack (the runner holds the old network until then).
#
# THE FUSE, both ways. (1) Only the project `anubis-schedule` may use Toadie's real network (`toadie_default`), the store's real one
# (`anubis_default`, whichever of the two settings names it: the Toadie network, or the store project, since its network is
# `<store project>_default`), the real store project (`anubis`) or the real report key and token files (compared by their inode as well
# as their path, so a link to one does not hide it): a project of any other name (a live check's throwaway) is refused all of them,
# so it can never report to the user's Toadie or write the real history. (2) The real report key file is used only with the real
# Toadie network, the default Toadie URL and the real store project (any project, the default one too): ANUBIS_SCHEDULE_ALLOW_CUSTOM=1
# lifts this second rule only, for a deliberate use of the real key somewhere else. `baseline` and `store-prune` are held to the first
# rule's store half: a project other than `anubis-schedule` may not write the real store (it would be accepting a baseline in, or
# pruning, the user's history).
#
# Settings (environment): ANUBIS_SCHEDULE_PROJECT (compose project, default anubis-schedule), ANUBIS_SCHEDULE_TOADIE_NETWORK
# (toadie_default), ANUBIS_SCHEDULE_TOADIE_URL (http://toadie-app:8081), ANUBIS_SCHEDULE_TOADIE_KEY_FILE
# (~/.config/anubis/toadie-report.key), ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE (~/.config/anubis/github.token),
# ANUBIS_SCHEDULE_ALLOW_CUSTOM (1 lifts the fuse's second rule), ANUBIS_SCHEDULE_FIRST_DELAY (300) and ANUBIS_SCHEDULE_INTERVAL (3600, at least 60) in seconds, ANUBIS_SCHEDULE_SWEEP_HOURS (24: `off` or a whole
# number of hours, at least 1, nine digits at most; anything else is refused with exit 1, before docker is asked anything; the loop's
# daily advisory sweep, which the browser suite's throwaway runner switches off), ANUBIS_SCHEDULE_REPORT_URL (the
# evidence links' base, used with --evidence only: https://anubis.localhost:$ANUBIS_APP_PORT, 8491) and ANUBIS_STORE_PROJECT (anubis).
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
sweep_hours="${ANUBIS_SCHEDULE_SWEEP_HOURS:-24}"
app_port="${ANUBIS_APP_PORT:-8491}"
report_url="${ANUBIS_SCHEDULE_REPORT_URL:-https://anubis.localhost:$app_port}"
# The store as the runner reaches it on the store's network: the alias of `ops/postgres/compose.yaml` (`ops/schedule/compose.yaml` says the same).
store_url=jdbc:postgresql://anubis-store:5432/anubis
compose_file="$root/ops/schedule/compose.yaml"
# What the real user's stack is called, for the fuse.
default_project=anubis-schedule
real_toadie_network=toadie_default
real_store_project=anubis
real_anubis_network="${real_store_project}_default"
real_toadie_url=http://toadie-app:8081
real_key_file="${HOME:-/nonexistent}/.config/anubis/toadie-report.key"
real_token_file="${HOME:-/nonexistent}/.config/anubis/github.token"
allow_custom="${ANUBIS_SCHEDULE_ALLOW_CUSTOM:-}"
# The evidence setting compose gets: set by `up --evidence` only (set and empty is off).
evidence_url=""
# What the image is built from, for its labels (`source_state`): the commit and whether the tree had changes. `up` and `baseline`, which
# build, set them; every other command passes `unknown`, which compose needs set but no build of theirs uses.
revision=unknown
dirty=unknown
hash_pattern='^[0-9a-f]{40,64}$'
# The release (`read_version`), for the image's version label; a release is `x.y.z`, with a pre-release suffix at most.
version=unknown
version_pattern='^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]{1,30})?$'

die() {
  echo "schedule: $*" >&2
  exit 1
}

usage() {
  echo "usage: scripts/schedule.sh up [--evidence] | status | run-now [ARGS...] | baseline list|accept [ARGS...] | store-prune ARGS... | down" >&2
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

# The daily sweep's setting, the loop's own rule (`whole_hours_or_off` in ops/schedule/anubis-due): `off`, or a whole number of hours of
# nine digits at most with a non-zero digit (at least 1). Refused with `die` like the other settings: the loop would refuse it with 64 and the
# container would restart and refuse again, so the script says so before anything is built or started.
check_sweep_hours() { # <variable name> <value>
  case "$2" in
    off) return 0 ;;
    '' | *[!0-9]* | ??????????*) ;;
    *[1-9]*) return 0 ;;
  esac
  die "$1 must be off or a whole number of hours, at least 1 (nine digits at most)"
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
  check_sweep_hours ANUBIS_SCHEDULE_SWEEP_HOURS "$sweep_hours"
  check_absolute ANUBIS_SCHEDULE_TOADIE_KEY_FILE "$key_file"
  check_absolute ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE "$token_file"
  [ -n "$toadie_url" ] || die "ANUBIS_SCHEDULE_TOADIE_URL is empty"
  [ -n "$toadie_network" ] || die "ANUBIS_SCHEDULE_TOADIE_NETWORK is empty"
  case "$toadie_network" in
    *[!a-zA-Z0-9_.-]* | [!a-zA-Z0-9]*) die "ANUBIS_SCHEDULE_TOADIE_NETWORK must be a Docker network name (letters, digits, - _ and .)" ;;
  esac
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

# Whether two paths are one file: the same resolved path, or the same device and inode (a hard link, or a link under another name).
same_file() { # <file> <file>
  [ "$(resolved "$1")" = "$(resolved "$2")" ] || [ "$1" -ef "$2" ]
}

# The store half of the fuse's first rule: a project other than the default one may not take Toadie's network as its store's, nor use the
# real store.
check_store_fuse() {
  [ "$project" = "$default_project" ] && return 0
  [ "${store_project}_default" != "$real_toadie_network" ] || die "project $project may not take Toadie's network $real_toadie_network as its store's (store project $store_project): only $default_project does"
  [ "$store_project" != "$real_store_project" ] || die "project $project may not use the real store (project $real_store_project): only $default_project does"
}

# The fuse (see THE FUSE above): the first rule keeps a throwaway project away from everything real, whichever setting names it; the
# second keeps the real key where it belongs.
check_fuse() {
  if [ "$project" != "$default_project" ]; then
    [ "$toadie_network" != "$real_toadie_network" ] || die "project $project may not use Toadie's network $real_toadie_network: only $default_project does"
    [ "$toadie_network" != "$real_anubis_network" ] || die "project $project may not use the real store's network $real_anubis_network as Toadie's: only $default_project does"
    check_store_fuse
    local slot file real
    for slot in "key:$key_file" "token:$token_file"; do
      file="${slot#*:}"
      for real in "$real_key_file" "$real_token_file"; do
        ! same_file "$file" "$real" || die "project $project may not use the real Toadie report key or the real GitHub token (${slot%%:*} file): only $default_project does"
      done
    done
  fi
  if same_file "$key_file" "$real_key_file" && [ "$allow_custom" != 1 ]; then
    [ "$toadie_network" = "$real_toadie_network" ] && [ "$toadie_url" = "$real_toadie_url" ] && [ "$store_project" = "$real_store_project" ] ||
      die "the real Toadie report key goes only with Toadie's network $real_toadie_network, $real_toadie_url and the store project $real_store_project (ANUBIS_SCHEDULE_ALLOW_CUSTOM=1 overrides)"
  fi
}

# The host of a base URL, lower case: what a container on Toadie's network must answer to.
url_host() { # <url>
  local rest="${1#*://}"
  rest="${rest%%/*}"
  rest="${rest##*@}"
  rest="${rest%%:*}"
  printf '%s' "$rest" | tr '[:upper:]' '[:lower:]'
}

# A running container on Toadie's network that answers to the URL's host: its name or one of its aliases there (a compose service
# name is one). Without one the runner would send the report key to whatever else the name resolves to.
check_toadie_host() {
  local host id names=""
  local -a ids=()
  host="$(url_host "$toadie_url")"
  while IFS= read -r id; do
    [ -z "$id" ] || ids+=("$id")
  done < <(docker ps -q --filter "network=$toadie_network" --filter "status=running")
  if [ "${#ids[@]}" -gt 0 ]; then
    names="$(docker inspect --format \
      "{{.Name}} {{with index .NetworkSettings.Networks \"$toadie_network\"}}{{range .Aliases}}{{.}} {{end}}{{end}}" "${ids[@]}")"
  fi
  case " ${names//$'\n'/ } " in
    *" $host "* | *" /$host "*) ;;
    *) die "no running container on network $toadie_network answers to the host $host of ANUBIS_SCHEDULE_TOADIE_URL: is Toadie's stack up, and is the URL right?" ;;
  esac
}

# The report URL the CLI would accept (`ReportUrl.parse`): https://host.name[:port][/], a DNS name with a dot whose last label starts
# with a letter, no address, no credentials, path, query or fragment, printable ASCII. The value is never shown (it may hold a secret).
valid_report_url() { # <url>
  local url="$1" host port label last re='^[Hh][Tt][Tt][Pp][Ss]://([^/:@?#]+)(:([0-9]{1,5}))?/?$'
  local -a labels
  [[ "$url" != *[!\!-\~]* ]] && [[ "$url" =~ $re ]] || return 1
  host="$(printf '%s' "${BASH_REMATCH[1]}" | tr '[:upper:]' '[:lower:]')"
  port="${BASH_REMATCH[3]}"
  [ "${#host}" -le 253 ] || return 1
  case "$host" in
    .* | *. | *..*) return 1 ;; # a dot is needed, and no empty label
    *.*) ;;
    *) return 1 ;;
  esac
  IFS=. read -r -a labels <<< "$host"
  for label in "${labels[@]}"; do
    [ "${#label}" -le 63 ] && [[ "$label" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?$ ]] || return 1
  done
  last="${labels[${#labels[@]}-1]}"
  [[ "$last" =~ ^[a-z] ]] || return 1
  [ -z "$port" ] || { [ "$((10#$port))" -ge 1 ] && [ "$((10#$port))" -le 65535 ]; }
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
    ANUBIS_SCHEDULE_SWEEP_HOURS="$sweep_hours" \
    ANUBIS_SCHEDULE_HOST_TOADIE_KEY="$key_file" \
    ANUBIS_SCHEDULE_HOST_GITHUB_TOKEN="$token_file" \
    ANUBIS_SCHEDULE_VERSION="$version" \
    ANUBIS_SCHEDULE_REVISION="$revision" \
    ANUBIS_SCHEDULE_DIRTY="$dirty" \
    ANUBIS_STORE_PROJECT="$store_project" \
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
    report_url="${report_url#"${report_url%%[![:space:]]*}"}" # trimmed, as the CLI does
    report_url="${report_url%"${report_url##*[![:space:]]}"}"
    case "$app_port" in
      '' | *[!0-9]*) die "ANUBIS_APP_PORT must be a port number" ;;
    esac
    case "$report_url" in
      [Hh][Tt][Tt][Pp][Ss]://?*) ;;
      *) die "ANUBIS_SCHEDULE_REPORT_URL must start with https://" ;;
    esac
    valid_report_url "$report_url" ||
      die "ANUBIS_SCHEDULE_REPORT_URL must be https://host.name[:port], a DNS name with a dot (no address), without credentials, path, query or fragment"
    evidence_url="$report_url"
  fi
  check_fuse
  check_secret ANUBIS_SCHEDULE_TOADIE_KEY_FILE "$key_file"
  check_secret ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE "$token_file"
  need_docker
  [ -n "$(store_container)" ] || die "the store is not running (project $store_project): scripts/store.sh up"
  docker network inspect "$toadie_network" > /dev/null 2>&1 || die "Toadie's network $toadie_network does not exist: is Toadie's stack up?"
  check_toadie_host
  source_state
  compose up -d --build --wait --force-recreate
  echo "schedule: up (project $project): the first run in ${first_delay}s, then every ${interval}s"
  if [ -n "$evidence" ]; then
    echo "schedule: evidence links: on ($evidence_url)"
  else
    echo "schedule: evidence links: off (scripts/schedule.sh up --evidence turns them on)"
  fi
}

# The summary `status` leads with, from the `=== STAMP anubis ...` headers and `=== exit N` lines of the loop's log (stdin): when the
# newest three or more runs (due or sweep) all ended with something other than 0 or 1 (an ERROR, a time-out), it says how many and which
# codes, newest first; otherwise it says how the last run exited. Three, as the report app's "failing". A skipped run (75, no `=== exit`
# line) is no run. It sees exit codes only: a run with a FAIL result and a failed report exits 1, which the app counts (the attempts'
# `trouble`) and this line cannot. bash 3.2 and BSD awk.
run_summary() {
  awk '
    /^=== [0-9]/ { if ($3 == "anubis") stamp = $2; next }
    /^=== exit [0-9]+$/ { n++; code[n] = $3; at[n] = stamp; stamp = "" }
    END {
      if (n == 0) { print "schedule: no run has finished in the log yet"; exit }
      k = 0
      for (i = n; i >= 1; i--) { if (code[i] == 0 || code[i] == 1) break; k++ }
      if (k >= 3) {
        list = ""
        for (i = n; i > n - k; i--) list = list (list == "" ? "" : ", ") code[i]
        print "schedule: the last " k " runs ended in an error (exit " list ")"
      } else {
        print "schedule: the last run exited " code[n] (at[n] != "" ? " at " at[n] : "")
      }
    }'
}

# `schedule: image [<version> ]<short revision>[ (dirty)], git <version>`: the release (when the image has a version label that is one) and
# the commit the running runner's image was built from (its labels, from
# `docker image inspect` of the image the container runs) and the git inside it. What cannot be read is `unknown`; nothing here shows a
# label's raw value, and nothing here fails `status`.
image_line() { # <runner container id>
  local image="" image_labels="" said="" short=unknown note="" vnote="" git_version=unknown label_revision label_dirty label_version
  image="$(docker inspect --format '{{.Image}}' "$1" 2> /dev/null)" || image=""
  if [ -n "$image" ]; then
    image_labels="$(docker image inspect --format \
      '{{index .Config.Labels "org.opencontainers.image.revision"}}|{{index .Config.Labels "ch.nokillswit.anubis.dirty"}}|{{index .Config.Labels "org.opencontainers.image.version"}}' "$image" 2> /dev/null)" || image_labels=""
  fi
  label_revision="${image_labels%%|*}"
  label_dirty="${image_labels#*|}"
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
  said="$(compose exec -T anubis-runner git --version 2> /dev/null)" || said=""
  said="${said%%$'\n'*}"
  if [[ "$said" =~ ^git\ version\ ([0-9][0-9A-Za-z.]{0,30})([^0-9A-Za-z.]|$) ]]; then
    git_version="${BASH_REMATCH[1]}"
  fi
  echo "schedule: image $vnote$short$note, git $git_version"
}

# `schedule: sweep every 24 h` or `schedule: sweep off`: the daily sweep's setting the container was created with (`ANUBIS_SWEEP_HOURS` in its
# environment, from `docker inspect`, so a restarting container has one too). `unknown` for anything else (no value, no answer, a value the
# loop would refuse); the value itself is never shown, and nothing here fails `status`.
sweep_line() { # <runner container id>
  local env="" line value="" said=unknown
  env="$(docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' "$1" 2> /dev/null)" || env=""
  while IFS= read -r line; do
    case "$line" in
      ANUBIS_SWEEP_HOURS=*) value="${line#ANUBIS_SWEEP_HOURS=}" ;;
    esac
  done <<< "$env"
  case "$value" in
    off) said="sweep off" ;;
    '' | *[!0-9]* | ??????????*) ;;
    *) [ "$((10#$value))" -lt 1 ] || said="sweep every $((10#$value)) h" ;;
  esac
  [ "$said" != unknown ] || said="sweep unknown"
  echo "schedule: $said"
}

status() {
  need_docker
  local state=0 running=0 log="" runner="" restarting=""
  runner="$(compose ps --status running -q anubis-runner)" || runner=""
  if [ -z "$runner" ]; then
    restarting="$(compose ps --status restarting -q anubis-runner)" || restarting=""
  fi
  if [ -n "$restarting" ]; then
    # A container that exits at once and is started again (a setting the loop refuses, exit 64, or a crash): there is nothing to `exec` into,
    # but its log has the reason, and its environment is still readable.
    echo "schedule: the runner is restarting: it keeps exiting and being started again; the end of its log is below"
    sweep_line "${restarting%%$'\n'*}"
    compose logs --no-log-prefix anubis-runner | tail -n 40 || true
  elif [ -n "$runner" ]; then
    running=1
    # The end of the log, streamed through `tail` so no more than its last 2000 lines is ever held (Docker bounds the log itself: three
    # files of 10 MB): the summary counts the headers and `=== exit` lines among them, and the last 40 are shown below.
    if log="$(compose logs --no-log-prefix anubis-runner | tail -n 2000)"; then
      printf '%s\n' "$log" | { grep -E '^=== ([0-9]{4}-.* anubis |exit [0-9]+$)' || true; } | run_summary
    else
      state=$?
      log=""
      echo "schedule: the log could not be read"
    fi
  else
    echo "schedule: the runner is not running"
  fi
  compose ps --all || state=$?
  if [ "$running" = 1 ]; then
    compose exec -T anubis-runner /app/bin/anubis --version || state=$?
    image_line "${runner%%$'\n'*}"
    sweep_line "${runner%%$'\n'*}"
    local links
    links="$(compose exec -T anubis-runner printenv ANUBIS_REPORT_URL || true)"
    if [ -n "$links" ]; then
      echo "evidence links: on ($links)"
    else
      echo "evidence links: off"
    fi
    [ -z "$log" ] || printf '%s\n' "$log" | tail -n 40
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

# `anubis COMMAND…` in a one-off container of the runner's image (`.claude/docs/schedule.md`): `baseline list|accept` and `store prune`.
# The container joins the store's network and no other, mounts nothing and gets no setting but the store's address (the places those
# commands read: the store's password is built into the CLI), so it holds no key and no token and cannot reach Toadie. Its stdout and
# exit code are ours.
one_off() { # <anubis arguments…>
  check_store_fuse
  need_docker
  [ -n "$(store_container)" ] || die "the store is not running (project $store_project): scripts/store.sh up"
  docker network inspect "${store_project}_default" > /dev/null 2>&1 || die "the store's network ${store_project}_default does not exist: scripts/store.sh up"
  # The image the runner is built from, rebuilt so the CLI is this checkout's (build output to stderr: stdout is the command's).
  source_state
  compose build anubis-runner >&2
  local image code=0
  image="$(compose config --images | head -n 1)"
  [ -n "$image" ] || die "could not tell the runner's image (project $project)"
  docker run --rm \
    --network "${store_project}_default" \
    --read-only --tmpfs /tmp:size=128m \
    --cap-drop ALL --security-opt no-new-privileges:true \
    --memory 1g --pids-limit 256 \
    --dns-search . --dns-option ndots:0 \
    --env "ANUBIS_STORE_URL=$store_url" \
    --entrypoint /app/bin/anubis \
    "$image" "$@" || code=$?
  return "$code"
}

# `anubis baseline list|accept ARGS…` (DESIGN.md Q15).
baseline() {
  case "${1:-}" in
    list | accept) ;;
    *) usage ;;
  esac
  one_off baseline "$@"
}

# `anubis store prune ARGS…` (retention of old runs, 0.29.0): without `--yes` a dry run; with it the delete, in one transaction.
store_prune() {
  one_off store prune "$@"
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
  up | status | run-now | baseline | store-prune | down) ;;
  *) usage ;;
esac
case "$command" in
  status | down) [ "$#" -eq 0 ] || usage ;;
  baseline | store-prune) [ "$#" -ge 1 ] || usage ;;
  up) [ "$#" -le 1 ] || usage ;;
esac
check_settings
case "$command" in
  up) up "$@" ;;
  status) status ;;
  run-now) run_now "$@" ;;
  baseline) baseline "$@" ;;
  store-prune) store_prune "$@" ;;
  down) down ;;
esac
