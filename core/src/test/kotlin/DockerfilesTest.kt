package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.BaseImage
import ch.nokillswit.anubis.checks.Dockerfile
import ch.nokillswit.anubis.checks.Dockerfiles
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a Dockerfile's `FROM`s name: read as text, with the shapes of real files (continuations, heredocs, build arguments). */
class DockerfilesTest {
    private fun parse(text: String): Dockerfile = Dockerfiles.parse(text.trimIndent())

    private fun named(reference: String, line: Int) = BaseImage.Named(reference, line)

    private fun unknown(written: String, reason: String, line: Int) = BaseImage.Unknown(written, reason, line)

    @Test
    fun `the images of a multi-stage file are its FROMs, with the stages and scratch left out`() {
        val file = parse(
            """
            FROM node:24-alpine@sha256:${"a".repeat(64)} AS build
            RUN npm ci
            FROM build AS test
            FROM scratch
            FROM --platform=linux/amd64 eclipse-temurin:21-jre-noble
            COPY --from=build /out /out
            FROM test
            """,
        )
        assertEquals(5, file.froms)
        assertEquals(listOf(named("node:24-alpine@sha256:${"a".repeat(64)}", 1), named("eclipse-temurin:21-jre-noble", 5)), file.bases)
    }

    @Test
    fun `instruction names are in any case, comments are dropped, continuations are joined and a stage name is any case`() {
        val file = parse(
            """
            # FROM in a comment:1
            from node:24-alpine \
              AS App
              # a comment inside a continuation

            RUN echo one \
              && echo two \
              FROM inside:1
            FrOm APP
            FROM   postgres:18-alpine   AS    db
            FROM Db
            """,
        )
        assertEquals(listOf(named("node:24-alpine", 2), named("postgres:18-alpine", 10)), file.bases)
        assertEquals(4, file.froms)
        assertEquals(1, parse("FROM node:1 \\").froms)
        assertEquals(listOf(named("node:1", 1)), parse("FROM node:1 \\\n# a comment, and then the file ends").bases)
    }

    @Test
    fun `a line inside a heredoc is no instruction, whatever it says, and the next instruction after it is read`() {
        val file = parse(
            """
            FROM node:1 AS a
            RUN <<EOF
            FROM users
            EOF
            RUN <<-"SQL" psql
            ${'\t'}FROM tables
            ${'\t'}SQL
            COPY <<A <<'B' /x/
            FROM first
            A
            FROM second
            B
            RUN cat <<<"FROM here-string"
            RUN echo ${'$'}((1<<2)) && true
            ENV X=<<EOF
            FROM node:2 AS b
            ADD <<C /x
            C
            FROM node:3
            """,
        )
        assertEquals(listOf(named("node:1", 1), named("node:2", 16), named("node:3", 19)), file.bases)
        assertEquals(3, file.froms)
        // A heredoc that is never closed swallows the rest of the file; a delimiter with trailing text is not the delimiter.
        assertEquals(listOf(named("node:1", 1)), parse("FROM node:1\nRUN <<X\nFROM node:2\nX \nFROM node:3\n").bases)
        val crlf = parse("FROM node:1\r\nRUN <<X\r\nFROM no\r\nX\r\nFROM node:2\r\n")
        assertEquals(listOf(named("node:1", 1), named("node:2", 5)), crlf.bases)
    }

    @Test
    fun `a build argument before the first FROM gives its default, and one with no default leaves the image unknown`() {
        val file = parse(
            """
            ARG BASE=node:24-alpine
            ARG TAG
            ARG V="3.20" KEEP=1
            ARG KEEP
            ARG not-a-name=1
            ARG Y=${'$'}Z
            ARG EMPTY=
            FROM --platform=${'$'}BUILDPLATFORM ${'$'}BASE AS a
            FROM alpine:${'$'}{V}
            FROM alpine:${'$'}{TAG:-edge}
            FROM alpine:${'$'}TAG
            FROM ${'$'}{BASE}
            FROM alpine:${'$'}{NOPE}
            FROM ${'$'}A${'$'}B
            FROM ${'$'}{EMPTY:-}
            FROM alpine:${'$'}KEEP
            FROM alpine:${'$'}Y
            FROM alpine:${'$'}{EMPTY:-d}
            FROM alpine:${'$'}EMPTY
            FROM node:1 NOT stage
            ARG LATE=1
            FROM alpine:${'$'}LATE
            """,
        )
        assertEquals(
            listOf(
                named("node:24-alpine", 8),
                named("alpine:3.20", 9),
                named("alpine:edge", 10),
                unknown("alpine:${'$'}TAG", "the build argument TAG has no default", 11),
                named("node:24-alpine", 12),
                unknown("alpine:${'$'}{NOPE}", "the build argument NOPE has no default", 13),
                unknown("${'$'}A${'$'}B", "the build argument A has no default", 14),
                unknown("${'$'}{EMPTY:-}", "the reference is empty", 15),
                named("alpine:1", 16),
                unknown("alpine:${'$'}Y", "the reference is an expression", 17),
                named("alpine:d", 18),
                unknown("alpine:${'$'}EMPTY", "the build argument EMPTY has no default", 19),
                named("node:1", 20),
                unknown("alpine:${'$'}LATE", "the build argument LATE has no default", 22),
            ),
            file.bases,
        )
    }

    @Test
    fun `a file with no FROM, or a FROM that names nothing, has no images`() {
        assertEquals(Dockerfile(0, emptyList()), parse(""))
        assertEquals(Dockerfile(0, emptyList()), parse("# only a comment\nRUN echo hi\nARG X=1\n"))
        assertEquals(Dockerfile(1, emptyList()), parse("FROM"))
        assertEquals(Dockerfile(1, emptyList()), parse("FROM --platform=linux/amd64"))
        assertEquals(Dockerfile(2, emptyList()), parse("FROM scratch AS base\nFROM base"))
        assertEquals(Dockerfile(1, listOf(named("node:1", 1))), parse("FROM node:1 AS"))
    }
}
