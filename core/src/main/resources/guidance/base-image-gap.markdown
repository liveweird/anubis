### What Anubis reads

The `FROM` of every Dockerfile of the repo's own files: a file named `Dockerfile`, `Containerfile`, `Dockerfile.<x>` or `<x>.dockerfile` in any case. It is read as text, the way BuildKit reads it (continuations, directives, heredocs); `ARG`s with a default before the first `FROM` are substituted, and the name of an earlier stage or `scratch` is not a dependency. It then asks Docker Hub, and only Docker Hub, for the tags of each image.

### How to keep each measurement within its bar

The gap is the time between the last push of your tag and of the newest tag of its kind (push dates). `libyears` sums the gaps, `majors_behind` counts the images a major behind, `outdated` those behind at all.

- Raise the tag of the oldest images. The findings list the ten largest gaps with file and line.
- `unpinned` counts the images with no digest. Pin each one and keep the tag, which gives the version: `FROM node:22.4-slim@sha256:<64 hex digits>`. A digest is never resolved or dated; when you bump the tag, bump the digest.
- An image counts in `unresolved` when it is on another registry than Docker Hub (`ghcr.io`, `localhost:5000`), has no version tag (`latest`, or none), has a tag that Docker Hub does not list, names a digest with no tag, lives in a repository whose tag list spans more than one Docker Hub page, or uses an `ARG` that has no default.

### When it cannot measure

In a pack the check applies only to a repo that has a Dockerfile; a repo without one is NOT_APPLICABLE. Run alone, no Dockerfile is an ERROR. It is an ERROR when the repo has more than 100 Dockerfiles; a Dockerfile is over 512 KiB or one BuildKit would refuse (a heredoc never closed, an `escape` directive it does not accept), which names the file; the Dockerfiles name more than 20 distinct images; none of the images can be placed; or Docker Hub does not answer. A Dockerfile with no `FROM` is skipped and counts as one unresolved.
