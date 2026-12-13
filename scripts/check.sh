#!/usr/bin/env bash
# Checks one repo against one pack or check (`anubis try`, DESIGN.md §6.1) in a ONE-OFF container of the runner's image, so a sibling
# repo can check itself with nothing of Anubis on the host (`.claude/docs/schedule.md`, "Checking a repo by hand").
#
#   scripts/check.sh <pack|check> <path|https URL>
#
#   scripts/check.sh docs.v2 .                                    the committed HEAD of this checkout (a path inside a git work tree)
#   scripts/check.sh tests.v1 https://github.com/liveweird/toadie  the pushed default branch, the CI-based checks included
#
# Its stdout and exit code are `try`'s (0 PASS, 1 FAIL, 2 usage, 3 ERROR); the image's build output and every note go to stderr. This
# script's own refusals (a bad argument, no docker) exit 2, a build that fails 3. Nothing is stored or reported: the container has the
# default network only (no store, no Toadie, no report key), and the GitHub token (the file `ANUBIS_GITHUB_TOKEN_FILE`, else
# `~/.config/anubis/github.token`) is mounted read-only only when it exists; it is never read here. The image is `anubis-check-runner`,
# built from this checkout's Dockerfile (`runner` stage, the labels of `scripts/schedule.sh`), never the hourly runner's; remove it with
# `docker image rm anubis-check-runner:latest`.
set -euo pipefail
# Character ranges below mean ASCII ranges, whatever the user's locale.
LC_COLLATE=C

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
image=anubis-check-runner:latest
token_file="${ANUBIS_GITHUB_TOKEN_FILE:-${HOME:-/nonexistent}/.config/anubis/github.token}"
version_pattern='^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]{1,30})?$'
hash_pattern='^[0-9a-f]{40,64}$'
id_pattern='^[a-z0-9][a-z0-9.-]*$'
name_pattern='^[A-Za-z0-9._-]+$'
version=unknown
revision=unknown
dirty=unknown

die() {
  echo "check: $*" >&2
  exit 2
}

usage() {
  echo "usage: scripts/check.sh <pack|check> <path|https URL>" >&2
  exit 2
}

# The release of this checkout, for the image's version label (the root build script's `version = "x.y.z"` line).
read_version() {
  local line
  [ -r "$root/build.gradle.kts" ] || return 0
  while IFS= read -r line || [ -n "$line" ]; do
    if [[ "$line" =~ ^version\ =\ \"([^\"]+)\"$ ]]; then
      line="${BASH_REMATCH[1]}"
      if [[ "$line" =~ $version_pattern ]]; then version="$line"; fi
      return 0
    fi
  done < "$root/build.gradle.kts"
  return 0
}

# The commit of this checkout and whether its tree has changes, for the image's labels; `unknown` for what git does not answer plainly.
source_state() {
  local head changes
  command -v git > /dev/null 2>&1 || return 0
  head="$(git -C "$root" rev-parse HEAD 2> /dev/null)" || return 0
  [[ "$head" =~ $hash_pattern ]] || return 0
  revision="$head"
  changes="$(GIT_OPTIONAL_LOCKS=0 git -C "$root" status --porcelain --untracked-files=normal 2> /dev/null)" || return 0
  if [ -n "$changes" ]; then dirty=true; else dirty=false; fi
}

# A host path that goes into a `--volume` argument: absolute, and without the `:` that would split it.
check_mountable() { # <what> <path>
  case "$2" in
    /*) ;;
    *) die "$1 must be an absolute path" ;;
  esac
  case "$2" in
    *:*) die "$1 ($2) holds a ':', which a mount cannot carry" ;;
  esac
}

[ "$#" -eq 2 ] || usage
id="$1"
target="$2"
[[ "$id" =~ $id_pattern ]] || die "'$id' is not a pack or check id (lowercase letters, digits, . and -)"
command -v docker > /dev/null 2>&1 || die "docker is not on the PATH"

repo_arg="$target"
mounts=()
if [ -f "$token_file" ]; then
  check_mountable "the GitHub token file" "$token_file"
  # The CLI refuses a token its group or others can read (`SecretFile`); say so here, before a build, as `schedule.sh` does.
  [ -r "$token_file" ] || die "the GitHub token file $token_file is not readable"
  listing="$(ls -ld "$token_file")"
  case "${listing:4:6}" in
    ------) ;;
    *) die "the GitHub token file $token_file can be reached by its group or others: chmod 600 it" ;;
  esac
  mounts+=(--volume "$token_file:/run/secrets/github.token:ro" --env ANUBIS_GITHUB_TOKEN_FILE=/run/secrets/github.token)
else
  echo "check: no GitHub token file ($token_file): GitHub-based checks run unauthenticated (60 requests an hour) and may not measure" >&2
fi
case "$target" in
  https://*)
    [[ "$target" != *[[:space:][:cntrl:]]* ]] || die "the URL holds a space or a control character"
    echo "check: reads $target as pushed (a shallow fetch of its default branch)" >&2
    ;;
  *://* | *@*:*) die "only an https:// URL or a path is supported, not '$target'" ;;
  *)
    [ -d "$target" ] || die "$target is not a directory"
    top="$(git -C "$target" rev-parse --show-toplevel 2> /dev/null)" || die "$target is not in a git work tree"
    top="$(cd "$top" && pwd -P)"
    # A linked worktree or a submodule has a `.git` FILE that points at a git directory outside the mount: the container could not read it.
    [ ! -f "$top/.git" ] || die "$top is a linked worktree or a submodule (its git directory is outside what a mount carries): check its main checkout, or its https URL"
    name="${top##*/}"
    [[ "$name" =~ $name_pattern ]] || die "the repo's directory name '$name' is not one that can be mounted (letters, digits, . _ -)"
    check_mountable "the repo's path" "$top"
    mounts+=(--volume "$top:/repos/$name:ro")
    repo_arg="/repos/$name"
    echo "check: reads the committed HEAD of $top (uncommitted changes are not seen); checks that read CI from GitHub need the repo's https URL" >&2
    ;;
esac

# The runner stage, tagged for this script alone (never the schedule's image), with the release, commit and dirt as labels. Build output
# goes to stderr: stdout is the check's. The layer cache makes a second build quick.
read_version
source_state
docker build --target runner --tag "$image" \
  --build-arg "ANUBIS_VERSION=$version" --build-arg "ANUBIS_REVISION=$revision" --build-arg "ANUBIS_DIRTY=$dirty" \
  "$root" >&2 || {
  echo "check: the image did not build" >&2
  exit 3
}

# The host user's uid:gid, as the runner: the mounted checkout and token are theirs. A read-only root; /tmp (the workspace of a fetched
# URL) is a tmpfs of 256 MB, ample for a shallow snapshot (the family's eight repos took 52 MB, `.claude/docs/schedule.md`), and well
# inside the 1 GB (a tmpfs's pages count against it, beside the JVM's half); the runner's 1 GiB bound on a file a run writes.
code=0
docker run --rm \
  --user "$(id -u):$(id -g)" \
  --read-only --tmpfs /tmp:size=256m --ulimit fsize=1073741824 \
  --cap-drop ALL --security-opt no-new-privileges:true \
  --memory 1g --pids-limit 256 \
  --dns-search . --dns-option ndots:0 \
  --env ANUBIS_WORKSPACE=/tmp/workspace \
  ${mounts[@]+"${mounts[@]}"} \
  --entrypoint /app/bin/anubis \
  "$image" try "$id" --repo "$repo_arg" || code=$?
exit "$code"
