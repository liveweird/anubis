# Sign-in and sign-out

- **Spec**: [tests/auth.spec.ts](../tests/auth.spec.ts)
- **Actors**: the one account (the default `admin@anubis.local` with `changeme`, as the compose file gives it), an anonymous visitor
- **Owns** (exclusive state): nothing durable. Sessions live in the app's memory; the one failed sign-in of a scenario is cleared by
  the next success (the lockout is five in a row).

## Scenario: the account signs in with its password and lands on the overview

1. The visitor opens `/login` and submits the account's email and password through the form.
   - *Expected*: the address is the root (`/`), the **Overview** heading is shown and the shell's **Account** menu button is visible.

## Scenario: a wrong password is rejected and the form stays

1. The visitor submits the account's email with a wrong password.
   - *Expected*: "Invalid email or password" is shown, the address is still `/login` and the **Sign in** button is still there.

## Scenario: signing out ends the session for good

1. The account is signed in with a session of its own (a real `POST /api/v1/login`, stored as the SPA stores it, one load of the runs; the
   other specs share one session, and signing out revokes it).
   - *Expected*: the shell is up.
2. The account opens the **Account** menu and clicks the **Sign out** button.
   - *Expected*: the sign-in form is shown with "You've been signed out."
3. The visitor opens `/runs` again.
   - *Expected*: they are bounced to `/login`.
4. The access token the session had is replayed against `GET /api/v1/runs`.
   - *Expected*: `401`: the server revoked it, it did not merely stop being sent.

## Scenario: a missing session sends a protected address to the sign-in and back after signing in

1. An anonymous visitor opens `/runs?page=1`.
   - *Expected*: they are on `/login` with the sign-in form.
2. They sign in through the form.
   - *Expected*: the address returns to `/runs?page=1`, inside the shell.

## Scenario: an expired session ends at the sign-in with its notice

1. The account is signed in; its stored access and refresh tokens are replaced with ones the server does not know, and the page reloads.
   - *Expected*: the runs call answers `401`, the silent refresh is refused as well, and the visitor is on `/login` with the sign-in
     form and "You've been signed out."

## Not covered here (and why)

- **Lockout (429 after five failures) and the per-address rate limits**: they would lock the one shared account or exhaust the one
  bucket of the run. Covered by `LoginThrottleTest`, `RateLimitsTest` and the sign-in route tests of `:server`.
- **Token refresh rotation and replay grace**: needs clock control; covered by `:server`'s session tests and `web/src/api/*.test.ts`.
