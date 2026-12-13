### What Anubis reads

The size in bytes of the root `AGENTS.md` and of the largest own `AGENTS.md` below the root, which is the one loaded when an agent works in that directory. No file is read, only the repo's file listing. `AGENTS.md` imports nothing (Codex does not expand `@path`), so the file alone is what is loaded. A symlink such as `AGENTS.md -> CLAUDE.md` is followed when its target is inside the repo, and the target's size counts.

### How to keep each measurement within its bar

- `agents_md_bytes` is the root file's size. Keep it within the pack's bar: shorten it, and move long reference material into documents the file points to by name, to be read when needed.
- `nested_agents_md_bytes` is the largest `AGENTS.md` in a subdirectory. Keep these short as well.
- Files in directories named `fixtures`, `samples`, `sample-data`, `examples`, `testdata`, `node_modules`, `build` or `.gradle` (case-sensitive), and in test resources (`src/test/resources`, `src/<name>Test/resources`), are not the repo's own and are not counted.

### When it cannot measure

The check does not fail on a missing file: a repo without a root `AGENTS.md` measures 0 with a finding, because the pack does not require the file. A symlink that leaves the repo, or a chain of more than 4, is not measured, and a finding says so.
