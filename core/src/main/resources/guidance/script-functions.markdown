### What Anubis reads

The repo's own TypeScript and JavaScript main source (`ts`, `tsx`, `mts`, `cts`, `js`, `jsx`, `mjs`, `cjs`), except files in a test or generated place: a directory named `test`, `tests`, `__tests__`, `__mocks__`, `generated` or `dist`; a source set of `src` that has `test` as a camel-case word (`src/test`, `src/testUtils`, `src/jvmTest`); names with `.test.`, `.spec.` or `.stories.` in them; declaration files (`.d.ts`, `.d.mts`, `.d.cts`); and `api/schema.ts`. Places that are not the repo's own are left out: directories named `fixtures`, `samples`, `sample-data`, `examples`, `testdata`, `node_modules`, `build` or `.gradle` (case-sensitive), and test resources (`src/test/resources`, `src/<name>Test/resources`).

A function starts at a `function` keyword, an arrow (`=>`) or a method `name(...) {`. Its length is the physical lines it spans, comments and blank lines included, and a nested function's lines are also in its parent's. Its decision points are 1, plus one for each `if`, `for`, `while`, `do`, `case`, `catch`, `&&`, `||`, `??` and ternary `?`, counted in the function's own body.

### How to keep each measurement within its bar

- `long_functions` counts functions over 360 lines and `complex_functions` those over 50 decision points. The findings list each at its first line.
- Split a long function into named steps, move the branches of a large `switch` or `if` chain into small functions or a lookup object, and pull a long component's helpers out of its body. A nested function counts in its parent, so moving it out shortens the parent.
- `function_lines_p90` is the length that 90% of the functions stay at or under; keep functions short, not only the worst ones.
- A ratchet bar on a count lets it go down and never up, against the baseline the repo last kept.

### When it cannot measure

An ERROR when the repo has more than 20,000 source files, a source file over 4 MiB, or more than 256 MiB of source in all. A repo with no TypeScript or JavaScript main source measures zeros, with a finding that says so. In a pack the check applies only to a repo that has `.ts` or `.tsx` files (the `typescript` trait); a repo of JavaScript only is NOT_APPLICABLE.
