package ch.nokillswit.anubis.cli

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What the tests of `scripts/schedule.sh` share (M1-2b): offline and never near a real engine, a stub `docker`, first on PATH,
 * records every call (its arguments, and the variables the script gives compose: names and values, no secret among them) and answers
 * like a small engine. HOME is a temporary directory holding the two 0600 files the script mounts; the script must make nothing in
 * it, and no output of it may contain what the files hold.
 */
abstract class ScheduleScriptBase {
    protected val repo = File(System.getProperty("repo.root"))
    protected val tmp: Path = Files.createTempDirectory("anubis-schedule-script").toRealPath()
    protected val home = Files.createDirectories(tmp.resolve("home"))
    protected val config = Files.createDirectories(home.resolve(".config/anubis"))
    protected val key = config.resolve("toadie-report.key")
    protected val token = config.resolve("github.token")
    protected val stubBin = Files.createDirectories(tmp.resolve("stub-bin"))
    protected val callsFile = tmp.resolve("docker.calls")
    protected val outputs = mutableListOf<String>()

    protected val keyContent = "THE-KEY-CONTENT-NEVER-SHOWN"
    protected val tokenContent = "THE-TOKEN-CONTENT-NEVER-SHOWN"

    protected val variables = listOf(
        "ANUBIS_SCHEDULE_USER", "ANUBIS_SCHEDULE_TOADIE_URL", "ANUBIS_SCHEDULE_TOADIE_NETWORK", "ANUBIS_SCHEDULE_EVIDENCE_URL",
        "ANUBIS_SCHEDULE_FIRST_DELAY", "ANUBIS_SCHEDULE_INTERVAL", "ANUBIS_SCHEDULE_SWEEP_HOURS", "ANUBIS_SCHEDULE_HOST_TOADIE_KEY",
        "ANUBIS_SCHEDULE_HOST_GITHUB_TOKEN",
        "ANUBIS_SCHEDULE_VERSION", "ANUBIS_SCHEDULE_REVISION", "ANUBIS_SCHEDULE_DIRTY", "ANUBIS_STORE_PROJECT",
    )

    /** The release of this checkout (`version = "x.y.z"` of the root build script), the image's version label. */
    protected val version = Regex("""^version = "([^"]+)"$""", RegexOption.MULTILINE)
        .find(File(System.getProperty("repo.root"), "build.gradle.kts").readText())!!.groupValues[1]

    /** What the stub `git` says the checkout's HEAD is, unless a test says otherwise (`STUB_GIT_HEAD`). */
    protected val head = "0123456789abcdef0123456789abcdef01234567"

    init {
        write(key, keyContent)
        write(token, tokenContent)
        val docker = stubBin.resolve("docker")
        docker.writeText(dockerStub())
        docker.toFile().setExecutable(true)
        val git = stubBin.resolve("git")
        git.writeText(gitStub())
        git.toFile().setExecutable(true)
    }

    /** A stub `git` for the script's `git -C <root> rev-parse HEAD` and `status --porcelain`: a fixed commit, a clean tree. */
    protected fun gitStub(): String = """
        #!/bin/bash
        case " ${'$'}* " in
          *" rev-parse "*) echo "${'$'}{STUB_GIT_HEAD-$head}"; exit "${'$'}{STUB_GIT_EXIT:-0}" ;;
          *" status "*) printf '%s' "${'$'}{STUB_GIT_STATUS-}"; exit "${'$'}{STUB_GIT_STATUS_EXIT:-0}" ;;
        esac
        exit 1
    """.trimIndent() + "\n"

    @AfterTest
    fun `no output showed a file's content, and the temporary directory is removed`() {
        outputs.forEach {
            assertFalse(keyContent in it || tokenContent in it, "an output showed a credential")
        }
        tmp.toFile().deleteRecursively()
    }

    protected fun write(file: Path, content: String, mode: String = "rw-------") {
        file.writeText(content)
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode))
    }

    protected data class Result(val code: Int, val out: String, val err: String)

    /** One docker call: the arguments, and the variables the script gave it as `NAME=value` (`<unset>` for a name it did not set). */
    protected data class Call(val args: List<String>, val env: Map<String, String>) {
        val first get() = args.first()
        val isCompose get() = first == "compose"
        fun composeVerb(): String = args.drop(args.indexOf("-f") + 2).first()
        fun line() = args.joinToString(" ")
    }

    protected fun dockerStub(): String {
        val names = variables.joinToString(" ")
        return """
            #!/bin/bash
            printf '%s\037' "${'$'}@" >> "$callsFile"
            printf '\036' >> "$callsFile"
            for name in $names; do
              printf '%s=%s\037' "${'$'}name" "${'$'}{!name-<unset>}" >> "$callsFile"
            done
            printf '\n' >> "$callsFile"
            case "${'$'}1" in
              ps)
                case " ${'$'}* " in
                  *" --filter network="*) [ -z "${'$'}{STUB_TOADIE_IDS-toadiec1}" ] || echo "${'$'}{STUB_TOADIE_IDS-toadiec1}" ;;
                  *) [ -z "${'$'}{STUB_STORE-abc123}" ] || echo "${'$'}{STUB_STORE-abc123}" ;;
                esac
                ;;
              inspect)
                case "${'$'}*" in
                  *"{{.Image}}"*)
                    [ -z "${'$'}{STUB_IMAGE_ID-sha256:image123}" ] || echo "${'$'}{STUB_IMAGE_ID-sha256:image123}"
                    exit "${'$'}{STUB_IMAGE_ID_EXIT:-0}"
                    ;;
                  *".Config.Env"*)
                    printf '%b' "${'$'}{STUB_ENV-ANUBIS_TOADIE_URL=http://toadie-app:8081\nANUBIS_SWEEP_HOURS=24\n}"
                    exit "${'$'}{STUB_ENV_EXIT:-0}"
                    ;;
                  *) echo "${'$'}{STUB_TOADIE_NAMES-/toadie-app toadie-app app }" ;;
                esac
                ;;
              image)
                echo "${'$'}{STUB_IMAGE_LABELS-$head|false}"
                exit "${'$'}{STUB_IMAGE_LABELS_EXIT:-0}"
                ;;
              network)
                exit "${'$'}{STUB_NETWORK_EXIT:-0}"
                ;;
              build)
                echo "stub image build output"
                exit "${'$'}{STUB_IMAGE_BUILD_EXIT:-0}"
                ;;
              run)
                echo "stub run: ${'$'}*"
                exit "${'$'}{STUB_RUN_EXIT:-0}"
                ;;
              compose)
                for argument in "${'$'}@"; do
                  case "${'$'}argument" in
                    ps)
                      case " ${'$'}* " in
                        *" --status restarting "*)
                          [ "${'$'}{STUB_RESTARTING-0}" != 1 ] || echo "runner123"
                          exit "${'$'}{STUB_PS_Q_EXIT:-0}"
                          ;;
                        *" -q "*)
                          [ "${'$'}{STUB_RUNNING-1}" != 1 ] || echo "runner123"
                          exit "${'$'}{STUB_PS_Q_EXIT:-0}"
                          ;;
                        *) echo "stub compose ps" ;;
                      esac
                      exit 0
                      ;;
                    build) echo "stub build output"; exit "${'$'}{STUB_BUILD_EXIT:-0}" ;;
                    --images) echo "${'$'}{STUB_IMAGE-stub-runner-image}"; exit 0 ;;
                    printenv) echo "${'$'}{STUB_REPORT_URL-}"; exit 0 ;;
                    git) echo "${'$'}{STUB_GIT_IN_RUNNER-git version 2.43.0}"; exit "${'$'}{STUB_GIT_IN_RUNNER_EXIT:-0}" ;;
                    --version) echo "anubis 9.9.9"; exit 0 ;;
                    logs)
                      default_log="the runner's log line"
                      printf '%s\n' "${'$'}{STUB_LOGS-${'$'}default_log}"
                      exit "${'$'}{STUB_LOGS_EXIT:-0}"
                      ;;
                    /app/anubis-due)
                      while [ "${'$'}1" != /app/anubis-due ]; do shift; done
                      shift
                      echo "stub run: ${'$'}*"
                      exit "${'$'}{STUB_EXEC_EXIT:-0}"
                      ;;
                  esac
                done
                echo "stub compose output"
                ;;
            esac
            exit 0
        """.trimIndent() + "\n"
    }

    protected fun calls(): List<Call> = if (callsFile.exists()) {
        callsFile.readText().lines().filter { it.isNotEmpty() }.map { line ->
            val args = line.substringBefore('\u001e').split('\u001f').dropLast(1)
            val env = line.substringAfter('\u001e').split('\u001f').filter { it.isNotEmpty() }.associate {
                it.substringBefore('=') to it.substringAfter('=')
            }
            Call(args, env)
        }
    } else {
        emptyList()
    }

    protected fun id(flag: String): String {
        val process = ProcessBuilder("id", flag).start()
        return process.inputStream.readBytes().decodeToString().trim().also { process.waitFor() }
    }

    /** A PATH of the stub docker and, optionally, a stub `id`; the rest is the system's. */
    protected fun schedule(
        vararg args: String,
        extra: Map<String, String> = emptyMap(),
        path: String = "$stubBin:${System.getenv("PATH")}",
    ): Result {
        val out = tmp.resolve("out.txt").toFile()
        val err = tmp.resolve("err.txt").toFile()
        val process = ProcessBuilder("bash", "scripts/schedule.sh", *args).directory(repo).redirectOutput(out).redirectError(err).apply {
            environment().apply {
                keys.filter { it.startsWith("ANUBIS_") || it.startsWith("STUB_") }.forEach { remove(it) }
                put("HOME", home.toString())
                put("PATH", path)
                putAll(extra)
            }
        }.start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "schedule.sh ${args.toList()} did not finish")
        return Result(process.exitValue(), out.readText(), err.readText()).also { outputs += it.out + it.err }
    }

    protected fun assertRefused(result: Result, message: String) {
        assertEquals(1, result.code, result.out + result.err)
        assertEquals("schedule: $message\n", result.err)
        assertEquals("", result.out)
    }

    protected fun composeCalls() = calls().filter { it.isCompose }

    /** A throwaway: a project, a Toadie network, a store project and both files of its own (nothing real among them). */
    protected fun throwaway(): Map<String, String> {
        val other = Files.createDirectories(tmp.resolve("other"))
        if (!other.resolve("toadie.key").exists()) {
            write(other.resolve("toadie.key"), keyContent)
            write(other.resolve("github.token"), tokenContent)
        }
        return mapOf(
            "ANUBIS_SCHEDULE_PROJECT" to "anubis-check-schedule",
            "ANUBIS_SCHEDULE_TOADIE_NETWORK" to "anubis-check-toadie",
            "ANUBIS_SCHEDULE_TOADIE_KEY_FILE" to "${other.resolve("toadie.key")}",
            "ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE" to "${other.resolve("github.token")}",
            "ANUBIS_STORE_PROJECT" to "anubis-check",
        )
    }

    protected val project = "project anubis-check-schedule"
    protected val onlyDefault = "only anubis-schedule does"
    protected val realFiles = "may not use the real Toadie report key or the real GitHub token"
}
