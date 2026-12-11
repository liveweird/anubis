# The web build on the build machine's own platform; the image comes from a build argument with a default, tag and digest both.
ARG WEB_IMAGE=node:24.22.3-alpine@sha256:1111111111111111111111111111111111111111111111111111111111111111

FROM --platform=$BUILDPLATFORM $WEB_IMAGE AS web
RUN npm ci && npm run build

# The JDK stage: its exact tag is pushed again in its own line (21.0.13.1_2), a little after this one.
FROM eclipse-temurin:21.0.13_9-jdk-noble@sha256:2222222222222222222222222222222222222222222222222222222222222222 AS build
COPY --from=web /app/dist /app/dist
RUN ./gradlew installDist

# A stage of its own, named by what it is built from: no image.
FROM build AS package

# The runtime: the newest tag of the 21 line, while a higher line exists whose last push is older.
FROM eclipse-temurin:21.0.13.1_2-jre-noble@sha256:3333333333333333333333333333333333333333333333333333333333333333
COPY --from=package /app/build/install /app
