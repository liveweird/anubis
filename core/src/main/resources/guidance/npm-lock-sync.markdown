### What Anubis reads

Every `package.json` of the repo's own files that has a `package-lock.json` beside it. For each, the range text of every dependency in `dependencies`, `devDependencies`, `optionalDependencies` and `peerDependencies`, against the lockfile's root entry (`packages[""]`, lockfileVersion 2 or 3), in both directions. Nothing is installed and no network is used.

### How to keep each measurement within its bar

`out_of_sync` counts the entries that differ: a range only one of the two files has, or a range the two spell differently. It is stricter than `npm ci`, which accepts a range that the locked version still satisfies.

- After you edit a range, add or remove a dependency in `package.json`, run `npm install` and commit `package.json` and `package-lock.json` together. The findings name the dependency, the section and both spellings.
- A name in both `dependencies` and `optionalDependencies` counts as optional only, as npm writes it.
- `unlocked` counts the dependencies of a `package.json` that has no `package-lock.json` beside it (another tool's lockfile, `yarn.lock`, `pnpm-lock.yaml`, `bun.lock`, `bun.lockb`, or none). They are not compared. Commit a `package-lock.json` to have them compared.
- At most 10 differences are findings; the rest is one line.

### When it cannot measure

An ERROR when the repo has no `package.json`, when none has a `package-lock.json` beside it, or when a `package.json` or lockfile cannot be read (not valid JSON, or over 4 MiB), when a lockfile is not lockfileVersion 2 or 3 (npm 6 and older write 1) or has no `packages` object, or when a range in the root entry is not text.
