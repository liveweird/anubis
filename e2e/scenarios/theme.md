# The light, dark and system theme

- **Spec**: [tests/theme.spec.ts](../tests/theme.spec.ts)
- **Actors**: the one account
- **Owns** (exclusive state): nothing. The theme is device-level: Mantine keeps it in `localStorage` (`mantine-color-scheme-value`), which
  `login()` clears, so a spec starts on "system" and nothing touches the server.

## Scenario: the theme switches between light and dark from the account menu, and the choice survives a reload

1. The browser prefers light; the account signs in and opens the overview.
   - *Expected*: the page is light (`data-mantine-color-scheme="light"`, a white body).
2. They open the account menu.
   - *Expected*: its **Theme** control is on **System**.
3. They pick **Dark**.
   - *Expected*: the page turns dark at once (the attribute, and the body is `#242424`) and the device stores `dark`.
4. They reload.
   - *Expected*: the page is still dark although the browser prefers light, and the control is on **Dark**.
5. They pick **Light**.
   - *Expected*: the page is light again.

## Scenario: the system theme follows the browser's colour scheme, live and after a reload

1. The browser prefers dark; the account signs in.
   - *Expected*: with nothing picked the page is dark.
2. They open the account menu, pick **Light**, then **System**.
   - *Expected*: light, then dark again (the browser's preference), and the device stores `auto`.
3. The browser's preference changes to light while the page is open.
   - *Expected*: the page follows it to light with no reload (white body).
4. The preference changes back to dark and the page reloads.
   - *Expected*: dark, and the control is on **System**.

## Not covered here (and why)

- **No flash of the wrong theme on load**: `web/public/color-scheme.js` stamps the stored or preferred scheme on `<html>` before the bundle runs;
  a flash is a paint-timing matter this suite cannot assert reliably. The stamp and the provider agreeing after a reload is covered here.
- **Every colour in both themes**: contrast is tuned by hand against Mantine's palette (`web/src/tones.ts`, `theme.ts`, the cue's CSS) and
  there is no accessibility sweep in this suite.
