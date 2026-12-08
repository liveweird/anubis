# The report app: running it

The report app (`server/` and `web/`, DESIGN.md §4.3) runs in a container of its own, next to the store, with https on
`https://anubis.localhost:8091`. Everything is started by `scripts/app.sh`; `ops/app/compose.yaml` is never run by hand.

## One-time setup (the user's, once per machine)

`scripts/app.sh cert` makes the https keystore with the JDK's `keytool` (JAVA_HOME's, else mise's pinned JDK, else one on the PATH):
nothing is installed and **no certificate authority** is made or trusted anywhere (0.18.1; until then it was mkcert and its CA). It
writes `~/.config/anubis/tls/anubis.localhost.p12` and its public certificate `anubis.localhost.crt` beside it (umask 077, the
directory 0700): a self-signed EC P-256 leaf for `anubis.localhost` ONLY (SAN `dns:anubis.localhost`, `CA:false`, key usage digital
signature, extended key usage server authentication, 825 days, macOS's limit for a TLS certificate). An existing keystore is kept, so
a trust already given stays valid; to make a new one, remove both files and run `cert` again (and trust the new one). The keystore's
password is the fixed `changeit` (also in `ops/app/compose.yaml`): it guards a file that stays in that directory, not a secret of the
app. `*.localhost` resolves to loopback by itself in browsers and curl, so no hosts entry is needed.

Then, to have the browsers trust it, run once yourself (it asks for your password; `cert` prints it with the real path):

```
security add-trusted-cert -r trustRoot -p ssl -s anubis.localhost -k ~/Library/Keychains/login.keychain-db ~/.config/anubis/tls/anubis.localhost.crt
```

It adds that one certificate to your login keychain, trusted for https to `anubis.localhost` and nothing else. Because the certificate
is not a CA, its key cannot vouch for any other site even if it leaked; the worst a reader of the key could do is pose as this app on
this machine. Undo: `security remove-trusted-cert ~/.config/anubis/tls/anubis.localhost.crt && security delete-certificate -c
anubis.localhost ~/Library/Keychains/login.keychain-db`. Safari and Chrome read the keychain; Firefox does too on macOS by default
(`security.enterprise_roots.enabled`), else accept its warning once. Without the trust the app still works behind the browser's warning.

## Running it

1. `scripts/store.sh up`, the store (`persistence.md` "Running the store"); the app joins its network `anubis_default` and reaches the
   Postgres by its service name, `postgres`.
2. `scripts/app.sh up`: refuses to run as root, and unless the store container is running and the keystore exists; makes
   `report.password` and `app.password` when absent (and their directory, 0700, when it makes it); refuses a password file that its group
   or others can reach (`chmod 600` it) and a password under 24 characters (both of them); gives the store's SELECT-only role
   `anubis_report` its login and the password of `report.password` (`ops/postgres/report-role.sql`, then `ALTER ROLE … LOGIN PASSWORD`,
   both over one `docker exec -i … psql -1` fed on stdin; a checkout without that file is refused up front); builds the image and
   starts the app, waiting until it is healthy; when this `up` made a password file the container is **recreated** (`--force-recreate`:
   one that started before mounts the file it saw then), and otherwise a hint says that a file replaced while the app ran needs `down`,
   then `up`. It then prints the URL, the sign-in email and the **paths** of the files.
3. Sign in at `https://anubis.localhost:8091` as `anubis@anubis.localhost` (`ANUBIS_APP_EMAIL` changes it) with the password in
   `~/.config/anubis/app.password`. Open the file; no command prints it.
4. `scripts/app.sh status` (the container, which files exist, whether evidence links are on), `scripts/app.sh down` (the container
   goes; the store, its data and every file stay). The app has no state of its own.

The first `up` of a store that was never migrated shows the app's `/api/v1/ready` as 503 until a run has been kept
(`anubis run --all`, `--due`): the app only reads, and it never migrates. The store's schema must be at version 2 or newer.

## The files (`~/.config/anubis/`, none ever printed)

| File | Made by | What |
|---|---|---|
| `report.password` | `up`, when absent (0600, `openssl rand -hex 24`) | the password of the SELECT-only role `anubis_report`; mounted read-only into the container, which reads it once (`ANUBIS_REPORT_PASSWORD_FILE`) |
| `app.password` | `up`, when absent (0600, 48 hex characters) | the one account's password; mounted read-only (`ANUBIS_APP_PASSWORD_FILE`); the app refuses one under 24 characters, and keeps only a digest of it in memory |
| `tls/anubis.localhost.p12` | `cert` (dir 0700, file 0600) | the https keystore, mounted read-only as a directory |
| `report.url` | `evidence on` (0600) | the base URL of the evidence links; absent means off |

Passwords reach the container as **files, never as environment values** (`docker inspect` and `/proc` show an environment). They reach
the database only as the environment of one `docker exec` (`-e NAME` with no value, so not on a command line) that `psql` reads with
`\getenv`. Before the SQL, for that session only, the script sets `log_min_error_statement = panic` (a failing statement's text),
`log_statement = 'none'` (every statement), `log_min_duration_statement = -1` and `log_min_duration_sample = -1` (a slow or sampled one)
and `log_transaction_sample_rate = 0` (a sampled transaction's statements), so the password is in no server log. Not covered:
`pg_stat_activity` shows the running statement's text to a superuser while it runs, and an auditing extension (the store's image has none)
would record on its own terms. A failure's text is shown with the password blanked out. A password file is read the way the app reads it:
every trailing newline and carriage return is dropped (`read_secret` in the script, `AppConfig` in the app), so the role and the app hold
the same password. `AppScriptTest` holds that no password is on a command line, in an output or in an error, and pins the SET lines.
The role can always change **its own** password (Postgres lets every role); that can only lock the app out, and the next `up` sets it back.

## What the container is

The image (`Dockerfile`, ported from Hammurabi's; base images by digest, `ComposeAppTest`) builds the SPA (Node of `mise.toml`) and
`:server:installDist` (strict dependency verification, behind `scripts/gradle-retry.sh`), and runs the latter on a Temurin JRE with the
web build at `WEB_STATIC_DIR`. The compose service:

- runs as the **host user's uid:gid** (`id -u`:`id -g`, passed by `app.sh`), so it can read the 0600 mounts; the image is root-owned and
  read-only to it; `read_only`, `tmpfs /tmp`, `cap_drop: ALL`, `no-new-privileges`, 512m memory, `pids_limit: 256`, and a json-file log of at
  most three files of 10 MB;
- publishes **only the https connector, on the host's loopback**: `127.0.0.1:${ANUBIS_APP_PORT:-8091}:8443`. The app binds
  `0.0.0.0` inside the container (`ANUBIS_APP_TLS_HOST`) because the published port reaches its own interface; the plain connector (8080)
  is on the container's loopback, never published, and with https on it serves **`GET /api/v1/health` only**: every other request on it
  (any method, any other path, the web app, the API) is a 404 problem (`PlainConnectorGuard`, told apart by the connection's scheme).
  Without a keystore (a local `:server:run`, the tests) the plain connector is the whole app. Nothing else is published, which is what
  stops a DNS-rebinding page from reaching the app;
- sets `dns_search: .` and `dns_opt: ndots:0`, so the single-label store host `postgres` never resolves through a search domain of the
  host's network;
- joins the store's network as an external one, `${ANUBIS_STORE_PROJECT:-anubis}_default`; it never loads the store's compose file.

## A lockout: restart the app

The one account locks after repeated wrong passwords, and the lockout lives in the app's memory. A local process that tries wrong
passwords can therefore lock the account out for a while (accepted: the sign-in guards a read-only report on loopback). To unlock at
once, restart: `scripts/app.sh down && scripts/app.sh up`. To rotate a password, remove `report.password` or `app.password` and run `up`:
it makes a new one (a new report password is applied to the role) and recreates the container, which reads it. A file you replace by
other means is read only when the app starts: `down`, then `up` (`up` says so when it made nothing).

## Evidence links

`scripts/app.sh evidence on` writes `https://anubis.localhost:<port>` to `report.url`; `off` removes it; `status` shows it. The CLI reads
the file when it reports to Toadie: present means each row carries a link to the run's result in the app, absent (the default) means no
links. A link opens only after the app is up and the browser trusts its certificate (or you accept the warning).

## Overrides, and a throwaway for a live check

`ANUBIS_APP_PROJECT` (the compose project, default `anubis-app`), `ANUBIS_APP_PORT` (8091), `ANUBIS_STORE_PROJECT` (the store's, default
`anubis`), `ANUBIS_APP_EMAIL`, and the absolute paths `ANUBIS_APP_REPORT_PASSWORD_FILE`, `ANUBIS_APP_PASSWORD_FILE`, `ANUBIS_APP_TLS_DIR`
and `ANUBIS_APP_REPORT_URL_FILE`. A live check uses a throwaway store (`ANUBIS_STORE_PROJECT=anubis-wt ANUBIS_STORE_PORT=25442
ANUBIS_STORE_PASSWORD_FILE=<scratch> scripts/store.sh up`), a keystore made with `keytool` (CN and SAN `anubis.localhost`, password
`changeit`) in a scratch directory, and every override above pointing into a scratch directory and a project of its own; it never
touches `~/.config/anubis`, the real store or another stack's container. CI's `images` job (master pushes, and pull requests that change the image's inputs) builds the image and scans it
with Trivy (`ci.md`).
