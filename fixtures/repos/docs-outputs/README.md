# docs-outputs

A fixture repo whose docs name what the build writes and git ignores, files by a number pattern, and scripts by their bare
names. Nothing here is built.

What `docs.v2` counts and `docs.v3` does not: a path under a directory that a committed `.gitignore` ignores and the commit holds
nothing of, a file name with the number placeholder N when a file of that directory fits it, and a directory git ignores. What
`docs.v3` reads and `docs.v2` does not: a bare file name whose extension is not a source one. What stays broken in both: a path
nothing ignores, a directory a later line takes back, a pattern no file fits, and a link.

The guide is [docs/guide.md](docs/guide.md); the web app has a [README](web/README.md) of its own.
