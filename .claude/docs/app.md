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
2. `scripts/app.sh up`: refuses to run as root, and unless the store container is running and the keystore exists; gives the store's
   SELECT-only role `anubis_report` its login and its fixed password (`ops/postgres/report-role.sql`, then `ALTER ROLE anubis_report
   LOGIN PASSWORD 'anubis_report'`, both over one `docker exec -i … psql -1` fed on stdin; a checkout without that file is refused up
   front); builds the image and starts the app, waiting until it is healthy. It then prints the URL, the sign-in email and whether the
   password is the default or the caller's own (never the caller's value). No file is made or read: **no password file exists**.
3. Sign in at `https://anubis.localhost:8091` as `admin@anubis.local` with `changeme` (`ANUBIS_APP_EMAIL` and `ANUBIS_APP_PASSWORD`
   change them; see "Overrides"). The app logs one warning at start while the account has the default password.
4. `scripts/app.sh status` (the container, whether the keystore exists), `scripts/app.sh down` (the container goes; the store, its
   data and the keystore stay). The app has no state of its own.

The first `up` of a store that was never migrated shows the app's `/api/v1/ready` as 503 until a run has been kept
(`anubis run --all`, `--due`): the app only reads, and it never migrates. The store's schema must be at version 2 or newer.

## The boundary

The report role's password (`anubis_report`) and the sign-in (`admin@anubis.local` / `changeme`) are **committed local values**, as in
Toadie, Flow, Lettuce and Hammurabi (0.20.0, the user's decision; DESIGN.md "Fixed local credentials"). They are in
`ops/app/compose.yaml`, and `docker inspect` shows them; nothing is secret about them. **The boundary is that the app (`:8091`) and the
store (`:5441`) are published on this machine's loopback only** (`127.0.0.1:…`, pinned by `ComposeAppTest` and `StoreComposeTest`):
do not widen either binding, and know that a running container keeps its old binding until it is recreated (`scripts/app.sh up`
after a change). The lockout (5 failures, 15 minutes), the per-address rate limits, the cross-site guard, the in-memory sessions and
https are unchanged; they bound guessing, they do not make a public value private. Anyone on this machine who can reach the loopback
can sign in and read the history, which the store's own port already gives them. Before the app is reachable from anywhere else,
set a password of your own (below).

## The files

`scripts/app.sh` makes and reads **no file** of passwords. The one file is the https keystore, `~/.config/anubis/tls/anubis.localhost.p12`
(`cert`, dir 0700, file 0600), mounted read-only into the container as a directory. The password of the keystore is the fixed
`changeit`. The report role can change **its own** password (Postgres lets every role); that can only lock the app out, and the next
`up` sets it back. `AppScriptTest` holds that no password of the caller's is on a command line, in an output or in the SQL, and that
`up` makes no file.

## What the container is

The image (`Dockerfile`, ported from Hammurabi's; base images by digest, `ComposeAppTest`) builds the SPA (Node of `mise.toml`) and
`:server:installDist` (strict dependency verification, behind `scripts/gradle-retry.sh`), and runs the latter on a Temurin JRE with the
web build at `WEB_STATIC_DIR`. The compose service:

- runs as the **host user's uid:gid** (`id -u`:`id -g`, passed by `app.sh`), so it can read the 0600 keystore; the image is root-owned and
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
once, restart: `scripts/app.sh down && scripts/app.sh up`.

## Evidence links

A `--due` run is given the app's URL, `--report-url https://anubis.localhost:8091` or `ANUBIS_REPORT_URL`, and its reports to Toadie then carry
a link to each result's page in the app; without it (the default) there are no links, silently. A wrong URL is one `report:` note and an
`ERROR`, never a lost report. The switch for the hourly runner arrives with `scripts/schedule.sh` (`--evidence`). A link opens only after the app is up and the browser trusts its certificate (or you accept the warning).

## Overrides, and a throwaway for a live check

`ANUBIS_APP_PROJECT` (the compose project, default `anubis-app`), `ANUBIS_APP_PORT` (8091), `ANUBIS_STORE_PROJECT` (the store's, default
`anubis`), `ANUBIS_APP_EMAIL` (default `admin@anubis.local`), `ANUBIS_APP_PASSWORD` (default `changeme`; at least 8 characters, shorter is
refused before anything runs, and never shown) and the absolute path `ANUBIS_APP_TLS_DIR`. **The email and the password are read by compose from the environment
of the `up` that starts the container and are not remembered**: give them at every `up`, or the container goes back to the defaults
(`ANUBIS_APP_PASSWORD=… scripts/app.sh up`; the shell's history and process list then hold the value, so this is for a password you accept
as local). A live check uses a throwaway store (`ANUBIS_STORE_PROJECT=anubis-wt ANUBIS_STORE_PORT=25442
scripts/store.sh up`), a keystore made with `keytool` (CN and SAN `anubis.localhost`, password
`changeit`) in a scratch directory, and the overrides above pointing into a scratch directory and a project of its own; it never
touches `~/.config/anubis`, the real store or another stack's container. CI's `images` job (master pushes, and pull requests that change the image's inputs) builds the image and scans it
with Trivy (`ci.md`).
