# Layout

## Modules

- `src/.../Main.kt` is the entry point (an elided path), and `src/main/kotlin/Gone.kt` was removed.
- The bundle lands in `web/build/assets/app.js` (a build artifact, never counted).
- Requests are `application/json`; `src/gone/` and `src/main/nothing` name no file, so they never break.

```text
`src/main/kotlin/Fenced.kt` sits in a fenced block and is not read.
```
