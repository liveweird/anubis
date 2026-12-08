package ch.nokillswit.anubis.cli

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * A stub `docker` for the tests of `scripts/app.sh`: it records every call (its arguments, and the app script's variables that
 * reach it, never a password's value: only the LENGTH of `ANUBIS_APP_PASSWORD`) and answers like a small engine whose volume, image
 * and keystore exist only after the script made them (or a test did, through [make]). Builtins only, so a test with a bare PATH
 * reaches it too. `docker exec` copies its stdin to [stdinFile]. What a test can ask for: `STUB_STORE` (the store's container id, ""
 * for none), `STUB_EXEC_EXIT` and `STUB_EXEC_SAYS` (psql), `STUB_EXIT` (any `docker compose` call), `STUB_KEYTOOL_EXIT` (a
 * `-genkeypair` in a one-off container).
 */
internal class AppDockerStub(root: Path) {
    /** What the stub's engine holds: a state file per thing that exists. */
    enum class Thing(val file: String) { VOLUME("volume"), IMAGE("image"), KEYSTORE("keystore") }

    /** One call: the arguments after `docker`, and the variables the script gave it (`port=… store=… volume=… email=… pwlen=…`). */
    data class Call(val args: List<String>, val env: String) {
        /** The call as one line, for a regular expression or a `startsWith`. */
        fun line(): String = args.joinToString(" ") + " | " + env
    }

    val bin: Path = root.resolve("stub-bin")
    val stdinFile: Path = root.resolve("docker.stdin")
    private val callsFile = root.resolve("docker.calls")
    private val state = root.resolve("docker-state")

    /** Writes the stub and returns its directory, to be put on the PATH. */
    fun install(): Path {
        val docker = bin.resolve("docker")
        if (!docker.exists()) {
            Files.createDirectories(bin)
            Files.createDirectories(state)
            docker.writeText(script())
            docker.toFile().setExecutable(true)
        }
        return bin
    }

    /** Makes [thing] exist in the stub's engine. */
    fun make(thing: Thing) {
        install()
        state.resolve(thing.file).writeText("")
    }

    fun has(thing: Thing): Boolean = state.resolve(thing.file).exists()

    fun calls(): List<Call> = if (callsFile.exists()) {
        callsFile.readText().lines().filter { it.isNotEmpty() }.map { line ->
            Call(line.substringBefore('\u001e').split('\u001f').dropLast(1), line.substringAfter('\u001e'))
        }
    } else {
        emptyList()
    }

    private fun script(): String = """
        #!/bin/bash
        printf '%s\037' "${'$'}@" >> "$callsFile"
        printf '\036port=%s store=%s volume=%s email=%s pwlen=%s\n' "${'$'}{ANUBIS_APP_PORT-}" "${'$'}{ANUBIS_STORE_PROJECT-}" \
          "${'$'}{ANUBIS_APP_TLS_VOLUME-}" "${'$'}{ANUBIS_APP_EMAIL-}" "${'$'}{#ANUBIS_APP_PASSWORD}" >> "$callsFile"
        case "${'$'}1" in
          ps)
            [ -z "${'$'}{STUB_STORE-abc123}" ] || echo "${'$'}{STUB_STORE-abc123}"
            exit 0
            ;;
          exec)
            while IFS= read -r line || [ -n "${'$'}line" ]; do printf '%s\n' "${'$'}line"; done > "$stdinFile"
            [ -z "${'$'}{STUB_EXEC_SAYS:-}" ] || echo "${'$'}{STUB_EXEC_SAYS}" >&2
            exit "${'$'}{STUB_EXEC_EXIT:-0}"
            ;;
          volume)
            case "${'$'}2" in
              inspect) [ -e "$state/volume" ]; exit ${'$'}? ;;
              create) : > "$state/volume"; echo "${'$'}3"; exit 0 ;;
            esac
            ;;
          image)
            [ -e "$state/image" ]; exit ${'$'}?
            ;;
          compose)
            for argument in "${'$'}@"; do
              [ "${'$'}argument" != build ] || : > "$state/image"
            done
            echo "stub docker output"
            exit "${'$'}{STUB_EXIT:-0}"
            ;;
          run)
            for argument in "${'$'}@"; do
              case "${'$'}argument" in
                -genkeypair)
                  [ -z "${'$'}{STUB_KEYTOOL_EXIT:-}" ] || { echo "stub keytool failed" >&2; exit "${'$'}STUB_KEYTOOL_EXIT"; }
                  echo "stub keytool chatter" >&2
                  : > "$state/keystore"
                  exit 0
                  ;;
                -list) [ -e "$state/keystore" ]; exit ${'$'}? ;;
                -exportcert)
                  [ -e "$state/keystore" ] || exit 1
                  printf '%s\n' "-----BEGIN CERTIFICATE-----" "STUBCERTIFICATE" "-----END CERTIFICATE-----"
                  exit 0
                  ;;
              esac
            done
            exit 0
            ;;
        esac
        echo "stub docker output"
        exit "${'$'}{STUB_EXIT:-0}"
    """.trimIndent() + "\n"
}
