# Quality assessor: design note

Status: **draft for discussion** (2026-12-06). Nothing here is decided until the user settles the open questions in §12.
Revised 2026-12-06 by Anubis's session with the Hammurabi session's answers (§12 "Answered by the Hammurabi session").
Name: **Anubis** (`~/Sources/anubis`; the user's choice, 2026-12-06). "The assessor" below means Anubis, and the CLI is
`anubis` (`assessor run` below is `anubis run`).

Purpose of this note: to be broken down into work later. Concepts get IDs, decisions are numbered (D*, Q*), and milestones
list work items (M*-*) with what each depends on and how it is accepted.

---

## 1. Problem

The user wants to keep **project** quality (not only code quality) under control across the sibling apps (Lettuce, Toadie,
Covenant, Flow, Astrolabe, Astrid, Adder, Hammurabi). The concerns:

1. documentation quality, and docs that match the code;
2. conformance to the ground rules and conventions each repo has written down;
3. minimal accidental complexity;
4. a bounded dependency update gap (it must not get out of control);
5. API quality, and the quality of its spec;
6. design principles: SRP, DRY, SOLID;
7. test coverage and a proper test pyramid;
8. build and check times kept in bounds (for example, no creeping test time-outs).

Wanted capabilities:

- pluggable checks: some universal, some specific to a language or framework;
- some checks run existing tools (linters and the like), some need an LLM through an API key;
- run on demand and on a schedule;
- a quantified result, so it is visible whether quality improves or degrades;
- exceptions, permanent or temporary.

## 2. Non-goals

- **Not a merge gate.** Each repo's own gates (`scripts/gates.sh`, CI) keep blocking merges per commit. The assessor measures
  drift, judgement-based qualities and the differences between repos, on a schedule. It never duplicates a gate that already
  blocks; it may *read* a gate's output (coverage, timings) as a measurement.
- **Not a new decision registry.** Decisions live in Hammurabi.
- **Not a new asset catalogue.** Assets live in Toadie.
- **Not an exceptions workflow.** Waivers and overrides live in Hammurabi and Toadie.
- **Not one ADR per industry practice** (§5.2).

## 3. What already exists (the foundation this builds on)

The Hammurabi–Toadie conformance contract is `<repo>/server/src/test/resources/conformance-contract/v1/CONTRACT.md` in
`~/Sources/hammurabi` and `~/Sources/toadie`, mirrored byte-for-byte. Read it in full before M1-5; every `§6.x` below refers to it.

| Capability | Where | Contract § |
|---|---|---|
| A rule = an ADR with *Applies to*: `scopeQuery`, mode `AUTOMATED` (`checkId`, `freshnessDays` 1–365) or `MANUAL` (`cadenceDays`, `instructions`), `complyBy`, ≤ 200 per-asset overrides | Hammurabi 1.4.0+ | 5.1 |
| The rule is pushed to Toadie through an outbox; Toadie reconciles the scope into one record per asset | Hammurabi → Toadie | 5.2, 5.3, 6.4 |
| **Runner role**: a process with a `report` key (bound to its check ids, T-CR-9) polls due work and reports `PASS`/`FAIL`/`ERROR` | Toadie (**no runner exists yet**) | 6.8, 6.9 |
| A result row: `verdict`, `checkedAt`, optional `evidenceUrl` (https, never fetched), optional `message` (≤ 500 chars, one line); `runId` is per request, not per row (a retry is `DUPLICATE` per record) | Toadie | 6.9 |
| An entity is named by Toadie's `id` (from 6.8; survives renames, matched as of the request) or, as a fallback, by its repository address (matched as of the last reconciliation; `AMBIGUOUS_ENTITY` when two entities share it) | Toadie | 6.2 |
| Status derivation: `UNKNOWN`/`ADOPTING`/`COMPLIANT`/`NON_COMPLIANT`/`STALE`/`EXEMPT` | Toadie | 5.4 |
| Temporary exceptions: waivers per asset with a last day; no self-approval; extension and reminder | Hammurabi 1.7.0–1.8.0, Toadie 2.42+ | 6.5 |
| The view per decision: the Conformance panel, the weekly report, My work | Hammurabi 1.5.0–1.8.0 | 6.6, 6.7 |
| The view per asset: the entity page and the conformance rule pages | Toadie (`ViewEntity.tsx`, `ConformanceRule*.tsx`) | 6.10 |
| Manual, LLM-driven checkups across 9 dimensions | `~/.claude/agents/checkup-lead.md`, `auditor.md`; `audit-status.md` per repo | — |

**Consequence:** the assessor is a **runner** in the sense of contract 6.8–6.9. It adds what is missing: the check engine,
the packs of checks, a history of measurements, and a detailed report.

## 4. Architecture

```
                         ┌──────────────────────────┐
  decision (why, bar,    │        HAMMURABI         │  per-decision view: Conformance panel,
  scope, checkId,        │  ADR + Applies to        │  weekly report, waivers, My work
  waivers, overrides)    └────────────┬─────────────┘
                                      │ rule push / waiver set (6.4, 6.5)
                                      ▼
                         ┌──────────────────────────┐
  assets (repos) +       │          TOADIE          │  per-repo view: entity page,
  records + results      │  catalogue, records      │  conformance rules
                         └───────▲──────────┬───────┘
                 results (6.9)   │          │ due work (6.8)
                                 │          ▼
                         ┌──────────────────────────┐
  how it is checked      │        ASSESSOR          │  detail + trend: HTML report per run,
  (packs, checks,        │  CLI / scheduled job     │  measurement history
  thresholds)            └────────────┬─────────────┘
                                      │ clone / checkout, run tools, call LLM
                                      ▼
                             the sibling repos
```

### 4.0 Communication (who talks to whom)

**The assessor talks to Toadie only, and only by polling. It never talks to Hammurabi.** Every arrow already exists in
`conformance/v1`, and none needs a contract change.

| From → To | Call | Key (contract 6.1) | What travels |
|---|---|---|---|
| Hammurabi → Toadie | 6.4 push rule, 6.5 waiver set | `rules` (one per deployment) | scope, `checkId` (= pack id), freshness, overrides, waivers |
| Assessor → Toadie | 6.8 `GET …/due?checkId=<pack>` | `report`, **bound to the pack ids** (1–50, T-CR-9) | which (rule, repo) records are due: `rule` key, entity id, canonical `repository` |
| Assessor → Toadie | 6.9 `POST …/results` (1–200 rows, one `runId` per request) | same `report` key | per row: `rule`, `checkId`, `entity: {id}`, `verdict`, `checkedAt`, `message` (score + delta), `evidenceUrl` (report link) |
| Hammurabi → Toadie | 6.6 summary, 6.7 records | `rules` | the statuses and latest results, which the Conformance panel and weekly report render |
| Toadie → anyone | — | — | **nothing**: Toadie never calls out (6.8) |
| People → assessor report | browser | — | the `evidenceUrl` link from Hammurabi or Toadie |

A run, step by step:

1. An Approver activates the dimension ADR. Hammurabi pushes the rule (6.4), and Toadie reconciles the scope into one record
   per repo.
2. The scheduled assessor polls 6.8 once per pack id it holds. Each item gives it the `rule` key, the entity `id` and the repository
   to check out. It remembers the (rule, entity id, repository) triple as a known pair (§7.2).
3. It runs the pack and reports one row per (rule, repo) to 6.9, naming the entity by the `id` from 6.8 (6.2 recommends it: the id
   survives renames and address changes, and repository matching can answer `AMBIGUOUS_ENTITY`). The repository form is only a
   fallback for a pair that never came from 6.8. `DUPLICATE` counts as success (a retry), and `NOT_IN_SCOPE`,
   `RULE_NOT_ACTIVE` and `MODE_MISMATCH` are logged and skipped (the scope or an override changed between poll and report).
4. Toadie derives the status (5.4). Hammurabi reads it through 6.6 and 6.7 on its own schedule (cached 10 s), so the panel,
   the weekly report and My work pick it up without either side knowing about the assessor.

Consequences to plan for:

- **The rule key comes from due work.** A 6.9 row needs `rule` (the ADR key). The `report` key cannot read 6.6/6.7, so the
  assessor learns which ADR carries its pack id only through 6.8. An on-demand run that reports to Toadie therefore starts with a
  6.8 poll; a local run with `--no-report-to-toadie` needs neither.
- **A new pack version means rebinding the key.** `tests.v2` is outside a key bound to `tests.v1` (403). Toadie's
  administrator adds the new id when the superseding ADR is activated, and removes the old one after the old rule closes
  (an operational step per version bump, M5-4).
- **Evidence links are off by default in Hammurabi.** Hammurabi shows `evidenceUrl` as a link only when its host is in
  `TOADIE_EVIDENCE_HOSTS` (otherwise just the host as text). The report's host must be added there (M3-4).
- **Results must be recent.** `checkedAt` is accepted only within the last 30 days, so a backfill of older history goes to the
  assessor's own store, never to Toadie.
- **Hammurabi needs no new outbound target and no new key.** Its SSRF guard keeps allowing Toadie only.

### 4.1 Responsibilities

| Component | Owns | Never does |
|---|---|---|
| Hammurabi | The decision: why, the bar in prose, scope, `checkId`, freshness, comply-by, waivers, overrides, approval, history | Run code, hold LLM keys, store measurements |
| Toadie | Assets, records, the latest verdicts, status derivation, the view per repo | Trigger runs (contract 6.8: Toadie never calls out) |
| Assessor | Packs and checks (code), thresholds, running them, measurements, findings, history, the detailed report | Decide what the bar is without a matching ADR (§5.3); grant exceptions |
| Each repo | Its own gates; file-level justified suppressions; optional applicability declarations (§7, tier 0) | Lower a pack threshold for itself |

### 4.2 Components and how they run

**Shape: a batch job, not a service.** One short-lived process per run, started by a schedule (a container on the user's
machine, see "Where it runs"), by hand (a local CLI call), or by a frequent cheap poll. The job has **no inbound API**: the contract is
pull-only (Toadie never calls out), and the results surface in Hammurabi and Toadie. The one inbound surface is the separate, read-only
report app over the kept history (§4.3, from 0.17.0); the job never talks to it. The core is a library and the CLI is a thin
shell over it, so a service can wrap the same core later (§4.3) without a rewrite.

```
assessor run [--due | --repo X --pack P | --all]
  │
  ├─ 1 Planner ─────────── what to run: 6.8 due work per pack id, or the explicit repo/pack; dedupes; orders; applies the budgets
  ├─ 2 Workspace ───────── a snapshot per repo at its default-branch sha (shallow, cached a day, read from git; no checkout yet)
  ├─ 3 Fact detector ───── RepoFacts once per repo, lazily (traits, languages, Gradle, npm, OpenAPI specs, e2e, docs, CI)
  ├─ 4 Check runtime ───── runs the applicable checks, bounded parallelism, per-check time-out → ERROR
  │     ├─ tool adapters ─ run a tool or read an artifact the repo's CI already produced (coverage, timings), parse to measurements
  │     ├─ script checks ─ plain code over the checkout or the GitHub API
  │     └─ LLM runtime ─── single-shot judges and bounded agents (§9, §4.4)
  ├─ 5 Evaluator ───────── thresholds and ratchets against the baselines → verdict + score per (pack, repo); deterministic
  ├─ 6 Store ───────────── reads the baselines before 5; keeps the run and advances the baselines after (Q3, M3-1: Postgres)
  └─ 7 Reporters ───────── Toadie client (6.9) · the report app reads what 6 kept (§4.3, M3-2b) · console/JSON for local runs
```

**Component 6 as built (M3-1).** The CLI's `StoreSession` opens the store only when it has something to do: to read when the plan
has a ratchet (the baselines go to the Assessor, so the Evaluator stays deterministic), to keep when a `--due` or `--all` run has
results. `--repo` reads and never keeps, `try` never opens it, and an hourly `--due` with nothing due never opens it unless it adds known pairs (the runner's loop always does since 0.22.0, M2-8, so a store that is down makes each hourly run an `ERROR`). A run is kept
after its report and, in `--due`, before Toadie is told (M3-2: the kept run answers each score's predecessor, which the 6.9
message needs; a store that fails costs Toadie the change, never the row). Without the store (`--no-store`): `--repo` and `--all` show a ratchet as "no baseline yet" (it holds), `--due` judges it `UNMEASURED` (what Toadie is
told must not rest on a guess). A store that is not there or fails (unreachable, a refused statement; since 0.20.0 there is no "never set up" state: the password is a fixed local one, the family's way) is one
`anubis: store: <why>` line, ratchets `UNMEASURED`, nothing kept, and the run exits 3 unless a result is a `FAIL`. Persistence:
`.claude/docs/persistence.md`.

Every arrow is in-process. Components 1–3 and 5–7 are plain deterministic code. Only the LLM part of 4 is non-deterministic, and
it is fenced (§4.4).

**Where it runs:** on the user's machine, **in a container**: every process of the family's running environment is one, and nothing of
Anubis runs on the host (since 0.20.0, M1-2b; a launchd agent ran the CLI on the Mac until then). Toadie (`127.0.0.1:8081`) and Hammurabi
(`127.0.0.1:8090`) listen on loopback only, so a GitHub-hosted runner cannot reach them; the schedule's **runner container**
(`ops/schedule/compose.yaml`, `scripts/schedule.sh`, `.claude/docs/schedule.md`) joins Toadie's Docker network and reaches it as
`toadie-app:8081`, and the store's network. A self-hosted GitHub runner was rejected (registering one is a repo setting the user must
approve, and riskier with public repos). Caveats: the machine must be awake (a run missed during sleep is just the next one: `--due` is
idempotent), and the GitHub API checks read a GitHub token (`~/.config/anubis/github.token`, §12), one of the two files of the user's the
runner mounts read-only.
GitHub-hosted CI may still run the **advisory sweep** (§5.5), which only produces a report and never talks to Toadie.

| Trigger | Runs | Typical scope |
|---|---|---|
| Known pairs, kept fresh (the runner's loop, since 0.22.0) | the **known pairs** (§7.2) last tried 7 or more days ago, added to the hourly run | every (rule, repo) pair ever seen, waived or not, and anything new, stale or unknown |
| Frequent poll (the runner's loop, hourly) | `--due` only; exits in seconds when 6.8 returns nothing | new and unknown records, and **on-demand from the UI**: a person flags a record for re-check in Toadie (6.10), and the next poll picks it up as `RECHECK` |
| Local CLI | `--repo X [--pack P]`, report to Toadie optional | a developer checking before a release; also callable from a Claude Code session the way `gate-runner` is |

Why the known pairs are needed beside `--due` (written for a weekly run; since 0.22.0 the hourly run adds each pair once its last
report is 7 days old, which keeps the same promise per pair, M2-8): 6.8 returns only `UNKNOWN`, `STALE`, `ADOPTING` without a fresh result, and `RECHECK`. With
a weekly `--due` and `freshnessDays` 8, a record is still fresh on day 7, so it is skipped and sits `STALE` from day 8 until day 14.
(A `--due`-only weekly run would need `freshnessDays` ≥ 2× the interval and would still leave records `STALE` part of the time.)

The re-check flag already exists in Toadie, so the poll gives the "run now" button without the assessor exposing an API.

### 4.3 When a service with an API would be justified

- **A UI of its own (Q5 answered; built in M3-2b, 0.17.0):** a read-only app over the store, ported from the family's foundation
  (Ktor on Netty, React 19, Mantine 9 with its charts, TanStack Query, react-router, i18next, Vite, Vitest, OpenAPI types,
  Playwright, the Dockerfile and the gates). The batch job writes the store; the app only reads it, as a Postgres role that holds
  `SELECT` and nothing else, through a read API of its own (`server/`, spec-first in `documentation.yaml`). It is **one container,
  one account**: the family's sign-in shape (opaque tokens in memory, refresh rotation, lockout, rate limits; no users table, no
  database write) and https by the app itself from a self-signed keystore (no CA; in a Docker volume since 0.20.0), at `https://anubis.localhost:8491`
  (`.claude/docs/app.md`). **What it shows today:** the cross-repo overview at `/` (M3-3, 0.18.0: repos × packs, each cell the newest kept result of its
  pair, whichever run kept it, with its verdict, score, age and the arrow since the previous kept score) and a pair's trend page (its
  scores charted, its results listed newest first), the runs list (newest first, paged) and one run's report, a card per result with
  the verdict, score, the change since the last result, commit, each threshold with its margin, each measurement with a sparkline
  over the repo's earlier results, the checks and their first findings; EN and PL. **Later (none built):** search, statistics and the distribution across repos. The catalogue pages: built (M2-9b, 0.24.0, §10.2). The account menu (language, a light/dark/system theme, sign-out) and the
  `/changelog` page of every release, in EN and PL, as the siblings have them: built (0.25.0). The runner's health (0.26.0): every
  `--due`/`--all` records its attempt (V5 `run_attempts`, 90 days), and the overview's Runner line turns into a warning when the
  runner is late or keeps failing (`GET /api/v1/runner`).
- Push triggers (a webhook on merge to re-assess one repo right away) when an hourly poll is too slow.
- Many concurrent runs that need a queue.

The app is the same `core` behind a small Ktor service (`server/`), with the CLI kept for local runs and the batch job.

### 4.4 Agentic? Only at the leaves

**The orchestrator is deterministic code, never an agent.** An agent as orchestrator would make the plan, the cost and the
verdicts vary from run to run, which defeats the goal of quantifying quality over time. Agents are allowed **only inside an
`llm` check**, in one of two forms:

| Form | Use for | Bounds |
|---|---|---|
| **Judge** (one call) | a question answerable from a given excerpt: is this endpoint's error model consistent; does this doc section match this code | the input is sampled by code; output is a JSON schema; pinned model and prompt |
| **Bounded agent** (a tool-use loop) | a question that needs exploration: docs-vs-code drift, convention conformance, SRP across files (the `auditor` dimensions) | read-only tools over the checkout only (read, grep, list; **no shell, no network, no writes**); max turns, max tokens, wall-clock limit; output is a JSON schema of claims with `path:line` |

For both forms:
- **Re-verification:** every claim with severity medium or higher is checked again by an independent judge call, given only the
  claim and the cited lines. An unconfirmed claim is dropped and counted (a measurement of the check's noise).
- **Only measurements leave the check:** for example "confirmed violations: 3". The evaluator applies thresholds to that count
  exactly as for a tool check, so an LLM never writes the verdict itself.
- **Prototype path (M4):** run the existing `auditor` agent definitions headless to learn what the prompts need, then harden each
  into a judge or bounded agent on the provider's API (Q8). The prototype does not report to Toadie.

## 5. Concepts

### 5.1 Vocabulary (IDs used in the work items)

| ID | Term | Meaning |
|---|---|---|
| C1 | **Check** | One executable unit with an id (`doc.links-resolve`) and a `run` that yields measurements and findings. Kind: `tool`, `script` or `llm`. Where it applies is the pack's to say, per check entry (`appliesTo`, M2-1). |
| C2 | **Measurement** | A named number with a unit and a direction (`higher-is-better` / `lower-is-better`): `kover.line_pct = 98.85`. Raw and lossless; trends are computed on these. |
| C3 | **Finding** | A located observation (`path:line`, severity, message). It explains a measurement; it is not the verdict. |
| C4 | **Threshold** | Maps a measurement to pass or fail: an absolute bound (`min`, `max`: `≥ 98`) or a **ratchet** (`ratchet: true`: no worse than the accepted baseline, "worse" being the measurement's own direction (C2); the baseline only moves in the good direction; the repos' "floors only go up" rule, generalised). A ratchet with no baseline yet holds. Built (M2-2, 0.15.0): the evaluator judges against the baselines it is given, the store that keeps them is M3-1. |
| C5 | **Pack** | A versioned set of checks and thresholds for one quality dimension: `tests.v1`. **The pack id is the contract's `checkId`.** |
| C6 | **Verdict** | Per (pack, repo): `PASS` when every applicable threshold holds, `FAIL` when any breaks, `ERROR` when a threshold could not be measured (its check failed or yielded no such measurement) and none broke: a known failure outranks an error (M1-3). `NOT_APPLICABLE` when no threshold applies (M2-1). This is what Toadie receives (`NOT_APPLICABLE` since 0.9.0, A-CR-1). |
| C7 | **Score** | A 0–100 convenience number per (pack, repo): the share of the pack's applicable thresholds that hold, rounded down so only a full pass scores 100 (M1-3; a margin-weighted score can replace it later); none for `NOT_APPLICABLE`. Shown, never the source of truth; trends use C2. |
| C8 | **Run** | One execution of one or more packs over one or more repos; it has a `runId` (6.9 idempotency) and produces one report. |
| C9 | **Baseline** | The accepted value per (repo, pack with its version, measurement) of a ratchet threshold; it advances automatically when a run improves on it, and a new pack version starts without one. In the model: `BaselineKey`, and `Baselines` (`Known`, or `Unreadable` with its reason: every ratchet is then unmeasured). |

### 5.2 The decision layer: one ADR per dimension, not per practice

An ADR records the decision **to adopt a pack** for a scope, with the reasoning, for example: *"ADR-00xx: we hold test quality to
the `tests.v1` pack in all services."* The industry knowledge lives in the pack's code and documentation, and the ADR links to it.
That gives about 8–10 ADRs (§8), not hundreds. Project-specific ground rules (the conventions under a repo's `.claude/docs`) can
become their own ADRs where a status per repo is useful.

### 5.3 Binding the two layers: versioned check ids (D-proposal)

Contract v1 carries no check parameters on a rule, only a `checkId`. So **a material change of thresholds or check set bumps
the pack version**: `tests.v1` → `tests.v2`. The new id needs a new or amended ADR (an amendment of a rule in force needs the
Approver and a reason). As a result, nobody can lower the bar in the assessor repo without the decision changing too.

- Non-material changes (a bug fix in a check, a message wording) keep the version.
- What counts as material: anything that can turn a `PASS` into a `FAIL` or the reverse with the code unchanged. The pack's
  changelog states which kind each change is.
- The alternative (Q6): a contract change that lets a rule carry check parameters. Rejected for now: the pack would only make
  sense together with the ADR, and the contract would grow.

### 5.4 ADR, pack and check: the relationships

```
ADR ──(0..1 rule)── checkId ═══ Pack@version ──(1..N)── Check
 │                     ▲            (immutable)           (reusable across packs)
 │ overrides (≤ 200)   │
 └── per repo: a different checkId (a pack variant) or MANUAL
 │ waivers
 └── per repo: Exempt until a day
```

| Relationship | Cardinality | Notes |
|---|---|---|
| ADR → rule | 0..1 | An ADR without *Applies to* is an ordinary decision (contract 5.1). |
| Rule → pack | exactly 1 (`checkId` = pack id with version) | Per-repo overrides may name another pack id, typically a variant (`tests.v1-legacy`). |
| Pack id → ADRs | 1..N allowed | Two decisions may adopt the same pack for different scopes (services vs libraries). Overlapping scopes would assess a repo twice, so the scope queries should not overlap. |
| Pack version | immutable once an ADR in force names it | A material change is a new version and a new or amended ADR (§5.3). |
| Pack → checks | 1..N | A check (for example `suppressions.count`) can sit in several packs, each with its own threshold. |
| Check → ADR | none directly | A check never knows which ADR uses it; the binding is only through the pack id. |

**The pack is the unit of decision, status and exception.** One ADR, one status per repo in Toadie, one waiver per repo. So pack
boundaries follow the question *"would someone want to decide or waive this separately?"*:

- Most checks sit in a dimension pack (`tests.v1` holds coverage, pyramid shape and flake rate).
- A check that deserves its own decision or its own waivers gets a **single-check pack** and so its own ADR (for example
  `buildtime.no-timeouts.v1`).
- The verdict of a pack is FAIL when any of its thresholds fails, so a pack that grows too wide makes the status less specific.
  That is the signal to split it.

**Keeping the two texts from diverging.** The ADR states the intent and the reasoning in prose and links the **published page of
that pack version** (generated from the pack definition: checks, thresholds, applicability, changelog). The pack definition is the
source of truth for numbers; the ADR does not copy them. Because a pack version is immutable, the link stays correct for the ADR's
whole life.

**MANUAL-mode ADRs need no pack.** A quality rule a person attests (for example "the architecture overview was reviewed this
quarter") stays a plain manual rule, and the assessor is not involved.

### 5.5 Rules and checks outside ADRs

Not every rule is a decision. Three homes, by kind:

| Kind | Defined in | Enforced by | Reaches Toadie/Hammurabi? |
|---|---|---|---|
| **The catalogue**: every check and pack, the industry knowledge (SRP, libyears, pyramid shape…) | **the assessor repo**, as code plus a generated catalogue page per pack version | the assessor, when run | only when an ADR adopts the pack |
| **A repo's own ground rules**: the conventions in its `CLAUDE.md` and `.claude/docs`, its budgets and floors | **that repo** (docs, convention tests, gates), as today | the repo's gates, on every commit | no; the generic `conventions.v1` pack may *measure* them (§8) |
| **Advisory measurements**: catalogue packs nobody has adopted yet | the assessor's **targets file** (which repos; every pack that is not deprecated runs) | nobody: they inform only | no; report and history only |

**A pack's life cycle in the catalogue:**

```
incubating ──► available ──► adopted (by ≥ 1 ADR) ──► deprecated
 report only     report only    report + Toadie          no new adoptions; runs while an ADR in force names it
```

- **incubating:** new or still noisy (every new LLM check starts here, R2); runs in the advisory sweep; never adoptable.
- **available:** shown stable (for example the same measurements on the same sha, within tolerance, over N runs; for a pack that
  reads a registry, such as `deps.v1`, against the same registry answers); an ADR may adopt it.
- **adopted:** derived, never declared: the assessor sees the pack id in 6.8 due work and lists the rule keys on the catalogue page
  ("adopted by ADR-0031"). **Built (M2-9b, 0.24.0):** the rule keys come from the store's known pairs (§7.2), the (rule, pack)
  pairs 6.8 has listed and 6.9 has not said are gone; so a pack shows as adopted once its key is bound and 6.8 has listed a record of it.
- **deprecated:** replaced by a newer version; kept runnable while any ADR in force still names it.

**The advisory sweep** runs every catalogue pack (incubating and available) over the repos in the targets file, on the same
schedule, into the history and the report, under an "advisory" heading. It needs no ADR and so no exceptions: nothing is
enforced, so there is nothing to waive (tier-1 suppressions are still counted). This is how a pack proves itself before someone
proposes an ADR for it, and how the cross-repo trend covers dimensions nobody has decided on yet.

**The targets file** (`targets.yaml` in the assessor repo, reviewed in PRs) lists the repos the assessor knows outside Toadie: the
clone address (no per-repo packs or fact hints: `appliesTo` decides what applies, and a repo cannot exempt itself, Q4). Toadie
stays the authority for scope; the file is only for the advisory sweep and local runs. **Built (M2-9a, 0.12.0):** shipped in the
jar, strict (`repos: [{ url: https://… }]`, canonical addresses, no duplicates); `anubis run --all [--pack …] [--targets FILE]`
sweeps it with every pack that is not `deprecated`, as one run, and never contacts Toadie. On demand only until the store
existed (M3). **Daily since 0.23.0:** the runner's loop runs `anubis run --all --since-last 24` after each hourly `--due`, which sweeps
only when the newest kept sweep started 24 or more hours ago (`ANUBIS_SWEEP_HOURS`, `off` disables it). Measured on 2026-12-08 in the
runner: 8 repos × 5 packs, 40 results in 305 s, at most 486 MiB of its 1 GiB. A sweep is kept like any run (`SWEEP`), so it fills the
overview and its trends and sets and advances ratchet baselines.

## 6. The check interface (sketch, language-neutral)

```
Check {
  id:          "tests.pyramid-ratio"              // ^[a-z0-9][a-z0-9._-]{0,63}$
  kind:        tool | script | llm
  appliesTo:   (RepoFacts) -> Applicable | NotApplicable(reason)
  requires:    [tool versions, env, network?]     // declared, so a run can be sandboxed
  run:         (RepoCheckout, Context) -> CheckOutcome
}
CheckOutcome {
  measurements: [Measurement]                     // C2
  findings:     [Finding]                         // C3, capped per check
  status:       OK | ERROR(reason)                // ERROR ≠ FAIL
  provenance:   { tool+version | model+promptVersion, durationMs }
}
Pack {
  id: "tests.v1", dimension, checks: [checkId], thresholds: [Threshold], changelog
}
RepoFacts {                                       // detected once per repo per run
  languages, frameworks (Ktor, React, Vite, Gradle, npm…), has OpenAPI spec at…, has e2e…, conventions docs at…
}
```

Rules for checks:

- **Idempotent and read-only** against the checkout. A check may run the repo's own tooling (for example the Gradle tasks that
  produce coverage) but never pushes, commits or calls the repo's deployed services.
- **Tool first, LLM last:** a check is `llm` only when no tool can measure the quality (§9).
- **Universal vs stack-specific** is expressed only through `appliesTo`. There is no separate plugin type.

### 6.1 Authoring: files in the assessor repo, no editing GUI

Packs and checks are **files**, changed by pull request. The PR is the editor, the review is the approval, git is the history, and
a tag is the immutable pack version. A GUI would have to rebuild all four. Viewing gets a GUI (the generated catalogue pages,
§5.5); editing does not.

Layout:

```
packs/
  tests/v1/pack.yaml          # the pack: status, checks, thresholds, applicability, changelog
checks/
  coverage-line/check.yaml    # a configured tool adapter: no code
  pyramid-shape/Check.kt      # a script check: code (or .ts, per Q2)
  docs-drift/
    check.yaml                # an llm check: model, form (judge | agent), sampling, budgets, output schema
    prompt.md                 # the prompt, versioned with the check
    schema.json               # the claim schema the answer must match
fixtures/
  repos/<name>/               # small sample repos with known flaws
  expected/<check>/<repo>.json   # golden measurements
targets.yaml                  # §5.5
```

A pack is data. As built (M1-3a, 0.6.0; `packs/buildtime/v0/pack.yaml` is the first):

```yaml
id: tests.v1                 # the name, then the version: the file sits at packs/tests/v1/pack.yaml
dimension: tests
status: available            # incubating | available | deprecated
checks:
  - id: coverage-line
    thresholds:
      - { measurement: line_pct, min: 90 }   # exactly one of min, max, ratchet
  - id: pyramid-shape
    thresholds:
      - { measurement: e2e_share_pct, max: 15 }
      - { measurement: count, ratchet: true }  # no worse than the repo's accepted baseline; `ratchet: false` is refused
    appliesTo: [gradle, kotlin]             # optional: the traits a repo must have (all of them); default every repo
changelog:
  - "v1: initial (material)" # every entry ends in (material) or (non-material)
```

The traits (M2-1) say what a repo **is**, never which tool or artifact a check needs (a missing report is the check's `FAIL` or
`ERROR`, as a missing budget is for `buildtime.v0`, Q12): `kotlin`, `typescript`, `javascript`, `python` (files of that
language), `gradle` (a Gradle build), `npm` (a `package.json`), `ktor` (`io.ktor` in the catalog or a Gradle build), `react`,
`vite` (a `package.json` dependency), `docker` (a Dockerfile of the repo's own: `Dockerfile`, `Containerfile`,
`Dockerfile.<x>` or `<x>.dockerfile`, in any case, never `*.dockerignore`), `compose` (a compose file of the repo's own: `compose.yaml`,
`compose.yml`, `docker-compose.yaml`, `docker-compose.yml` or `compose.<x>.yaml`/`docker-compose.<x>.yml` of them, in any case), `ci-reports` (a workflow of the repo's own that both names the
artifact `anubis-reports` and has an `actions/upload-artifact` step: the repo's agreement with Anubis, Q11, M2-5a). `anubis facts --repo X` prints what Anubis detects; a threshold whose check does not apply
is `NOT_APPLICABLE` and left out of the verdict and score. Changing `appliesTo` on a released pack is a material change.

The manifests are read strictly (kaml): an unknown key, a missing field or a file in the wrong place is refused. They ship inside
the jar with an index, since the schedule's runner container has no checkout of the repo. A pack ratchets a measurement at most once; adding a
ratchet to a released `available` pack is a material change (§5.3). Still to come, with the checks that need them: the `checks/`
manifests (M2, with the tool adapters). Until then every check is Kotlin and declares the measurements it reports (`Check.measures`).

Three kinds of check, from cheapest to write:

1. **A configured tool adapter** (`check.yaml` only): "read this report, extract this number". Adapters are written once per tool
   (Kover XML, vitest JSON, detekt, Spectral, `npm outdated`, the GitHub runs API), so most new checks need no code.
2. **A script check** (code): when no adapter fits (the pyramid shape, libyears).
3. **An LLM check** (`check.yaml` + `prompt.md` + `schema.json`): the prompt is a file reviewed like code; changing it can be a
   material change (§5.3).

The authoring loop runs locally with the CLI:

- `anubis new pack <id> [--packs DIR]` writes a pack's skeleton, always `incubating` and never over an existing file: a new
  name gets a manifest with no checks yet (its comments list the checks Anubis has and what each measures; `validate` refuses it
  until it lists one), a name that has versions gets its newest version's checks, thresholds and `appliesTo` as the next version,
  valid as written (built, 0.19.0). `anubis new check` waits for the `checks/` manifests: until then a check is Kotlin;
- `anubis try <check|pack> --repo <path|url> [--packs DIR]` runs it against one repo and prints the measurements, findings and
  verdict, without storing or reporting anything; `--packs` reads edited manifests from a directory (built, 0.6.0);
- `anubis validate [--packs DIR] [--since TAG]` checks every manifest against its schema and place, every check a pack lists
  against the checks Anubis has, every threshold against a measurement the check declares, and with `--since` the
  material-change rule against that release, read from git: a released pack may not be removed (deprecate it) and its checks
  and thresholds may not change, unless it was still `incubating` (built, 0.6.0; CI runs it against the nearest `v*` tag);
- the assessor's CI runs every check against `fixtures/` and diffs the result against the golden measurements (built, 0.19.0:
  `GoldensTest` rides `check`, byte for byte, with canned API answers; `./gradlew :core:updateGoldens` rewrites them after a
  change that is meant; what the released packs decide about the fixture repos is pinned by hand beside them, so a check change
  that moves one is seen as the material change it is, §5.3); an LLM check is compared within its tolerance (M4);
- on merge, the catalogue pages are regenerated and published (Q5).

**In practice the conversation is the GUI.** You describe the rule in a Claude Code session in the assessor repo ("flag any
test class whose slowest test is over half its time-out"); the agent writes the manifest or the prompt, runs `anubis try`
against a real repo, shows you the numbers, and opens the PR. Writing a check becomes the same loop as any other change.

**Where a non-developer starts:** a Hammurabi ADR. "We want X measured" is raised as a problem there (`PROBLEM_RAISED`), discussed,
and decided. The pack is written to match, and the decided ADR adopts it. Hammurabi is already the GUI for the decision half.

## 7. Exceptions: four tiers, from finest to coarsest

| Tier | Granularity | Mechanism | Where it lives | Visible as |
|---|---|---|---|---|
| 0 | A check is irrelevant to this repo (no UI, so no UI checks) | Applicability detection; failing that, a declared *not applicable* with a reason in a repo-local file (Q4) | Assessor / repo | Listed in the report; never silently |
| 1 | One line or file | A justified suppression (`@Suppress` with a comment, an eslint override with its idiom comment, a grandfathered ceiling) | Each repo, as today | **Counted as a measurement** (`suppressions.count`, ratcheted), so suppression creep shows |
| 2 | One repo × one rule, **temporary** | A Hammurabi waiver with a last day (asset shows `EXEMPT`) | Hammurabi → Toadie | Waiver card; "Exempt until <day>" |
| 3 | One repo × one rule, **permanent** difference | A per-asset override on the rule: a different `checkId` (for example `tests.v1-legacy`) or `MANUAL` mode | Hammurabi (rule overrides) → Toadie | The override on the ADR, under its history |

A repo can never lower a threshold for itself in a repo-local file. That is tier 3, which goes through the ADR.

### 7.1 Who approves, how long it lasts, and how the assessor learns of it

| Tier | Registered by / approved by | Lifetime | How the assessor sees it |
|---|---|---|---|
| 0 | a repo PR, reviewed like code | permanent until removed | reads the file in the checkout; listed in the report |
| 1 | a repo PR, reviewed like code (the comment is the justification) | permanent, but the count is ratcheted | counts them during the run |
| 2 | anyone signed in requests it in Hammurabi; the ADR's Approver or an ADMIN approves it, **never their own request**; extendable, with a reminder before the last day | temporary: a last day no later than the ADR's expiry | **indirectly:** Toadie derives `EXEMPT` before looking at any result (contract 5.4), so the record is never in 6.8 due work |
| 3 | the Approver or an ADMIN amends the ADR's overrides, with a required reason, recorded in its history | permanent while the ADR is in force | **indirectly:** 6.8 returns the record under the override's pack id (the key must be bound to it), or never when the override is `MANUAL` |

The assessor never reads waivers or overrides itself: a `report` key cannot, and it does not need to. The due work already reflects
them.

### 7.2 Keep measuring what is waived (proposal)

A waived repo drops out of due work, so its numbers would stop. That hides the debt the waiver is for, and when the waiver ends the
record falls back to `UNKNOWN` until the next run. So:

- The assessor remembers every (rule, repo) pair it has seen in 6.8, with the entity `id` it came with, and re-assesses each of them
  at least weekly, waived or not (since 0.22.0 the hourly run adds a pair once its last attempt is 7 days old; this is also what keeps
  non-waived records fresh, §4.2).
- It reports them to 6.9 like any other record. Toadie still shows `EXEMPT` while the waiver lasts, and the day it ends the latest
  result is already there.
- A pair is forgotten when 6.9 answers `NOT_IN_SCOPE` or `RULE_NOT_ACTIVE`, and (0.22.0) `UNKNOWN_ENTITY` or `UNKNOWN_RULE`: the entity or
  rule is gone, and 6.8 lists the pair again if it comes back. Any other row answer (`MODE_MISMATCH`, a refusal) counts as an attempt,
  so the pair waits its 7 days like an accepted one.
- **From Toadie 2.90.0 (T-CR-13)** a bound key, which ours is, gets `MODE_MISMATCH` for every rule that does not use the check id, one that
  does not exist included, and never `UNKNOWN_RULE`. So a pair whose rule moved to another check and left no record of the old one, or whose
  rule Toadie lost, is not forgotten: it is tried weekly until the old check id is unbound from the key. Accepted (2026-12-21): it is
  one assessment a week per pair, and the `detail` text, which tells it apart, is never matched on.
- The report shows a waived repo's real numbers marked "waived" (the waiver itself is in Hammurabi, linked from Toadie's entity page).

### 7.3 Gap: no single list of every exception

Tiers 0–1 are visible in the assessor's report, tiers 2–3 per ADR in Hammurabi (waiver cards, overrides) and per repo in Toadie.
Nothing lists all of them across ADRs. Candidates, for the user to decide (Q10):

- a cross-ADR "Waivers and overrides" page in Hammurabi (ADMIN, possibly everyone), a Hammurabi feature on its own data, no
  contract change;
- or a contract CR letting a `report` key read the waivers and overrides of its own check ids, so the assessor's report can show
  all four tiers in one place.

## 8. Initial packs (one per dimension; the candidate checks are a starting list, not commitments)

Each check is marked **U** (universal) or **S** (stack-specific: Kotlin/Ktor/Gradle, React/TS/Vite) and by kind.

| Pack | Candidate checks | Main measurements |
|---|---|---|
| `docs.v1` (**M2-6a built, 0.11.0, incubating**: the first two) | U-script: links and `path:line` references resolve; U-script: always-loaded doc size budget; S-script: OpenAPI paths == routes (read the existing conformance gap report); U-llm: docs-vs-code drift on a sample of claims (port the `auditor` dimension 1) | broken refs, budget bytes, drift claims confirmed |
| `docs.v2` (**M2-6c built, 0.33.0, incubating**; **`available` since 0.35.0**, the user's bars, 2026-12-11) | `docs.v1`'s two checks and bars, and U-script: links to a heading, bare source file names and directories the docs name (`doc-targets`); U-script: the size of `AGENTS.md` (`agents-md`) | broken anchors, unresolved file names, missing directories, `AGENTS.md` bytes |
| `docs.v3` (**M2-6d built, 0.48.0, incubating**; **`available` since 0.50.0**, the user's bars, 2026-12-21) | `docs.v2`'s bars, measured by `doc-paths` in place of `doc-references` (a path under a directory the repo's own `.gitignore` ignores, and a number pattern a file fits, are not broken) and by `doc-names` in place of `doc-targets` (bare names of scripts, SQL and configuration files; a directory git ignores is not missing) | `docs.v2`'s, and ignored references, pattern references, pattern names, ignored directories |
| `conventions.v1` (**M2-7 built, 0.14.0, incubating**: `suppressions`) | U-script: every inline suppression (`@Suppress`, `eslint-disable`, `@ts-…`) in the repo's own sources says why (tier 1, §7); U-script: the repo's own convention tests exist and run (presence, not result); U-llm: sampled diff of the documented rules against the code (port `auditor` dimension 4) | suppressions (count, without a reason, per kind), violations confirmed per rule |
| `complexity.v1` (**built, 0.27.0, incubating**: `kotlin-functions`, `script-functions`, M2-6b) | S-tool: detekt complexity metrics (cyclomatic, cognitive), sonarjs; U-script: file-size distribution, dead code (knip; detekt unused) | p95 complexity, files over cap, dead exports |
| `deps.v1` (the update gap; **built, 0.8.0, incubating**) | `gradle-update-gap` (catalog libraries and plugins, imported catalogs, against Maven Central), `npm-update-gap` (direct dependencies at their lockfile versions, against the npm registry), `dependabot-bumps` (open Dependabot PRs) | libyears, majors behind, outdated, unresolved; open bumps, oldest bump (days) |
| `deps.v2` (**built, 0.34.0, incubating**) | `deps.v1`'s three checks and bars unchanged, plus `gradle-wrapper-gap` (the wrapper's version against the releases of `gradle/gradle` on GitHub), `actions-update-gap` (every `uses:` of the workflows against the action's releases), `npm-lock-sync` (whether each `package-lock.json` records the ranges of its `package.json`), `base-image-gap` (the base images of the repo's own Dockerfiles against Docker Hub's tags; joined the incubating pack in place) and `compose-image-gap` (the `image:` of the services of the repo's own compose files against the same tags; joined in place) | libyears, majors behind, outdated, unresolved; ranges out of sync, unlocked; base and compose images without a digest |
| `api.v1` | S-tool: Spectral against `api-guidelines/` (the existing `lint:api`); U-llm: the `api-review` skill's checklist on changed paths | lint findings, guideline violations |
| `design.v1` | U-llm: SRP, DRY and SOLID on the largest and most-changed files (port `auditor` dimension 2); S-tool: duplication detection | duplicated lines %, confirmed principle violations |
| `tests.v1` (**available, 0.42.0**; **M2-5a built, 0.38.0**: `coverage`; **M2-5b built, 0.40.0**: `flake-rate`; **M2-5c built, 0.41.0**: `pyramid-shape`) | `coverage`: the line and branch coverage of the JVM and web code from the repo's own reports (Kover, vitest) in the CI artifact `anubis-reports` (repos with the trait `ci-reports`); `flake-rate`: how often the default branch's CI runs of the last 30 days fail for a commit they also pass, from re-runs and from a later pass on the same commit (GitHub API; every repo); `pyramid-shape`: the tests a repo declares in each layer (unit, integration, e2e), read from the test files of the snapshot (every repo; no bar yet: Q18; the time per layer is not built) | line/branch %, the artifact's age (days); flake %, flaky and failed runs; tests per layer, each layer's share (%), inversions |
| `tests.v2` (**available, 0.52.0**; M2-5b) | `tests.v1`'s `coverage` and `pyramid-shape` and bars unchanged, and `flake-rate-v2` for `flake-rate`: the same bar `flake_pct <= 5`, only runs in which a step that runs tests failed (0.51.0), a job cut by its time-out read as a failure, and no `ERROR` over 40 runs to look into (the newest 40 are); `flake-rate` stays what `tests.v1` bars | `tests.v1`'s, and the runs that broke elsewhere than in tests, the flaky runs a time-out made so, the time-outs not read, the runs left unlooked, the days the rate reads |
| `buildtime.v1` (**M2-4a built, 0.10.0, `available` since 0.21.0**) | `ci-job-times`: per job (ci, e2e, quality), median and p90 of the newest 20 successful default-branch runs (GitHub API), against the repo's own alarm and the job's `timeout-minutes` (read at the snapshot's sha); the test times are `buildtime.v2`'s (M2-4b) | budget declared, jobs whose p90 is over the alarm, p90 as a % of the time-out, jobs whose time-out cannot be read; per job median/p90/alarm/time-out (s) |
| `buildtime.v2` (**M2-4b built, 0.39.0, incubating**) | `buildtime.v1`'s check and bars unchanged, plus `test-times`: the JVM tests' times from the JUnit XML of the CI artifact `anubis-reports` (repos with the trait `ci-reports`): the median over the newest (at most three) runs that hold them, each test JVM's first test left out of the bars | slowest test and class (s), tests over 10 s, test count, the classes' total (s), jvm_first_test_s (no bar), the artifact's age (days) |

The checkup dimensions 6 (UI consistency), 7 (authn/authz) and 9 (infrastructure) can become packs later. Authn/authz stays
with `security-auditor` until then.

## 9. LLM checks

- **Pinned:** model id and prompt version are part of the check; both go into `provenance`. Changing either is a pack version
  bump when it can flip a verdict (§5.3).
- **Bounded:** each LLM check samples (the N largest or most-changed files, or N doc claims) under a token budget per run; the
  sample and its seed are in the report.
- **Verified:** a finding an LLM raises is re-checked once (an independent second pass, the `checkup-lead` "re-verify every
  high/medium claim" pattern) before it counts.
- **Failure is `ERROR`,** never `FAIL`: no key, quota exhausted, timeout or an unparseable answer.
- **Keys:** an API key in the runner's secret store only (a CI secret or a local env var); never in a repo or a report.
- **Privacy:** source code is sent to the LLM provider. Acceptable for the user's own repos; the report states which files were
  sent.

## 10. Results: where they are seen

| Question | Audience | Where |
|---|---|---|
| Is this decision followed? | the rule's Approver, Driver | **Hammurabi**, the ADR's Conformance panel and weekly report (exists) |
| How does my repo do across all rules? | the team | **Toadie**, the entity page (exists) |
| Why did it fail, and is it getting better? | whoever fixes it | **The assessor's report**, linked from every result through `evidenceUrl` (new) |

### 10.1 What goes to Toadie per (pack, repo)

- `verdict`: C6.
- `message` (≤ 500 chars, one line): `score 82 (−3 since last) · 2 of 9 thresholds break: tests.flake_pct, tests.pyramid_e2e_share`.
  A partly applicable pack adds `not applicable: <check> (needs react)`; a pack that applies to nothing sends `NOT_APPLICABLE`
  with no `evidenceUrl` and `no threshold applies · not applicable: <check> (<reason>)…` (A-CR-1, 0.9.0).
  The change (M3-2, built): after the score, `(−3 since last)` with U+2212 for a drop, `(+3 since last)`, or `(no change since
  last)`, against the newest earlier kept result of the same repo address and pack id that has a score, of either run kind
  (`NOT_APPLICABLE` results have none and are skipped); nothing on a first result, a result without a score, or when there is no
  store (`--no-store`, a store that failed). The store reads it in the transaction that keeps the run, so a
  `--due` run is kept first and reported after. An `ERROR` says which thresholds are not measured and the first check error.
- `evidenceUrl` (M3-2b, built; **off until `--report-url` or `ANUBIS_REPORT_URL` names the app**, since 0.20.0): `<base>/runs/<runId>#<repo name>/<pack id>`,
  the run's page in the report app and the card `id="<repo name>/<pack id>"` on it; the run id is percent-encoded as a path
  segment, the repo name as a URI component. The value is the app's https URL: a DNS host with a dot, an optional
  port, ASCII, no credentials, path, query or fragment (what Toadie accepts and Hammurabi shows), whose last label starts with a
  letter and which `java.net.URI` reads as a host (`https://anubis.8491` is not one: Toadie would refuse every row). Rows carry it only for a `--due` run that reports and that the store **kept** (a link to a run nobody can open would
  mislead), never on a `NOT_APPLICABLE` row. No URL: no links, silently. A URL that is wrong: one `report:` note (it never repeats the value), an `ERROR`
  (a `FAIL` outranks it), the rows go without links. `--all` reports nothing and `--repo` keeps nothing, so neither has one.
  **Limitation:** the fragment names a repo and pack, not a result, so two results of one run with the same repo name and pack (a
  `targets.yaml` with two repos of one name; names are unique today) share it: the card of the first one opens (the app keys each
  card's state by result id, so they still open and shut apart).
- `entity`: `{ "id": <from 6.8> }` (6.2); the repository form only for a pair that never came from 6.8.
- `runId`: one per request, not per row: the run's id, `anubis-<UTC stamp>-<6 hex>`. `DUPLICATE` is keyed on (reporting key, `runId`, the entity's current
  record for the rule), so a retried POST is safe, and reusing one `runId` across all the POSTs of a run is safe too (each record
  appears once per run).
- **Freshness:** the ADR's `freshnessDays` should exceed the known pairs' 7 days with some slack (8 or 10). This holds because the
  hourly run re-assesses every known pair whose last attempt is 7 days old, not only due work (§4.2, M2-8).

### 10.2 The assessor's own report and history

- **History store** (**built, M3-1, 0.15.0; V2 in M3-2a, 0.16.0**): Postgres 19 (Q3; 18 until 2026-12-08), schema V1 + V2
  (`core/src/main/resources/db/migration`): `runs`, `results` (verdict, score and commit per repo and pack), `measurements` (each
  value, with the baseline a ratchet judged it against) and `baselines` (C9), then, from V2, `checks`, `thresholds` (each outcome
  with its margin) and `findings` (the first 200 per check); all but `baselines` are append-only (the one deletion is `anubis store prune`, run by hand, below). `--due` and `--all` runs are kept;
  results kept by 0.15.0 have no detail. The report app reads them (M3-2b, 0.17.0; the read side `History`, over a SELECT-only role,
  `ops/postgres/report-role.sql`). How the store is run and changed: `.claude/docs/persistence.md`.
  **Looking after it (0.29.0)**: `scripts/store.sh backup|backups|verify|restore` keep `pg_dump -Fc` copies in a Docker volume of the
  store's project (the newest 14 by default), prove one good by restoring it into a scratch database, and replace the store's database
  from one only when the user says so and nothing else is running on its network; `anubis store prune --older-than DAYS` (at least 30,
  a dry run unless `--yes`) removes old runs with everything that hangs off them in one transaction. It keeps each pair's newest kept
  result and the earlier scored one its arrow reads (so the overview does not change), and every run a baseline or an acceptance names.
  It removes the trend and history points older than DAYS, can leave a spared run's page without the "since last" of its other pairs'
  results, and a Toadie evidence link to a pruned run becomes a 404 in the app. A restore takes only a dump of the store's own Flyway
  version. Both are the user's to run: nothing in the runner calls either, `run_attempts` keeps its own 90 days and `known_pairs` is
  never pruned.
- **The report is the app** (**built, M3-2b, 0.17.0**; not static HTML, which Q5 settled against): the run's page at
  `<base>/runs/<runId>` is what `evidenceUrl` links to (§10.1). It contains, per repo and pack: the verdict, the score and its change
  since the last result, each threshold with its margin, the checks and their findings (the first 200 kept, with "N of M kept"), a
  sparkline per measurement over the repo's earlier results, and the provenance (pack, Anubis version, commit). A result kept before
  0.16.0 shows as kept without detail. The **cross-repo overview** (**built, M3-3, 0.18.0**) is the app's home: a matrix of repos × packs, each cell the newest kept
  result of the pair (a `--due` run keeps only the due pairs), its score and the trend arrow (the previous kept score by the same
  `lastScore` rule as the delta), linking to its card and to the pair's trend page. Not yet built: the exceptions in effect (tiers
  0–3). **The catalogue pages (built, M2-9b, 0.24.0)** are the app's `/packs` (every pack version the release ships, grouped by name)
  and `/packs/<id>` (the page an ADR links: status, dimension, description, each check with what it measures, when it applies and its
  bars, the changelog, the other versions and the rules that adopted it); a deep link survives the sign-in.
- **Guided tutorials (0.49.0)** live in the report app. The header opens the guide for the current page, and the library offers a quick
  tour and a guide for every sidebar destination. English and Polish instructions and diagrams are bundled with the web app, and the
  walkthrough still works when an illustrated section has no data to show (`.claude/docs/app.md`, "Guided tutorials").

### 10.3 Later: trends inside the apps (contract change, through the user)

When trends should show in Toadie or Hammurabi: a CR adding an optional `measurements: [{name, value, unit, direction}]` (bounded)
to a 6.9 result row. The view per repo with trends would belong in **Toadie**, which is organised around assets, not Hammurabi.
Not before M5.

## 11. Running it

- **On demand:** `anubis run --repo <path|url>… --pack <id>… [--format text|json]`: local output only (exit 0 = all `PASS`,
  1 = a `FAIL`, 2 = usage, 3 = an `ERROR` and no `FAIL`). It cannot report: a 6.9 row needs the rule key, which a `report` key
  learns only from 6.8 (6.6/6.7 are `rules`-scoped).
- **Due work (M1-5):** `anubis run --due [--pack <id>…] [--no-report-to-toadie] [--toadie-url URL] [--toadie-key-file PATH]`.
  Polls 6.8 per pack (every catalog pack that is not `incubating` without `--pack`, since no ADR can adopt an incubating pack
  and Toadie refuses a pack the key is not bound to; an explicit `--pack` polls it anyway), plans each repo with the packs due for it, prints the report, and
  reports one row per (rule, entity) under the run's id. Defaults: `http://localhost:8081`, `~/.config/anubis/toadie-report.key`.
  What cannot be done is a note on stderr and makes the exit code an `ERROR`, while the rest still runs: a pack 6.8 refuses (a key
  not yet bound to a new pack version), a due entity whose repository is not an `https://` address (anything else would be read
  as a path on the Mac), a second due repo with a name already taken, a refused row, a refused request. Skipped rows
  (`NOT_IN_SCOPE`, `RULE_NOT_ACTIVE`, `MODE_MISMATCH`) are noted only. Because `FAIL` outranks `ERROR`, a run with a `FAIL` exits
  1 even when its report did not reach Toadie: a scheduler reads stderr for the `toadie:` lines.
- **The history store (M3-1):** `--due` and `--all` runs with at least one result are kept in the store after the report (`--due`:
  before Toadie is told, M3-2), unless `--no-store`; `--repo` never keeps. Flags: `--store-url` (`jdbc:postgresql://localhost:PORT/DATABASE`,
  default `127.0.0.1:5441/anubis`; nothing else is accepted, so no credentials or foreign host can reach a log line) and
  (the password is the fixed local one, `PostgresStore.LOCAL_PASSWORD`; no flag, no file). A plan with a ratchet threshold reads its baselines first, in
  every mode. Stderr says `anubis: store: N result(s) kept, K baseline(s) set or advanced`, or `anubis: store: <why>` when the store does not
  answer, which makes the run an `ERROR` (exit 3) unless a result is a `FAIL` (`--no-store` is the opt-out; Toadie still gets its rows). A `--due` run with `--no-store` judges its ratchets `UNMEASURED`; `--repo`
  and `--all` hold them with "no baseline yet".
- **Regular:** the runner container on the user's machine (§4.2). Hourly, it runs `--due` (which is what picks up `RECHECK` flags) and,
  since 0.22.0, adds every known pair (§7.2) last tried 7 or more days ago (`--known-older-than 7`, M2-8), so each is re-assessed weekly. It checks out each repo at its default branch,
  runs, keeps the run and reports (6.9); the report app (§4.3) reads what it kept. Since 0.23.0 each hourly round then runs the advisory
  sweep (`--all --since-last 24`), which sweeps once a day (§5.5).
- **Due work vs everything:** `--due` assesses what 6.8 returns (`UNKNOWN`/`STALE`/`ADOPTING`/`RECHECK`) and adds the
  known pairs that are 7 or more days old; a full sweep of the targets file is `--all`, daily in the runner (`--since-last 24`).
- **Places (0.20.0):** where a run finds Toadie, its key, the store, the report app, the GitHub token and the workspace comes from the flag
  (`--toadie-url`, `--toadie-key-file`, `--store-url`, `--report-url`), else the environment (`ANUBIS_TOADIE_URL`, `ANUBIS_TOADIE_KEY_FILE`,
  `ANUBIS_STORE_URL`, `ANUBIS_REPORT_URL`, `ANUBIS_GITHUB_TOKEN_FILE`, `ANUBIS_WORKSPACE`; `Places.kt`), else the built-in place. Only the
  environment may name one single-label http host on a compose network (`http://toadie-app:8081`, `anubis-store`); a wrong variable is exit 3
  naming it, never its value. `--help` and `--version` read none of it.
- **Secrets:** the Toadie `report` key, a GitHub token (read-only; the GitHub API checks such as `buildtime.v0`), and from M4 the LLM
  key. Each scoped and revocable, read from a file path or the environment, never printed.
- **Sandboxing:** running a repo's build means running its code, and on the Mac nothing isolates it. The M1 check needs no build.
  Before the first pack that builds a repo (M2), decide where builds run (Q11). Checks declare network needs (`requires`).
- **Cost and time budget** per run (wall clock, LLM tokens), reported and itself measured (`buildtime` for the assessor).

## 12. Decisions

### Proposed (accepted unless the user objects)

- **D1** The assessor is a separate component acting as a contract runner; Hammurabi and Toadie need no code change for M1–M4.
- **D2** One ADR per dimension adopting a versioned pack; the pack id is the `checkId`.
- **D3** A material threshold change bumps the pack version (§5.3).
- **D4** Trends are computed on raw measurements; the score is a convenience.
- **D5** Exceptions use the four tiers of §7; no repo-local threshold lowering (one deliberate exception: a pack may adopt a repo's own declared budget as its bar, as `buildtime.v0` does, §12).
- **D6** Tool first, LLM last; an LLM failure is `ERROR`.
- **D7** A batch job (library + CLI), no inbound API until §4.3 applies; "run now" uses Toadie's re-check flag and a frequent poll.
- **D9** Rules that are not decisions live in the assessor's catalogue (packs as code) or in each repo's own docs and gates; unadopted packs run only in the advisory sweep and never reach Toadie (§5.5).
- **D10** Packs and checks are files in the assessor repo, changed by PR: pack manifests as data (YAML), tool adapters configured by manifest, script checks as code, LLM prompts as Markdown; no editing GUI; the catalogue pages are the read-only view (§6.1).
- **D8** A deterministic orchestrator; agents only inside `llm` checks, read-only and bounded, and they emit measurements, never verdicts (§4.4).

### Answered by the user (2026-12-06)

- **Q1** Name: **Anubis**, repository `~/Sources/anubis`.
- **Q2** Stack: **Kotlin/JVM** (library + CLI), the family's conventions and gates; the Toadie client is ported from Hammurabi's `toadie/`.
- **Q7 + M1 target:** M1 reports to the user's **running** Toadie (`:8081`) and Hammurabi (`:8090`), not throwaway stacks.
  Found on 2026-12-06 (the Toadie session, read-only):
  - Toadie `:8081` had `INTEGRATION_ENABLED=true` but `CONFORMANCE_ENABLED=false`. **Conformance is ON since 2026-12-06** (the
    user's request, kept in Toadie's local `.env`, so it survives rebuilds): 6.8 answers `401` without a key.
  - No rules have been pushed (`conformance_rules` is empty). The only integration key is the user's MCP key (scope `write`), so
    there is no `rules` key for Hammurabi and no `report` key for Anubis yet.
  - `CONFORMANCE_REPOSITORY_PROPERTY` is unset (default `repository`) and should stay unset. The `service` and `library`
    blueprints declare a property **named** `repository` whose **format** is `url`; no blueprint has a property named `url`.
  - Of the eight siblings only Lettuce is described: product, system `lettuce`, services `lettuce-server`/`lettuce-web`, library
    `lettuce-core`, whose `repository` values are monorepo subpaths (`…/lettuce/tree/master/server`). These canonicalise
    differently from the bare `https://github.com/liveweird/lettuce`, so they would not collide with a repo-level entity. The
    other seven have no entity.
  - Hammurabi has `TOADIE_ENABLED=false`, so its integration must be switched on first (M1-2).
  - `toadie-sandbox` (`:18081`, postgres `:15433`, mailpit `:18026`; formerly `toadie-check`) is the Toadie session's
    **disposable** verification stack, rebuilt from master on every Toadie release, with conformance on; it starts empty. It is not a runner target. Anubis may
    smoke-test against it only with the user's OK, with prefixed fixtures and no reliance on its state between runs.
- **Q9** First scope: **all eight siblings** (Lettuce, Toadie, Covenant, Flow, Astrolabe, Astrid, Adder, Hammurabi); all are on
  GitHub under one owner and all use Kover. Only Toadie's CI uploads a coverage artifact, so M1's check must not need a build
  (M1-4).
- **Build-time bar** (2026-12-06): each repo's own budgets (`scripts/timings/budgets.json`), not one shared threshold (M1-4). This
  is a deliberate exception to D5. The pack decides that a repo's declared budget is the bar, and the repo changes its budget by a
  reviewed PR (the files already say "never raise a number here silently"). Because the budget values are measured too, a raise
  shows in the trend.
- **Dependencies for M1** (2026-12-06): approved: Ktor client, kotlinx.serialization, a YAML parser and a CLI parser. Anything else,
  such as SQLite JDBC for Q3 or the Anthropic SDK for M4, still needs the user's OK.
- **Q12** (2026-12-06): a repo without `scripts/timings/budgets.json` is a `FAIL` for `buildtime.v0`, with the message "no budget
  declared": the gap shows red, so the repo adds a budget by a reviewed PR (M1-4).
- **GitHub token** (2026-12-06): `buildtime.v0` reads the Actions API with a read-only token from the start, not anonymously
  (60 requests an hour is too tight for eight repos: a repo takes about 45). The user creates it (a fine-grained token, public
  repositories read-only) and saves it to `~/.config/anubis/github.token`, `chmod 600`. Anubis refuses a file others may read
  or one that does not hold one printable token, and never prints it. Without the file a run still works, anonymously, and says
  so on stderr (M1-2a, M1-4).
- **Q13** (2026-12-06): the user OKs the M1-2 changes to the running stacks. The `report` and `rules` keys stay minted by the
  user (M1-2 step 3); the other steps are made by the owning session or by Anubis with that OK.
- **Q14** (2026-12-06): Anubis may smoke-test against `toadie-sandbox` (`:18081`), with prefixed fixtures and no reliance on its
  state between runs.
- **Q4** (2026-12-06): a repo cannot declare itself exempt. An exception is a Hammurabi waiver (temporary) or override
  (permanent), enforced by Toadie. Tier 0 stays detection only: Anubis skips a check that cannot apply (by `RepoFacts`, M2-1)
  and lists it in the report.
- **Q3** (2026-12-06): a store, not the repo: **Postgres** (18, then 19 from 2026-12-08) in its own container, loopback only, the family's persistence
  stack (Exposed, Flyway; ported from Hammurabi, its dependencies OK'd when M2-2 starts). **Built (0.15.0)**; the user chose
  (2026-12-07) Hammurabi's full stack, Exposed on R2DBC with Flyway over pgjdbc, at Astrolabe's pins.
- **Q5** (2026-12-06; answered as built, M3-2b, 2026-12-08): a **dedicated read-only Anubis app** (§4.3), ported from the family's
  foundation, linkable from Toadie and Hammurabi. Its evidence links meet 6.9's https rule with **https on loopback and a local
  certificate**: the app serves https itself from a keystore at `https://anubis.localhost:8491` (a name with a dot, as
  Hammurabi's `TOADIE_EVIDENCE_HOSTS` needs; `*.localhost` resolves to loopback by itself), no contract change. Its sign-in is the
  family's, with **one account** (D2 of the 0.17.0 plan). Since 0.18.1 that keystore holds a self-signed certificate for
  `anubis.localhost` only (`scripts/app.sh cert`, keytool), never a certificate authority; the user trusts that one certificate
  in the login keychain (optional), Anubis never does. Since 0.20.0 the keystore lives in the Docker volume `<project>_tls`, made by
  keytool in a one-off container of the app's own image (the host needs no JDK and keeps no file), and `scripts/app.sh certificate`
  prints the certificate for the trust command. (0.17.0 to 0.18.0 used mkcert, whose CA could vouch for any site.)
- **The workspace fetches any https host** (M2-1, 2026-12-07): a repository address from Toadie's 6.8 (`entity.repository`) or
  `--repo` is fetched over https whatever its host, internal ones included; accepted because Toadie is the user's own stack.
  git runs hermetic (no inherited `GIT_*`, no user or system config, https only, no lazy fetch) and nothing is checked out.
- **The workspace cleans only what it marked as its own** (0.28.0, audit L6): the sweep (snapshots and fetch directories unused for 24 hours) runs only in a
  root that holds `.anubis-workspace`. A new or empty root is marked by the first fetch; a root from before the marker is adopted once when every entry is the
  layout Anubis writes (`<name>-<12 hex>/<commit>-<8 hex>.git`, `fetch.<digits>`); any other root is refused untouched (that repo's `ERROR`, naming the path
  and the marker), so a wrong `ANUBIS_WORKSPACE` cannot make a sweep delete a directory Anubis did not make. The runner also bounds the largest file a
  process may write (`ulimits: fsize`, 1 GiB), and refuses a git older than 2.43.0 (`.claude/docs/schedule.md`).
- **Hardening (0.13.0, 2026-12-07):** every HTTP answer Anubis reads is bounded (GitHub 16 MiB, Toadie 8 MiB and 64 KiB for an
  error body, the registries as in M2-3); GitHub's answers are memoised for a run (both `buildtime` packs share them); the text
  report rounds values to two decimals (JSON stays exact); a result names the commit it assessed when the repo's snapshot was
  read (`commit` in `anubis.run.v2`, an additive field).
- **M2-9a defaults, taken overnight for the user to confirm** (2026-12-07): (1) `targets.yaml` lives in the Anubis repo and
  ships in the jar (`--targets FILE` for another list; not the working directory, not `~/.config`); (2) it lists repos only, no
  per-repo packs; (3) `--all` runs every pack that is not deprecated (incubating included), never contacts Toadie, and exits by
  verdict like any run; (4) on demand only until M3 (daily in the runner since 0.23.0, §5.5).
- **Store and ratchet defaults, taken for the user to confirm** (2026-12-07, M3-1 and M2-2): (1) a baseline is keyed by (repo
  address, pack id with its version, check, measurement), so a new pack version starts without one; (2) no baseline yet holds,
  and the first kept run sets it; (3) a baseline moves only to a strictly better value of a kept run, whatever the pack's
  verdict, with no tolerance; a check whose direction changes resets it; (4) kept runs are `--due` and `--all` with at least one
  result (`--no-store` opts out); `--repo` reads baselines and keeps nothing; `try` never opens the store; (5) without a store,
  `--repo` and `--all` show a ratchet as "no baseline yet" (it holds) while `--due` judges it `UNMEASURED`, so Toadie never gets
  a PASS that no baseline backs; (6) store trouble never stops a run: a `store:` note, exit 3 unless a FAIL; in `--due` the run is
  kept first and then reported (M3-2, D6: the 6.9 message carries the score's change, which the store answers; a store that failed
  costs Toadie the change only); (7) only `conventions.v1` ratchets, on `suppressions.count` (libyears move with the calendar, CI times
  are noisy without a tolerance); (8) JSON becomes `anubis.run.v3`; the 6.9 message carries the score's change since 0.16.0 (M3-2a);
  (9) the store's tests run inside `check` on a Testcontainers Postgres pinned by digest; opening the store migrates it; no
  retention yet; (10) the libraries under the store (Flyway, Netty, Reactor, R2DBC) do not log; their failures reach the run; (11) V2 keeps
  every check, every threshold outcome and the first 200 findings per check; older results show as kept without detail.
- **Report app defaults, taken for the user to confirm** (2026-12-08, M3-2b, 0.17.0): (1) the app reads the store as its own
  Postgres role `anubis_report`, `SELECT` only (the app is given that role's credentials and never the store owner's, so a flaw in
  the app's own code cannot write or alter history over its connection; since 0.20.0 both passwords are committed literals, so this
  does not stop a process that can reach the store's port and tries the owner's, which is why the boundary below matters); (2) the sign-in is the family's shape for ONE account: its email from `ANUBIS_APP_EMAIL`, its password from
  `ANUBIS_APP_PASSWORD` (at least 8 characters; since 0.20.0 a fixed local value, see the note below; until then a `0600` file of at least
  24 characters), opaque random tokens kept in memory (a restart signs everyone out), access 900 s, refresh
  3600 s rotating with a 60 s replay grace, lockout after 5 failures for 15 minutes; no users table, no JWT, no bcrypt, no dev
  bypass; (3) https is the app's own, from a PKCS#12 keystore (a self-signed `anubis.localhost` leaf since 0.18.1), on `anubis.localhost:8491` (container 8443, published on the
  host's loopback only; the plain connector serves only `GET /api/v1/health`); (4) evidence links are **off until a run is given the app's URL** (`--report-url` or `ANUBIS_REPORT_URL`; until 0.20.0 the file
  `~/.config/anubis/report.url`, made by `scripts/app.sh evidence on`), so no row carries a link to an app that is not up; (5) the
  pages are in English and Polish; (6) the app has its own compose project (`anubis-app`) on the store's network, started by
  `scripts/app.sh`, never from the store's compose file; (7) the Kover floors stay 100% lines and 100% branches over `core`, `cli`
  and `server`, and the web floors are the measured ones; (8) the browser suite (`e2e/`) runs nightly and on demand against a
  throwaway stack, only its statics on push; (9) the rate limits are **per bucket, not per client**: behind the container's published
  port every request arrives from one address, so the login, refresh and ready buckets are shared by every caller (a local process
  can exhaust them: accepted for a loopback app); (10) a session ends 12 h after its sign-in however often it is refreshed;
  (11) a **cross-site guard**: an `/api/` request whose `Sec-Fetch-Site` is neither `same-origin` nor `none` is a 403 (no CORS, no
  CSRF token).
- **Fixed local credentials, like the siblings'** (2026-12-08, the user's decision, 0.20.0): the report role's password
  (`anubis_report`) and the sign-in (`admin@anubis.local` / `changeme`) are committed values in `ops/app/compose.yaml`, as Toadie, Flow,
  Lettuce and Hammurabi commit theirs; no password file is made or read, `scripts/app.sh` writes nothing on the host. The boundary is
  the loopback publishing of `:8491` and `:5441`, which is **this Mac and every container on its engine** (a container reaches the Mac's
  loopback through `host.docker.internal`), not only the user's own processes. Unchanged: the lockout, the rate limits, the cross-site guard, the sessions and https.
  Changed: the app reads `ANUBIS_APP_PASSWORD` and `ANUBIS_REPORT_PASSWORD` as values (the `_FILE` names are not read), the minimum is 8
  characters instead of 24, and the app warns once at start while the account has the default password. An own password is exported
  as `ANUBIS_APP_PASSWORD` at every `scripts/app.sh up` (it is not remembered).
- **`conventions.v1`** (2026-12-07, M2-7): the user chose the pack: the suppression count is the first check of a
  `conventions` dimension pack, not a pack of its own and not a check inside the other packs. **Defaults, taken for the user to
  confirm:** (1) only the inline form of tier 1 is counted, not per-file overrides in `detekt.yml`, `eslint.config.js` or
  `knip.json`, grandfathered ceilings or coverage exclusions; (2) Kotlin, TypeScript and JavaScript only (no Python `# noqa`,
  no shell directives; the family's own files hold two shell directives and no Python one); (3) "says why" is lenient: a comment
  on the line, or a comment line directly above or below (a KDoc above counts); eslint's own `-- reason` counts, and a `@ts-…`
  directive needs text after it; same-line only would report 3, 25, 5, 7, 6, 19, 4, 2 bare suppressions instead of 0, 4, 0, 0,
  0, 13, 1, 0 (the targets' order); (4) tests and build scripts count with the rest, generated files are not told apart;
  (5) the bar is `unjustified <= 0`, and `count` has no bar until the ratchet (M2-2); (6) at most 20,000 source files, 4 MiB a
  file, 256 MiB in all, beyond them an `ERROR`; (7) no `appliesTo`: a repo without Kotlin, TypeScript or JavaScript passes on
  zeros, with a finding; (8) the scanners are approximations with known misses (KDoc of `KotlinSuppressions` and
  `ScriptSuppressions`; BACKLOG).
- **`docs.v3` defaults, confirmed by the user on 2026-12-21** (2026-12-14, M2-6d): (1) every bar is docs.v2's; (2) only a whole ignored
  directory that the commit holds nothing of, under a directory it has, excuses a path, never a pattern for single files; (3) the number placeholder is `N`
  alone, verified against a real file; (4) bare names of `sh`, `sql`, `json`, `yaml`, `yml` and `toml` files are read, `md` and
  the rest are not; (5) the check ids `doc-paths` and `doc-names`, frozen once the pack is available.
- **`docs.v1` defaults, taken overnight for the user to confirm** (2026-12-07, M2-6a): (1) `broken_refs <= 0` (`<= 2` would
  pass five repos instead of one); (2) one shared bar of 36,000 bytes for the always-loaded docs (alternative: each repo's own
  number, as `buildtime` does); (3) `AGENTS.md` and nested `CLAUDE.md` are outside the always-loaded set (nested is measured
  without a bar); (4) no `CLAUDE.md` or no Markdown is 0 with a finding; (5) a `path:line` into a file over 4 MiB is an `ERROR`.
- **`buildtime.v1` defaults, taken overnight for the user to confirm** (2026-12-07, M2-4a): (1) the bar per job is the p90
  of the newest 20 successful runs within the repo's own alarm (not v0's median of 5); (2) time-out headroom p90 ≤ 50% of
  `timeout-minutes` (DESIGN's figure; 75% would pass Covenant, Lettuce, Adder and Astrolabe on this measure); (3) per-test timing
  (M2-4b) waits for the siblings' CI to upload JUnit XML, which only the user can ask for (built in 0.39.0: `test-times`, `buildtime.v2`); (4) v1 replaces v0 under ADR-0017
  only later, by a superseding ADR once v1 is `available`, never both on one scope.
- **`deps.v1` defaults, taken overnight for the user to confirm** (2026-12-07, M2-3): (1) the two public registries are read
  directly (not deps.dev, a third-party aggregator); (2) the provisional thresholds above; (3) Dependabot is not mandated;
  (4) deliberate major holds (`typescript`, `@types/node`, ignored in some repos' Dependabot) still count, which `majors
  behind <= 5` leaves room for; (5) reproducibility is "same sha + same registry answers" (a commit-date cutoff would read an
  idle repo as current forever). The pack stays `incubating` until the user sets its thresholds.
- **`flake-rate` defaults, taken overnight for the user to confirm** (2026-12-13, M2-5b; Q17): (1) the bar `flake_pct <= 5` (`<= 10`
  would pass Covenant, Astrolabe and Hammurabi too; the family measured 0 to 12.1); (2) the check applies to every repo, so a repo
  without `anubis-reports` is judged on it alone; (3) a run that failed and passed later on the same commit counts, not only a
  re-run; (4) the window is 30 days and under 20 runs the rate is not measured (Lettuce had 11: an `ERROR`); (5) only the default
  branch's own runs are read, never a pull request's (25 of the family's 62 runs that passed on a re-run in 30 days were on one);
  (6) an infrastructure failure counts like a flaky test (the API does not tell them apart).
- **`pyramid-shape` defaults, taken overnight for the user to confirm** (2026-12-13, M2-5c; Q18): (1) the layers are read from
  the snapshot's test files, not from a CI artifact, so every repo is measured and GitHub is asked nothing; (2) a test is one the
  code declares (`@Test`; a bare `it(` or `test(`), run or not; (3) end-to-end is a `.spec.` file under a directory with a
  Playwright or Cypress config; (4) a Kotlin test file whose code names a harness (Ktor's test host or a server engine,
  Testcontainers, a database library, a stub HTTP server, a server socket, the JDK's HTTP client, Kafka) holds integration tests,
  and every other test is a unit test, every `.test.` script file included; (5) no bar: the check measures and decides nothing;
  (6) the time per layer is not measured (the JUnit XML holds the JVM tests of two repos). The pack stays `incubating`.
- **A-CR-1** (2026-12-06): the `NOT_APPLICABLE` verdict and status, approved for Hammurabi (1.9.3) and Toadie (2.52.0) as a
  v1 change request (`ops/contract-requests/A-CR-1-not-applicable.md`). **Live** (2026-12-07): Hammurabi 1.9.3 on `:8090`,
  Toadie 2.52.0 on `:8081`; Anubis sends it from 0.9.0 (the contract file and `results-request-not-applicable.json` copied
  byte for byte). A fresh `NOT_APPLICABLE` is not due in 6.8; after `freshnessDays` it reads `STALE` and is re-assessed.

- **Confirmed by the user (2026-12-08):**
  - **The pack bars:** `deps.v1` as written; `buildtime.v1` with time-out use at most 50% (not 75%); `docs.v1` with no broken
    reference and one shared 36,000-byte bar, once the cross-repo false positive is fixed; `conventions.v1` as written, once
    Q15's command exists. Each becomes `available` in turn (0.21.0).
  - **The overnight defaults above, as a batch:** M2-9a's, the store and ratchet defaults (a baseline has no tolerance; the store
    keeps everything, with no retention or backup for now), the report app's, `conventions.v1`'s and the `docs.v1`, `buildtime.v1` and
    `deps.v1` lists.
  - **The sign-in** stays the committed `admin@anubis.local` / `changeme` (no own password to persist).
  - **The overview** dims a (repo, pack) whose newest kept result is more than 30 days old.
  - **The runner reaches Toadie over https** (R2), not plain http. That needs Toadie to serve TLS on its Docker network, so it is asked of
    Toadie's session through the user. Until then the runner stays on `http://toadie-app:8081`.
- **Confirmed by the user (2026-12-11):** `docs.v2`'s bars as provisionally chosen: `agents_md_bytes <= 32768` (Codex's default, not
  36,000) and `unresolved_names` a ratchet (not no bar); `docs.v2` becomes `available` (0.35.0). `deps.v2` may read Docker base images from
  a registry (Docker Hub or the image's own), a new outbound host; taken by Anubis's session the same day, within that OK: Docker Hub only, its three fixed hosts
  (`registry-1.docker.io` for tag names, `auth.docker.io` for the anonymous token the list requires, `hub.docker.com` for a tag's last
  push), every other registry `unresolved` and never fetched; the provisional bars are `libyears <= 1` and `unpinned <= 0`, no bar on
  `majors_behind` (provisional, for the user to confirm). `base-image-gap`'s `unresolved` gets no bar while `deps.v2` incubates (the user,
  2026-12-11); it is decided with the pack's other bars. `deps.v2`'s other bars (the compose images' `libyears <= 1` and `unpinned <= 0` included, taken the same way) and `complexity.v1`'s p90 bar (30 or 35) stay provisional.
- **Confirmed by the user (2026-12-13):** `tests.v1`'s bars: `flake_pct <= 5` with the six `flake-rate` defaults above (every
  repo, the later pass counted, 30 days and 20 runs, the default branch only, infrastructure counted), and no bar on `pyramid-shape`
  (Q18 (b)); the coverage bars stand as set on 2026-12-12. `tests.v1` becomes `available` (0.42.0): an ADR may adopt it, and from
  then on a change to its checks, the layer rule included, or its thresholds is material and ships as `tests.v2` (§5.3). Q18's
  layer rule, the time per layer and a layer for the web's tests stay open.
- **Approved by the user (2026-12-14):** two fixes to `flake-rate`, built as `flake-rate-v2` in `tests.v2` (incubating; M2-5b): a job
  cancelled after it ran for its `timeout-minutes` is a time-out and a failure, and more than 40 runs that passed on a re-run are no
  `ERROR` (the newest 40 are looked into, the rest are measured as unlooked). `tests.v1` is untouched. The bars of `tests.v2` (the same
  `flake_pct <= 5`) are for the user to confirm before it becomes `available`.
- **Approved by the user (2026-12-21):** `flake-rate-v2` counts only failures in steps that run tests (0.51.0, in place: `tests.v2` is
  incubating). `tests.v1`, whose infrastructure failures count (confirmed 2026-12-13), stays as it is and out of wave 2.
- **Confirmed by the user (2026-12-21):** `docs.v3`'s bars (docs.v2's) and the five defaults above, the six extensions included;
  `docs.v3` becomes `available` (0.50.0): an ADR may adopt it, and from then on a change to its checks or thresholds is material and
  ships as `docs.v4` (§5.3).
- **Confirmed by the user (2027-01-02):** `tests.v2`'s bars: `flake_pct <= 5`, the floor of 7 days under which `flake_pct` is not
  measured when the 40 looks cut the window, and no bar on `flaky_elsewhere`, `timeouts_unread` and `runs_unlooked`; the coverage bars
  are `tests.v1`'s. `tests.v2` becomes `available` (0.52.0) and takes `tests.v1`'s place in the adoption (M5-1): an ADR may adopt it,
  and from then on a change to its checks or thresholds is material and ships as `tests.v3` (§5.3).

### Answered by the Hammurabi session (2026-12-06)

- **H1** `runId` is per request (contract 6.9), not per row; one `runId` per run, reused across its POSTs, is safe (§10.1). The
  earlier per-row `assessor-<run>-<repo>-<pack>` was a mistake.
- **H2** Results name the entity by the `id` from 6.8; the repository form is a fallback for pairs that never came from 6.8
  (§4.0, §7.2, §10.1).
- **H3** The weekly run assesses every known pair (§7.2) plus whatever 6.8 returns; the hourly poll stays `--due` only (§4.2, §11).
  **Amended in 0.22.0** (M2-8): no separate weekly run; each hourly `--due` adds the known pairs whose last attempt (any 6.9 row answer) is 7
  or more days ago (`--known-older-than 7`), so every pair is re-reported at least weekly, the state is per pair in the store, and a missed
  week or a restart loses nothing.
- **H4** The scheduler runs on the user's machine, because both stacks are loopback-only; not a self-hosted GitHub runner.
  GitHub-hosted CI may run the report-only advisory sweep (§4.2). **Superseded in 0.20.0** (Q16): a container on Toadie's Docker
  network, not a launchd agent on the Mac.

### Open questions (for the user)

- **Q6** (2026-12-08, answered by the user: **yes**) ADRs may carry check parameters, e.g. the expected coverage percentage, so a
  team can raise its expectations step by step without a new pack version. A contract change (6.8 carries them, Hammurabi's ADR
  holds them), drafted as a CR when the first pack with a parameter worth setting lands (`tests.v1`, M2-5). Proposed guard rails:
  a pack declares which thresholds take a parameter, the default and the allowed range; a result records the parameters it was
  judged with, so a verdict stays reproducible.
- **Q8** (2026-12-08, the user: the provider is reached **with an API key**) The LLM provider and budget per run. The key is the
  user's own file, mounted read-only into the runner like the other two; the model, the per-run budget and the transport (Ktor
  over HTTP needs no new dependency; an SDK would) are settled at M4-0 from the prototype's measurements.
- **Q16** (2026-12-08, answered by the user, 0.20.0) Where the schedule runs. **Every process of the running environment runs in a
  container; nothing of Anubis is on the host** (no launchd agent, no log or password or key file of its own: the user's own
  `toadie-report.key` and `github.token` are mounted read-only). Hence: **D2** the runner joins Toadie's `toadie_default` network and calls
  `http://toadie-app:8081` (plain http, single-label host, only from the environment); **D3** git is installed in the runner image by apt;
  **U1** the fixed local credentials (the store `anubis`/`anubis`, the report role `anubis_report`, the sign-in `admin@anubis.local` /
  `changeme`, the keystore `changeit`), as the siblings'; **U2** a run that needs the store when none answers is an `ERROR` (one
  `anubis: store: <why>` line, exit 3 unless a `FAIL`), `--no-store` is the opt-out. The keystore is a Docker volume made by keytool in
  the app's image, and evidence links are a value (`--report-url`, `ANUBIS_REPORT_URL`), not a file. Supersedes H4 and M1-2a.
- **Q15** (2026-12-08, answered by the user: **a command run by the user**) How a ratchet's baseline is re-accepted after a
  justified regression (a new, explained suppression raises `suppressions.count` for good): a command the user runs, with a
  required reason, recorded in the store (not a Hammurabi override, not a file in the repo, which Q4 rules out). Needed before a
  ratcheted pack becomes `available`. The report app shows the record, and only shows it: no write endpoint.
- **Q10** (2026-12-08, answered by the user: **a page is a must**) A single list of every exception: a cross-ADR page in
  Hammurabi, which owns the exceptions (§7.3); asked of Hammurabi's session through the user.
- **Q11** Where packs that build a repo run (M2-5 onward). Proposed (2026-12-06), the user asked for more options first (2026-12-08): an isolated
  **Linux builder reached over SSH**, with its own container engine (every repo's tests use Testcontainers, so a container on
  the stacks' engine, through its socket or Docker-in-Docker, would not isolate them); any runtime can host it (an OrbStack or
  Podman machine, Colima/Lima, a Linux box), OrbStack's first. Rejected: GitHub-hosted CI (couples Anubis to each repo's CI)
  and a container sharing the host engine.
  **Decided (2026-12-11, the user): option A**: read each repo's own CI artifact `anubis-reports` (the Kover XML, the JUnit XML and the web
  `coverage-summary.json` its CI uploads, kept 14 days) instead of building on a builder of Anubis's. Piloted on Toadie and Hammurabi (asked
  through their sessions, 2026-12-11); the other six once the reader works; Lettuce last (it has no coverage tool in CI). This reverses the
  rejection of GitHub-hosted CI above for the measurements it already produces.
  **The contract and the pilots (2026-12-12)**: what each repo's CI uploads is ONE artifact named `anubis-reports` (14 days) holding Kover's
  `kover/report.xml` (JaCoCo-format XML), the JUnit `TEST-*.xml` files and vitest's `coverage-summary.json`, found by file name anywhere in
  the zip; that and nothing else was told to the sessions of Toadie (master run 48969196933: the three under `anubis-reports-backend` and
  `anubis-reports-frontend`, plus a `planTest` suite) and Hammurabi (master run 48968558250: at the zip's root; a docs-only run has the web
  half only, a failed server build no Kover XML). Anubis reads the successful push runs of the default branch (never a pull
  request's, never a fork's), each half from the newest that holds it, three downloads at most; a part that is missing is "not measured", never 0; two Kover reports or two summaries are an `ERROR` (the
  contract is one: summing could count an aggregate twice). From 0.39.0 the `TEST-*.xml` are read too (M2-4b), summed over every directory, as Gradle writes
  them (a `name` and a `time` in seconds on every suite and test); nothing more is asked of a repo. The reader is built (M2-5a, below); the other six repos are asked after the
  next release proves it on the two pilots, Lettuce last.
- **Q17** (2026-12-13, **answered** the same day: the user kept the bar `flake_pct <= 5` and the six defaults as built; `tests.v1` is
  `available` in 0.42.0) What the flake rate counts, and its bar (`tests.v1`, M2-5b). Built with six defaults (above, "`flake-rate`
  defaults"): `flake_pct <= 5`, every repo, the later pass counted, 30 days with at least 20 runs, the default branch only,
  infrastructure counted. For the user: the bar (5 passes Toadie and Flow of the seven repos measured on 2026-12-13; 10 passes
  Covenant, Astrolabe and Hammurabi too; none yet: measure for a month first), 30 or 90 days (90 measures Lettuce, and a quiet repo
  carries an old flake three times longer), whether the later pass counts (without it Astrid reads 4.8 and Covenant 2.7), every
  repo or the two pilots, and whether pull-request runs are read (a follow-up: paging, a fork guard, a measurement of its own). The
  numbers: M2-5b (§13).
- **Q18** (2026-12-13, open for (a), (c) and (d); (b) **answered** the same day: no bar yet, the check measures and decides nothing) What
  a layer of the test pyramid is, and whether its shape gets a bar (`tests.v1`, M2-5c). Built with
  six defaults (above, "`pyramid-shape` defaults"). For the user: (a) what an integration test is: a harness named in the test
  file, as built; or with the family's helper names too (`PostgresTestSupport`, `sharedDatabaseForTests`, `PostgresTestDatabase`:
  a test that reaches Postgres through a helper; Flow's integration share goes from 33.5 to 35.9, Anubis's from 12.0 to 14.1, the
  others move by 1.2 at most); or without Ktor's in-process host (a `testApplication` test over in-memory fakes is then a unit
  test, but so is a sibling's that reaches a real Postgres through a helper: Toadie reads 10.3 for 27.5); (b) the bar: none yet,
  or `e2e_share_pct <= 15` (§6's sketch; all nine keep it, Astrid is at 12.2), `inversions <= 0` (Astrid breaks it: 155
  end-to-end against 137 integration), `unit_share_pct >= 50` (all nine keep it, Hammurabi is at 57.1); (c) the time per layer,
  which needs each repo's JUnit XML joined to its test files by class name, and has nothing for the web and Playwright tests; (d)
  whether the web's tests get a layer of their own (a script test is never an integration test today). The numbers: M2-5c (§13).
- Q1–Q5, Q7, Q9, Q11–Q14 and Q17 are answered (above); Q7 by M1-2 (the eight repos imported as entities, ids 21–28).

## 13. Milestones and work items

Each milestone is releasable on its own. Dependencies are shown as `← M*-*`.

### M0 Decisions

- **M0-1** The user settles Q1–Q9 (at least Q1, Q2, Q7, Q9 before M1).
- **M0-2** Record D1–D6 and the answers in the assessor repo's product doc.

### M1 Walking skeleton (one check, the eight repos, end to end)

- **M1-1** Scaffold the assessor repo in the family's shape (gates, CI, CLAUDE.md, docs) ← M0-1.
- **M1-2** (done 2026-12-06: the Toadie session imported the eight entities, ids 21–28, from `ops/toadie/m1-2-entities.json`
  and wrote both keys to `0600` files, `~/.config/anubis/toadie-report.key` for client `anubis-runner`, bound to
  `buildtime.v0`; the Hammurabi session backed up and switched on `TOADIE_ENABLED`, until the next plain `docker compose up`
  unless the user moves the settings into Hammurabi's `.env`.)
  Toadie and Hammurabi prerequisites on the running stacks, each made by the user or with the user's explicit OK
  (proposed by the Toadie session, 2026-12-06; the user's OK 2026-12-06, Q13):
  1. ~~Turn conformance on in Toadie `:8081`~~: done 2026-12-06 (`CONFORMANCE_ENABLED=true` in Toadie's local `.env`).
  2. Create one `service` entity per repo, identifier = the repo name, `repository` = `https://github.com/liveweird/<name>` (bare,
     no `.git`, no `/tree/…`), the required `type` and `lifecycle` chosen by the user per repo, and for Lettuce the optional
     `system` relation to `lettuce`. Dry-run first (Ontology → Import, or `POST /api/v1/entities/import/check`), then
     `POST /api/v1/entities/import`. Every bare URL is unique, so repository matching never answers `AMBIGUOUS_ENTITY`. Let one
     reconciler cycle run before the first report (any entity write wakes it).
  3. Create the keys in Toadie, ADMIN only: a `rules` key for Hammurabi, and a `report` key for Anubis bound to `buildtime.v0`
     (Integration clients → New → scope Report, or `POST /api/v1/integration-clients {name, scope: "report", checkIds: [...]}`;
     later changes through `PUT …/{id}/check-ids`). The plaintext key is shown once; the user saves it straight into a
     `chmod 600` file only Anubis reads (for example under `~/.config/anubis/`) and gives Anubis the path. No agent mints, handles
     or relays a key.
  4. Switch on Hammurabi's `TOADIE_ENABLED` with the `rules` key, after `~/Sources/hammurabi/scripts/db-backup.sh`.
  - Toadie's per-key result limits: `CONFORMANCE_RESULT_ROWS_PER_MINUTE` 1200, `CONFORMANCE_RESULT_ROWS_PER_DAY` 20000 (defaults).
- **M1-2a** The launchd agents (weekly sweep, hourly `--due` poll) and a GitHub read-only token on the Mac (§4.2, §11).
  **Replaced in 0.20.0 by M1-2b**: the launchd agent, its installer and its log are gone; what follows is the history of 0.5.0.
  **Built (0.5.0)**, the hourly poll: `scripts/schedule.sh install` copies the built launcher to
  `~/.local/share/anubis/releases/<version>` (the schedule never runs the repo's working tree; nothing else under
  `~/.local/share/anubis` is touched), writes the agent `ch.nokillswit.anubis.due` (every 3600 s, background priority, the JDK
  path written in, since launchd has no mise) and loads it. A loaded agent is unloaded first, so no run uses files being
  swapped. `status`, `run-now` and `uninstall` go with it. Each run appends to `~/Library/Logs/anubis/due.log` (moved to
  `due.log.1` past 1 MiB) with a header and the exit code; a log that cannot be written is exit 74, and a run started by hand
  while another is going is skipped (exit 75). The weekly known-pairs sweep waits for the store (M2-8, M5-2): until
  then, freshness 8 days and the hourly `--due` bring `STALE` records back. The token is the user's to create.
  **Running since 2026-12-06:** the user's read-only token is in place and the agent is loaded (0.6.0); its first run stored
  all eight results in Toadie (2 PASS, 6 FAIL).
- **M1-2b** The hourly run in a container, and nothing of Anubis on the host (0.20.0; Q16). `scripts/schedule.sh up [--evidence] | status |
  run-now | down` over `ops/schedule/compose.yaml`: one service, the Dockerfile's `runner` stage (the `:cli` distribution, git, and the
  loop `ops/schedule/anubis-due` as PID 1: the first run after 300 s, then every 3600 s, one at a time under a lock, each stopped after
  3000 s; a header and the exit code to stdout, Docker's log the only log). It joins the store's network (`anubis-store`) and Toadie's
  (`toadie-app:8081`), publishes nothing, is read-only, capability-free and bounded, mounts only the user's two `0600` files read-only,
  and runs as the host uid:gid. Its places come from `ANUBIS_*` variables (`Places`, §11). A fuse keeps any project but `anubis-schedule` away
  from Toadie's real network, the store's, the real store project and the real key and token files (by path and by inode), and keeps
  the real key to Toadie's real network, URL and store unless told otherwise; `up` also needs a running container on Toadie's network
  that answers to the URL's host, and a plain-http Toadie name is held to private-network addresses by the client (`PrivateNetworkDns`).
  `.claude/docs/schedule.md`. **Built (0.20.0).** **Hardened (0.28.0):** a stale lock is taken over only under a takeover guard (a second hard-linked pid
  file), a git older than 2.43.0 is refused with exit 78, the images carry their commit and dirty flag as labels (`status` prints them), the runner's
  `fsize` is 1 GiB and the workspace is swept only when it is marked as Anubis's own.
- **M1-3** The core model (C1–C8) and the CLI `run` with local output only.
- **M1-3a** The manifest schemas and `anubis validate`, `anubis try` (§6.1).
  **Built (0.6.0)**: `buildtime.v0` moved from Kotlin to `packs/buildtime/v0/pack.yaml` (same checks and thresholds, so no
  material change); the pack manifest schema (the `checks/` manifests come with M2's adapters); `anubis validate` with the
  material-change rule against the nearest release tag in CI; `anubis try` for a pack or a single check.
- **M1-4** One check plus one pack that needs no build, since seven of the eight CIs keep no coverage artifact: `buildtime.v0`. For
  each job in the repo's main workflow on master (`ci.yml`; Lettuce's is `quality.yml`), take the median duration of the recent
  **successful** runs from the GitHub API (cancelled and failed runs are skipped: 10 of Covenant's last 20 were cancelled). Compare
  each median with **the repo's own budget**, `alarm` in `scripts/timings/budgets.json` under `budgets.ci.<job>` (the user,
  2026-12-06). Port the logic of the repos' `<repo>/scripts/timings/ci-times.mjs` rather than reinventing it. Each budget value is also
  recorded as a measurement, so a raised budget shows in the trend. Only Flow, Astrolabe, Adder and Hammurabi have `budgets.json`;
  Lettuce, Toadie, Covenant and Astrid have no budgets file yet: `FAIL`, "no budget declared" (Q12).
  **Built (0.3.0)** as the check `ci-durations`:
  - It reads `ci.yml`, the nightly `e2e.yml` and Lettuce's `quality.yml` on the default branch, and the newest 20 successful
    runs of each. A job's median covers its last `trend.window` (default 5) successful runs, as `ci-times.mjs` computes it.
  - Because the bar is each repo's own budget, the pack's two thresholds are counts:
    - `budget_declared >= 1`;
    - `jobs_over_alarm <= 0`.
  - Each job's `<job>_median_s` and `<job>_alarm_s` are kept as measurements, for trends.
  - Over-target jobs and budget rows no job matched are low-severity findings, not failures.
  - Not a github.com address, an invalid `budgets.json`, no workflow, or a GitHub refusal is an `ERROR`.
- **M1-5** The Toadie client: 6.8 due work, 6.9 results (one `runId` per run, entities by `id`), per-row statuses handled (`DUPLICATE` = success,
  `NOT_IN_SCOPE`/`MODE_MISMATCH` logged). Contract fixtures reused verbatim from `conformance-contract/v1` (`due.json`,
  `results-request.json`, `results-response.json`), behind an in-process fake Toadie of Anubis's own: Toadie has no runner-side
  fake. The fake must honour the row statuses and 6.9's request-level `403`-before-`400` order. References to read: Toadie's
  `tools/conformance-report/` (`report.sh`, the reference POSIX runner: headers, batch shape, error handling) and
  `~/Sources/toadie/e2e/tests/conformance-runner.spec.ts` (the whole journey: push rule → due → results → status).
  **Built (0.4.0)** as `anubis run --due` (§11):
  - The fixtures sit verbatim in `core/src/test/resources/conformance-contract/v1/`; the fake (`FakeToadie`) builds its due work
    from rules and entities and judges each row as Toadie does.
  - Rows name entities by the `id` from 6.8, carry `checkedAt` = the run's start (so a re-check flagged while the run was going
    is not cleared by an older measurement, 6.10), and go in batches of 200 under the run's id; the first refused request stops
    the reporting.
  - `evidenceUrl` was left out until the report is published (Q5); from M3-2b it is sent when the report URL is given (§10.1; a file `report.url` until 0.20.0).
  - The client follows Toadie's `report.sh`: https, or http on localhost/127.0.0.1 only; no redirects, no retries; the key file
    must be `0600`, and no message carries the key.
  - Explicit `--repo` runs stay local (§11); the weekly known-pairs sweep needs the store (M2-8).
- **M1-6** In Hammurabi (data, not code): an ADR with *Applies to* naming `buildtime.v0` and a scope over the eight repos,
  created and activated by the user in the UI. **Done 2026-12-06:** ADR-0017, created by the Hammurabi session with the
  user's go-ahead, scope `MATCH (s:service) WHERE s.$identifier IN [the eight] RETURN s`, `AUTOMATED` `buildtime.v0`,
  freshness 8 days. Hammurabi reaches Toadie over Docker's `toadie_default` network (OrbStack's `host.docker.internal` is an
  address Hammurabi's outbound guard refuses); recreating either container drops that link.
- **Accept:** a scheduled run makes Hammurabi's Conformance panel show `COMPLIANT` or `NON_COMPLIANT` for each of the eight
  repos, with the `message` and an evidence link.

### M2 Tool-based packs

- **M2-1** `RepoFacts` detection and `appliesTo`. **Built (0.7.0)**: the workspace (`~/.local/share/anubis/workspace`: one
  shallow snapshot per remote commit, kept a day, https only, hermetic git, nothing checked out or run; a local clone is read at
  `HEAD`, a plain directory as files), `RepoFacts` (bounded: 100,000 files, 200 reads of at most 1 MiB), `appliesTo` per check
  entry in the manifests, `NOT_APPLICABLE` in the evaluator and the reports (JSON `anubis.run.v2`), `anubis facts`, and the
  sample repos under `fixtures/repos/`. Facts are lazy: a run without `appliesTo` never opens the workspace.
- **M2-2** Ratchet thresholds and baselines (C4, C9). **Built (0.15.0)**: a threshold may be `ratchet: true` (the user's choice
  of grammar): no worse than the accepted baseline of (repo, pack version, check, measurement), "worse" by the measurement's
  own direction; the evaluator takes the baselines as an input and stays deterministic. The first kept run sets a baseline, and
  only a strictly better value advances it (the database enforces it). `conventions.v1` ratchets `suppressions.count`; on
  2026-12-07 the first sweep set the eight baselines (Lettuce 27, Toadie 40, Covenant 9, Flow 21, Astrolabe 21, Astrid 47,
  Adder 10, Hammurabi 8). A baseline is re-accepted after a justified regression with `anubis baseline accept` (Q15, 0.21.0). Open: a tolerance for noisy measurements.
- **M2-3** `deps.v1` (libyears, majors behind). **Built (0.8.0)**, `incubating` until the user confirmed its thresholds; **`available` since 0.21.0**
  (2026-12-08):
  - **What is used:** the Gradle version catalog's libraries (with a version) and plugins, read by hand (the subset the family
    uses; anything else is refused with its line), plus the catalogs imported in settings (`settings-gradle.lockfile`, where
    Ktor's comes from); npm's direct dependencies (dev ones included) at their `package-lock.json` versions.
  - **What is latest:** Maven Central's `maven-metadata.xml` (the newest of the used version's kind: pre-releases only against a
    pre-release, a qualifier such as `-jre` must match, date-style strays never compete) with release dates from a `.pom`'s
    `Last-Modified`; npm's `latest` dist-tag and the packument's `time`.
  - **libyears** = the sum over dependencies of published(newest) − published(used); **majors behind** = dependencies whose
    newest major is higher. Not found, not from the public registry, an answer over its bound, or a `package.json` whose
    lockfile is not `package-lock.json` (yarn, pnpm, bun) or that has none: `unresolved`, a finding (at most ten, then a
    count); a repo with no readable `package-lock.json` at all fails the npm check (`ERROR`), never a PASS on nothing measured.
    An aliased dependency (`npm:bar@…`) is measured as the package it resolves to. The lockfile's version is what is measured. A registry failure (3xx, 429,
    5xx, time-out, the 1,000-request budget per run) fails the check: `ERROR`, never a partial sum.
  - Two fixed https hosts (`repo1.maven.org`, `registry.npmjs.org`); no URL from a repo is fetched; bodies bounded after
    decompression (2 MiB metadata, 64 MiB packument); answers memoised per run.
  - **dependabot-bumps:** the open pull requests by `dependabot[bot]` (GitHub issues API, the existing token); no Dependabot
    configuration is 0 with a finding (Dependabot is not mandated: the gap is bounded however it is kept).
  - Measured on 2026-12-07 (Gradle libyears / majors, npm libyears / majors, oldest bump days): Toadie 0 / 0, 0.78 / 1, 0;
    Astrolabe 0.10 / 0, 0.80 / 2, 8; Astrid 1.03 / 1, 3.15 / 3, 22; Adder 1.03 / 1, 3.38 / 3, 12; Hammurabi 1.74 / 1, 4.30 / 5,
    16; Flow 1.74 / 1, 4.32 / 5, 28; Covenant 2.72 / 2, 10.17 / 5, 77; Lettuce 5.19 / 1, 9.26 / 7, 23. With the provisional
    thresholds (libyears 3 Gradle / 6 npm, majors 2 / 5, oldest bump 30 days): 6 PASS, Covenant and Lettuce FAIL.
- **M2-3b** `deps.v2` (**built, 0.34.0**, `incubating`; `base-image-gap` and `compose-image-gap` added to it in place, as an incubating pack may change): what
  `deps.v1` left out, as a new pack version (a new check set is material, §5.3); `deps.v1` stays as it is, and so do its three checks and
  bars, which `deps.v2` repeats.
  - `gradle-wrapper-gap` (`appliesTo: gradle`): the version in the `distributionUrl` of the root
    `gradle/wrapper/gradle-wrapper.properties` (read as text, never fetched) against the releases of `gradle/gradle`. A repo with no
    wrapper, a `distributionUrl` set twice (Java properties take the last), a URL that names no orderable version, or a version
    GitHub has no release for, is an `ERROR`.
  - `actions-update-gap` (every repo): every `uses:` of every workflow file (jobs and steps, read as YAML; the comment after each
    is read from its line) against the releases of the action's repository. `@v6` is the newest 6.x; a SHA takes its version from
    its trailing comment (`# v6.0.1`: never verified, so a stale comment passes); `./` is skipped (the repo's own); a Docker image,
    a branch, an expression or a SHA with no comment is `unresolved`. No workflow, or no action it can place, is an `ERROR`. A
    floating pin (`@v2`, or a SHA with `# v2`) whose line is older than the newest hundred releases is not current: with a newer
    release above it, it is behind (a new major counts in `majors_behind`), dated by the release its tag gives (`v2`, else `v2.0.0`,
    the line's first release, so the longest the gap can be), and an `ERROR` when no tag gives a date. An exact version matches a
    listed release of its own flavour only.
  - `base-image-gap` (new trait `docker`: a Dockerfile of the repo's own; `appliesTo: docker`): the `FROM` of every `Dockerfile`,
    `Containerfile`, `Dockerfile.<x>` and `<x>.dockerfile` of the repo's own (`OwnFiles`; never `*.dockerignore`; at most 100 files of
    512 KiB, 20 distinct references) against the tags of the image on Docker Hub, read as text, never run, the way BuildKit reads it
    (`DockerfileText`): a leading U+FEFF dropped, `\r\n` a line end and a lone `\r` plain whitespace, the `# escape=` directive at the
    top of the file (backslash or backtick; any other value makes the file unreadable), instruction names in any case, comment lines
    dropped, continuations joined with nothing between, and heredocs: a `RUN`, `COPY` or `ADD` (after `ONBUILD`, not in JSON form)
    opens one for each word outside quotes that is `<<WORD` or `<<-WORD` (any non-space word, quotes stripped, a file descriptor in
    front allowed), its body up to the closing line is no instruction (an SQL `FROM users` in one is not an image) and a heredoc
    never closed makes the FILE unreadable (an `ERROR` naming the file: a skipped file would be a measurement of what its author left in
    it). The `ARG`s before the first
    `FROM` are substituted (`$X`, `${X}`, `${X:-d}`, `${X-d}`; a default is expanded against the arguments declared before it; no
    default is `unresolved`, and an empty or partly empty reference too), and an earlier stage's name and `scratch` are told AFTER
    the substitution (`FROM build_${TARGET}`, `ARG BASE=scratch` / `FROM $BASE`), as BuildKit does; `--platform=` skipped. Bounded
    and linear: a `FROM` word or an `ARG` value over 1 KiB is unresolved before any pattern runs, a substitution stops once its result
    passes 1 KiB, and the scanner has no backtracking; the references are kept distinct as the files are read, and the 21st is
    refused before the rest is read. Two references to one image and tag that differ only in their digest are one dependency (one
    set of libyears), unpinned when either is. A digest is never resolved or dated: the tag beside it gives the version (as an action's SHA
    takes its version from its comment), and the gap of a reference is **the time between the last pushes of its tag and of the
    newest tag above it**. Push dates, not release dates (the measurement keeps the name `libyears`): the registry gives no date
    without a manifest read, which spends the pull allowance, so a date comes from `hub.docker.com`. The newest above is the
    later-pushed of the newest of the tag's own major line and the newest overall (`21.0.13_9-jdk-noble` against the highest noble
    tag, `26.0.2.1_1`, last pushed before it, would read 0; its own line's `21.0.13.1_2` pushed 14 days after it gives 14). A higher
    major is counted in `majors_behind` either way, but the finding names the tag it measures to and weighs by it: a target in the
    used tag's own line is `node 24.22.3-alpine -> 24.24.0-alpine: 90 day(s) behind; 26.15.0-alpine is a new major` (low), a target
    that is itself the new major says `, a new major version` (medium).
    Tags are ordered by `ImageTag`, composed over `MavenVersion` (whose grammar is untouched: `deps.v1` orders by it): `v?`, numbers,
    an optional `_build` (`21.0.13.1_2` is above `21.0.13_9`), an optional qualifier; only tags of the same flavour (`-alpine`,
    `-jdk-noble`), the same `v` prefix and the same numbering compete, and a pre-release never competes with a release. A tag with no
    build stands for every longer tag that begins with its numbers (`24-alpine` holds `24.24.0-alpine`), so those are not above it;
    of equal versions the most specific wins (`19.0-alpine` over `19-alpine`). `unresolved`: a tag that names no version
    (`latest`, `lts-alpine`, `8u472-b08-jdk`), a digest with no tag, a tag the list does not hold, a list over one page, a tag with no
    push date, an `ARG` with no default, and any registry other than Docker Hub (`ghcr.io`, `quay.io`, `localhost:5000`: never
    fetched). A repo with no Dockerfile, or whose references none can be placed, is an `ERROR`; only stages and `scratch` is zeros; a
    Dockerfile with no `FROM` is a skipped file (one unresolved); one BuildKit would not read (an unclosed heredoc, an `escape` directive
    it refuses) is an `ERROR` that names the file. Measures the five of `deps.v1` over the distinct references, plus
    **`unpinned`**: the references with no `sha256` digest, each a finding.
  - **Docker Hub** is three fixed https hosts, all constants (no URL is built from a repo's text or from an answer: not the token
    service's realm, a `Link` or a `Location`; a reference's host is only compared): `registry-1.docker.io` lists a repository's tag
    names in one answer (`library/node` is 9,433 names, 157 KB), given an anonymous bearer token from `auth.docker.io` (300 s; kept
    in memory, asked per list, sent to the registry host only, its characters checked before it enters a header, never logged);
    `hub.docker.com` answers one tag in 1.4 to 5.5 KB with its `tag_last_pushed` (else `last_updated`). Namespace, name and tag pass
    strict grammars before they enter a path. Bounds after decoding: token 64 KiB, list 4 MiB, tag 256 KiB. The list is asked whole:
    an answer with a `Link` to a next page is not complete, so that image is `unresolved` (no paging). A 401, 403 or 404 on the list
    is no such public repository (the token is issued even for one that does not exist, and its list answers 401), `unresolved`; a
    429, a 5xx, a time-out or a spent budget is an `ERROR`; so is a 200 answer for a tag that is no JSON or carries no usable push
    time (a 404 for the tag is "no push date", `unresolved`), while an answer over a bound is `unresolved` for that image only. Its own budget, 300 requests a run (`KtorDockerHub.MAX_REQUESTS`), so an
    incubating check never spends the released checks' 1,000.
  - Known limits (BACKLOG.md): the highest version of a flavour reads current even when its line is no longer rebuilt; a flavour that
    names an OS release (`-noble`) competes only with itself; a stale digest passes (the tag beside it is what is read);
    **`unpinned` counts placed references only**: an image behind an `ARG` with no default (or over 1 KiB, or empty) is `unresolved`,
    which has no bar in `deps.v2`, so such an image is neither pinned nor unpinned (whether `unresolved` gets a bar is the user's
    decision); the reader follows BuildKit for the lines, the escape directive and heredocs, but not for a `FROM` word's quotes and
    escapes (`FROM "node:24"`), a default inside a default (`${A:-${B}}`), the JSON form of `RUN` told by its closing `]` only, and the
    other parser directives (`syntax`, `check`), which are not read.
  - `compose-image-gap` (new trait `compose`: a compose file of the repo's own; `appliesTo: compose`): the `image:` of every service of
    every `compose.yaml`, `compose.yml`, `docker-compose.yaml`, `docker-compose.yml` and `compose.<x>.yaml` / `docker-compose.<x>.yml` of
    them (an SSO stack's file under `e2e`, a perf stack's under `perf`; any case; the repo's own, `OwnFiles`; at most 100 files of 64 KiB and
    20 distinct references) against Docker Hub, through the SAME `ImageRegistry` as `base-image-gap` (one client, one 300-request budget,
    one memo: an image both checks name is asked once) and the same code (`ImageDependencies`: the distinct references, the 21st refused as
    it is met, `unpinned`; `ImageReferences`, `ImageGap`, `ImageTag`), so the measurements, findings and `unresolved` are `base-image-gap`'s
    (`unpinned` counts placed references only, a digest is never resolved, only Docker Hub is asked). It is a check of its own, not part of
    `base-image-gap`, because a compose `image:` is a service and not a base (a Postgres major is a data migration): its bars are decided apart.
    `YamlGuard` reads the file's parser EVENTS first, before kaml builds a tree: one streaming pass over the events of `snakeyaml-engine-kmp`,
    the parser kaml itself reads with (a direct dependency of `core` since 2026-12-12, the version kaml resolves, bumped with it), so it counts
    exactly what kaml will build (the security audit: a 512 KiB file took minutes or more than the runner's 512 MB through `%TAG` prefixes,
    aliases of a wide node, `<<` merges, or 700 levels of nesting, and `OutOfMemoryError` cannot be caught safely; the first guard scanned
    the TEXT, and a `#` glued to a flow token hid anchors, aliases, merge keys and closing brackets from it while kaml read them). It
    refuses a text over 3 Mi code points (the engine's own limit for a document, kaml's default) or with a line over 64 KiB (the engine's
    reader copies its window at every far peek, so a token of megabytes costs seconds; one linear scan, before the engine reads; the longest
    line of the family's 397 compose files and workflows is 406), a `%` directive, an explicit tag but compose's `!reset` and `!override`,
    more than 20 anchors and aliases together, more than 32 levels of nesting (block and flow together), a tree that kaml would build to
    over 64 MiB (estimated: 200 bytes a node and 8 a level of its path, every anchor counted as a copy kaml may not even make, so the
    charge is conservative, every alias as the whole node it copies, anchors in anchors expanded, every merged map copied once more), a
    map of over 1,000 entries (a merge key's counted; the largest of the family's has 36), and maps that cost over 100,000,000 units to
    build: the square of the entries of each map, paid again by every alias or merge that copies it. That last is kaml's hash map: its
    keys' hash code is `62 * content.hashCode() + 31 * line + column + …`, so a text can make every key of a map collide, and a bin of
    colliding keys costs the square of its entries (30,000 keys: 14 s; 150,000: over 400 s; each copy again). Measured under
    `-Xmx512m -XX:+UseSerialGC`, the most such a file may cost is about 5 to 8 ns a unit at 1,000 entries, so the worst files it allows (a map of
    998 colliding keys aliased 99 times, or 5 such maps aliased 19 times each) are read in 0.7 to 0.9 s by kaml (the guard's own pass adds about 0.15 s,
    mostly the JVM warming up), holding at most about 45 MB of tree (eight at once fit); a real workflow or compose file has a largest map
    of 36 entries, 1,825 units of map work and an estimate of at most 0.2 MB (swept by hand over the family's 397 compose files and
    workflows: none refused). Only the first document is read (kaml reads exactly one). The tests assert on what the guard
    counts and what a read allocates; wall-clock bounds are 20 s backstops only.
    A refused file, a text that is not YAML (NUL, BEL, ESC, DEL, UTF-16, `%YAML 2.0`: every exception of the engine, and the stack
    overflow) and a text of several documents is an `ERROR` that names the file with a constant reason, never its text: a skipped file is a
    measurement that holds only what its author left in it. The same guard reads the workflows of `actions-update-gap` (512 KiB, 20 anchors
    and aliases), and those of `ci-job-times` (4 MiB, which the 3 Mi code points make about 3 MiB; kaml's own 100 aliases, counted weighted, so up to
    200 anchors and aliases together, and a file of over 200 anchors and few aliases is refused now, which kaml would read; the directive,
    tag, depth, size, map and line refusals as above; its goldens and verdicts are unchanged). A reusable workflow is read once in a run
    of that check, whoever calls it (`WorkflowJobs.Reader`), and the jobs built in a run are capped at 2,000 (the family's workflows have 9
    jobs at most and 41 jobs that call another workflow): a workflow of thousands of jobs that each call one of thousands built millions
    of them and an `OutOfMemoryError`; over the cap the check is an `ERROR`. `ComposeFiles` reads the file as YAML
    with kaml, never run: `services.<name>.image`, at the `image:` line (an alias gives the line of its
    anchor; a merge key `<<` is followed; a service or an `image:` under `!reset` or `!override` is read as compose does). A service with
    a `build:` names the image it BUILDS (a tag of its own), so it is not measured, with an `image:` or not (`build: !reset null` is no
    build); a service that `extends:` another is skipped, and so is a service with an `image:` only whose name has a `build:` in another
    compose file of the same directory (an override file); a service with no `image:` is skipped. A null `image:` and an empty one are
    two unresolved references of their own. The value is substituted as compose does, over `BuildArgs` with its
    compose dialect: `$VAR`, `${VAR}`, `${VAR:-d}`, `${VAR-d}`, `${VAR:?e}` and `${VAR?e}` (no default), and `$$` is a literal `$`; every
    variable is unset here (no `.env`, no environment), so one with a default takes it and one without is `unresolved` ("the variable X has
    no default here"). The result then goes through `ImageReferences` as a `FROM` does. An `image:` that is no text, is empty, holds white
    space after the substitution or is over 1 KiB is `unresolved`, unread; an empty default (`${REGISTRY:-}postgres:16`) is not a partly empty
    reference here, as it is in a Dockerfile. A compose file with a top level that is not a mapping or whose `services` is not one is one
    skipped file (one `unresolved`, a finding). A file with no `services` (only `include`, only volumes)
    names no image and is no problem. A repo with no compose file is `NOT_APPLICABLE` in the pack and an `ERROR` when the check is run
    directly; one whose images none can be placed is an `ERROR`; one whose services all build their own measures zeros.
    Known limits (BACKLOG.md): `extends`, `include` and `profiles` are not followed (an included file is read only when it is itself a compose
    file by name), no `.env` or environment is read, so a variable with a default is measured at its default; 20 aliases is a small number for a
    file that shares a block among many services; `extends` and an override file's own `build:` are only partly followed (above); a file of
    several documents is refused whole; a service of the same name that `build:`s in an unrelated compose file of the same directory (not an
    override of this one) hides this file's `image:`; `${VAR:+x}` is an expression, `unresolved`. Errors and findings carry paths and reasons as plain
    text: control characters and format characters (bidi controls, zero-width: Unicode `Cf`) are a space (`plainText`: `Finding`,
    `ToadieReport`, `CheckOutcome.failed`, `FactsReport`).
  - Both GitHub checks read `api.github.com` only (no new host): `/repos/{owner}/{repo}/releases?per_page=100` (130 to 460 KB, under the 16 MiB
    bound), memoised per run, and `/releases/tags/{tag}` for an exact release outside the newest hundred, the tag rebuilt from the
    parsed numbers, never from the repo's text. **The newest release is the highest version among the non-prerelease ones, never
    the latest date** (`actions/checkout` v7.0.1 and a v2.8.0 backport were published on one day); a same-day backport adds no
    libyears, which `majors_behind` catches. A repo name is built through `GitHubRepo.of` only, which refuses `.` and `..` and anything
    but letters, digits, `.`, `_` and `-` (it enters an API path that carries the token); `Actions/Checkout` and `actions/checkout`
    are one repository (the memo and the cap). A repo with over 100 workflow files or actions of over 50 repositories, a workflow
    file over 512 KiB (`ManifestFiles.MAX_WORKFLOW_BYTES`), with over 20 YAML aliases or that `YamlGuard` refuses is an `ERROR` (`ci-job-times`, a released check, keeps kaml's 100 aliases and its 3 Mi code points, and adds the guard's other refusals: a directive, a tag, over 32 levels, a tree over 64 MiB estimated, a map of over 1,000 entries, map work over 100,000,000, a line over 64 KiB).
    The GitHub client sends at most 3,000 requests in a run (`MAX_REQUESTS`; a normal eight-repo run sends about 650: per repo the
    build-time checks' default branch, budgets file, runs of up to three workflows and the jobs of each newest 20, and the
    Dependabot list, about 75; `deps.v2` adds the Gradle releases once and one list per distinct action repository, about 15 for
    the family, shared through the run's memo; `coverage` adds at most 17 a repo and `flake-rate` at most 43, so eight repos stay under about 1,134, M2-5; `flake-rate-v2` (`tests.v2`) adds at most 40 looks and 60 workflow-file reads a repo to those, so about 1,934, M2-5b): the next request is an error, so a check ends as an `ERROR`, never a hang.
    **The repo's text chooses which repository the token reads** (an action's `owner/name` is a request to that repository), which
    is safe only while the token is public-only, the documented requirement: a wider one (BACKLOG.md's `Actions: read`) would need
    its answers for private repositories dropped first. A finding's text is made plain when it is built (control characters become
    spaces, a message is cut at 500 characters), since it carries text a repo holds.
  - `npm-lock-sync` (`appliesTo: npm`): the text of every range in `dependencies`, `devDependencies`, `optionalDependencies` and
    `peerDependencies` of each `package.json` against the root entry of the `package-lock.json` beside it, both ways; no network.
    Stricter than `npm ci`, which accepts a range its lockfile's version still satisfies. Measures `out_of_sync`, `dependencies`,
    `unlocked` (the dependencies of a `package.json` with another tool's lockfile or none, which is not compared). No lockfile
    at all is an `ERROR`.
  - Provisional bars, set where the family is: `gradle-wrapper-gap.libyears <= 1`, `actions-update-gap.libyears <= 1` and
    `majors_behind <= 1`, `npm-lock-sync.out_of_sync <= 0`. Measured 2026-12-09 on the eight siblings (wrapper libyears;
    actions libyears over the actions used; ranges compared, all in sync): Lettuce 0.27, 0.32 over 5, 58; Toadie 0, 0 over 4, 62;
    Covenant 0.11, 0.23 over 5, 85; Flow 0.11, 0.18 over 5, 58; Astrolabe 0, 0 over 7, 62; Astrid 0.11, 0.18 over 4, 48; Adder
    0.05, 0.15 over 5, 58; Hammurabi 0.11, 0.18 over 5, 57; no majors behind and nothing unresolved anywhere, so all eight pass.
    The user confirms the bars before the pack is `available`. `base-image-gap` adds `libyears <= 1` and `unpinned <= 0` (no bar on
    `majors_behind`; provisional, for the user to confirm; no bar on `unresolved` while the pack incubates, the user's call of 2026-12-11). Measured 2026-12-11 on the live hosts, with this check
    (libyears over the distinct base images, unresolved, unpinned): Anubis 0.01, 0, 0; Toadie 0, 0, 0; Hammurabi 0.21, 0, 0; Covenant
    0.64, 0, 0; Flow 0.08, 0, 0; Astrolabe 0.08, 0, 0; Astrid 0.21, 0, 0; Adder 0.15, 0, 0; Lettuce 0, 1, 0 (its `e2e/visual/Dockerfile`
    takes its image from a build argument with no default); all nine pass. Lettuce's `node:24-alpine` and Temurin `21-jdk`/`21-jre`
    are floating tags, read as of today's pushes.
    `compose-image-gap` adds the same two, `libyears <= 1` and `unpinned <= 0` (no bar on `majors_behind` or `unresolved`; provisional, for the user
    to confirm). Measured 2026-12-12 on the live hosts, with this check (libyears over the distinct compose images, majors behind, unresolved, unpinned,
    distinct images): Toadie 0.03, 1, 0, 0 over 3; Hammurabi 0.03, 2, 0, 0 over 3; Covenant 0.03, 1, 0, 0 over 3; Flow 0.03, 0, 0, 0 over 4;
    Astrolabe 0.11, 2, 0, 0 over 3; Astrid 0, 1, 0, 0 over 1; Adder 0.03, 2, 0, 0 over 3; Lettuce 0.79, 2, 0, 0 over 5; Anubis 0, 0, 0, 0 over 1; all nine
    pass, Lettuce nearest to the bar (a Postgres tag 155 days behind its line, Mailpit 82). The majors behind are Postgres 19 and Node 26 against
    Postgres 18 and Node 24 images.
  - Left out, on purpose: build-script constraints (a floor sits below the newest on purpose), yarn, pnpm and bun (a new check id, `node-update-gap`: `npm-update-gap` is `deps.v1`'s), whether a lockfile's
    version satisfies the range, the SHA against its comment, composite and tag-only actions (BACKLOG.md).
  - Fixtures: no new repo. `kotlin-service` gains a wrapper at 9.9.3 and a SHA-pinned `setup-java`; `neglected` a wrapper at 7.6, an
    old SHA-pinned `setup-java`, a floating `actions/cache@v3`, a SHA with no comment, and a `typescript` range its lockfile does
    not record; the canned releases (with a later-dated backport and a release candidate) are `GoldenAnswers`'. For `base-image-gap`,
    `kotlin-service` gains a `Dockerfile` that keeps the bars (all digest-pinned: an `ARG` with a default, `--platform`, a stage
    reference, one tag 90 days behind its line, one newest of its line under a higher line with an older push) and `neglected` one
    that breaks both (an old exact tag and a floating tag with no digest, `latest`, a `ghcr.io` reference, an `ARG` with no
    default); Docker Hub's canned answers are `GoldenAnswers.images()`. For `compose-image-gap`, `kotlin-service` gains a `compose.yaml` that
    keeps the bars (two images pinned by a digest and a little behind, one tag from a `${VAR:-default}`, a `v`-prefixed tag, a service that
    builds its own) and `neglected` a `docker-compose.yml` that breaks both (an old tag with no digest, `latest`, a `ghcr.io` image, a
    `${VAR}` with no default, a service that builds its own); their canned tags are Postgres and Mailpit's.
- **M2-4** `buildtime.v1` (GitHub API durations; tests near their time-out). **M2-4a built (0.10.0)**, `incubating`; **`available` since 0.21.0** (the user's bars, 2026-12-08):
  - `ci-job-times`: per job of `ci.yml`, `e2e.yml`, `quality.yml` (as v0), the median and the nearest-rank p90 of the newest 20
    successful default-branch runs (latest attempt, queue time excluded); the p90 against the repo's own `alarm` and against
    the job's `timeout-minutes`, read from the workflow at the snapshot's sha (a local reusable workflow one level deep as
    `caller / callee`, matrix legs share their job's time-out, a job without one counts GitHub's 360 minutes). A check that
    reads the repo opens the workspace even without `appliesTo`; a `buildtime.v0`-only run still never does.
  - Provisional thresholds: a budgets file, no job's p90 over its alarm, p90 ≤ 50% of the time-out, and no declared job whose
    `timeout-minutes` cannot be read (an expression, a non-number, set only through a `<<:` merge), so an unreadable time-out
    never passes by omission. YAML anchors are accepted, as GitHub accepts them. Measured 2026-12-07
    (budget, jobs over alarm, % of time-out): Hammurabi 1, 0, 32 (PASS); Covenant 0, 0, 35; Toadie 0, 0, 77; Lettuce 0, 0, 54;
    Astrid 0, 0, 94; Astrolabe 1, 1, 60; Adder 1, 1, 52; Flow 1, 4, 83 (FAIL). A GitHub 5xx is an `ERROR` for that run.
  - **M2-4b built (0.39.0)**, as the check `test-times` in **`buildtime.v2`** (incubating; `buildtime.v1` is untouched, §5.3): how long a
    repo's tests take, read from the JUnit XML (`TEST-*.xml`) of the artifact `anubis-reports` (Q11, M2-5a). Running the suites on a
    builder of Anubis's would time the wrong machine, so it never did.
    - **Not "near their time-out"**: JUnit XML records no time-out and neither pilot sets one per test, so that cannot be measured. A
      test's own time is held to a fixed ceiling instead (10 s, the check's constant, in the measurement's name), and a job's time-out
      stays `ci-job-times`'. **JVM only for now**: Gradle writes the XML, the web suites write none.
    - **Measurements**: `slowest_test_s`, `tests_over_10s` (strictly over: a test of 10.000 s is not), `slowest_class_s`, `test_count`,
      `classes_total_s` (the sum of the classes' times, not wall-clock: forks run side by side), `jvm_first_test_s` (no bar) and
      `artifact_age_days`, summed over every `TEST-*.xml` of an artifact, whatever its directory (Toadie has two test tasks).
      **The median** (2026-12-13, after Toadie's session: one commit varies a lot between runners, four master runs gave 12 to 18 tests
      over 10 s): every one of the newest three artifacts is read (each is downloaded once for both checks by `CiReports`, and a repo's 17
      requests at most stand), and each number is the median over the runs that hold a `TEST-*.xml` with at least one test; with
      two runs, the strict side of the two middle values by the number's direction (the higher, for everything but `test_count`,
      whose better direction is higher: the lower); `artifact_age_days` is the newest of those runs'.
      A docs-only run uploads none and is passed over. When no run holds times, or the files hold no test, the times are left out
      with a finding, never 0, and the pack is an `ERROR` (nothing measured is never a pass). A later artifact that fails ends the
      look there, what was read is used and a finding says why. **A JVM's first test** carries the JVM's cold start (a database
      container, migrations, the app's boot: 12 to 20 s on a CI runner) and so says nothing of the test: it is counted in
      `test_count` but left out of `slowest_test_s` and `tests_over_10s`, and the slowest of them is `jvm_first_test_s` (left out
      when a run has none; the median is over the runs that have one). Gradle names no fork in `TEST-*.xml`, so `JvmStarts` tells
      from each class's `timestamp` (the start, UTC, with a fraction of a second) and `time`, within ONE test task's directory: sort the classes by start, keep
      each fork's end; a class that starts before every fork so far has ended found none free and opened a JVM (a class that starts
      exactly at a fork's end reuses it); its first `<testcase>` in file order is the JVM's first test. The rule errs towards
      strictness only: a fork it misses stays under the bars, and a directory where a class has no start with a fraction of a
      second (a `timestamp` to the second only, as older Gradle writes it, cannot tell classes apart; or none at all) is not judged at all. A class with no test holds its fork too. Held aside until every
      file has been seen, the classes' first tests are bounded (at most 5,000 classes; past that nothing is taken out). Toadie's own
      artifact (run 49156187710): the rule finds two forks in its main test task, as the second class starts 15 ms after the first has
      ended, so a cold start charged to a JVM's second class stays under the bars (AnnotationKeyTest: the class took 24.5 s, its first
      test 19.6 s). Findings: a
      "measured from" line for each run measured, a `LOW` one that the times are the median of N run(s) (naming them), then the newest
      run's own: the ten slowest tests (`MEDIUM` when over the ceiling, and how many more are over it), a `LOW` one for each of its
      JVM-first tests and the five slowest classes.
    - **The reader** (`JUnitReport`; StAX through `UntrustedXml`, the one hardened factory `KoverReport` uses too; hardened further
      after the security audit of 0.39.0: the bytes are decoded as strict UTF-8 first, with a BOM allowed, and a declaration must say XML 1.0 and UTF-8,
      and before the parser sees a character the text holds at most one declaration, at its start and with `version="1.0"` first, and no DOCTYPE
      with an internal subset (a second declaration would select the JDK's XML 1.1 scanner, quadratic on line ends in an attribute: 7 s a 4 MiB file),
      so no control character of XML 1.1 and no other charset gets in and the JDK's `[Fatal Error]` line never reaches the runner's log; only elements and
      attributes in no namespace are read, so `a:time` is no `time` and `<x:testsuite>` is an unknown element; every exception the parser throws, a
      `MissingResourceException` included, is the reader's constant `ERROR` with NO cause, since a parser's exception pins the parser, its tables and
      the input for as long as the run keeps it): a file is at most
      4 MiB (the pilots' largest is 0.64 MB; a larger one is an `ERROR` that says so) and 64 levels deep; its root is a `<testsuite>`
      (a class) or a `<testsuites>` of them. A suite anywhere else, a `<testcase>` that is not a suite's child, a suite or a test with
      no `name` or no `time`, and a time that is not plain decimal seconds (at most 7 digits, then a dot and at most 9 more: no
      sign, exponent, separator, `NaN` or `Infinity`) are one constant `ERROR`, never a guess. Times are kept in whole milliseconds
      (half up). At most 200,000 tests an artifact; a name is cut at 160 characters and made plain (`plainText`) where it is cut. `ArtifactZip` hands
      each `TEST-*.xml` to the reader as it inflates it and keeps none, so memory holds one file at a time.
    - **One download for both checks**: `CiReports` (area `ci/`), one per catalogue and so one per run, reads each artifact once for
      `coverage` and `test-times`. Per repo it keeps what each artifact read so far gave (`ArtifactReports`: the run and the three
      parts, a few numbers, never the bytes) and its place in the look, so the second check waits for the first one's download and
      gets its result, and a check that needs an older artifact goes on from there: three artifacts a repo at most, 17 requests,
      shared. A part that is not valid fails only the check that asks for it (a bad JUnit file never costs the coverage); a zip over
      a bound, or with a second report, fails the artifact for both; what is kept of a refused part is a fresh exception of the same message, never one with a cause.
      **Which failure is whose**: a `CiArtifactsException` at a position (the CI refused, a time-out or a refusal of the storage that
      `ArtifactStorage` makes a `GitHubException`, an unreadable zip, a digest that differs) ends the look there and is thrown, the same
      exception, to every reader that gets there. Anything else that leaves a step is not the CI's answer and is not kept as one: a check that timed
      out inside a download (its thread is interrupted; `ArtifactStorage` rethrows an `InterruptedException`, an `InterruptedIOException` and a
      cancellation as what they are, the flag restored), an `Error`, and a failure of the API's request that is no `GitHubException` (a
      time-out, `HttpRequestTimeoutException`, is one: stated, not mapped, since nothing is retried). The downloading check's `ERROR` names
      the exception itself, and the next reader that needs that position gets a constant `ERROR` ("an earlier read ... was cut short") and no
      second download. A reader waits for the lock of a repo's look interruptibly: an abandoned check (timed out, its thread interrupted)
      leaves with an `InterruptedException` and touches nothing, so it can never cut short the step of the check that is still in time. The
      wait of a reader that is not interrupted is the other's whole step: the HTTP time-outs (30 s the API's, 120 s the storage's) and
      the read of the artifact inside the lock (the zip and every report, about 5 s at most, measured in the review), not the HTTP time alone.
    - **`buildtime.v2`**: `ci-job-times` with `buildtime.v1`'s four bars, and `test-times`, `appliesTo: [ci-reports]`, with the user's
      provisional bars (2026-12-12): `slowest_test_s <= 10`, `tests_over_10s <= 0`, `artifact_age_days <= 14`. Measured 2026-12-12:
      Hammurabi 1,615 tests in 209 files, the slowest test 4.5 s and class 14.3 s, none over 10 s (keeps them); Toadie 2,785 tests in
      265 files, the slowest test 23.6 s and class 28.5 s, 12 over 10 s (breaks them). Fixtures: `kotlin-service` keeps the bars (two
      test tasks, every test fast; three artifacts, `fixtures/artifacts/kotlin-service.older-1` and `.older-2` the older runs 4241
      and 4240, so the median is exercised), `slow-ci` breaks them (three tests over 10 s, one at exactly 10 s that is not over; its
      first test, a fast one, is the JVM's), `neglected` has no artifact. Pinned by `BuildTimeV2PackTest`, `CiTestTimesTest`,
      `CiReportsTest`, `TestTimesTallyTest`, `JUnitReportTest` and the goldens.
- **M2-5** `tests.v1` (coverage, pyramid shape, flake rate). **M2-5a built (0.38.0)**: the reader of a repo's CI artifact, the
  check `coverage` and the pack `tests.v1` (incubating, the user's bars, below; `available` from 0.42.0, when the user confirmed the flake bar and no bar on the pyramid). **M2-5b built (0.40.0)**: the check `flake-rate` in the same pack (below). **M2-5c built (0.41.0)**: the check `pyramid-shape` in the same pack, measured without a bar (below).
  - **The seam** (the user, 2026-12-12: a self-hosted GitLab may replace GitHub one day): `CiArtifacts` (area `ci/`) finds and downloads a repo's
    artifact by name (`serves(address)`, `recent(address, name)`); its only implementation is `GitHubArtifacts`, in `github/`, over the
    `GitHub` client (the default branch) and `GitHubActionsArtifacts` (`pushRuns`, `runArtifacts`, `isOnBranch`, `downloadArtifact`: `KtorGitHubArtifacts`,
    which shares `KtorGitHub`'s connection, `GitHubApi`, so one request budget; `MemoGitHubArtifacts` is its memo). Everything
    that reads the zip (`ArtifactZip`, `KoverReport`, `CoverageSummary`, `JUnitReport`, `CiReports` and the two checks) sees bytes and a run, and knows nothing of GitHub. A
    GitLab port is one class (`GET /projects/:id/jobs/artifacts/:ref/download?job=…` on the instance) and one host setting the user
    approves; `ci-job-times`, `actions-update-gap` and `dependabot-bumps` are GitHub's own and a separate port.
  - **`GitHubArtifacts`** looks from the default branch, not from the artifacts (fixed 2026-12-12 after a review and a security audit: a
    listing of artifacts is crowded out by the pull requests', forks' and tags' that are newer): (1) `GET /repos/{o}/{r}/actions/runs?branch=<default>&event=push&status=success&per_page=20`
    (one request), keeping only runs whose `head_branch` is the default branch, `event` `push`, `conclusion` `success` and `head_repository` the
    repo itself (a fork's branch of the same name never counts), newest first; (2) for each of the first five of them, lazily, as the
    sequence is read, `GET .../actions/runs/{id}/artifacts?name=anubis-reports` (expired ones skipped); (3) before an artifact is
    downloaded, `GET .../compare/<default>...<head_sha>` must say `behind` or `identical` (the commit is on the branch: a tag can be named
    like the branch and its run says `push` and the branch's name too), else the run is skipped. The first that passes is downloaded.
    Its listed size must be at most 32 MiB before any byte is fetched (the largest seen is 1.44 MB), the bytes are read within that
    bound, and the `sha256:` digest GitHub lists, when there is one, must match. When the runs have artifacts but every one has expired, the
    `ERROR` says "the newest default-branch anubis-reports artifact expired on <date>", not that there is none. An answer that is no valid
    JSON or time is one constant `ERROR`. The run's page is built by Anubis (`https://github.com/<repo>/actions/runs/<id>`), never taken
    from an answer. **Requests a repo spends at most**: 1 (runs) + 5 (a run's artifacts) + 5 (comparisons) + 2 per download (3 at most) =
    17, and the default branch (1, the memo's, shared with the build-time checks); the 3,000 budget (`MAX_REQUESTS`) stands: eight repos are
    about 650 requests without `coverage` and about 790 with it (`test-times` reads all three artifacts for its median where `coverage` stops at the first that holds both halves, so beside `coverage` it can add up to two downloads, within the same 17 a repo at most, and spends the same 17 when it runs alone). `flake-rate` (M2-5b) adds at most 43 a repo: at most about 1,134 for eight; `flake-rate-v2` shares those requests through the run's memo and adds at most 40 looks and 60 reads of workflow files a repo (about 1,934 for eight). `pyramid-shape` (M2-5c) asks nothing: it reads the snapshot.
  - **The one new outbound host** (the user's OK, 2026-12-12): the download endpoint (`GET .../actions/artifacts/{id}/zip`, with the existing
    read token, verified to work on the public repos) answers 302 to a read-only, single-blob signed address of GitHub's own storage that
    lives about ten minutes. Anubis follows THAT redirect only, and only when the whole text of the address is `https://productionresultssa`
    + 1 to 4 digits + `.blob.core.windows.net/` + printable ASCII (the host in any case; no user, no port; a `%` only before two hexadecimal
    digits; at most 8 KiB), matched as text, never parsed for its host. It is fetched by a second HTTP client that is never given the
    token, follows no redirect (a second redirect is a refusal), asks for no content encoding (`Accept-Encoding: identity`) and has a request
    time-out of its own (120 s; the API's is 30 s). The signed address is a secret for its minutes: it is in no message, finding or log (the
    host is named), and a failure of that request, of whatever class, is reported by its class name alone, without its message or cause,
    because a library's own message carries the address. Both requests spend the
    GitHub budget. Any other host is refused without a request.
  - **`ArtifactZip`** (`java.util.zip`, no dependency, in memory, never on disk): at most 5,000 entries, 16 MiB inflated in any one, 128 MiB
    inflated in all (the entries it skips, and a directory entry that carries data, are inflated and counted too: a bomb hides there); an
    entry's name is only compared (`\` read as `/`), never a path; a zip over a bound or not a zip is the check's `ERROR`, in constant text.
    It keeps `kover/report.xml` (or `*/kover/report.xml`) and `coverage-summary.json`, and hands each `TEST-*.xml` to the JUnit reader as it inflates it, keeping none (M2-4b). A second report or a second
    summary is refused AT its entry, before it is inflated, so at most one of each is ever held (memory: the zip, up to 32 MiB, the one report
    and the one summary, up to 16 MiB each and a few times that while they are copied out, one `TEST-*.xml` of up to 16 MiB while it is
    inflated and read, and an 8 KiB buffer). Once the times have failed (a file the JUnit reader refused, or the test bound), the later `TEST-*.xml` are
    still inflated and counted against the bounds, but not kept: the reader does not want them. Whatever its callback throws that is not a
    `CiArtifactsException` is one constant `ERROR`, never "not a readable zip".
  - **The readers**: `KoverReport` reads the report-level `<counter type="LINE|BRANCH">` (direct children of `<report>`) with StAX: the
    DOCTYPE JaCoCo writes is skipped and never fetched (DTDs and external access off), a reference to any entity but the five predefined ones
    is a parse error (so a billion-laughs document is refused at once), depth 64 at most, and the report at most 4 MiB (so about a million elements at most)
    (the largest of the family's is 2.6 MiB; the JDK's parser holds an element's namespace declarations whole, and measured, 4 MiB of them
    in one element take about 135 MiB of heap and 16 MiB over 300 MiB, so the size is the bound that comes early enough; the parser is
    `XMLInputFactory.newDefaultFactory()`, the JDK's own, whatever else is on the class path); anything else wrong is one constant `ERROR`. `CoverageSummary` reads `total.lines` and `total.branches` of vitest's summary with kotlinx.serialization and computes
    the share from `covered` and `total` (`pct` is "Unknown" when there is nothing to count and is never read). Nothing to count (0 of 0) is
    "not measured", not 100%.
  - **`coverage`** measures `jvm_line_pct`, `jvm_branch_pct`, `web_line_pct`, `web_branch_pct` (each left out when its file or its count is
    missing, with a finding that says which) and `artifact_age_days`. **Each half comes from the newest artifact that holds its file** (the
    look-back, 2026-12-12: a docs-only run uploads the web half alone, a failed server build no Kover XML, and a newest-run-only reader would
    call that a missing half): `CiArtifacts.recent` is a lazy newest-first sequence over the run look-ups the seam already bounds (the 20
    runs listed, five run look-ups), and at most three artifacts a repo are downloaded, each once for `coverage` and `test-times` together (`CiReports`, M2-4b);
    `coverage` stops at the first that completes both halves (each still within 32 MiB; a download serves both halves when it holds both). An artifact is read whole or not at all: when an older
    one (not the first) fails after something was read, what was read stays, the other half is not measured, and a finding says the look
    stopped and why (the first artifact failing is the `ERROR`). `artifact_age_days` is the OLDER artifact's of those
    used; a finding names the run of each half (id, commit, upload time, page). A half no look finds stays absent. A repo with no artifact
    in a successful push run is an `ERROR` ("no successful default-branch run has an anubis-reports artifact"), never a silent pass. A new trait `ci-reports` (a workflow file that names the artifact, a step or `with` key `name: anubis-reports`, quoted or not, or the same in
    a flow mapping, AND has a step `uses: actions/upload-artifact` (or `.../merge`, at any ref): a name in a comment, an `echo` or a download
    is no agreement) says which repos agreed to it; it is the one trait about CI, the way a Dockerfile makes a repo `docker`.
  - **Fixtures and goldens**: `kotlin-service` and `slow-ci` gain a workflow that uploads the artifact (a real shape: `actions/upload-artifact@v7` with `name: anubis-reports`; it adds a
    third action to `actions-update-gap` (incubating `deps.v2`, canned releases in `GoldenAnswers`), whose two goldens were regenerated; `ci-job-times`
    reads them as before, and no released verdict moved), and `fixtures/artifacts/<repo>/` holds the files the canned CI zips into the run's artifact
    (`GoldenAnswers.artifacts`): `kotlin-service` both halves, above the bars (a Kover report with JaCoCo's DOCTYPE and counters at the package
    level that must not count, lines 94 and branches 80; the JUnit files of two test tasks (the second from 0.39.0); a summary, web 92 and 80), `slow-ci` the web coverage and, from 0.39.0, the JUnit XML of a slow suite, never a Kover report, `neglected` none (the `ERROR`). Three new
    goldens; the two `actions-update-gap` goldens of `kotlin-service` and `slow-ci` count one more dependency (the action is up to date); no released verdict moved.
  - **`tests.v1`** (`available` from 0.42.0, incubating before; `packs/tests/v1/pack.yaml`): the check `coverage`, `appliesTo: [ci-reports]`, the user's provisional bars
    (2026-12-12): `jvm_line_pct >= 90`, `jvm_branch_pct >= 75`, `web_line_pct >= 90`, `web_branch_pct >= 75`, `artifact_age_days <= 14`.
    They sit under what the two pilots measure live (Toadie jvm 98.1 lines and 80.71 branches, web 98.16 and 92.71; Hammurabi jvm 99 and
    89.27, web 99.42 and 96.78) and are revisited when the other six repos publish. The model's rule is kept: **nothing measured is never a
    pass**, so a repo that publishes one half only (or a half with nothing to count) is an `ERROR` until it publishes both, and a broken bar
    outranks an unmeasured one (a web-only repo whose web lines are 25% is a `FAIL`). Pinned by `TestsV1PackTest` (the fixtures' verdicts,
    the one-half `ERROR`s, a repo without reports judged on its flake rate alone) and the look-back by `CiCoverageTest`. The goldens that hold the bars are
    `kotlin-service` (keeps them all) and `slow-ci` (web lines 25). From 0.40.0 the pack also holds `flake-rate` with one bar, `flake_pct <= 5` (M2-5b, below); that check has no `appliesTo`, so a repo that publishes no reports is no longer `NOT_APPLICABLE`: its five coverage bars are, and the flake bar decides.
  - **M2-5b built (0.40.0)**: the check `flake-rate` (`CiFlakeRate`) in `tests.v1`, added in place (the pack is incubating, §5.3): how
    often the default branch's CI fails for a commit it also passes.
    - **What is read**: for each of `ci.yml`, `e2e.yml` and `quality.yml` (names in the code), `GET /repos/{o}/{r}/actions/workflows/{file}/runs?branch=<default>&status=completed&per_page=100`
      (`GitHub.completedRuns`; a 404 is "no such workflow"), and for each run that ended in `success` on attempt 2 or later,
      `GET .../actions/runs/{id}/jobs?filter=all&per_page=100` (`GitHub.attemptJobs`: the jobs of every attempt, each with its first
      failed step). Nothing of the snapshot is read, no artifact, no log.
    - **The window**: the runs whose `head_branch` is the default branch, whose `event` is `push`, `schedule` or `workflow_dispatch`
      (never a pull request's: its plain failures are the code's, and every fork's run is one), created in the last 30 days, at most
      the newest 100 a workflow (a busier one says so in a finding). `success`, `failure` and `timed_out` are counted; `cancelled`,
      `skipped` and the rest are left out. Fewer than 20 counted runs: `flake_pct` is left out with a finding, never 0 (the pack is
      then an `ERROR`); 20, because one flake in twenty is 5%.
    - **A run is flaky** when it **passed on a re-run** (a job of an earlier attempt ended in `failure` or `timed_out`; a re-run of
      a cancelled attempt is not one: Flow's 16 re-runs of October were of runs a newer push cancelled) or **passed on a later run**
      (it failed, and a later run of the same workflow passed on the same `head_sha`: a nightly is never re-run, it goes green the
      next night untouched; Astrid, 3 of 29 nights). A pass followed by a failure on one commit is not counted (the world changed:
      a new CVE in the scan), nor is a pass of another workflow.
    - **Infrastructure counts.** GitHub does not say why a job failed. Of the 34 jobs that failed before a re-run passed (nine
      repos, 30 days to 2026-12-13), 28 failed at an image build (14), a dependency download (6), the Gradle plugin audit (7) or an
      image scan (1), and 6 at a step that runs tests. A CI that needs a re-run costs the same whoever is at fault, so both count;
      the finding names the job and its first failed step. **Not seen**: a job cut by its own `timeout-minutes` (GitHub concludes it
      `cancelled`, like a cancelled run: Astrolabe's `images`, run 41228792457; `flake-rate-v2` reads it, below), a test that passes on a retry inside one run
      (Playwright's `retries`, `scripts/gradle-retry.sh`), and every pull request (25 of the family's 62 runs that passed on a
      re-run after a failure; 30 were on a default branch, 7 on another branch). BACKLOG holds each (the time-out is `flake-rate-v2`'s, below).
    - **Measurements**: `flake_pct` (flaky of counted runs, the one with a bar), `flaky_runs`, `passed_on_rerun`,
      `passed_on_later_run`, `failed_runs` (every counted run whose latest attempt failed) and `runs_considered`. Findings: one
      `MEDIUM` per flaky run at its workflow file, newest first (`run 123 (abc1234) passed on attempt 2; failed before: images
      (Build images)`), at most 50 and then one `and N more` line as the documentation checks do, and `LOW` notes for a rate that is not measured, a listing that does not reach back 30 days and a run whose
      jobs one page did not hold.
    - **Requests a repo spends at most**: 3 listings (a 404 counts) + 40 looks (a repo with more runs that passed on a re-run is
      an `ERROR` before any look is sent; a re-run of a run a newer push cancelled counts toward the 40 too, since only the look
      tells it apart) = 43, and the default branch (the memo's). Eight repos: 344, so a run of every pack is at
      most about 1,134 of the 3,000 (`MAX_REQUESTS`). Measured 2026-12-13: 53 for the eight (24 listings, 29 looks). None is shared
      with `ci-job-times`, which lists the successful runs, 20 a workflow.
    - **The bar** (proposed 2026-12-13 and confirmed by the user the same day: Q17): `flake_pct <= 5`. Measured that day (counted runs, flaky by
      re-run + by later run, rate): Toadie 42, 0+0, 0; Flow 34, 0+1, 2.94; Covenant 37, 1+1, 5.41; Astrolabe 131, 8+1, 6.87;
      Hammurabi 117, 8+2, 8.55; Astrid 42, 2+3, 11.90; Adder 91, 10+1, 12.09; Lettuce 11 runs, not measured; Anubis itself 59, 1+0,
      1.69. The check has no `appliesTo`: every repo is judged, and for one without `anubis-reports` the coverage bars are
      `NOT_APPLICABLE`.
    - **Fixtures and goldens**: the canned runs of `GoldenAnswers` (`kotlin-service` 40 runs, one re-run: 2.5, keeps the bar;
      `slow-ci` 25 runs, two re-runs and one later pass: 12, breaks it; `neglected` 4 runs in the window: not measured; `docs-only`
      no workflow: the `ERROR`). Four new goldens, none moved. Pinned by `CiFlakeRateTest`, `TestsV1PackTest`, `GitHubTest` and
      `MemoGitHubTest`.
  - **`tests.v2`, `flake-rate-v2` (available since 0.52.0, the user's bars of 2027-01-02; the user approved both fixes, 2026-12-14)**: `flake-rate` read as it should be, in a
    pack of its own, because `tests.v1` is `available` and about to be adopted, so nothing it bars may move (§5.3).
    - **Why a new check id, not new measurements on `flake-rate`**: a check yields one outcome per repo. Fix 1 changes which runs are
      flaky, so it changes `flake_pct`, the very measurement `tests.v1` bars; fix 2 turns an `ERROR` (over 40 re-runs) into a verdict,
      and a check cannot be an `ERROR` for one pack and a verdict for another. New v2-only measurements beside an unchanged
      `flake_pct` would leave v2 barring a second rate and still failing over 40. So `CiFlakeRate` takes its rules (`FlakeRules.V1`:
      `flake-rate`, byte for byte what it was; `V2`: `flake-rate-v2`), the catalogue has both, and `tests.v2` is `tests.v1` with
      `flake-rate-v2` in the place of `flake-rate` (same bar `flake_pct <= 5`, `coverage` and `pyramid-shape` unchanged). The two share
      their GitHub requests through the run's memo, so a run of both packs asks little more than one (from 0.51.0 the looks at failed runs are v2's own). The v1 goldens and the pinned
      verdicts of `tests.v1` did not move; `fixtures/expected/flake-rate-v2/` are new.
    - **Only failed tests count (0.51.0; the user, 2026-12-21)**: a run that failed and then passed is in `flake_pct` when a step that
      runs tests failed in it; one that broke elsewhere only is `flaky_elsewhere`, without a bar, and a `LOW` finding with its step.
      Why: of the 45 flaky runs of the sweep of 2026-12-20, at least 21 broke only at an image build, a download or a scan, and
      five of eight repos were over the bar.
      - **The rule** (`TestSteps`) reads the step's name, all the API gives without the job's log: a word of tests (`test`, `e2e`,
        `coverage`, `playwright`, `journeys`, `smoke`, `gates`, …) or a `gradlew` call with `check`, `build` or a task that ends in
        `test`; a name that starts with a verb of preparing or scanning (`Pull the test PostgreSQL image`) is not one. A job with no
        failed step named, or none listed, is not known to have failed a test. A time-out counts by the step GitHub marks `cancelled`.
      - **A failed run that passed on a later run is looked into too** (one request, as a re-run), so its step is known; the two kinds
        share the 40 looks, and what is left out is `runs_unlooked` (`reruns_unlooked` before 0.51.0).
      - **Measured 2026-12-21** (`anubis try`, as counted): Adder 4.71, Astrolabe 3.33, Hammurabi 2.92, Covenant 2.5, Astrid, Flow and
        Toadie 0; Lettuce has 8 runs. The logs of the 12 failures at test steps: 8 failed tests and 4 outages (Maven Central's 429
        three times, the Gradle plugin portal once). So the rule errs on the strict side; the way out is a download step of its own.
        No failure outside those steps was at a step that runs tests, by name.
      - **Not done**: reading the jobs' logs, which would tell an outage inside a test step (megabytes a job, another host, and a
        parser of every tool's output).
    - **A time-out is a failure**: GitHub concludes a job cut by `timeout-minutes` as `cancelled`, like a run a newer push cancelled.
      A job of an earlier attempt that is `cancelled`, ran (its `started_at` to `completed_at`, now `AttemptJob.ran`, and only when
      one of its steps started: a job queued a long time and cancelled before a runner took it never ran) and ran for at
      least its limit is a time-out (`JobTimeOuts`), a failure at the step that was running; the limit is the job's `timeout-minutes` read from the workflow file at the
      **run's commit** (`GitHub.file` at the `head_sha`, `WorkflowJobs.find` as `ci-job-times` finds a job, a matrix leg and a job of a
      reusable workflow included), and GitHub's 360 minutes when the job declares none. Astrolabe's `images` (run 41228792457): attempt
      1 ran from 18:19:03 to 18:54:03 against a limit of 30 minutes, cancelled; a newer push's cancellation stops a job earlier. A run
      that passed on a re-run after such a job is flaky (the finding says `failed before: images (Build images, timed out after 35 min)`), the same
      as after a failed job. A limit that cannot be read (no such file at the commit, not a workflow, a job the file does not declare,
      an expression or a merge key, or the reads spent) is **not guessed**: one `LOW` finding a run names each job and why, the
      measurement `timeouts_unread`, and the run is read as `flake-rate` reads it (not flaky). A job that never ran is not asked
      about, and a run with a failed test step already is flaky, so neither costs a read. **Not seen still**: a time-out of a run that
      ended `cancelled` and was never re-run (cancelled runs are left out of the count), and a later pass over a timed-out run.
    - **Over 40 re-runs is no `ERROR`**: the newest 40 runs that passed on a re-run (across the three workflows, newest first by
      creation, then id) are looked into, and the rate is read over the runs from the oldest of them on, of every workflow. Every run it
      counts has had its attempts looked at, so none is counted clean unseen; the older re-runs and the runs before them are left out
      of numerator and denominator alike. Counting them as clean would read a busy repo's rate low (a wrong `PASS`), and counting
      them as flaky would read it high; leaving the window short keeps the rate true to what was looked at, and it can never
      come to under 40 counted runs (the 40 re-runs are counted runs), so the 20 it needs are there. **A floor on the window**: a
      repo whose newest 40 re-runs are mostly of cancelled runs may reach back only a few days, and a rate over those days would
      push the older flakes out of sight (41 re-runs in 2 days put 12 real flakes of days 5 to 28 out of the window, and the pack
      passes). So when the cut leaves under 7 days, `flake_pct` is **not measured**, with a `LOW` finding that says why, and the
      pack's bar is an `ERROR`, as `flake-rate` is over 40 today. **The 7 days were confirmed by the user** with the bars
      (2027-01-02). The measurement `runs_unlooked` (runs to look into older than the newest 40), `window_days` and a `LOW` finding are reported
      either way. `window_days` is to a tenth of a day (under a day is a fraction, 0.4), 30 when nothing cut the window, and
      otherwise the shortest reach: the oldest run of the newest cut listing (a listing of 100 runs that does not reach back 30
      days), or the oldest looked re-run, whichever is more recent. The floor applies to the re-run cut only; a cut listing alone
      is measured and said in its finding, as in `flake-rate`.
    - **Why the cap stays 40**: raising it costs a request a run (the look is the only way to tell a re-run of a cancelled run from a
      retry), and the cap's whole use is to bound them; v2 no longer fails on it. Flow had 16 re-runs in October and the busiest
      repo measured 10 failing ones.
    - **Requests**: `flake-rate-v2` shares `flake-rate`'s listings and looks (3 + 40 = 43 a repo, memoised), adds at most 40 looks of its own at failed runs that
      passed later (0.51.0; it makes 40 in all, and `flake-rate` looks at re-runs only) and at most 60 reads
      of workflow files a repo (`JobTimeOuts.MAX_READS`: a commit's workflow and the reusable workflows it calls, memoised per commit,
      the reads counted: over it a limit is unread; the reads go to the newest runs first, so the oldest are the ones left unread).
      A run of both packs on eight repos: at most about 790 + 344 + 320 + 480 = 1,934 of the
      3,000 (`MAX_REQUESTS`); until 0.52.0 `--due` did not poll `tests.v2` (incubating); from then the hourly runner asks these for the due `tests.v2` pairs only.
    - **Measurements**: `flake-rate`'s six, and `passed_after_timeout` (flaky runs a time-out made so; a subset of
      `passed_on_rerun`), `timeouts_unread`, `runs_unlooked`, `window_days` and, from 0.51.0, `flaky_elsewhere`. The changelog of `packs/tests/v2/pack.yaml` marks
      each change material or not. Pinned by `CiFlakeRateV2Test`, `TestStepsTest`, `JobTimeOutsTest`, `TestsV2PackTest` and `GitHubTest`.
  - **M2-5c built (0.41.0)**: the check `pyramid-shape` (`PyramidShape`) in `tests.v1`, added in place (the pack is incubating,
    §5.3): how many tests a repo declares in each layer of the pyramid. It has no bar: it measures and decides nothing (Q18).
    - **What is read**: the test files of the snapshot and nothing else: no artifact, no request, no build. The JUnit XML of
      `anubis-reports` cannot tell a layer (every class is `*Test`, one Gradle task, no tag, in all nine repos) and holds the JVM
      tests of two repos; the files tell it for every repo. A test file is the repo's own (`OwnFiles`) and is a Kotlin file in a
      Gradle source set of tests (`MainSources.inTestSourceSet`) or a TypeScript or JavaScript file whose name has `.test.` or
      `.spec.` in it.
    - **A test** is one the code declares, run or not: a Kotlin annotation whose last name segment is `Test`,
      `ParameterizedTest`, `RepeatedTest`, `TestFactory` or `TestTemplate` (`KotlinTests`, over `KotlinLexing.code()`); a call of
      a bare `it(` or `test(`, and an `it.each` or `test.each` once (`ScriptTests`, over `ScriptCode.mask`).
    - **The layer rule** (provisional; `TestFiles`; the layer is the file's): **end-to-end** is a `.spec.` file under a directory
      that holds a Playwright or Cypress config (`RepoFacts.e2e`); **integration** is a Kotlin test file whose code names a
      harness (`KotlinTests.HARNESSES`: `io.ktor.server.testing.` and three Ktor server engines, `org.testcontainers.`,
      `java.sql.`, `javax.sql.`, `io.r2dbc.`, `org.jetbrains.exposed.`, `org.flywaydb.`, `org.postgresql.`, `com.zaxxer.hikari.`,
      WireMock, OkHttp's MockWebServer, `com.sun.net.httpserver.`, `java.net.ServerSocket`, `java.net.http.`,
      `org.apache.kafka.`); **unit** is every other test, every `.test.` script file included.
    - **Why this rule**: it is what the nine repos do (read 2026-12-13). `.spec.` appears only beside a Playwright config, and
      `e2e/scripts/*.test.mjs` are `node:test` unit tests. The JVM tests have no naming or source set for a layer, and their
      Testcontainers Postgres sits behind same-package helpers, so the file's own imports are what can be read. Tried and dropped:
      an import of `org.testcontainers` (one file in the family), an import of Playwright's test package (Anubis's specs import
      `test` from a helper), everything under the Playwright directory.
    - **Against time** (the pilots' JUnit XML of 2026-12-12, joined to the files by class name; JVM tests only): the tests the
      rule calls integration take 341.6 s of Hammurabi's 350.9 s (1,204 tests, 284 ms a test, against 411 unit tests at 23 ms) and
      781.2 s of Toadie's 815.0 s (1,573 tests at 497 ms, against 1,212 at 28 ms).
    - **Not seen, accepted**: a test that reaches a harness through a helper of another file reads as unit (Flow 146 tests,
      Astrolabe 45, Anubis 44, Adder 21, Astrid 15, Hammurabi 1); a unit test that only names a database type reads as
      integration (Toadie: about 87 of 1,573); `it.skip`, `it.only`, `it.todo`, `it.concurrent` and `test.fixme`; a test made in
      a loop; kotest; `*.cy.*`; a Playwright `testMatch` of another name (Lettuce's `e2e/perf/*.perf.ts`, seven files); a test
      file that is not the repo's own (`OwnFiles`: two `node:test` files under `sample-data` in Flow, 25 tests, and two in
      Astrolabe, 32); a script test is never an integration test; a Java test (`src/test/java`: the family writes none); a
      config's `testDir` is not read, so every `.spec.` file under a Playwright config's directory is end-to-end (a
      Playwright config in `web` beside vitest files named `.spec.` would count them too; the family names those `.test.`).
      BACKLOG holds each.
    - **Measurements**: `tests`, `unit_tests`, `integration_tests`, `e2e_tests`, `test_files`; `unit_share_pct`,
      `integration_share_pct`, `e2e_share_pct`; `inversions` (0 to 2: integration over unit, end-to-end over integration). A repo
      that declares no test has the counts at 0 and no share and no `inversions`, with a `LOW` finding: a later bar on them is
      then `UNMEASURED`, never a pass. Findings: one `MEDIUM` for each inversion, one `LOW` for each directory with an e2e config
      and no counted test under it (at most 50, then `and N more`).
    - **Bounds and cost**: no request. Only test files are read, in batches, within `ReadBounds` (20,000 files, 4 MiB a file,
      256 MiB in all; past one the check is an `ERROR`, never a partial count); the scanners are the linear ones of
      `suppressions` and `complexity.v1` plus two counters. The family's largest is Astrolabe: 940 test files, 10.2 MiB.
    - **Measured 2026-12-13** (unit / integration / e2e tests; shares): Toadie 4,061 / 1,573 / 95 (70.9 / 27.5 / 1.7); Hammurabi
      1,730 / 1,215 / 86 (57.1 / 40.1 / 2.8); Flow 3,875 / 2,002 / 99 (64.8 / 33.5 / 1.7); Astrolabe 6,171 / 1,983 / 276 (73.2 /
      23.5 / 3.3); Astrid 977 / 137 / 155 (77.0 / 10.8 / 12.2; one inversion); Adder 3,120 / 1,579 / 134 (64.6 / 32.7 / 2.8);
      Covenant 945 / 376 / 69 (68.0 / 27.1 / 5.0); Lettuce 3,080 / 1,627 / 155 (63.3 / 33.5 / 3.2); Anubis 1,760 / 243 / 30 (86.6
      / 12.0 / 1.5). Toadie's 2,785 declared JVM tests are the 2,785 of its JUnit XML.
    - **Fixtures and goldens**: `kotlin-service` gained four test files (a pyramid: 5 / 2 / 1), `neglected` two (on its head: 1 /
      3 / 0, one inversion), `suppressed` is read as it is (a test file with no test). Three new goldens, none moved. Pinned by
      `PyramidShapeTest`, `TestFilesTest`, `KotlinTestsTest`, `ScriptTestsTest`, `MainSourcesTest` and `TestsV1PackTest`.
- **M2-6** `complexity.v1`, `api.v1` (the tool parts), `docs.v1` (the script parts). **M2-6a built (0.11.0)**: `docs.v1`,
  `incubating` (**`available` since 0.21.0**, the user's bars, 2026-12-08), read from the snapshot only (no build, no network):
  - `doc-references`: in every own `.md`, relative links, path-shaped code spans rooted in the repo and `path:line` must name a
    file (and a line) of the repo; a hand-written line scanner (fenced blocks skipped, `...` stands for any segments). Anchors,
    bare file names, directories and external URLs are not counted. `broken_refs` = broken links + paths + lines.
  - `always-loaded-docs`: root `CLAUDE.md` plus its `@` imports (recursive, depth 5), in bytes; missing imports; the largest
    nested `CLAUDE.md` (measured, no bar). No `CLAUDE.md` is 0 with a finding (the pack does not mandate docs).
  - Provisional thresholds: no broken reference, at most 36,000 bytes (the four siblings that gate theirs use that number),
    no missing import. Measured 2026-12-07 (refs, broken, always-loaded bytes): Covenant 362, 0, 23,061 (PASS); Toadie 839, 1,
    52,257; Hammurabi 479, 1, 35,995; Lettuce 964, 2, 91,585; Flow 875, 2, 35,951; Astrolabe 652, 2, 35,611; Astrid 968, 3,
    58,126; Adder 445, 1, 34,594 (FAIL). Two runs on the same sha are equal.
  - Docs are untrusted input, so every scan is linear and bounded: hand-written scanners (no backtracking regex) for code
    spans, links, fences (CommonMark's rules, in list items and block quotes) and HTML comments; a line over 64 KiB is not
    scanned (a finding); a path over 64 segments or with more than 4 `...` is not a reference; 2,000 docs, 4 MiB a doc, 64 MiB
    in all. Symlinks inside the repo are followed (at most 4 hops, never out of the repo; a symlinked `CLAUDE.md` counts as its
    target); links in foreign directories (`node_modules`, `build`, …) are not read.
  - **Another repo's file** (2026-12-08): a bare path is always this repo's, so a doc names a sibling's file with its repo,
    `~/Sources/<repo>/path` (or `<repo>/path` for a file every repo has), which is not read. The six such paths in Anubis's own
    DESIGN.md were written bare and read as broken; no scanner can tell a sibling's file from a broken one when the text does not
    say. Anubis passes its own pack since 0.21.0 (with `scripts/timings/budgets.json` of its own).
  - Not yet: OpenAPI paths == routes (it reads a report the test run produces: Q11) and the LLM drift check (M4).
  - **M2-6b built (0.27.0)**: `complexity.v1`, `incubating` (an ADR may not adopt it until the user makes it `available`; it is not
    in `GoldensTest`'s released verdicts). The tool parts (detekt, sonarjs) stay with the repos' own gates; what Anubis measures is
    the size and branchiness of functions, from the snapshot only, with hand-read linear scanners shaped like `suppressions`
    (no parser; the known errors are listed in each scanner's KDoc):
    - `kotlin-functions` (applies to Kotlin) and `script-functions` (reads TypeScript and JavaScript; it applies to repos with the
      `typescript` trait, since `appliesTo` asks for ALL the traits it lists and cannot say "TypeScript or JavaScript": a repo of
      JavaScript only is `NOT_APPLICABLE`): in the main sources only (not a `test`, `testFixtures` or `*Test` source set, a
      `test`, `tests`, `__tests__` or `__mocks__` directory, `.test.`, `.spec.` or `.stories.` names, `build/`, generated or `.d.ts`
      files, build scripts), every function, method, lambda-bodied arrow and local function, with its first and last line and its decision points counted in its own body (nested functions count their own). Decisions:
      `if for while do catch`, `&&`, `||`, `?:`, the entries of a `when` but not `else` (Kotlin); `case`, `??` and the ternary `?`
      instead of `?:` and `when` (TypeScript). Measured: `functions`, `long_functions` (over 100 lines in Kotlin, over 360 in
      TypeScript, where a React component is a function), `complex_functions` (over 25 decision points, 50 in TypeScript),
      `function_lines_p90` (nearest rank), `function_lines_max`, `decision_points_max`. One finding per function over a limit, at
      `path:line` (the cap `DocFindings.CAP`, then a count). In TypeScript a function TYPE (`cb: (e: Event) => void`, an alias, an
      `as` cast, an interface member) is no function (the scanner follows where an annotation begins and ends, without parsing),
      `<…>` after a word is skipped whole when a `(` follows it or it is inside a type (a bounded look-ahead, so a `,` in
      `mapOf<String, Int>(` ends nothing), and a curried arrow `(a) => (b) => …` is one function. The reading's limits are the scanners' KDoc.
    - Thresholds (`packs/complexity/v1/pack.yaml`, provisional, chosen after measuring the eight siblings on 2026-12-08, so
      that the pack is not a surprise to most): the two counts of functions over a limit **ratchet** (a pair is never worse than
      its accepted baseline; no baseline holds), and `function_lines_p90` at most 30 lines for both languages. Measured
      (p90 Kotlin / TypeScript): Lettuce 29 / 29, Toadie 25 / 25, Covenant 29 / 27, Flow 25 / 26, Astrolabe 24 / 22, Astrid 35 / 24,
      Adder 25 / 21, Hammurabi 23 / 25 (the TypeScript p90s rose by 1 to 3 once function types stopped counting as one-line
      functions): seven PASS, Astrid FAIL on its Kotlin p90. The largest functions are route
      installers (`configureAuthRoutes` 524 lines in Lettuce), React page components and a sample-data script (684 lines).
    - Not yet: cognitive complexity, nesting depth, file size, dead code, a parser-backed count (detekt's own). Why a limit of 360
      for TypeScript: a component's body is its markup; 100 would flag every page.
  - **M2-6c built (0.33.0)**: `docs.v2`, `incubating`, **`available` since 0.35.0** (the user's bars, 2026-12-11). docs.v1 stays `available` and is no longer the
    newest version of `docs`; the report app's page of docs.v1 showed no "not the newest" notice while docs.v2 incubated (it never sends a reader to
    an incubating successor), and names docs.v2 since it is available.
    It keeps docs.v1's two checks and bars and adds two NEW checks (none is edited: a scanner that is still incubating inside
    `doc-references` could turn the available docs.v1 into an `ERROR`, and would share its cap of 50 findings), from the snapshot only:
    - `doc-targets`, over the same own `.md` documents and bounds as `doc-references`, read in batches like `suppressions`: links
      `file.md#anchor` and `#anchor` to a heading of an own Markdown document (`anchors`, `broken_anchors`; GitHub's slugs by
      github-slugger's rule, repeats `-1`, `-2`, `id=` and `name=` attributes, headings in block quotes and list items, a front
      matter skipped, a code span kept as written, a multi-line setext heading read as `foobar` and `foo-bar`,
      and a lenient match: the fragment is percent-decoded and
      lower-cased and `_` ignored; `#top`, `#L12`, links to what is not own Markdown, a missing file (`doc-references`' `broken_links`)
      and external links are not counted); bare file names in code spans (`Main.kt`, `Foo.kt:12`: one segment, not starting with a
      dot, a source extension (`SourceFiles.language`) that an own file has; `names`, and `unresolved_names` when no file or symlink
      of the tree has the name); directories (a path-shaped code span that names no file, rooted as `doc-references` roots a path;
      `dirs`, `missing_dirs`, a LOW finding, one ending in `…` not read). Names and anchors share a check because a ratchet without a
      baseline always holds, so it cannot be a check's only bar (`GoldensTest` asks for a repo that breaks one).
    - `agents-md`: the root `AGENTS.md` in bytes (a symlink is followed, as for `CLAUDE.md`) and the largest nested one. Codex does not
      expand `@path`, so `AGENTS.md` imports nothing and does not join the `CLAUDE.md` set.
    - Thresholds (confirmed by the user on 2026-12-11, as provisionally chosen): `broken_anchors <= 0`; `unresolved_names` a
      ratchet (a repo's unresolved names mix noise, a `Foo.tsx` in a testing guide, with drift, so a bar of zero would cry wolf and
      a ratchet only stops them growing); no bar on `missing_dirs` (a `web/dist` the build makes is no drift);
      `agents_md_bytes <= 32768`, Codex's default `project_doc_max_bytes` (36,000 was the other candidate); the measurement is the
      root `AGENTS.md` alone, while Codex's limit covers the combined chain (the root, the nested files down to the working
      directory and `AGENTS.override.md`), so a repo under the bar can still be cut off in a deep directory. Measured 2026-12-09 (anchors,
      broken, names, unresolved names, dirs, missing dirs; `AGENTS.md` bytes): Adder 12, 0, 421, 13, 61, 5; 2,463. Astrid 172, 4, 67, 5, 87,
      5; 1,663 (the four broken anchors are real: a heading that was renamed). Astrolabe 39, 0, 1029, 13, 82, 5; 2,488. Covenant 16, 0,
      168, 8, 55, 2; 23,838. Flow 30, 0, 700, 11, 69, 6; 2,449. Hammurabi 9, 0, 324, 15, 56, 5; 2,463. Lettuce 14, 0, 454, 7, 110, 7;
      17,143. Toadie 14, 0, 614, 11, 96, 18; 37,367 (over the bar). Anubis itself: 0 broken, 3 unresolved, `AGENTS.md` absent.
    - Not yet: the nested `AGENTS.md` as a bar. File names with other extensions and directories read against `.gitignore` came
      with M2-6d.
  - **M2-6d built (0.48.0)**: `docs.v3`, `incubating`, **`available` since 0.50.0** (the user's bars, 2026-12-21): docs.v2's bars, measured by two NEW checks in place of docs.v2's two
    scanners. As in M2-6c none is edited: the manifest has no per-pack option of a check, one list of findings cannot serve two
    rules, and more bare names would move docs.v2's ratchet on a repo that did not change. `doc-references` and `doc-targets`
    measure for docs.v1 and docs.v2 as before (their goldens and pins are untouched; the scans are shared code, and the new rules
    are an option only the new checks pass). What prompted it: 3 of the family's 14 broken references in the sweep of 2026-12-12
    were not drift (two files the build writes and git ignores, one file name that is a pattern).
    - `doc-paths` is `doc-references` with two cases in which a code span that names no file is not broken. A link is never
      excused (it is dead on GitHub whatever git ignores), a span with an elision neither.
      - **An ignored output.** The path's directories are walked from the top against the commit's own `.gitignore` files
        (`IgnoreRules`): the regular files of that name on the way, the deepest first, in each the last matching line winning, `!`
        taking a directory back, nothing below an ignored directory taken back, as git decides. When the first ignored directory
        holds nothing in the tree and its parent directory is there (a path through a directory the commit lacks, such as an old module's,
        stays broken, whatever the ignore line), the span counts as `ignored_refs` (no bar), with a LOW finding that names the
        directory and the line. It extends the rule for `node_modules`, `build` and `.gradle` to what the repo itself declares. It is decided from
        the commit alone, by Anubis's own reader: git is not asked (it would need a work tree, and reads ignore files outside the
        commit, the repo's local exclude file and a global one, which differ per machine) and no library is added. The files are
        read one at a time, as the walk needs them (a handful a run), not in a batch: reading ahead would open files git's own
        decision never opens. Only a subset of the syntax is read and everything else falls on the
        strict side: a pattern for single files, a line with a backslash, `[` or `**` inside a name, and a path with `.` or `..`
        leave the reference broken, and a `!` line that is not understood takes everything back. Held against `git check-ignore`
        on about 33,000 directories of the nine repos, and in `IgnoreRulesTest` against real git: Anubis calls no directory
        ignored that git does not.
      - **A number pattern.** A file name with the token `N` holds when a file or symlink directly in that directory has digits
        in its place; it counts as `pattern_refs` (no bar), with no finding and no line check. Verified, not skipped.
    - `doc-names` is `doc-targets` with: bare names of six more extensions (`sh`, `sql`, `json`, `yaml`, `yml`, `toml`; a closed
      list, each read only when an own file has it); the number pattern on a bare name (`pattern_names`); a directory span that
      git ignores counted as `ignored_dirs`, not `missing_dirs`, with no finding. Measured and left out: `md`, `txt` and
      `properties`, whose unresolved names are table columns, exported files and JSON paths.
    - Thresholds: docs.v2's, confirmed by the user (§12). A new version starts without a baseline, so each repo's
      first kept run sets the one for `unresolved_names`.
    - Measured 2026-12-14 on the siblings' HEADs (broken references under docs.v2 then docs.v3; unresolved names; missing
      directories): Adder 1, 1; 13, 16; 5, 0. Astrid 3, 3; 5, 10; 5, 3.
      Astrolabe 2, 1; 13, 13; 5, 0. Covenant 0, 0; 8, 9; 2, 0. Flow 2, 2; 11, 16; 6, 0. Hammurabi 2, 1; 15, 16; 5, 0. Lettuce 2, 2; 7, 11;
      7, 2. Toadie 2, 1; 11, 12; 18, 16. The 11 references still broken are real (stale lines, deleted files, another repo's file written
      bare, a path relative to a directory only the prose names). docs.v3 gives the same verdict and score as docs.v2 for all nine repos.
      Anubis itself: docs.v2 and docs.v3 PASS; 5 and 22 unresolved names.
    - Measured beside docs.v2 in the seven daily sweeps of 2026-12-14 to 2026-12-20 over the eight repos: the same verdict and score in
      all 56 pairs, no error, no count of unresolved names moved. In the last sweep the six extensions add 754 names, 20 of them
      unresolved (2.7%; the other extensions: 3,934 and 83, 2.1%). Read one by one, none of the 20 is a stale name: files a doc says are
      absent or gone, another repo's files, generated files. They stand in each repo's baseline, so only a rise breaks the ratchet.
    - Not yet: a pattern for single files as a reason (also the `.gitignore` of `*` inside a kept directory); bare names of other
      extensions; the nested `AGENTS.md` as a bar.
- **M2-7** The tier-1 suppression count as a measurement in every applicable pack. **Built (0.14.0)** as the first check of
  `conventions.v1` (`incubating`, **`available` since 0.21.0** with Q15's `anubis baseline accept`; the user chose the pack, §12):
  - `suppressions`: in the repo's own `.kt`, `.kts`, `.ts`, `.tsx`, `.mts`, `.cts`, `.js`, `.jsx`, `.mjs`, `.cjs` files, every
    `@Suppress`/`@SuppressWarnings` annotation (Kotlin is lexed, so one in a string or a comment is not code), every
    `eslint-disable`, `eslint-disable-line`, `eslint-disable-next-line`, and every `@ts-ignore`, `@ts-expect-error`,
    `@ts-nocheck` comment. Measured: `count`, `unjustified` (no comment that says why: on the line, or a comment line directly
    above or below; eslint's `-- reason`), `kotlin_suppress`, `eslint_disable`, `ts_directive`, `source_files`. One finding
    per unjustified suppression at `path:line` (50, then a count).
  - The repo's files are read with one `git cat-file --batch` per 8 MiB (`RepoTree.read`), not a git process per file; the
    bounds (20,000 files, 4 MiB a file, 256 MiB in all) are checked on the listing first, so a breach is an `ERROR`, never a
    partial count. The scanners are linear and bounded (no regex over file text).
  - Provisional threshold: `unjustified <= 0`. Measured 2026-12-07 (source files, suppressions, without a reason): Lettuce
    1,309, 27, 0; Toadie 1,286, 40, 4; Covenant 713, 9, 0; Flow 1,690, 21, 0; Astrolabe 2,015, 21, 0; Astrid 468, 47, 13;
    Adder 1,247, 10, 1; Hammurabi 920, 8, 0: 5 PASS, Toadie, Astrid and Adder FAIL. The sweep of the eight took 7 s; two runs
    are equal.
  - Not yet: per-file overrides in tool configuration, grandfathered ceilings, coverage exclusions, other languages (BACKLOG);
    the ratchet on `count` (M2-2).
- **M2-9** The catalogue: the pack life cycle (incubating, available, deprecated; adopted derived from 6.8), a generated page per pack version (the page an ADR links), the targets file and the advisory sweep (§5.5).
  **M2-9a built (0.12.0)**: `targets.yaml` and `anubis run --all` (§5.5). The first sweep (2026-12-07, 8 repos × 4 packs, 3–4
  minutes, two runs identical): 10 PASS, 22 FAIL, no ERROR. `buildtime.v0` PASS: Adder, Hammurabi; `buildtime.v1` PASS:
  Hammurabi; `deps.v1` PASS: Toadie, Flow, Astrolabe, Astrid, Adder, Hammurabi; `docs.v1` PASS: Covenant. Not yet (M2-9b):
  the catalogue page per pack version and "adopted" from 6.8; the scheduled sweep waits for the store (M3). **M2-9b built (0.24.0)**:
  the catalogue pages in the report app (§10.2), "adopted" read from the known pairs (§5.5); the daily sweep came in 0.23.0.
- **M2-10** `anubis new`, the fixture repos with known flaws, and the golden-measurement test in the assessor's CI (§6.1).
  **Built (0.19.0)**: `anubis new pack <id>`; seven fixture repos (new: `slow-ci`, `neglected`); 24 goldens over the eight checks,
  each check a pack puts a bar on with a repo that keeps its bars and one that breaks one; the API answers canned in the tests;
  `buildtime.v0` pinned over all seven repos (1 PASS, 2 FAIL, 4 ERROR). Not yet: `anubis new check` (waits for the `checks/`
  manifests); a fixture that breaks `npm-update-gap.majors_behind` or `always_loaded_bytes`; the canned answers as files beside
  the fixtures (BACKLOG).
- **M2-8** The known (rule, repo) pairs: remembered from 6.8, re-assessed in the weekly sweep even when waived, pruned on
  `NOT_IN_SCOPE`/`RULE_NOT_ACTIVE` (§7.2). **Built (0.22.0)** with M5-2: the store's `known_pairs` (V4: rule, pack, entity id,
  repository, first and last seen in 6.8, last accepted by 6.9); every `--due` that reaches the store remembers what 6.8 returned;
  `--due --known-older-than DAYS` adds the pairs last tried DAYS or more ago (never tried: always), for the packs that were
  polled and answered; a pair is marked reported when 6.9 answers `STORED` or `DUPLICATE` and forgotten on `NOT_IN_SCOPE` or
  `RULE_NOT_ACTIVE`, and also on `UNKNOWN_ENTITY`/`UNKNOWN_RULE` (review, 0.22.0); a pair is chosen by its last attempt (any row answer),
  not only its last acceptance, so a `MODE_MISMATCH` waits a week; 6.8's repository moves every pair of that entity; one run adds the
  pairs of at most 16 repos, the longest untried first. The runner's loop passes 7 (`ANUBIS_DUE_KNOWN_DAYS`). Not yet: the report marking a waived repo's numbers
  "waived" (Anubis cannot read waivers; §7.2's last point).
- **Accept:** all tool-based packs run against Hammurabi and one sibling; the verdicts are reproducible (for a pack that reads a
  registry, against the same registry answers; two runs on the same
  sha give the same measurements).

### M3 History and report

- **M3-1** The history store (Q3) and the baselines persisted. **Built (0.15.0)**: Postgres 18.7 (19.0 since 2026-12-08, the user's OK: no deployed store yet) in its own container
  (`scripts/store.sh up|status|down`, compose project `anubis`, `127.0.0.1:5441`, the fixed local password of the family's stacks since 0.20.0, no file),
  four tables (§10.2), Exposed on R2DBC with Flyway (the user's choice), every call bounded (connect 5 s, statement 30 s, 60 s a
  call). `anubis run --due` and `--all` keep their runs; store trouble never stops a run (a `store:` note, exit 3 unless a
  FAIL). Verified live on a throwaway instance; the real store is started by the user. Not yet: retention and backup.
- **M3-2a** The store keeps the detail. **Built (0.16.0)**: schema V2 (`checks`, `thresholds`, `findings`: every check, every
  threshold outcome with its margin, the first 200 findings per check; results kept by 0.15.0 show as kept without detail), `--due`
  keeps the run first and then reports, and Toadie's 6.9 message carries the score's change since the last kept result.
- **M3-2b** The report app over the store (§10.2) and its publication (Q5); `evidenceUrl` deep anchors. **Built (0.17.0)**: the
  `:server` module (a SELECT-only read API, the one-account sign-in, https from a keystore: mkcert's until 0.18.1, a self-signed one since), `web/` (the runs list and a run's
  report, EN and PL), the image, `ops/app/compose.yaml` and `scripts/app.sh`, `e2e/` (Playwright, nightly), and evidence links in the
  6.9 rows, off until the report URL is given (a file `~/.config/anubis/report.url` until 0.20.0). **M3-2 is done.** The real store and app are started by the user (BACKLOG).
- **M3-3** The cross-repo overview with trend arrows. (The app's trends, search and statistics views belong here and after.)
  **Built (0.18.0)**: `/` is the overview (repos × packs, the newest kept result of each pair, the arrow since the previous kept
  score, the age), `/trend?repo=&pack=` a pair's scores charted and listed, paged (`GET /api/v1/overview`, `GET /api/v1/trend`, no
  schema change); the runs list moved to `/runs`, `/runs/<id>` links unchanged. Search, statistics and distributions stay later.
  The baseline acceptances of Q15 are shown there too (read-only: accepting stays `anubis baseline accept`): the trend page lists a pair's
  re-acceptances and a run report's ratchet says when its baseline was last accepted, from which value to which and why.
- **M3-4** Add the report's host to Hammurabi's `TOADIE_EVIDENCE_HOSTS` (configuration, not code), so its evidence links are clickable.
- **Accept:** after three runs, the report shows sparklines and the deltas since the last run, and Toadie's `message` carries
  the delta. **Built and tested** (0.16.0, 0.17.0; the e2e seed keeps three runs); what remains is the user's: start the store and
  the app (`scripts/app.sh cert`, trusting its one certificate), turn the links on and see the report once on the real data (actions on the running stacks are the user's, not Anubis's),
  and M3-4 (Hammurabi's `TOADIE_EVIDENCE_HOSTS`, through its session and the user's OK).

### M4 LLM checks

- **M4-0** Prototype: the `auditor` agents run headless against one repo, without reporting to Toadie, to shape the prompts and
  claim schema (§4.4).
- **M4-1** The LLM check runtime: the judge and bounded-agent forms, read-only tool set, pinned model and prompt, sampling, token
  and turn budgets, re-verification, `ERROR` on failure.
- **M4-2** Port the `auditor` dimensions 1, 2 and 4 as `llm` checks in `docs.v1`, `design.v1` and `conventions.v1`.
- **M4-3** The `api-review` checklist as an `llm` check in `api.v1`.
- **Accept:** an LLM check's findings are reproducible within a stated tolerance across two runs, and the cost per run is
  reported.

### M5 Rollout

- **M5-1** The dimension ADRs in Hammurabi, one per pack (D2), with scopes over the sibling repos ← M2, M4. **Drafted (2026-12-13)**
  for the five available packs over the eight repos, with the day-one verdicts: `ops/adr-requests/M5-1-adopt-five-packs.md`. The user
  (2026-12-13): `complyBy` 2027-01-15, staged: `deps.v1` and `conventions.v1` first (sent that day), then `tests.v1` and `docs.v3`
  (`docs.v3`, `available` since 0.50.0, takes `docs.v2`'s place in wave 2; `docs.v2` is not adopted; `tests.v2`, `available` since 0.52.0,
  takes `tests.v1`'s), then
  `buildtime.v1` superseding ADR-0017.
- **M5-2** The weekly schedule (the runner container, known pairs plus due work) across all siblings ← Q9. **Built (0.22.0)** as
  M2-8's per-pair rule in the hourly loop (H3 amended).
- **M5-3** Exercise the exceptions end to end: a tier-2 waiver and a tier-3 override.
- **M5-5** (2026-12-13, the user) What a repo must do to comply, where its developers and agents read it, and a check before pushing.
  **Built (0.43.0):** a "How to comply" text per check (`core/src/main/resources/guidance/<check>.markdown`, `CheckGuidance`; no bar in it,
  so it never changes with a pack version) on the pack page (`.claude/docs/app.md`), linked from the run report and printed by `anubis try`;
  `scripts/check.sh <pack|check> <path|https URL>`, `anubis try` in a one-off container of the runner's image (`.claude/docs/schedule.md`).
  Still asked of the siblings, through the user: a paragraph in each one's docs that points at both (BACKLOG).
- **M5-4** A runbook for a pack version bump: the superseding ADR, rebinding the `report` key's check ids in Toadie, retiring the old id.
  **Written (2026-12-13):** `.claude/docs/pack-versions.md`.
- **Accept:** the Hammurabi weekly report and the Toadie entity pages reflect the assessor's verdicts for every sibling.

### M6 Optional: trends in the apps

- **M6-1** A CR for optional measurements on 6.9 (§10.3), through the user; Toadie implements its side; Hammurabi mirrors the
  contract file.
- **M6-2** The view per repo with trends in Toadie.

## 14. Impact on the existing repos

| Repo | M1–M5 | M6 |
|---|---|---|
| Hammurabi | No code. ADRs authored as data (M1-6, M5-1). Possibly a backlog `[new]` item for showing the score in the Conformance panel (it already shows `message`). | Mirror the contract change. |
| Toadie | No code. Entities and a `report` key (M1-2). | The contract change and the trend view. |
| Each sibling | No code. Keep the gates; justified suppressions are now counted. | — |

## 15. Working with the other agents

Anubis is built by its own Claude Code session in `~/Sources/anubis`. Hammurabi and Toadie each have their own session (both
running as of 2026-12-06; the Toadie session helps with M1-2).

- **Ask, don't edit.** Anubis's session never edits Hammurabi or Toadie. Questions about Hammurabi's side (the ADR, *Applies to*,
  waivers, the Conformance panel, `TOADIE_EVIDENCE_HOSTS`) go to Hammurabi's session, and about the contract's Toadie side to
  Toadie's.
- **Contract changes go through the user.** A need the contract does not meet (for example §10.3 or §7.3) is written up as a
  change request and put to the user; peers only assess and comment.
- **Keys travel by file path,** never in a message body; nobody echoes or prints a key file.
- **The running stacks are the user's data.** Toadie `:8081` and Hammurabi `:8090` are never wiped or used for e2e. Changes to them
  (switching Hammurabi's integration on, creating entities and keys, creating the ADR) are made by the user or with the user's
  explicit OK, Hammurabi's after `~/Sources/hammurabi/scripts/db-backup.sh`.
- **Dependencies:** none added without the user's OK.

## 16. Risks

- **R1 Gaming the score:** a ratchet on raw measurements and the suppression count (tier 1) make it visible; the score is never
  the gate.
- **R2 LLM noise:** sampling, re-verification and pinned prompts; LLM-only verdicts start as warnings (the ADR's `complyBy`
  keeps them `ADOPTING`) until their stability is shown.
- **R3 Slow runs:** building eight repos weekly is expensive. Prefer reading the CI artifacts the repos already produce
  (coverage, timings) over rebuilding; build only when an artifact is missing.
- **R4 Duplicating gates:** §2 forbids it; a review checklist item for every new check.
- **R5 Threshold drift through the back door:** §5.3; the pack changelog states material vs non-material.
- **R6 Code execution:** §11 sandboxing; the runner holds only scoped keys.
