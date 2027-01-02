# The report app's image (M3-2b, `.claude/docs/app.md`): the web build and the :server distribution on a JRE, ported from Hammurabi's
# Dockerfile (a CDS archive, build identity and mail settings left out: this app is small and has none of them), and the schedule's
# runner (`--target runner`, `.claude/docs/schedule.md`): the :cli distribution and git on the same JRE. The last stage, `runtime`, is the
# default target: a plain `docker build .` is the app. Every base image is pinned by digest (`ComposeAppTest`); a bump moves the
# digest, the tag and the toolchain pins (mise.toml, .nvmrc, ci.yml) together.
# Built by `scripts/app.sh up` (ops/app/compose.yaml, `target: runtime`), by `scripts/schedule.sh up` (`target: runner`) and by CI's
# `images` job. No `# syntax=` line: it would pull a frontend image by tag at every build, outside the digest pins (`ComposeAppTest`).

# ── Stage 1: build the SPA ────────────────────────────────────────────────────
# The Node of mise.toml and .nvmrc (26.15.1, LTS, since 2027-01-02; 26.15.0 from 2026-12-14; 26.14.0 from 2026-12-08; 24.22.3, Astrolabe's, until 2026-12-08).
FROM node:26.15.1-alpine@sha256:5f34ae846dc28d3666d2929d94301a3cf79ca946c36f467525ee869dfb171e33 AS web
WORKDIR /web
# Dependencies first, for layer caching. --legacy-peer-deps per web/README.md (openapi-typescript declares TypeScript ^5, the repo
# uses 6); --no-audit: CI audits in its own step.
COPY web/package.json web/package-lock.json ./
RUN npm ci --legacy-peer-deps --no-audit --no-fund
COPY web/ ./
# src/api/schema.ts is committed, so the build needs no running server.
RUN npm run build

# ── Stage 2: build the server distribution ────────────────────────────────────
FROM eclipse-temurin:21.0.13.1_2-jdk-noble@sha256:43151467884a80872f6b3683c08969a8d07188ce3d0c357da52bb7e931c350c1 AS server
WORKDIR /src
# The build scripts and the wrapper first, so the Gradle distribution download caches.
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties gradle.lockfile settings-gradle.lockfile buildscript-gradle.lockfile ./
COPY gradle/ gradle/
# gradle-retry.sh re-runs a Gradle command only when it failed on a transient network miss (Maven Central / plugin portal 404 or
# 5xx, the distribution download); strict locking and dependency verification stay on.
COPY scripts/gradle-retry.sh /usr/local/bin/gradle-retry
RUN gradle-retry ./gradlew --version --no-daemon
# The module build files and locks (every module of settings.gradle.kts is configured, :cli's too; its sources are not built),
# then the sources. :core packages the pack manifests and the targets file as resources.
COPY core/build.gradle.kts core/gradle.lockfile core/buildscript-gradle.lockfile core/
COPY cli/build.gradle.kts cli/gradle.lockfile cli/buildscript-gradle.lockfile cli/
COPY server/build.gradle.kts server/gradle.lockfile server/buildscript-gradle.lockfile server/
COPY targets.yaml ./
COPY packs/ packs/
COPY core/src/ core/src/
COPY server/src/ server/src/
# installDist keeps every dependency as its own JAR, so Flyway's ServiceLoader plugin discovery works exactly as under
# `:server:run` (a fat JAR collapses the duplicate META-INF/services descriptors and breaks Flyway at startup).
RUN gradle-retry ./gradlew --dependency-verification strict :server:installDist --no-daemon

# ── Stage 3: the :cli distribution ────────────────────────────────────────────
# The server stage's layers (the Gradle distribution, every dependency of the lockfiles) plus :cli's own sources.
FROM server AS cli
COPY cli/src/ cli/src/
RUN gradle-retry ./gradlew --dependency-verification strict :cli:installDist --no-daemon

# ── Stage 4: base ─────────────────────────────────────────────────────────────
# What the app and the runner share: the JRE with the security floors, the work directory and the unprivileged user.
# Same major as the toolchain (jvmToolchain(21)) and the test JVM: what is tested is what runs.
FROM eclipse-temurin:21.0.13.1_2-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443 AS base
# The reviewed Temurin index still ships older Noble revisions of these packages (Hammurabi's step: upgrade them from Ubuntu's signed
# repositories and enforce the security floors; exact revision pins would stop clean rebuilds when Ubuntu supersedes them).
# Error-Mode=any: an index that cannot be fetched fails HERE with the real cause.
RUN apt-get -o APT::Update::Error-Mode=any update && apt-get install -y --no-install-recommends --only-upgrade \
      libexpat1 libsqlite3-0 perl-base libssl3t64 libbrotli1 apt libapt-pkg6.0t64 libc6 libc-bin locales login passwd \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' apt)" ge 2.8.4ubuntu0.1 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libapt-pkg6.0t64)" ge 2.8.4ubuntu0.1 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libexpat1)" ge 2.6.1-2ubuntu0.5 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libsqlite3-0)" ge 3.45.1-1ubuntu2.8 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' perl-base)" ge 5.38.2-3.2ubuntu0.6 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libssl3t64)" ge 3.0.13-0ubuntu3.16 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libbrotli1)" ge 1.1.0-2ubuntu0.1 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libc6)" ge 2.39-0ubuntu8.13 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libc-bin)" ge 2.39-0ubuntu8.13 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' locales)" ge 2.39-0ubuntu8.13 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' login)" ge 1:4.13+dfsg1-4ubuntu3.4 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' passwd)" ge 1:4.13+dfsg1-4ubuntu3.4 \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
# glibc gives every thread a malloc arena (up to 8 x cores); two are plenty for a process that is I/O- and heap-bound.
ENV MALLOC_ARENA_MAX=2
# An unprivileged fixed uid.
RUN groupadd --system --gid 10001 anubis \
    && useradd --system --uid 10001 --gid anubis --home-dir /app --shell /usr/sbin/nologin anubis

# ── Stage 5: the schedule's runner ────────────────────────────────────────────
# `anubis run --due` in a loop (ops/schedule/anubis-due, PID 1), with git for the workspace's shallow snapshots. Root-owned and
# read-only to its user; the only writable places are /tmp (a tmpfs) and the workspace directory, which compose mounts a volume on.
FROM base AS runner
RUN apt-get -o APT::Update::Error-Mode=any update && apt-get install -y --no-install-recommends git && rm -rf /var/lib/apt/lists/*
COPY --from=cli /src/cli/build/install/anubis/ ./
COPY --chmod=0755 ops/schedule/anubis-due /app/anubis-due
# World-writable with the sticky bit: a new volume takes this owner and mode, so the runner's user (the host uid of the files it reads) can write it.
RUN mkdir -p /var/lib/anubis/workspace && chmod 1777 /var/lib/anubis/workspace
# What this image was built from (`scripts/schedule.sh up` and CI pass them; `status` prints them): the release, the commit and whether
# the tree had changes. The version label overrides the one the Ubuntu base image carries (its own release, 24.04). After every RUN, so a
# new commit changes the image's labels and no layer before them.
ARG ANUBIS_VERSION=unknown
ARG ANUBIS_REVISION=unknown
ARG ANUBIS_DIRTY=unknown
LABEL org.opencontainers.image.version=$ANUBIS_VERSION \
      org.opencontainers.image.revision=$ANUBIS_REVISION \
      ch.nokillswit.anubis.dirty=$ANUBIS_DIRTY
ENV JAVA_OPTS="-XX:MaxRAMPercentage=50 -XX:+UseSerialGC"
USER 10001
ENTRYPOINT ["/app/anubis-due"]

# ── Stage 6: runtime (the report app; LAST, so the default target) ────────────
FROM base AS runtime
# Root-owned and world-readable: the container runs as the image's user 10001, and nothing under /app is ever written.
COPY --from=server /src/server/build/install/server/ ./
COPY --from=web /web/dist web
ENV WEB_STATIC_DIR=/app/web
# A small heap inside the compose file's memory limit (512m): the JVM sizes it from the container's limit.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=50 -XX:+UseSerialGC"
# /run/tls is the keystore volume's mount point, owned by that user and private: a volume that is empty takes this directory's owner and
# mode at its first mount, so `scripts/app.sh` can fill it with keytool as the image's user.
RUN mkdir -p /run/tls && chown 10001:10001 /run/tls && chmod 0700 /run/tls
# What this image was built from (`scripts/app.sh up` and CI pass them): the same three labels as the runner's, after every RUN.
ARG ANUBIS_VERSION=unknown
ARG ANUBIS_REVISION=unknown
ARG ANUBIS_DIRTY=unknown
LABEL org.opencontainers.image.version=$ANUBIS_VERSION \
      org.opencontainers.image.revision=$ANUBIS_REVISION \
      ch.nokillswit.anubis.dirty=$ANUBIS_DIRTY
USER 10001
# The TLS connector's port (published on the host's loopback only, by the compose file) and the plain connector, which binds the
# container's loopback and serves the health check alone.
EXPOSE 8443
# /api/v1/health is the liveness probe (the process is up, no database). The plain connector is on 127.0.0.1 inside the container.
HEALTHCHECK --interval=15s --timeout=3s --start-period=30s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8080/api/v1/health >/dev/null || exit 1
ENTRYPOINT ["/app/bin/server"]
