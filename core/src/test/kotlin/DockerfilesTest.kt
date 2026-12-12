package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.BaseImage
import ch.nokillswit.anubis.checks.Dockerfile
import ch.nokillswit.anubis.checks.Dockerfiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
                unknown("${'$'}{EMPTY:-}", "the reference is empty or partial", 15),
                named("alpine:1", 16),
                unknown("alpine:${'$'}Y", "the build argument Z has no default", 17),
                named("alpine:d", 18),
                unknown("alpine:${'$'}EMPTY", "the reference is empty or partial", 19),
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

    @Test
    fun `a stage and scratch are told after the build arguments are substituted, as BuildKit does`() {
        val file = parse(
            """
            ARG TARGET=prod
            ARG BASE=scratch
            ARG Upper=Next
            FROM alpine:3 AS build_prod
            FROM build_${'$'}{TARGET} AS next
            FROM ${'$'}BASE
            FROM ${'$'}{Upper}
            FROM build_${'$'}{TARGET}2
            FROM Next
            """,
        )
        assertEquals(6, file.froms)
        assertEquals(listOf(named("alpine:3", 4), named("build_prod2", 8)), file.bases)
    }

    @Test
    fun `a default is expanded against the arguments declared before it`() {
        val digest = "sha256:${"c".repeat(64)}"
        val file = parse(
            """
            ARG NODE=24.22.3
            ARG BASE=node:${'$'}{NODE}-alpine@$digest
            ARG LATER=${'$'}{GONE}-x
            ARG GONE=1
            ARG SET=
            FROM ${'$'}BASE
            FROM node:${'$'}{LATER}
            FROM node:${'$'}{SET-d}
            FROM node:${'$'}{SET:-d}
            FROM node${'$'}SET
            """,
        )
        assertEquals(
            listOf(
                named("node:24.22.3-alpine@$digest", 6),
                unknown("node:${'$'}{LATER}", "the build argument GONE has no default", 7),
                unknown("node:${'$'}{SET-d}", "the reference is empty or partial", 8),
                named("node:d", 9),
                unknown("node${'$'}SET", "the reference is empty or partial", 10),
            ),
            file.bases,
        )
    }

    @Test
    fun `a word or a value over 1 KiB is unknown before anything scans it, and a substitution stops once its result passes the bound`() {
        val kib = "a".repeat(1024)
        val file = parse(
            """
            ARG BIG=$kib${'$'}kib
            ARG FIT=$kib
            ARG TAG=${'$'}FIT
            FROM node:$kib
            FROM node:${'$'}{BIG}
            FROM ${'$'}FIT${'$'}TAG
            FROM ${kib}b
            FROM ${'$'}{FIT}
            """,
        )
        val over = "the reference is over 1 KiB"
        assertEquals(
            listOf(
                unknown("node:${kib.take(1019)}", over, 4),
                unknown("node:${'$'}{BIG}", "the build argument BIG is over 1 KiB", 5),
                unknown("${'$'}FIT${'$'}TAG", over, 6),
                unknown(kib, over, 7),
                named(kib, 8),
            ),
            file.bases,
        )
    }

    @Test
    fun `text built to make a pattern backtrack is read in linear time`() {
        val bomb = "${'$'}{a-".repeat(512 * 1024 / 4)
        val lines = "FROM ${'$'}{a-b}${'$'}{a:-b}x\n".repeat(512 * 1024 / 20)
        val started = System.nanoTime()
        val one = Dockerfiles.parse("ARG a=1\nFROM $bomb\nFROM node:$bomb\n")
        val many = Dockerfiles.parse("ARG a=1\n$lines")
        val millis = (System.nanoTime() - started) / 1_000_000
        assertEquals(2, one.bases.size)
        assertTrue(one.bases.all { it is BaseImage.Unknown && it.reason == "the reference is over 1 KiB" })
        assertEquals(512 * 1024 / 20, many.bases.size)
        // A backtracking pattern takes minutes here; the margin keeps a loaded CI runner from failing a linear reader.
        assertTrue(millis < 5000, "$millis ms")
        // Within the bound, a brace that is never closed leaves the text as it is, an expression the reference is refused for.
        val unclosed = Dockerfiles.parse("FROM ${'$'}{a-${'$'}{a-${'$'}{a-")
        assertEquals(listOf(unknown("${'$'}{a-${'$'}{a-${'$'}{a-", "the reference is an expression", 1)), unclosed.bases)
    }

    @Test
    fun `a fallback stands in for an argument with no default, never for one whose value cannot be known`() {
        val big = "x".repeat(1025)
        val file = Dockerfiles.parse(
            "ARG PIN\nARG V=${'$'}{PIN}\nARG BIG=$big\nFROM node:${'$'}{PIN:-22}\nFROM node:${'$'}{V-22}\nFROM node:${'$'}{BIG:-1}\n",
        )
        assertEquals(
            listOf(
                named("node:22", 4),
                unknown("node:${'$'}{V-22}", "the build argument PIN has no default", 5),
                unknown("node:${'$'}{BIG:-1}", "the build argument BIG is over 1 KiB", 6),
            ),
            file.bases,
        )
    }

    @Test
    fun `a Dockerfile keeps its own substitution, with no required form and no doubled dollar`() {
        val file = parse("ARG A=1\nFROM node:${'$'}{A:?e}\nFROM node:${'$'}${'$'}{A}\nFROM node:${'$'}{B}\n")
        assertEquals(
            listOf(
                unknown("node:${'$'}{A:?e}", "the reference is an expression", 2),
                unknown("node:${'$'}${'$'}{A}", "the reference is an expression", 3),
                unknown("node:${'$'}{B}", "the build argument B has no default", 4),
            ),
            file.bases,
        )
    }

    @Test
    fun `a byte order mark, the escape directive and carriage returns are read as BuildKit reads them`() {
        assertEquals(listOf(named("node:1", 1)), Dockerfiles.parse("\uFEFFFROM node:1\n").bases)
        val backtick = Dockerfiles.parse("# syntax=docker/dockerfile:1\n# escape = `\nFROM node:1 `\n  AS a\nRUN echo \\\nFROM node:2\n")
        assertEquals(listOf(named("node:1", 3), named("node:2", 6)), backtick.bases)
        assertEquals(2, backtick.froms)
        // A directive below a comment or a blank line is a comment: the backslash continues.
        val late = Dockerfiles.parse("\n# escape=`\nFROM node:\\\n1\nFROM node:2 `\n")
        assertEquals(listOf(named("node:1", 3), named("node:2", 5)), late.bases)
        val bad = Dockerfiles.parse("# escape=x\nFROM node:1\n")
        assertEquals(Dockerfile(0, emptyList(), "the escape directive is neither a backslash nor a backtick"), bad)
        val twice = Dockerfiles.parse("# escape=`\n# escape=\\\nFROM node:1\n")
        assertEquals(Dockerfile(0, emptyList(), "the escape directive is given twice"), twice)
        // \r\n ends a line; a lone \r is whitespace and no line end, and no continuation: BuildKit's one FROM names node:1.
        assertEquals(listOf(named("node:1", 1), named("node:2", 2)), Dockerfiles.parse("FROM node:1\r\nFROM node:2\r\n").bases)
        assertEquals(listOf(named("node:1", 1)), Dockerfiles.parse("FROM\rnode:1\rFROM node:2").bases)
        assertEquals(1, Dockerfiles.parse("FROM\rnode:1\rFROM node:2").froms)
        assertEquals(listOf(named("node:1", 1)), Dockerfiles.parse("FROM node:1 \\ \t\r\nAS a\r\n").bases)
        assertEquals(listOf(named("node:12", 1)), Dockerfiles.parse("FROM node:1\\\n2\n").bases)
    }

    @Test
    fun `a heredoc opens only for a word outside quotes, named as BuildKit names it, and one never closed makes the file unreadable`() {
        val file = parse(
            """
            FROM node:1
            RUN echo "a <<EOF b" 'c <<D'
            FROM node:2
            RUN cat <<"A B" <<'C-D' 3<<-'E'
            FROM no
            A B
            FROM no
            C-D
            ${'\t'}E
            ADD ["x", <<NOPE]
            FROM node:3
            ONBUILD RUN cat <<ON
            FROM no
            ON
            RUN [ -f x ] && cat <<ID
            FROM no
            ID
            COPY <<>OUT /x
            FROM no
            >OUT
            RUN <<""
            FROM node:4
            """,
        )
        assertEquals(listOf(named("node:1", 1), named("node:2", 3), named("node:3", 11), named("node:4", 22)), file.bases)
        val open = Dockerfiles.parse("FROM node:1\nRUN <<X\nFROM node:2\nX \nFROM node:3\n")
        assertEquals(Dockerfile(0, emptyList(), "a heredoc is never closed"), open)
        assertEquals("a heredoc is never closed", Dockerfiles.parse("RUN cat <<A <<B\nA\n").problem)
    }

    @Test
    fun `a dollar that starts no variable, or a shape that is not read, stays in the reference, which is then an expression`() {
        val file = parse(
            """
            ARG My_Arg2=1
            ARG E=
            FROM a${'$'}
            FROM a${'$'}-b
            FROM a${'$'}{1}
            FROM a${'$'}1
            FROM a${'$'}{a
            FROM a${'$'}{My_Arg2:+x}
            FROM a${'$'}{My_Arg2}b${'$'}My_Arg2
            FROM a${'$'}E${'$'}E-${'$'}My_Arg2
            """,
        )
        val expression = "the reference is an expression"
        assertEquals(
            listOf(
                unknown("a${'$'}", expression, 3),
                unknown("a${'$'}-b", expression, 4),
                unknown("a${'$'}{1}", expression, 5),
                unknown("a${'$'}1", expression, 6),
                unknown("a${'$'}{a", expression, 7),
                unknown("a${'$'}{My_Arg2:+x}", expression, 8),
                named("a1b1", 9),
                unknown("a${'$'}E${'$'}E-${'$'}My_Arg2", "the reference is empty or partial", 10),
            ),
            file.bases,
        )
    }

    @Test
    fun `parser directives that are not the escape one end the directives or are skipped, and a lone escape is no instruction`() {
        assertEquals(Dockerfile(0, emptyList()), Dockerfiles.parse("# syntax=docker/dockerfile:1\n# escape=`"))
        val explicit = Dockerfiles.parse("# check=skip=all\n# escape=\\\nFROM node:\\\n1\n")
        assertEquals(listOf(named("node:1", 3)), explicit.bases)
        // Not a directive: an unknown key, a key that is no word, an empty value, a comment with no equals sign.
        listOf("# foo=bar", "# a b=c", "# escape=", "# no directive", "#=x").forEach { top ->
            val file = Dockerfiles.parse("$top\n# escape=`\nFROM node:\\\n1\nFROM node:2\n")
            assertEquals(listOf(named("node:1", 3), named("node:2", 5)), file.bases, top)
        }
        assertEquals(Dockerfile(0, emptyList()), Dockerfiles.parse("\\"))
    }
}
