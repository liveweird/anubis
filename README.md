# Anubis

Anubis weighs the quality of a family of projects: docs that match the code, conventions, complexity, the dependency update
gap, API quality, design principles, tests and build times. It runs packs of checks (tools first, an LLM last) over each repo,
keeps the measurements as history, and reports a verdict per pack and repo to [Toadie](https://github.com/liveweird/toadie)
as a conformance runner, so that [Hammurabi](https://github.com/liveweird/hammurabi)'s decisions show whether they are followed.

Status: **0.3.0**: `anubis run` with the first pack, `buildtime.v0` (CI times against each repo's own budgets), local output only. The design and the plan are in [`DESIGN.md`](DESIGN.md).

## Build

Requires JDK 21 (`mise install` uses the pinned one).

```bash
scripts/gates.sh                                   # the gates CI's build job runs
./gradlew :cli:installDist                         # the launcher
cli/build/install/anubis/bin/anubis --help
```

## License

MIT, see [`LICENSE`](LICENSE).
