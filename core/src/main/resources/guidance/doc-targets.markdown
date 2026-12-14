### What Anubis reads

The repo's own Markdown files (`*.md`), outside fenced code blocks and HTML comments, for three kinds of reference that `doc-references` does not read:

- **Anchors.** A link `file.md#heading` or `#heading` to a heading of an own Markdown document. Headings become anchors the way GitHub makes them (lower case, spaces as `-`, repeated headings numbered `-1`, `-2`), and an `id=` or `name=` attribute of an HTML tag is an anchor too. `#top` and line anchors (`#L12`) are not counted.
- **Bare file names.** A code span that is one file name, such as `Main.kt` or `Foo.kt:12`, with an extension of a Kotlin, TypeScript or JavaScript source file that the repo has. It holds when any file or symlink of the repo has that name, anywhere.
- **Directories.** A code span shaped like a directory path that names none, such as `src/main/` or `docs/guide`.

### How to keep each measurement within its bar

- `broken_anchors`: fix the fragment after a heading is renamed, or rename the heading back. The finding names the document, the line and the link.
- `unresolved_names`: a name that no file of the repo has. Fix the name or delete the mention; when the file is another repo's, write it as `~/Sources/<repo>/path`, which is not read at all; a file that is not in git has no name to match. A pack may ratchet this count: it may go down but not up.
- `missing_dirs` is a LOW finding; fix the path all the same.

### When it cannot measure

An ERROR, found before any file is read, when the repo has more than 2,000 Markdown files, one over 4 MiB, or more than 64 MiB of them. It is an ERROR too, found while reading, when the files hold more than 200,000 links to headings of documents read later. Lines over 65,536 characters are not scanned, with a finding.
