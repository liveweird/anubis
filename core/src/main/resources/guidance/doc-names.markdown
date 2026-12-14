### What Anubis reads

The repo's own Markdown files (`*.md`), outside fenced code blocks and HTML comments, for three kinds of reference that `doc-paths` does not read:

- **Anchors.** A link `file.md#heading` or `#heading` to a heading of an own Markdown document. Headings become anchors the way GitHub makes them (lower case, spaces as `-`, repeated headings numbered `-1`, `-2`), and an `id=` or `name=` attribute of an HTML tag is an anchor too. `#top` and line anchors (`#L12`) are not counted.
- **Bare file names.** A code span that is one file name, such as `Main.kt`, `gates.sh` or `Foo.kt:12`. Its extension is a Kotlin, TypeScript or JavaScript source extension, or `sh`, `sql`, `json`, `yaml`, `yml` or `toml`, and an own file of the repo has that extension. It holds when any file or symlink of the repo has that name, anywhere. A name with a part `N`, set off by `-`, `_` or `.` or at its start or end (`format-N.json`, `N.json`), holds when a file has digits there (`format-1.json`); it counts as `pattern_names`.
- **Directories.** A code span shaped like a directory path, such as `src/main/` or `docs/guide`. One that names no directory is `missing_dirs`, unless a committed `.gitignore` ignores it, the commit holds nothing of it and its parent is there (`web/dist`): that one is `ignored_dirs`.

### How to keep each measurement within its bar

- `broken_anchors`: fix the fragment after a heading is renamed, or rename the heading back. The finding names the document, the line and the link.
- `unresolved_names`: a name that no file of the repo has. Fix the name or delete the mention. When the file is another repo's, write it as `~/Sources/<repo>/path`, which is not read at all. When the build writes the file, write its path (`web/coverage/summary.json`): `doc-paths` reads paths and sees that git ignores the directory. A pack may ratchet this count: it may go down but not up.
- `missing_dirs` is a LOW finding. Fix the path; when the build makes the directory, ignore it in a committed `.gitignore` (the whole directory, as `doc-paths` reads it).
- `pattern_names` and `ignored_dirs` have no bar.

### When it cannot measure

An ERROR, found before any file is read, when the repo has more than 2,000 Markdown files, one over 4 MiB, or more than 64 MiB of them. It is an ERROR too, found while reading, when the files hold more than 200,000 links to headings of documents read later, or when a `.gitignore` above a missing directory is over 64 KiB (4 MiB of them in all). Lines over 65,536 characters are not scanned, with a finding.
