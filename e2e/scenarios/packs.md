# The catalogue pages: the packs list and a pack's page

- **Spec**: [tests/packs.spec.ts](../tests/packs.spec.ts)
- **Actors**: the one account, signed in through the API (`login`), and a signed-out visitor who signs in through the form
- **Owns** (exclusive state): nothing, read-only. The pages list the packs the app's release ships (`packs/`: `buildtime.v0`,
  `buildtime.v1`, `buildtime.v2` (incubating), `complexity.v1` (incubating), `conventions.v1`, `deps.v1`, `deps.v2` (incubating), `docs.v1`, `docs.v2`, `docs.v3`, `tests.v1`, `tests.v2` (incubating)) and "adopted
  by" is read from the seeded known pairs (`core/src/test/kotlin/SeedStore.kt`): `docs.v1` under ADR-0007 and ADR-0031, `deps.v1` under ADR-0012,
  every other pack, `buildtime.v2`, `deps.v2`, `docs.v2`, `docs.v3` and `tests.v1` included, under none.

## Scenario: the packs list groups the shipped pack versions by name, the newest first, with the rules that adopted them

1. The account opens `/packs`.
   - *Expected*: the heading is "Packs", the navigation's Packs link is the current page, and a note says that "adopted by" is
     "derived, never declared".
   - *Expected*: the group headings are buildtime, complexity, conventions, deps, docs, tests. The table "Versions of buildtime" has three rows, `buildtime.v2`
     (marked "newest", Incubating) above `buildtime.v1` (Available) and `buildtime.v0`.
   - *Expected*: the table "Versions of docs" has three rows, `docs.v3` (marked "newest", Available) above `docs.v2` (Available) and `docs.v1`;
     `docs.v1`'s row has the dimension `docs` and "ADR-0007, ADR-0031"; `conventions.v1`'s is a dash read as "Not adopted as far as Toadie's due work shows".
   - *Expected*: the table "Versions of deps" has two rows, `deps.v2` (marked "newest", Incubating) above `deps.v1`, whose row has "ADR-0012".

## Scenario: a pack's page has its description, its checks with their bounds, its changelog and the rules that adopted it

1. The account follows the `docs.v1` link of the list.
   - *Expected*: the address is `/packs/docs.v1`; the heading is "docs.v1", with the status "Available" and "Dimension: docs"; the
     description (the leading comment of its `pack.yaml`) is shown; "Adopted by" names "ADR-0007, ADR-0031".
   - *Expected*: the check `doc-references` measures `broken_refs`, applies to "Every repo." and has "broken_refs ≤ 0"; the check
     `always-loaded-docs` has "always_loaded_bytes ≤ 36,000" and "missing_imports ≤ 0".
   - *Expected*: under its bounds `doc-references` has a "How to comply" section (the check's text shipped with the release, rendered as Markdown):
     a heading "What Anubis reads" and the sentence "Every Markdown file".
   - *Expected*: the changelog has two lines, the last ending "(non-material)"; a notice says "This version is not the newest of docs."
     with the link "Open docs.v3" (`docs.v3` is available) and "Other versions" links `docs.v2`.
2. They open `/packs/docs.v2`.
   - *Expected*: `doc-references` has "broken_refs ≤ 0"; `doc-targets` has "broken_anchors ≤ 0" and "unresolved_names ratchet: never worse than
     the baseline"; `agents-md` has "agents_md_bytes ≤ 32,768"; a notice says "This version is not the newest of docs."
   - Then they open `/packs/docs.v3`: `doc-paths` has "broken_refs ≤ 0" and `doc-names` has "unresolved_names ratchet: never worse than the
     baseline"; no notice says "This version is not the newest of docs."
3. They open `/packs/conventions.v1`, `/packs/deps.v1` and `/packs/buildtime.v1`.
   - *Expected*: `conventions.v1`'s check `suppressions` has "count ratchet: never worse than the baseline" and "unjustified ≤ 0";
     `deps.v1`'s `gradle-update-gap` applies to "Repos that have all of: gradle.", "Adopted by" names ADR-0012 and no notice says
     "This version is not the newest of deps." (the app skips an incubating successor); `buildtime.v1` says
     "No ADR has adopted this pack, as far as Toadie's due work shows."

## Scenario: an older version names the newer one, and an id this release does not ship says so

1. The account opens `/packs/buildtime.v0`.
   - *Expected*: the heading is "buildtime.v0" and a notice says "This version is not the newest of buildtime."
2. They follow "Open buildtime.v1".
   - *Expected*: the address is `/packs/buildtime.v1`, the heading is "buildtime.v1" and "Other versions" links `buildtime.v0` and `buildtime.v2`.
3. They open `/packs/nope.v9` and follow "To the packs".
   - *Expected*: the heading is "No such pack version" (the server's 404 problem, worded by the page); the link goes to `/packs`.

## Scenario: a signed-out visitor to a pack's page, the link an ADR carries, lands on that page after signing in

1. A visitor with no session opens `/packs/docs.v1`.
   - *Expected*: they are sent to `/login`.
2. They sign in through the form.
   - *Expected*: the address is `/packs/docs.v1`, the account menu's button shows and the heading is "docs.v1".

## Scenario: the overview's pack column headers link to the packs' pages

1. The account opens `/`.
   - *Expected*: the column headers of "Latest results by repo and pack" after Repo are links, api.v1, conv.v1, docs.v1, tests.v1.
2. They follow the `docs.v1` header.
   - *Expected*: the address is `/packs/docs.v1`, the heading is "docs.v1" and "Adopted by" names "ADR-0007, ADR-0031". (Only the
     `docs.v1` header is followed. The seeded `api.v1` and `conv.v1` are not shipped packs, so their pages would say "No such pack
     version"; `tests.v1` is shipped, but the column is the seed's own `tests.v1` results, and the spec does not open its page.)

## Not covered here (and why)

- **The store being down, a page for every status, Polish, the description's paragraphs**: pinned by `Pack.test.tsx`, `Packs.test.tsx` and
  the server's `PackRoutesTest`; the seed has no incubating or deprecated pack to point at.
- **A pack with two adopters from two entities**: the distinct rules are pinned by `PostgresHistoryTest` (the seed has ADR-0007 under two
  entities, so this spec shows it once).
