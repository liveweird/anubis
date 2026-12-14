### What Anubis reads

- Whether `.github/dependabot.yml` (or `.yaml`) exists in the repo.
- From the GitHub API: the oldest 100 open pull requests that `dependabot[bot]` opened. `open_bumps` is how many, and `oldest_bump_days` is the whole days since the oldest was opened (0 when none is open).

### How to keep each measurement within its bar

- Merge or close Dependabot's pull requests while they are young. The age of the oldest open one is what the pack bars, so one forgotten pull request is enough to break it: merge it, or close it and, if you do not want the bump, add an `ignore` entry to `dependabot.yml` so Dependabot does not open it again.
- Dependabot opens pull requests only when `.github/dependabot.yml` configures it. Without the file nothing is ever open, so the check measures 0 for both numbers and says so in a finding; with the file, keep the queue short.
- With 100 or more open Dependabot pull requests, only the oldest 100 are counted, and a finding says so.

### When it cannot measure

An ERROR when the repo is not on github.com, or when GitHub's API does not answer (rate limit, a private repo without a token).
