# A build argument nothing fills in: the image is unknown.
ARG BASE

# An old exact tag with no digest: years behind its line and the lines above it.
FROM node:20.5.0-alpine AS web

# A floating tag with no digest.
FROM eclipse-temurin:21-jre-noble

# A tag that names no version.
FROM node:latest

# A registry other than Docker Hub: not measured.
FROM ghcr.io/example/runtime:1.4.2

FROM $BASE
