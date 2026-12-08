# The report app: running it

The report app (`server/` and `web/`, DESIGN.md §4.3) runs in a container of its own, next to the store, with https on
`https://anubis.localhost:8091`. Everything is started by `scripts/app.sh`; `ops/app/compose.yaml` is never run by hand.

## One-time setup (the user's, once per machine)

`scripts/app.sh cert` needs mkcert on the PATH. It **never installs a certificate authority**: without mkcert it prints the two
commands and exits 1. Run them yourself:

```
brew install mkcert
mkcert -install      # adds mkcert's local CA to the system and browser trust stores; asks for your password
```

Then `scripts/app.sh cert` makes `~/.config/anubis/tls/anubis.localhost.p12` (umask 077, the directory 0700) with
`mkcert -pkcs12 -p12-file … anubis.localhost`. `*.localhost` resolves to loopback by itself in browsers and curl, so no hosts entry is
needed. The keystore's password is mkcert's fixed `changeit`: it guards a file that stays in that directory, it is not a secret of the app.

## Running it

1. `scripts/store.sh up`, the store (`persistence.md` "Running the store"); the app joins its network `anubis_default` and reaches the
   Postgres by its service name, `postgres`.
2. `scripts/app.sh up`: refuses unless the store container is running and the keystore exists; makes `report.password` and
   `app.password` when absent; gives the store's SELECT-only role `anubis_report` its login and the password of `report.password`
   (`ops/postgres/report-role.sql`, then `ALTER ROLE … LOGIN PASSWORD`, both over one `docker exec -i … psql -1` fed on stdin); builds the
   image and starts the app, waiting until it is healthy. It then prints the URL, the sign-in email and the **paths** of the files.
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
| `app.password` | `up`, when absent (0600, 48 hex characters) | the one account's password; mounted read-only (`ANUBIS_APP_PASSWORD_FILE`); the app refuses one under 24 characters; it is digested at start and not kept |
| `tls/anubis.localhost.p12` | `cert` (dir 0700, file 0600) | the https keystore, mounted read-only as a directory |
| `report.url` | `evidence on` | the base URL of the evidence links; absent means off |

Passwords reach the container as **files, never as environment values** (`docker inspect` and `/proc` show an environment). They reach
the database only as the environment of one `docker exec` (`-e NAME` with no value, so not on a command line) that `psql` reads with
`\getenv`, with `log_min_error_statement = panic` set first so a failing statement is not written to the server log; a failure's text is
shown with the password blanked out. `AppScriptTest` holds that no password is on a command line, in an output or in an error.

## What the container is

The image (`Dockerfile`, ported from Hammurabi's; base images by digest, `ComposeAppTest`) builds the SPA (Node of `mise.toml`) and
`:server:installDist` (strict dependency verification, behind `scripts/gradle-retry.sh`), and runs the latter on a Temurin JRE with the
web build at `WEB_STATIC_DIR`. The compose service:

- runs as the **host user's uid:gid** (`id -u`:`id -g`, passed by `app.sh`), so it can read the 0600 mounts; the image is root-owned and
  read-only to it; `read_only`, `tmpfs /tmp`, `cap_drop: ALL`, `no-new-privileges`, 512m memory;
- publishes **only the https connector, on the host's loopback**: `127.0.0.1:${ANUBIS_APP_PORT:-8091}:8443`. The app binds
  `0.0.0.0` inside the container (`ANUBIS_APP_TLS_HOST`) because the published port reaches its own interface; the plain connector (8080)
  is on the container's loopback and serves the health check only, never published. Nothing else is published, which is what stops a
  DNS-rebinding page from reaching the app;
- sets `dns_search: .`, so the single-label store host `postgres` never resolves through a search domain of the host's network;
- joins the store's network as an external one, `${ANUBIS_STORE_PROJECT:-anubis}_default`; it never loads the store's compose file.

## A lockout: restart the app

The one account locks after repeated wrong passwords, and the lockout lives in the app's memory. A local process that tries wrong
passwords can therefore lock the account out for a while (accepted: the sign-in guards a read-only report on loopback). To unlock at
once, or to apply a rotated password file (remove `report.password` or `app.password` first, then `up` makes a new one; `up` applies a
new report password to the role), restart: `scripts/app.sh down && scripts/app.sh up`.

## Evidence links

`scripts/app.sh evidence on` writes `https://anubis.localhost:<port>` to `report.url`; `off` removes it; `status` shows it. The CLI reads
the file when it reports to Toadie: present means each row carries a link to the run's result in the app, absent (the default) means no
links. A link opens only after the app is up and the browser trusts the mkcert CA.

## Overrides, and a throwaway for a live check

`ANUBIS_APP_PROJECT` (the compose project, default `anubis-app`), `ANUBIS_APP_PORT` (8091), `ANUBIS_STORE_PROJECT` (the store's, default
`anubis`), `ANUBIS_APP_EMAIL`, and the absolute paths `ANUBIS_APP_REPORT_PASSWORD_FILE`, `ANUBIS_APP_PASSWORD_FILE`, `ANUBIS_APP_TLS_DIR`
and `ANUBIS_APP_REPORT_URL_FILE`. A live check uses a throwaway store (`ANUBIS_STORE_PROJECT=anubis-wt ANUBIS_STORE_PORT=25442
ANUBIS_STORE_PASSWORD_FILE=<scratch> scripts/store.sh up`), a keystore made with `keytool` (CN and SAN `anubis.localhost`, password
`changeit`) in a scratch directory, and every override above pointing into a scratch directory and a project of its own; it never
touches `~/.config/anubis`, the real store or another stack's container. CI's `images` job (master pushes) builds the image and scans it
with Trivy (`ci.md`).
