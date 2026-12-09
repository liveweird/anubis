# docs-stale

A fixture whose docs went stale: anchors that no longer name a heading, a file name nobody has any more and a directory that is gone.
Everything `doc-references` reads is true here; what `doc-targets` and `agents-md` read is not. Start at [Install](#install).

## Install

Build it with Gradle, then read [the usage](#usage), [its sequel](#usage-1) and [a third part](#usage-2).

## Usage

The entry point is `Main.kt`, in `src/main/`. The old launcher `Gone.kt` and its directory `src/gone/` were deleted long ago.

## Usage

The same heading twice: GitHub numbers the second one `usage-1`, and there is no third.

## Where to go next

Start with [the guide](docs/guide.md#getting-started) and [the options](docs/guide.md#command-options).
