### What Anubis reads

Every own Markdown file (`*.md`), outside directories named `fixtures`, `samples`, `sample-data`, `examples`, `testdata`, `node_modules`, `build` or `.gradle`, and outside test resources (`src/test/resources`, `src/<name>Test/resources`). Fenced code blocks and HTML comments are skipped. Three kinds of reference are checked against the commit's files:

- a relative Markdown link, `[text](docs/guide.md)`, resolved from the document's directory, to any file or directory (a `#heading` fragment is `doc-names`'s);
- a code span shaped like a path of the repo, such as `src/main/Foo.kt` or `core/.../Foo.kt` (`...` is any directories), tried from the repo root and from the document's directory;
- `path:line` or `path:first-last`, where the line must exist in the file.

A code span that names no file is not broken in two cases:

- **Git ignores it.** The path lies under a directory that a committed `.gitignore` ignores, holds nothing in the commit, and has its parent there: `web/coverage/coverage-summary.json` with `coverage` in `web/.gitignore`. It counts as `ignored_refs`, with a LOW finding that names the `.gitignore` line. A path through a missing directory stays broken.
- **A number pattern.** A part of the file name is `N`, set off by `-`, `_` or `.` or at its start or end (`outline/format-N.json`, `N.json`), and a file of that directory has digits there (`format-1.json`). It counts as `pattern_refs`.

### How to keep each measurement within its bar

`broken_links`, `broken_paths` and `broken_lines` count the failing references; `broken_refs` is their sum. Each finding names the document and line. `ignored_refs` and `pattern_refs` have no bar.

- Fix the path, or delete the reference, when a file moved or went. Update a `path:line` when the file shrank.
- Name another repo's file with its repo, `~/Sources/<repo>/path` or `<repo>/path`. A code span is judged only when its first segment is at the root or beside the document.
- For a file the build writes, ignore its directory in a committed `.gitignore` (`coverage`, `/reports/`). Only a whole directory counts. Not read: a pattern for single files (`*.log`, `out/*`), a line with `[`, a backslash, a tab or other control character or `**` inside a name, a lone `**`, a line over 256 characters, and any ignore file outside the commit. A later `!` line takes a directory back, as in git. A link is never excused (it is dead on GitHub).
- A code span breaks only when it names a file (`stem.ext`); `doc-names` reads directory spans. An unresolved path through `node_modules`, `build` or `.gradle` is not counted.

### When it cannot measure

An ERROR when the repo has over 2,000 Markdown files, a Markdown file (or a file a `path:line` points into) over 4 MiB, over 64 MiB read in all, or a `.gitignore` above a missing path over 64 KiB (4 MiB of them in all). Keep generated or vendored Markdown in a directory named above. A line over 65,536 characters is not scanned; a finding says how many.
