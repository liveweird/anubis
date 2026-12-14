### What Anubis reads

Every Markdown file (`*.md`) of the repo's own files, outside directories named `fixtures`, `samples`, `sample-data`, `examples`, `testdata`, `node_modules`, `build` or `.gradle`, and outside test resources (`src/test/resources`, `src/<name>Test/resources`). Fenced code blocks and HTML comments are skipped. Three kinds of reference are checked against the files of the commit:

- a relative Markdown link, `[text](docs/guide.md)`, resolved from the document's own directory, to any file or directory (the fragment of `guide.md#heading` is `doc-names`'s);
- a code span shaped like a path of the repo, such as `src/main/Foo.kt` or `core/.../Foo.kt` (`...` stands for any directories), tried from the repo root and from the document's directory;
- `path:line` or `path:first-last`, where the line must exist in the file.

A code span that names no file is not broken in two cases:

- **Git ignores it.** The path lies under a directory that a committed `.gitignore` ignores and the commit holds nothing of: `web/coverage/coverage-summary.json` with `coverage` in `web/.gitignore`. It counts as `ignored_refs`, and a LOW finding names the `.gitignore` line.
- **A number pattern.** The file name has `N` between `-`, `_` or `.`, as in `outline/format-N.json`, and a file of that directory has digits there (`format-1.json`). It counts as `pattern_refs`.

### How to keep each measurement within its bar

`broken_links`, `broken_paths` and `broken_lines` count the references that do not hold, and `broken_refs` is their sum. Each finding names the document and the line. `ignored_refs` and `pattern_refs` have no bar.

- Fix the path, or delete the reference, when a file was moved or removed. Update a `path:line` when the file got shorter.
- Name another repo's file with its repo, `~/Sources/<repo>/path` or `<repo>/path`. A code span is judged only when its first segment exists at the repo root or beside the document.
- For a file the build writes, ignore its directory in a committed `.gitignore` (`coverage`, `/reports/`). Only a whole directory is a reason. Not read as one: a pattern for single files (`*.log`, `out/*`), a line with `[`, a backslash or `**` inside a name, and any ignore file outside the commit. A later `!` line takes a directory back, as in git. A link is never excused: it is dead on GitHub.
- A code span breaks only when it names a file (`stem.ext`); a directory span is read by `doc-names`. A path through `node_modules`, `build` or `.gradle` that does not resolve is not counted.

### When it cannot measure

An ERROR when the repo has more than 2,000 Markdown files, a Markdown file (or a file a `path:line` points into) over 4 MiB, more than 64 MiB read in all, or a `.gitignore` above a missing path over 64 KiB (4 MiB of them in all). Delete generated or vendored Markdown, or keep it in a directory named above. A line longer than 65,536 characters is not scanned; a finding says how many.
