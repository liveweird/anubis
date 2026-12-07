#!/usr/bin/env bash
# The hourly schedule on the user's Mac (DESIGN.md §4.2 "Where it runs", M1-2a): a launchd agent that runs `anubis run --due`
# against Toadie (localhost:8081) every hour.
#
#   scripts/schedule.sh render               print the agent's plist
#   scripts/schedule.sh install [--no-load]  copy the built launcher out of the repo, write the plist, load the agent
#   scripts/schedule.sh status               the agent's state, last exit code and the end of its log
#   scripts/schedule.sh run-now              start one run now (it still logs to the log)
#   scripts/schedule.sh uninstall            unload the agent and remove the plist and the installed launcher (logs stay)
#
# Install copies cli/build/install/anubis (build it first: scripts/gates.sh) to ~/.local/share/anubis/releases/<version>, with
# the wrapper ops/launchd/anubis-due, and points ~/.local/share/anubis/current at it: the schedule runs a fixed build, never the
# repo's working tree. A loaded agent is unloaded first (launchd stops a run in progress) and loaded again afterwards. It also writes the JDK path into the plist (launchd has no mise), so re-run install after a JDK change.
# Logs: ~/Library/Logs/anubis/due.log (each run) and launchd.log (launchd's own output, normally empty).
#
# For tests: ANUBIS_HOME (the install root), LAUNCH_AGENTS (the plist directory), ANUBIS_LOG_DIR and ANUBIS_DIST (the launcher
# to install) override the defaults.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
label="ch.nokillswit.anubis.due"
interval=3600
home="${ANUBIS_HOME:-$HOME/.local/share/anubis}"
releases="$home/releases"
agents="${LAUNCH_AGENTS:-$HOME/Library/LaunchAgents}"
log_dir="${ANUBIS_LOG_DIR:-$HOME/Library/Logs/anubis}"
dist="${ANUBIS_DIST:-$root/cli/build/install/anubis}"
plist="$agents/$label.plist"

die() {
  echo "schedule: $*" >&2
  exit 1
}

usage() {
  echo "usage: scripts/schedule.sh render | install [--no-load] | status | run-now | uninstall" >&2
  exit 2
}

java_home() {
  if [ -n "${JAVA_HOME:-}" ]; then
    echo "$JAVA_HOME"
  elif command -v mise > /dev/null 2>&1; then
    (cd "$root" && mise where java)
  else
    die "no JDK: set JAVA_HOME, or install mise and run 'mise install'"
  fi
}

xml() {
  sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g' <<< "$1"
}

render() {
  local java
  java="$(java_home)"
  cat << EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>$label</string>
  <key>ProgramArguments</key>
  <array>
    <string>$(xml "$home/current/anubis-due")</string>
  </array>
  <key>StartInterval</key>
  <integer>$interval</integer>
  <key>RunAtLoad</key>
  <false/>
  <key>EnvironmentVariables</key>
  <dict>
    <key>JAVA_HOME</key>
    <string>$(xml "$java")</string>
    <key>ANUBIS_LOG_DIR</key>
    <string>$(xml "$log_dir")</string>
    <key>PATH</key>
    <string>/usr/bin:/bin:/usr/sbin:/sbin</string>
  </dict>
  <key>StandardOutPath</key>
  <string>$(xml "$log_dir/launchd.log")</string>
  <key>StandardErrorPath</key>
  <string>$(xml "$log_dir/launchd.log")</string>
  <key>ProcessType</key>
  <string>Background</string>
  <key>LowPriorityIO</key>
  <true/>
  <key>Nice</key>
  <integer>10</integer>
</dict>
</plist>
EOF
}

loaded() {
  launchctl print "gui/$(id -u)/$label" > /dev/null 2>&1
}

# Unloads the agent and waits until launchd has let go of it: launchd kills a run in progress, so no run uses files that are
# about to be swapped, and a bootstrap straight after does not meet the old job (launchctl's "Input/output error").
unload() {
  launchctl bootout "gui/$(id -u)/$label" 2> /dev/null || true
  local waited=0
  while loaded; do
    [ "$waited" -lt 30 ] || die "launchd still holds $label after 15 s; try again"
    sleep 0.5
    waited=$((waited + 1))
  done
}

install() {
  local load=yes
  case "${1:-}" in
    "") ;;
    --no-load) load=no ;;
    *) usage ;;
  esac
  [ -x "$dist/bin/anubis" ] || die "no launcher at $dist: build it first (scripts/gates.sh)"
  local java version
  java="$(java_home)"
  version="$(JAVA_HOME="$java" "$dist/bin/anubis" --version | awk 'NR == 1 { print $2 }')" || die "$dist/bin/anubis --version failed"
  [[ "$version" =~ ^[0-9A-Za-z.+-]+$ ]] || die "$dist/bin/anubis --version printed no version"

  local was_loaded=no
  if loaded; then
    was_loaded=yes
    unload
  fi
  mkdir -p "$releases" "$agents" "$log_dir"
  rm -rf "$releases/$version.new"
  cp -R "$dist" "$releases/$version.new"
  cp "$root/ops/launchd/anubis-due" "$releases/$version.new/anubis-due"
  chmod 755 "$releases/$version.new/anubis-due"
  rm -rf "${releases:?}/$version"
  mv "$releases/$version.new" "$releases/$version"
  ln -sfn "releases/$version" "$home/current"
  # Only the installed release stays; nothing else under $home is touched (the store and the workspace may live there later).
  local entry
  for entry in "$releases"/*; do
    [ "$(basename "$entry")" = "$version" ] || rm -rf "$entry"
  done

  render > "$plist.new"
  if command -v plutil > /dev/null 2>&1; then
    plutil -lint -s "$plist.new" || die "the plist $plist.new is not valid"
  fi
  mv "$plist.new" "$plist"
  echo "schedule: anubis $version installed in $releases/$version; agent plist $plist"

  [ -f "$HOME/.config/anubis/toadie-report.key" ] || echo "schedule: no Toadie report key at ~/.config/anubis/toadie-report.key: every run will fail" >&2
  [ -f "$HOME/.config/anubis/github.token" ] || echo "schedule: no GitHub token at ~/.config/anubis/github.token: runs are anonymous, about one repo an hour" >&2
  [ -f "$HOME/.config/anubis/store.password" ] || echo "schedule: no store password at ~/.config/anubis/store.password: runs are not kept (scripts/store.sh up)" >&2

  if [ "$load" = yes ]; then
    launchctl bootstrap "gui/$(id -u)" "$plist"
    echo "schedule: agent $label loaded: anubis run --due every $((interval / 60)) minutes, the first in an hour (run-now starts one)"
  elif [ "$was_loaded" = yes ]; then
    echo "schedule: agent $label unloaded for the install and left unloaded (--no-load)"
  else
    echo "schedule: not loaded (--no-load)"
  fi
}

status() {
  if [ -f "$plist" ]; then
    echo "plist: $plist"
  else
    echo "plist: none (not installed)"
  fi
  if [ -L "$home/current" ]; then
    echo "installed: $(readlink "$home/current") in $home"
  fi
  local state
  if state="$(launchctl print "gui/$(id -u)/$label" 2> /dev/null)"; then
    grep -E '^[[:space:]]*(state|last exit code|runs) =' <<< "$state" | sed 's/^[[:space:]]*/agent: /' || echo "agent: loaded"
  else
    echo "agent: not loaded"
  fi
  if [ -f "$log_dir/due.log" ]; then
    echo "--- $log_dir/due.log (end)"
    tail -n 20 "$log_dir/due.log"
  fi
}

# Starts a run now. A run already going is left alone (no -k): launchd never runs the agent twice at once.
run_now() {
  loaded || die "agent $label is not loaded: scripts/schedule.sh install"
  launchctl kickstart "gui/$(id -u)/$label"
  echo "schedule: started; see scripts/schedule.sh status"
}

uninstall() {
  unload
  rm -f "$plist"
  rm -rf "${releases:?}" "${home:?}/current"
  rmdir "$home" 2> /dev/null || true
  echo "schedule: agent $label unloaded and removed; logs kept in $log_dir"
}

case "${1:-}" in
  render) [ "$#" -eq 1 ] || usage; render ;;
  install) [ "$#" -le 2 ] || usage; shift; install "${1:-}" ;;
  status) [ "$#" -eq 1 ] || usage; status ;;
  run-now) [ "$#" -eq 1 ] || usage; run_now ;;
  uninstall) [ "$#" -eq 1 ] || usage; uninstall ;;
  *) usage ;;
esac
