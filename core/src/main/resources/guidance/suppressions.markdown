### What Anubis reads

The repo's own Kotlin, TypeScript and JavaScript files (extensions `kt`, `kts`, `ts`, `tsx`, `mts`, `cts`, `js`, `jsx`, `mjs`, `cjs`; tests and build scripts included), outside directories named `fixtures`, `samples`, `sample-data`, `examples`, `testdata`, `node_modules`, `build` or `.gradle` (case-sensitive) and outside test resources (`src/test/resources`, `src/<name>Test/resources`). It counts:

- `kotlin_suppress`: a Kotlin `@Suppress` or `@SuppressWarnings` in code (a mention in a comment or a string is none), one per annotation however many rules it names;
- `eslint_disable`: an `eslint-disable`, `eslint-disable-line` or `eslint-disable-next-line` comment (`eslint-enable` is not counted);
- `ts_directive`: a `@ts-expect-error`, `@ts-ignore` or `@ts-nocheck` comment.

`count` is their sum, and `unjustified` is how many of them do not say why. Every suppression counts in `count`, justified or not, and a pack may ratchet `count`, so a new suppression raises it even with a reason.

### How to keep each measurement within its bar

- Prefer removing the suppression: fix the warning, or narrow the code that raises it. Every removed suppression lowers `count`.
- Give each one that stays a comment that says why:
  - Kotlin: a comment on the annotation's line, or alone on the line directly above or below it, for example `@Suppress("MagicNumber") // the wire format's header length`.
  - ESLint: text after `--`, for example `// eslint-disable-next-line no-console -- the CLI prints its report`.
  - TypeScript: any text after the directive, for example `// @ts-expect-error the library types lack this overload`.
  - Or, for ESLint and TypeScript, a comment on the line directly above or below that holds no directive. That line must itself be a comment-only line (after its indentation it starts with `//`, `/*` or `*`), not code with a trailing comment.
- The findings list each unjustified suppression with its file and line, 50 at most and then "and N more".

### When it cannot measure

An ERROR when the repo has more than 20,000 source files, a source file over 4 MiB, or more than 256 MiB of source in all; it is found before any file is read. A repo with no Kotlin, TypeScript or JavaScript source measures zeros, with a finding that says so.
