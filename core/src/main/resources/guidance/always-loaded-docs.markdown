### What Anubis reads

The root `CLAUDE.md` and every file it imports with `@path`, followed up to 5 levels deep (the root is level 0), each file once. An import is a line that starts with `@` followed by a path that has a `/` or ends in `.md`, `.mdx` or `.txt`, outside fenced code blocks and HTML comments; paths are resolved from the importing file's directory. A symlink such as `CLAUDE.md -> AGENTS.md` is followed when its target is inside the repo (up to 4 links in a row). The bytes of all the loaded files are summed.

### How to keep each measurement within its bar

- `always_loaded_bytes` and `always_loaded_files` are what an agent loads before it starts. Keep `CLAUDE.md` and its imports short: move reference material out of the imported files, and import only what every task needs; mention the rest in a table that says when to read it, without an `@` import.
- `missing_imports` counts an `@path` that names no file of the repo. Fix the path or remove the line. An import that starts with `~` or `/` is outside the repo and is not measured (a finding).
- `nested_claude_md_bytes` is the largest own `CLAUDE.md` below the root: the one an agent loads when it works in that directory. Keep it small too.
- A repo without a root `CLAUDE.md` measures zeros, with a finding.

### When it cannot measure

An ERROR when a loaded file is over 4 MiB. A symlink that leaves the repo, or a chain of more than 4, is treated as a missing file, with a finding that says why.
