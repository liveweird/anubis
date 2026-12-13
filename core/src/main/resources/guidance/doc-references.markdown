### What Anubis reads

Every Markdown file (`*.md`) of the repo's own files, outside directories named `fixtures`, `samples`, `sample-data`, `examples`, `testdata`, `node_modules`, `build` or `.gradle` (case-sensitive), and outside test resources (`src/test/resources`, `src/<name>Test/resources`). Fenced code blocks and HTML comments are skipped. Three kinds of reference are checked against the files of the repo:

- a relative Markdown link, `[text](docs/guide.md)`, resolved from the document's own directory; it may point to any file or directory, and the file part of `guide.md#heading` is checked here (only the fragment is `doc-targets`'s; external URLs and bare file names are not read);
- a code span shaped like a path of the repo, such as `src/main/Foo.kt` or `core/.../Foo.kt` (`...` stands for any directories), tried from the repo root and from the document's directory;
- `path:line` or `path:first-last`, where the line must exist in the file.

### How to keep each measurement within its bar

`broken_links`, `broken_paths` and `broken_lines` count the references that do not hold, and `broken_refs` is their sum. Each finding names the document and the line.

- Fix the path, or delete the reference, when a file was moved or removed. Update a `path:line` when the file got shorter.
- Name another repo's file with its repo, `~/Sources/<repo>/path` or `<repo>/path`; that is not read unless this repo has a top-level entry of that name. A code span is judged only when its first segment exists at the repo root or beside the document; otherwise it is not this repo's and is not counted.
- A code span breaks only when it names a file (`stem.ext`). A directory span such as `src/main/` is read by `doc-targets`, not by this check.
- A reference through `node_modules`, `build` or `.gradle` that does not resolve is not counted. A symlink counts as a path that exists, and `path:line` into one counts the lines of its target.
- A line longer than 65,536 characters is not scanned; a finding says how many.

### When it cannot measure

An ERROR when the repo has more than 2,000 Markdown files, a Markdown file (or a file a `path:line` points into) over 4 MiB, or more than 64 MiB read in all. Delete generated or vendored Markdown from the repo, or keep it in a directory that is not the repo's own (`fixtures`, `samples`, `sample-data`, `examples`, `testdata`).
