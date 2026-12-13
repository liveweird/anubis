### What Anubis reads

- Every `package.json` of the repo's own files (not under `node_modules`, `build`, or a directory of fixtures, samples or examples) that has a `package-lock.json` beside it: the names in `dependencies`, `devDependencies`, `peerDependencies` and `optionalDependencies`.
- The version each lockfile installs (lockfileVersion 2 or 3), and the `latest` dist-tag and release dates of each package on the public npm registry.

### How to keep each measurement within its bar

The gap of a dependency is the time between the release of the installed version and the release of `latest`. `libyears` sums them, `majors_behind` counts those a major behind, and `outdated` counts those behind at all.

- Update the installed versions with `npm update` or by raising the ranges, and commit the lockfile. The findings list the ten largest gaps. Dependabot with an `npm` ecosystem keeps this routine.
- Commit a `package-lock.json` next to each `package.json`. A `package.json` with another tool's lockfile (`yarn.lock`, `pnpm-lock.yaml`, `bun.lock`) or none is skipped, and its dependencies count in `unresolved`.
- A dependency counts in `unresolved` when the lockfile does not install it, installs it from somewhere other than the public registry (git, file, another registry), or installs a version that is not semantic. An alias (`"foo": "npm:bar@^1"`) is looked up as `bar`.

### When it cannot measure

An ERROR: the repo has no `package.json`; no `package.json` has a `package-lock.json` beside it; a lockfile or manifest is not valid or is over 4 MiB; or the npm registry does not answer.
