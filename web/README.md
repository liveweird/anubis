# Anubis web

The report app's single-page app: Vite, React 19, TypeScript, Mantine 9, React Router and TanStack Query, in English and Polish
(react-i18next). It is a standalone npm project; Gradle never builds it. The server (`:server`) serves its build when
`WEB_STATIC_DIR` points at `web/dist`, and `src/api/schema.ts` is generated from the server's OpenAPI spec.

## Setup

```
npm ci --legacy-peer-deps
```

`--legacy-peer-deps` is required: `openapi-typescript` declares a TypeScript `^5` peer while this project uses TypeScript 6 (the
generated output is compatible). Node is the pin in `../mise.toml` (`../.nvmrc` mirrors it).

## Scripts

| Command | What it does |
|---|---|
| `npm run dev` | Dev server on :5182; proxies `/api` to the app's plain port, `http://127.0.0.1:8080` |
| `npm run build` | Type-check and production build to `dist/` |
| `npm run test` / `test:watch` | vitest once / watching |
| `npm run test:coverage` | vitest with coverage; the floors are in `vite.config.ts` |
| `npm run lint` | ESLint with sonarjs and complexity backstops, zero findings |
| `npm run knip` | Dead-code gate: unused files, exports and dependencies |
| `npm run gen:api` | Regenerate `src/api/schema.ts` from `../server/src/main/resources/openapi/documentation.yaml` |
| `npm run check:api` | Fails when `src/api/schema.ts` differs from what `gen:api` would write |

`../scripts/gates.sh web` runs them all the way CI's `web` job does.

## Conventions

- **No suppressions.** No `eslint-disable`, `@ts-ignore`, `@ts-expect-error` or coverage-ignore comment anywhere: Anubis's own
  `conventions.v1` pack counts them. Restructure the code instead (for example, guards live in `auth.tsx`, the store in `authStore.ts`).
- **Storage keys** all start with `anubis.` (`anubis.auth.*` for the session, `anubis.lang`, `anubis.changelog` for the version last read); the theme is
  Mantine's own `mantine-color-scheme-value`.
- **A release** adds its entry to `src/changelog/entries.ts` and bumps `APP_VERSION` in `src/changelog/version.ts`; `entries.test.ts` pins it to the
  newest entry, the root `build.gradle.kts` and the server spec (`../.claude/docs/app.md`).
- **Strings** exist in `src/locales/en` and `src/locales/pl`; `locales/parity.test.ts` fails on a missing key, a changed placeholder or
  an empty value.
- **Session.** The server keeps one live token pair per session, so refreshes are single-flighted in a tab and serialised across tabs
  (Web Locks, with the stored pair adopted under the lock); see `src/api/http.ts`.
