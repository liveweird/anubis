#!/bin/bash
# A stub `docker` for StoreBackupScriptTest: records every call (its arguments, and how many password variables reached it: never a
# value) and answers like a small engine. A `docker run --entrypoint sh` really runs its script, on the host, with the volume's
# /backups swapped for the directory STUB_BACKUPS (the in-container scripts' logic is what the tests hold), and finds `pg_dump` in
# this directory. What a test can ask for: STUB_STORE (the store's container id, "" for none), STUB_NETWORK_CONTAINERS (what runs on
# the store's network: `<id> <name>` lines), STUB_NETWORK_EXIT, STUB_VOLUME_EXIT, STUB_IMAGE, STUB_FACTS (the dump's, in a scratch database), STUB_FACTS_STORE (the store's), STUB_STORE_NO_SCHEMA (the store positively has no Flyway table), STUB_STORE_QUERY_FAIL and STUB_STORE_FACTS_FAIL (its answers fail), STUB_PSQL_FAIL_ON (a psql
# statement that fails), STUB_LIST_EXIT, STUB_RESTORE_EXIT, STUB_COMPOSE_EXIT.
names=$(env | cut -d= -f1 | grep -ci password || true)
{ printf 'passwords=%s\037' "$names"; printf '%s\037' "$@"; printf '\036'; } >> "$STUB_CALLS"
case "$1" in
  compose)
    case " $* " in
      *" config --images "*) echo "${STUB_IMAGE-postgres:stub@sha256:0}" ;;
    esac
    exit "${STUB_COMPOSE_EXIT:-0}"
    ;;
  ps)
    case "$*" in
      *service=postgres*) echo "${STUB_STORE-store123}" ;;
      *) printf '%b' "${STUB_NETWORK_CONTAINERS-store123 anubis-postgres-1\n}" ;;
    esac
    ;;
  network) exit "${STUB_NETWORK_EXIT:-0}" ;;
  volume) exit "${STUB_VOLUME_EXIT:-0}" ;;
  run)
    shift
    entry=""
    while [ $# -gt 0 ]; do
      if [ "$1" = --entrypoint ]; then
        entry="$2"
        shift 3 # the option, its value and the image
        break
      fi
      shift
    done
    case "$entry" in
      sh)
        script="${2//\/backups/$STUB_BACKUPS}"
        shift 2
        sh -c "$script" "$@"
        exit $?
        ;;
      psql)
        db=""
        previous=""
        for argument in "$@"; do
          [ "$previous" = -d ] && db="$argument"
          previous="$argument"
        done
        case "$*" in
          *"${STUB_PSQL_FAIL_ON:-NO-SUCH-STATEMENT}"*) echo "psql: stub failure" >&2; exit 1 ;;
          *to_regclass*)
            [ -z "${STUB_STORE_QUERY_FAIL:-}" ] || { echo "psql: server closed the connection" >&2; exit 1; }
            if [ -n "${STUB_STORE_NO_SCHEMA:-}" ]; then echo t; else echo f; fi
            ;;
          *SELECT*)
            if [ "$db" = anubis ]; then
              [ -z "${STUB_STORE_FACTS_FAIL:-}" ] || { echo "psql: server closed the connection" >&2; exit 1; }
              echo "${STUB_FACTS_STORE-6|12|34}"
            else
              echo "${STUB_FACTS-6|12|34}"
            fi
            ;;
        esac
        ;;
      pg_restore)
        case "$*" in
          *--list*) exit "${STUB_LIST_EXIT:-0}" ;;
        esac
        exit "${STUB_RESTORE_EXIT:-0}"
        ;;
    esac
    ;;
esac
exit 0
