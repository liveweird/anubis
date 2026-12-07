#!/usr/bin/env bash
# The local gates, the way CI runs them (Hammurabi's script, trimmed to the one Gradle build this repo has).
#
#   scripts/gates.sh
#
# `check` = compile + detekt (zero findings) + tests + koverVerify (the floors in build.gradle.kts), plus `:cli:installDist`
# (the launcher the launchd agents run) and `:server:installDist` (the report app's launcher); the store's tests need Docker
# (Testcontainers). Stops at the first failing gate and
# exits with its code.
#
# CI-ONLY on purpose (.claude/docs/ci.md), a code change cannot fail it on its own: the HIGH/CRITICAL Gradle lockfile
# vulnerability scan reads a live advisory database and needs the network.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

if [ "$#" -gt 0 ]; then
  echo "usage: scripts/gates.sh" >&2
  exit 2
fi

build() {
  if [ -z "${JAVA_HOME:-}" ] && command -v mise > /dev/null 2>&1; then
    JAVA_HOME="$(mise where java)"
    export JAVA_HOME
  fi
  # The store's tests start a Postgres through Testcontainers: point it at OrbStack's socket unless DOCKER_HOST is set.
  local orbstack="$HOME/.orbstack/run/docker.sock"
  if [ -z "${DOCKER_HOST:-}" ] && [ -S "$orbstack" ]; then
    export DOCKER_HOST="unix://$orbstack"
  fi
  "$root/gradlew" --dependency-verification strict cleanTest check :cli:installDist :server:installDist
}

start=$(date +%s)
code=0
build || code=$?
secs=$(($(date +%s) - start))
echo
echo "gates summary"
if [ "$code" -ne 0 ]; then
  echo "FAIL  build  ${secs}s  exit $code"
  exit "$code"
fi
echo "PASS  build  ${secs}s"
