#!/bin/bash
# A stub `pg_dump -Fc … -f FILE` for StoreBackupScriptTest: writes eleven bytes to FILE, then exits STUB_DUMP_EXIT (0).
while [ $# -gt 0 ]; do
  [ "$1" = -f ] && printf 'PGDMP-fake\n' > "$2"
  shift
done
exit "${STUB_DUMP_EXIT:-0}"
