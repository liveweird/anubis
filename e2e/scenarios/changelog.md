# The changelog page and the what's-new dot

- **Spec**: [tests/changelog.spec.ts](../tests/changelog.spec.ts)
- **Actors**: the one account (any signed-in visitor would do)
- **Owns** (exclusive state): nothing. The changelog is a build-time artifact and the what's-new state is device-level `localStorage`
  (`anubis.changelog`), which `login()` clears, so a spec always starts unseen and nothing touches the server.

## Scenario: the what's-new dot leads to the changelog, whose newest entry is the current version, and clears once it is read

1. The account signs in on a device that has never read the changelog and opens the runs.
   - *Expected*: a dot (its wrapper titled "What's new") is on the header's account menu button, and the button's accessible name is
     "Account (What's new)".
2. They click the version (`vX.Y.Z`) at the foot of the navigation.
   - *Expected*: the address is `/changelog`, the **Changelog** heading is shown and the version link is the current page
     (`aria-current="page"`).
3. They look at the newest entry.
   - *Expected*: its heading is the very version the navigation shows (no exact version is asserted, so a release never breaks this
     spec) and it carries a release date (`YYYY-MM-DD`). Reading the page cleared the dot, and the button's name is "Account".
4. They open the overview, and a fresh load of it.
   - *Expected*: the dot stays cleared (the device remembers).

## Scenario: the account popover's Changelog link opens the changelog, and the release notes follow the interface language

1. The account signs in on a fresh device and opens the account popover (a dialog, not an ARIA menu).
   - *Expected*: its **Changelog** link is named "Changelog (What's new)".
2. They choose it.
   - *Expected*: the address is `/changelog` with the **Changelog** heading, and the newest entry's text names Anubis.
3. They open the menu again and pick **Polski**.
   - *Expected*: the heading is **Historia zmian** and the newest entry's text changes (the same release, in Polish).

## Not covered here (and why)

- **The exact entry list, the Markdown rendering, the version pins** (`APP_VERSION` against the newest entry, the root `build.gradle.kts`
  and the server spec), the seen-state storage's shape and its corrupt-state tolerance: pinned by the unit suites
  (`web/src/changelog/entries.test.ts`, `web/src/pages/Changelog.test.tsx`, `web/src/hooks/useChangelogSeen.test.tsx`, `web/src/components/AccountMenu.test.tsx`).
