### What Anubis reads

The `image:` of every service in the compose files of the repo's own files: `compose.yaml`, `compose.yml`, `docker-compose.yaml`, `docker-compose.yml`, or one of those with a word before the extension (`compose.sso.yaml`), in any case. It asks Docker Hub, and only Docker Hub, for the tags of each image.

- A service that has `build:`, or `extends:` another, names no image of its own and is not measured; neither is a service that builds in another compose file of the same directory (an override file may add an `image:` to it).
- `include:`, `profiles:` and `.env` are not followed.

### How to keep each measurement within its bar

The gap is the time between the last push of your tag and of the newest tag of its kind (push dates). `libyears` sums the gaps, `majors_behind` counts the images a major behind, `outdated` those behind at all. Bump a service's tag with care: a new database major is a data migration.

- Raise the tags of the oldest images. The findings list the ten largest gaps with file and line.
- `unpinned` counts the images with no digest: `image: postgres:17.2@sha256:<64 hex digits>`. A digest is never resolved or dated; the tag beside it gives the version, and a bumped tag needs a bumped digest.
- An image counts in `unresolved` when it is on another registry than Docker Hub, has no version tag (`latest`, or none), has a tag that Docker Hub does not list, or uses a variable that has no default.

### When it cannot measure

An ERROR when the repo has no compose file or more than 100; a compose file is over 64 KiB, is not valid YAML, has several YAML documents, or has no mapping of services, which names the file; the files name more than 20 distinct images; none of the images can be placed; or Docker Hub does not answer.
