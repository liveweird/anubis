# The report app: running it

The report app (`server/` and `web/`, DESIGN.md §4.3) runs in a container of its own, next to the store, with https on
`https://anubis.localhost:8491`. Everything is started by `scripts/app.sh`; `ops/app/compose.yaml` is never run by hand.

## Optional setup (the user's, once per machine)

Nothing is needed to run the app: `scripts/app.sh up` makes its https keystore itself. It is a self-signed EC P-256 leaf for
`anubis.localhost` ONLY (SAN `dns:anubis.localhost`, `CA:false`, key usage digital signature, extended key usage server authentication,
825 days, macOS's limit for a TLS certificate), made by **keytool in a one-off container of the app's own image** (the pinned JRE has
it) and kept in the Docker volume `<project>_tls` (`anubis-app_tls`): no JDK on the host, **no file of Anubis's on the host**, and no
certificate authority anywhere. `scripts/app.sh cert` does the same without starting the app. A keystore the volume already has is
kept, so a trust already given stays valid. The keystore's password is the fixed `changeit`: it guards a file inside a volume, not a
secret of the app. `*.localhost` resolves to loopback by itself in browsers and curl, so no hosts entry is needed.

To have the browsers trust the certificate, run once yourself in **zsh** (it asks for your password; `scripts/app.sh certificate`
prints the PEM and nothing else, and zsh's `=( )` hands `security` a temporary file it removes itself; `security` cannot read a pipe
or bash's `<( )`):

```
security add-trusted-cert -r trustRoot -p ssl -s anubis.localhost -k ~/Library/Keychains/login.keychain-db =(scripts/app.sh certificate)
```

(use the script's absolute path; `cert` and `up` print the line with it). In bash: `scripts/app.sh certificate > "$(mktemp)"`, trust that
file, and remove it. It adds that one certificate to your login keychain, trusted for https to `anubis.localhost` and nothing else.
Because the certificate is not a CA, its key cannot vouch for any other site even if it leaked; the worst a reader of the key could do is
pose as this app on this machine. Undo: `security remove-trusted-cert =(scripts/app.sh certificate) && security delete-certificate -c
anubis.localhost ~/Library/Keychains/login.keychain-db`. Safari and Chrome read the keychain; Firefox does too on macOS by default
(`security.enterprise_roots.enabled`), else accept its warning once. Without the trust the app still works behind the browser's warning.

## Running it

1. `scripts/store.sh up`, the store (`persistence.md` "Running the store"); the app joins its network `anubis_default` and reaches the
   Postgres by its service name, `postgres`.
2. `scripts/app.sh up`: refuses to run unless the store container is running; gives the store's SELECT-only role `anubis_report` its
   login and its fixed password (`ops/postgres/report-role.sql`, then `ALTER ROLE anubis_report LOGIN PASSWORD 'anubis_report'`, both
   over one `docker exec -i … psql -1` fed on stdin; a checkout without that file is refused up front); builds the image; makes the
   keystore in the volume when it has none; starts the app, waiting until it is healthy. It then prints the URL, the sign-in email and
   whether the password is the default or the caller's own (never the caller's value). No file is made or read.
3. Sign in at `https://anubis.localhost:8491` as `admin@anubis.local` with `changeme` (`ANUBIS_APP_EMAIL` and `ANUBIS_APP_PASSWORD`
   change them; see "Overrides"). The app logs one warning at start while the account has the default password.
4. `scripts/app.sh status` (the container, `app: image [<version> ]<revision>[ (dirty)]`: the release (`version = "x.y.z"` of the root `build.gradle.kts`) and the
   commit the image was built from, which `cert` and `up` pass to the build as the image's labels `org.opencontainers.image.version` (it
   overrides the Ubuntu base image's own, `24.04`; shown only when it is a release), `org.opencontainers.image.revision` and `ch.nokillswit.anubis.dirty`
   (`unknown` when git cannot say), and whether the keystore volume exists), `scripts/app.sh down` (the container goes; the store,
   its data and the keystore volume stay). The app has no state of its own.

The first `up` of a store that was never migrated shows the app's `/api/v1/ready` as 503 until a run has been kept
(`anubis run --all`, `--due`): the app only reads, and it never migrates. The store's schema must be at version 3 or newer (4 for the pack pages' "adopted by", 6 for the runner's health line).

## The catalogue pages (M2-9b)

The report app has a page per pack version, behind the same sign-in (the page an ADR links, DESIGN.md §5.5, §6.1, Q5): `/packs` (every
version this release ships, grouped by name, the newest first, with its status, dimension and "adopted by") and `/packs/<id>` (for example
`https://anubis.localhost:8491/packs/docs.v1`: the id, status and dimension, the description, "adopted by", each check with what it
measures, where it applies (`appliesTo`: the traits a repo must have) and the pack's bounds on it (`≤`, `≥`, or the ratchet), a **"How to comply"** text
per check (0.43.0: what Anubis reads, how to keep each measurement within its bar, when it cannot measure; below), the changelog, the other versions;
`/packs/<id>#check-<check id>` scrolls to the check). A signed-out visitor to either lands on it after signing in (the sign-in keeps the address, query and fragment). The
overview's pack column headers link to their page, and the navigation has "Packs".

The API is `GET /api/v1/packs` and `GET /api/v1/packs/{id}` (spec: `documentation.yaml`; DTOs `PackDtos.kt`, routes `PackRoutes.kt`; an id this
release does not ship is a `404` problem). **What is listed is the release's own packs**: `PackCatalogue.builtIn()` in core (`engine/`), the
manifests of the jar's `packs/index` that `anubis` runs (read through `PackManifests`, never copied), deprecated ones included so an old ADR's
link keeps working, with the manifest's leading `#` comment block as the description (`PackManifest.description`) and each check's `measures`
from the checks' own declarations (`Catalog.measures()`; the checks are built over clients that refuse every call, so the app reaches nothing).
**"Adopted by" comes from the store and nothing else**: the distinct rule keys of the `known_pairs` per pack (`History.adoptions()`,
`persistence.md` "The known pairs"), that is "as last seen in Toadie's due work"; the page says so, and a pack whose key is not bound in Toadie,
or that nothing has listed yet, shows none. The app calls no Toadie and runs no migration. The read needs schema V4. **The pages never need
the store**: the catalogue is the jar's, and an ADR links the page, so when the read fails (the store is down, or older than V4 and has no
`known_pairs`) the routes still answer `200` with `adoptedBy` null, one `warn` line in the log (the request, never the store's words), and
the web says "Adoption unknown: the history store did not answer" on both pages: unknown, not none. **How to comply** (0.43.0) is
`core/src/main/resources/guidance/<check id>.markdown`, one per check, read by `CheckGuidance` (`engine/`; the jar's `guidance/index` lists
them; at most 3,000 bytes, `###` at most; `CheckGuidanceTest` holds one per check of the catalogue). The extension is `.markdown`, not `.md`,
because the texts name files of the assessed repo, which Anubis's own `docs.v2` would read as broken references. The text is English content,
like the description; it names no bar (the page shows the version's bars beside it), so it never changes with a pack version. The run report
links each check to it, and `anubis try` (and `scripts/check.sh`) prints it after a check that breaks or cannot measure. (The other pages need only V3.) The older
version's notice links the highest newer version that is not incubating, and none when there is no such version.

## The accepted baselines

`anubis baseline accept` (Q15, store V3 `baseline_acceptances`) is a CLI act and stays one: **the app only reads it**, through the report role like
everything else (no write endpoint, no migration; `persistence.md` "Re-accepting a ratchet's baseline"). The store keeps no name for who accepted:
what is shown is what moved (check, measurement, the baseline before and after), when and why. The read needs schema V3, so the app's minimum
(`MIN_SCHEMA_VERSION`, the readiness probe and the "schema is older" 503) is now 3.

- **A result's ratchet** (`GET /api/v1/results/{id}`): a threshold's `acceptance` (null for any other threshold) is the newest acceptance of that
  measurement made **before the result was kept** (its `result_id` is smaller: an acceptance records the newest kept result at its time) whose
  `newValue` IS the threshold's `limit`, that is the baseline the result was judged against is still the one a person accepted; a run that
  advanced the baseline since leaves nothing to point at. The result an acceptance was made from was judged against the baseline before it and
  shows none. The run report's thresholds table shows it under the reason (`AcceptanceNote`): `Baseline accepted 4 days ago (2026-12-05 09:30 UTC) · 5 → 8` (the age is
  the report's, the exact instant beside it, "just now" for an instant ahead of the page's clock; "no baseline" for a first one) and `Reason: …` in full. **The reason is the user's own text** (at most 500
  characters): it is rendered as text with its line breaks (`white-space: pre-wrap`), never as markdown or HTML.
- **A pair's trend** (`GET /api/v1/trend?repo=&pack=`): `acceptances`, the pair's re-acceptances newest first, at most 50 (`MAX_ACCEPTANCES`), the same
  whatever page of results is asked for (`History.acceptances`: the pair is the index `baseline_acceptances_pair`'s prefix and its few rows are sorted by id; a result's ratchets read one row per measurement with `DISTINCT ON`). The trend page shows them as an "Accepted
  baselines" section (`AcceptedBaselines`) between the chart and the results table, absent when there are none, also on a page past the last. They are
  not marked on the chart: its x axis is a label per result, not a time axis.

## The runner's health (0.26.0)

`GET /api/v1/runner` (inside `protectedRoutes`, read through `HistoryReads` like the rest, spec-first, `RunnerRoutes.kt`) judges the attempts the
CLI records at the end of every `--due` run and sweep (`persistence.md` "Every attempt of the runner"; `schedule.md`). The answer is `status`
(`OK`, `STALE`, `FAILING`, `UNKNOWN`), `reasons` (each a `code`: `NO_RECENT_ATTEMPT`, `NO_RECENT_KEPT_SWEEP` or `CONSECUTIVE_ERRORS`; the `kind`; `at`, the
instant it was last heard of, for the first two; `count` and the newest attempt's `note` for the last), `now` (the server's clock: ages are told against it) and,
per kind (`due`, `sweep`), the `newest` attempt (with its `trouble`, `sweepHours` and `intervalSeconds`), its `consecutiveErrors` and the `newestKept` one. **The thresholds are
the server's** (the page words the reasons, it decides nothing). An attempt is as old as the LATER of its start and its finish (a sweep that has run for
50 minutes is not late for it: its row is written when it ends). **The loop's two settings are the newest DUE attempt's that recorded each** (an older
release's or a manual run's attempt resets nothing; the read side finds them, and the answer carries them as `sweepHours` and `intervalSeconds`):
`sweepHours` (the loop's `ANUBIS_SWEEP_HOURS`) and `intervalSeconds` (`ANUBIS_DUE_INTERVAL`). The limit L for an attempt is twice the interval and at
least 2 h (a 3 h interval: 6 h; unknown: 2 h). A sweep switched off (`sweepHours` 0) is not judged at all (no stale attempt, no stale kept sweep, no
errors); N hours and a kept sweep is late after N h + L; unknown (an older row) and N is 24, so 26 h at the default.

| Condition | Status |
|---|---|
| the newest due attempt, or (sweep on) the newest sweep attempt, ended MORE than L ago (2 h at the default hourly loop) | `STALE` |
| (sweep on) the newest sweep attempt that kept a run ended MORE than N h + L ago (26 h by default) | `STALE` |
| 3 or more attempts in a row, newest first, of one kind that were errors: an exit other than 0 and 1, or a run with `trouble` (a time-out never gets a row; a check that could not measure is trouble) | `FAILING` |
| no attempt of either kind (a runner never run, or a store older than V6, which is served, never a 503) | `UNKNOWN` |
| none of the above | `OK` |

`FAILING` wins over `STALE`. A kind with no attempt is not judged (a due run that never ran does not fail the sweep, and the reverse). A sweep with
attempts but no kept run is not judged by the kept age (a first day, or a store that never kept one: the limit L on its attempts still holds). With no
row at all for L (the runner down, or its runs timing out: exit 124 writes no row) the reason says "no attempt recorded for N hours: the runner may be
down or its runs may be timing out". A store that cannot answer is the usual 503.

The SPA shows it as the **runner line** (`RunnerLine`) between the overview's title and its matrix: when `OK` one dimmed `status` line, `Runner: due run
12 minutes ago · sweep 3 hours ago (40 results)` (the sweep part is the newest KEPT one, "no sweep kept yet" when there are attempts but none kept, and left out
when none, and `sweep off` when the runner's sweep setting is off); `UNKNOWN` is `Runner: no run recorded yet`; `STALE` a yellow Mantine Alert (`role="status"`) and `FAILING` a red one (`role="alert"`), each with its
reasons, e.g. `No due run has been recorded for 5 hours: the runner may be down or its runs may be timing out; see scripts/schedule.sh status.` or `The last 3 due runs ended in an error: store:
connection refused`. The line's own query never takes the page down: while it loads it is absent and a failure is one dimmed `Runner: status
unavailable`. Colours are Mantine's light variants and dimmed text (readable in both schemes, `tones.ts`). The e2e seed records a healthy runner.

## The theme and the changelog (0.25.0)

Both are ported from Adder (`~/Sources/adder/web/src`), and both live in the SPA alone: no endpoint, no store, no migration.

**The theme** is light, dark or system, a SegmentedControl in the header's **account popover** (`web/src/components/AccountMenu.tsx`, Adder's `UserMenu`
without a name or email: Anubis has one account and no users API; a Mantine `Popover`, a labelled dialog, never a `role="menu"`, which ARIA
forbids radiogroups in; Tab walks the language group, the theme group, the Changelog link and the Sign out button, Escape closes it and returns
focus to the trigger). The same popover holds the language (the `LanguageSwitcher`, which the sign-in card keeps), the changelog and Sign out. `MantineProvider` mounts `defaultColorScheme="auto"`, so a device that never picked follows the browser;
Mantine keeps the pick in `localStorage` (`mantine-color-scheme-value`), and `web/public/color-scheme.js` (an external file: the CSP forbids inline
scripts) stamps it on `<html>` before the bundle loads, so the first paint is already the right scheme. A colour is never a fixed shade of one
scheme: text that says better or worse is `tones.ts` (Mantine's `light-color` variables, over 5:1 on white and over 14:1 on the dark body), the
"dimmed" text is one step stronger than Mantine's default in each scheme (`theme.ts`'s `cssVariablesResolver`, handed to the provider in
`main.tsx` and in the tests' `render.tsx`), and a surface or border uses `light-dark(...)` or Mantine's own variables. A new colour is checked
against both bodies (white and dark-7, `#242424`) for 4.5:1 as text and 3:1 as a mark.

**The changelog** is the page `/changelog` (inside the signed-in shell, lazy), reached from the account menu and from the version, `vX.Y.Z`,
at the navigation's foot (`VersionStamp`). Its entries are authored in `web/src/changelog/entries.ts`, newest first, one per release, each a bold
title and two to five bullets in English and in Polish, shorter than the GitHub release notes; they are bundled, never fetched, and rendered by
`MarkdownView` (react-markdown with GFM, no raw HTML). `useChangelogSeen` keeps `anubis.changelog` in `localStorage`: while the newest version
has not been opened on this device, a blue dot (`UnreadCue`) rides the account menu's button, and the popover's Changelog link carries a "New"
badge; opening the page clears both.

**A release adds its entry** to `entries.ts`, bumps `APP_VERSION` in `web/src/changelog/version.ts` (a tiny module, so the shell never imports
the bilingual entries) and bumps the root `build.gradle.kts` `version` and the spec's `info.version`. `web/src/changelog/entries.test.ts` pins all four to
each other. Vite's test-mode file allowlist admits the build file and spec for this check. The test also checks the order and shape
of the entries. The e2e specs (`theme.spec.ts`, `changelog.spec.ts`) assert no exact version.

## Guided tutorials (0.49.0)

The signed-in header's help icon opens a guide for the current page. Overview, Runs, Packs and the Changelog each have a guide.
Trend, run reports and individual pack pages have their own guides. **All tutorials** opens the library with the four sidebar sections
and a quick tour. The library also opens directly on an unmatched page.

The guides live in `web/src/tutorials/`, with copy and diagram labels in the English and Polish locale bundles. Step targets use
`data-tour` attributes. A step can still be read when its target is offscreen, hidden on mobile or missing because there is no data.
The guides run in the browser over the current page and require no server calls of their own.

## The boundary

The report role's password (`anubis_report`) and the sign-in (`admin@anubis.local` / `changeme`) are **committed local values**, as in
Toadie, Flow, Lettuce and Hammurabi (0.20.0, the user's decision; DESIGN.md "Fixed local credentials"). They are in
`ops/app/compose.yaml`, and `docker inspect` shows them; nothing is secret about them. **The boundary is that the app (`:8491`) and the
store (`:5441`) are published on this machine's loopback only** (`127.0.0.1:…`, pinned by `ComposeAppTest` and `StoreComposeTest`):
do not widen either binding, and know that a running container keeps its old binding until it is recreated (`scripts/app.sh up`
after a change). **"This machine's loopback" is this Mac and every container on its engine**, not only the user's own processes: a
container reaches the Mac's loopback through `host.docker.internal`, so any container of any project on this engine (a stack of a
sibling, a throwaway, an image someone runs) can reach both ports. The lockout (5 failures, 15 minutes), the per-address rate limits,
the cross-site guard, the in-memory sessions and https are unchanged; they bound guessing, they do not make a public value private.
Anyone on this Mac, or in a container of its engine, who can reach the loopback can sign in and read the history, which the store's
own port already gives them (and write it: the store's owner password is the same kind of committed literal). Before the app is
reachable from anywhere else, set a password of your own (below).

## The files

**None on the host.** The one thing `scripts/app.sh` keeps is the keystore, in the Docker volume `<project>_tls` (`anubis-app_tls`),
external to compose so that `down` can never remove a certificate the user trusted. The script makes the volume, and fills it with
`keytool` in a one-off container of the app's own image (`docker run --rm --network none --read-only --cap-drop ALL --security-opt
no-new-privileges --tmpfs /tmp`, the volume mounted read-write for `-genkeypair` and read-only for `-list` and `-exportcert`); the
image's `/run/tls` is owned by its user 10001 and private (0700), the app's user, so a volume made empty takes that owner and mode.
**A new certificate:** `scripts/app.sh down`, `docker volume rm anubis-app_tls`, `scripts/app.sh up`, then trust the new one again (and
remove the old trust). The report role can change **its own** password (Postgres lets every role); that can only lock the app out, and
the next `up` sets it back. `AppScriptTest` holds that no caller's password is on a command line, in an output or in the SQL, that no
command makes or reads a file under HOME, and the one-off's exact flags (`AppCertScriptTest`).

## What the container is

The image (`Dockerfile`, ported from Hammurabi's; base images by digest, `ComposeAppTest`) builds the SPA (Node of `mise.toml`) and
`:server:installDist` (strict dependency verification, behind `scripts/gradle-retry.sh`), and runs the latter on a Temurin JRE with the
web build at `WEB_STATIC_DIR`. The Dockerfile has six stages, `web, server, cli, base, runner, runtime`: `base` (the JRE with the security
floors, `/app`, the user 10001) is shared with the schedule's **runner** (the `:cli` distribution, git and the loop `ops/schedule/anubis-due`;
`--target runner`), and `runtime`, the app, is the LAST stage, so a plain `docker build .` and this compose file's `target: runtime` build
it. `.dockerignore` keeps `cli/src/` but not its tests, and `ops/` but not `ops/schedule/anubis-due`. The compose service:

- runs as the **image's user 10001** (no `user:` in the compose file; nothing is mounted from the host and the keystore volume belongs to
  that user); the image is root-owned and read-only to it; `read_only`, `tmpfs /tmp`, `cap_drop: ALL`, `no-new-privileges`, 512m memory, `pids_limit: 256`, and a json-file log of at
  most three files of 10 MB;
- publishes **only the https connector, on the host's loopback**: `127.0.0.1:${ANUBIS_APP_PORT:-8491}:8443`. The app binds
  `0.0.0.0` inside the container (`ANUBIS_APP_TLS_HOST`) because the published port reaches its own interface; the plain connector (8080)
  is on the container's loopback, never published, and with https on it serves **`GET /api/v1/health` only**: every other request on it
  (any method, any other path, the web app, the API) is a 404 problem (`PlainConnectorGuard`, told apart by the connection's scheme).
  Without a keystore (a local `:server:run`, the tests) the plain connector is the whole app. Nothing else is published, which is what
  stops a DNS-rebinding page from reaching the app;
- sets `dns_search: .` and `dns_opt: ndots:0`, so the single-label store host `postgres` never resolves through a search domain of the
  host's network (`dns_search: .` is what leaves no search list; `ndots:0` only tries the name as typed first, measured in
  `schedule.md` "What bounds the path to Toadie");
- joins the store's network as an external one, `${ANUBIS_STORE_PROJECT:-anubis}_default`; it never loads the store's compose file.

## A lockout: restart the app

The one account locks after repeated wrong passwords, and the lockout lives in the app's memory. A local process that tries wrong
passwords can therefore lock the account out for a while (accepted: the sign-in guards a read-only report on loopback). To unlock at
once, restart: `scripts/app.sh down && scripts/app.sh up`.

## Evidence links

A `--due` run is given the app's URL, `--report-url https://anubis.localhost:8491` or `ANUBIS_REPORT_URL`, and its reports to Toadie then carry
a link to each result's page in the app; without it (the default) there are no links, silently. A wrong URL is one `report:` note and an
`ERROR`, never a lost report. The switch for the hourly runner is `scripts/schedule.sh up --evidence` (`schedule.md`): it puts the URL (`https://anubis.localhost:$ANUBIS_APP_PORT`) in the runner's `ANUBIS_REPORT_URL`, so give it at every `up`. A link opens only after the app is up and the browser trusts its certificate (or you accept the warning). **A link to a run `anubis store prune` removed is a 404 problem in the app** (the run's page is gone with its results): the prune keeps each pair's newest result's run, so the link of the latest report of a pair opens, an older one may not (`persistence.md` "Retention of old runs").

## Overrides, and a throwaway for a live check

`ANUBIS_APP_PROJECT` (the compose project, default `anubis-app`), `ANUBIS_APP_PORT` (8491), `ANUBIS_STORE_PROJECT` (the store's, default
`anubis`), `ANUBIS_APP_EMAIL` (default `admin@anubis.local`), `ANUBIS_APP_PASSWORD` (default `changeme`; at least 8 characters, shorter or only whitespace
(as the app reads it, blank) is refused before anything runs, and never shown) (the keystore's volume and the image's name follow `ANUBIS_APP_PROJECT`). **The email and the password are read by compose from the environment
of the `up` that starts the container and are not remembered**: give them at every `up`, or the container goes back to the defaults
(`ANUBIS_APP_PASSWORD=… scripts/app.sh up`; the shell's history and process list then hold the value, so this is for a password you accept
as local). A live check uses a throwaway store (`ANUBIS_STORE_PROJECT=anubis-wt ANUBIS_STORE_PORT=25442
scripts/store.sh up`) and an app project of its own (`ANUBIS_APP_PROJECT=anubis-wt-app ANUBIS_APP_PORT=28092`: its image, container and
keystore volume `anubis-wt-app_tls` follow the project); it never touches the real store, the real app or another stack's container, and
cleans up with `down`, `docker volume rm anubis-wt-app_tls` and `docker image rm anubis-wt-app-app`. CI's `images` job (master pushes, and pull requests that change the image's inputs) builds the image and scans it
with Trivy (`ci.md`).
