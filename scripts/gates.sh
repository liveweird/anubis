#!/usr/bin/env bash
# The local gates, the way CI runs them (Hammurabi's script, trimmed to the stages this repo has).
#
#   scripts/gates.sh [jvm|web|e2e|all]      (default: all)
#
# jvm = `check` (compile + detekt (zero findings) + tests + koverVerify (the floors in build.gradle.kts)) plus `:cli:installDist`
# (the launcher the schedule's runner image carries) and `:server:installDist` (the report app's launcher); the store's tests need Docker
# (Testcontainers).
# web = the report app's SPA in web/: `npm ci`, the API-contract drift check, eslint (zero findings), knip, the vitest suite in a
# shuffled order with its coverage floors, the production build and `npm audit` of the runtime dependencies. Node is the one in
# mise.toml (.nvmrc is the same pin for CI).
# e2e = the browser suite's DOCKER-FREE statics in e2e/: `npm ci`, eslint (zero findings), knip, tsc, the spec-to-scenario parity
# check and `npm audit`. The suite itself (`npm --prefix e2e test`: a store, the seeded runs and the app image started in Docker, a
# real browser) takes minutes and is NOT part of `all`; CI runs it nightly (`.github/workflows/e2e.yml`, `.claude/docs/ci.md`).
# Stops at the first failing gate and exits with its code.
#
# NEEDS THE NETWORK, and so is no gate a code change fails on its own (.claude/docs/ci.md): `npm ci` and `npm audit` (a live
# advisory database: the result changes overnight without a commit). CI-ONLY on purpose: the HIGH/CRITICAL Gradle lockfile
# vulnerability scan.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

which_gates="${1:-all}"
case "$which_gates" in
  jvm | web | e2e | all) ;;
  *)
    echo "usage: scripts/gates.sh [jvm|web|e2e|all]" >&2
    exit 2
    ;;
esac
if [ "$#" -gt 1 ]; then
  echo "usage: scripts/gates.sh [jvm|web|e2e|all]" >&2
  exit 2
fi

jvm_build() {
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

# The Node of mise.toml when mise is here (CI's setup-node reads .nvmrc instead).
use_mise_node() {
  if command -v mise > /dev/null 2>&1; then
    local node_home
    node_home="$(mise where node 2> /dev/null || true)"
    if [ -n "$node_home" ]; then
      PATH="$node_home/bin:$PATH"
      export PATH
    fi
  fi
}

web_gates() {
  use_mise_node
  # The shuffle seed is printed, so a shuffle-order failure can be replayed with
  # `cd web && npm run test:coverage -- --sequence.shuffle --sequence.seed=<seed>`.
  local seed="$RANDOM$RANDOM"
  echo "vitest shuffle seed: $seed"
  # --legacy-peer-deps: openapi-typescript declares a TypeScript ^5 peer while the repo uses TS 6 (web/README.md).
  # Chained with `&&`, not left to `set -e` (which does not apply here: run_gate calls this function as the left side of `||`),
  # so the first failing step is the status of the stage.
  (
    cd "$root/web" &&
      npm ci --legacy-peer-deps --no-audit --no-fund &&
      npm run check:api &&
      npm run lint &&
      npm run knip &&
      npm run test:coverage -- --sequence.shuffle --sequence.seed="$seed" &&
      npm run build &&
      npm audit --omit=dev --audit-level=high
  )
}

e2e_gates() {
  use_mise_node
  # Chained with `&&` for the reason web_gates gives. No --legacy-peer-deps: e2e/ has no openapi-typescript.
  (
    cd "$root/e2e" &&
      npm ci --no-audit --no-fund &&
      npm run lint &&
      npm run knip &&
      npm run typecheck &&
      npm run check:scenarios &&
      npm audit --audit-level=high
  )
}

summary=()
run_gate() { # <label> <function>
  local label="$1" fn="$2" start code=0
  start=$(date +%s)
  # `set -e` does not apply inside "$fn" here (it is the left side of `||`): each gate function must return its own
  # failing status explicitly (`|| return`) wherever a later command could mask it.
  "$fn" || code=$?
  local secs=$(($(date +%s) - start))
  if [ "$code" -ne 0 ]; then
    summary+=("FAIL  $label  ${secs}s  exit $code")
    printf '%s\n' "${summary[@]}"
    exit "$code"
  fi
  summary+=("PASS  $label  ${secs}s")
}

case "$which_gates" in
  jvm) run_gate jvm-build jvm_build ;;
  web) run_gate web-gates web_gates ;;
  e2e) run_gate e2e-static e2e_gates ;;
  all)
    run_gate jvm-build jvm_build
    run_gate web-gates web_gates
    run_gate e2e-static e2e_gates
    ;;
esac

printf '\n%s\n\n' "gates summary"
printf '%s\n' "${summary[@]}"
