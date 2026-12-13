### What Anubis reads

The repo's own Kotlin main source: `.kt` and `.kts` files, except `*.gradle.kts` build scripts and anything in a test or generated place: a directory named `test`, `tests`, `__tests__`, `__mocks__`, `generated` or `dist`, a source set of `src` that has `test` as a camel-case word (`src/test`, `src/integrationTest`, `src/jvmTest`), and the places that are not the repo's own: directories named `fixtures`, `samples`, `sample-data`, `examples`, `testdata`, `node_modules`, `build` or `.gradle` (case-sensitive), and test resources (`src/test/resources`, `src/<name>Test/resources`).

A function starts at a `fun` keyword (not `fun interface`). Its length is the physical lines it spans, blank and comment lines included; a local function's lines are also in its parent's, and a lambda is not a function. Its decision points are 1, plus one for each `if`, `for`, `while`, `do`, `catch`, `&&`, `||`, `?:` and each entry of a `when`, counted in the function's own body.

### How to keep each measurement within its bar

- `long_functions` counts functions over 100 lines and `complex_functions` those over 25 decision points. The findings list each at its first line.
- Split a long function into named steps, and move the branches of a large `when` or `if` chain into small functions or a lookup table. A nested function counts in its parent, so extracting it to the file's top level shortens the parent.
- `function_lines_p90` is the length that 90% of the functions stay at or under, so many mid-sized functions raise it; keep functions short, not only the worst ones.
- A ratchet bar on a count lets it go down and never up, against the baseline the repo last kept.

### When it cannot measure

An ERROR when the repo has more than 20,000 source files, a source file over 4 MiB, or more than 256 MiB of source in all. A repo with no Kotlin main source measures zeros, with a finding that says so.
