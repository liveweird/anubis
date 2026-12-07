package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.manifest.ManifestException
import ch.nokillswit.anubis.manifest.Targets
import ch.nokillswit.anubis.model.RepoRef
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.NullableOption
import com.github.ajalt.clikt.parameters.options.RawOption
import com.github.ajalt.clikt.parameters.options.convert
import java.nio.file.Path

/** Builds what a command runs with; a refusal (an unreadable token or key file) is an `ERROR`: nothing could be measured. */
internal fun <T> setUp(build: () -> T): T = try {
    build()
} catch (e: IllegalArgumentException) {
    throw CliktError("anubis: ${e.message}", e, statusCode = ExitCode.ERROR)
}

/** `--repo`: a local path or a repository URL. */
internal fun RawOption.repoRef(): NullableOption<RepoRef, RepoRef> = convert { address ->
    try {
        RepoRef.of(address)
    } catch (e: IllegalArgumentException) {
        fail("${e.message}")
    }
}

/** The repos of a sweep (`--all`): [file], or the built-in list; a file that cannot be used is a usage error naming it. */
internal fun sweepTargets(file: Path?): List<RepoRef> = try {
    if (file == null) Targets.builtIn() else Targets.fromFile(file)
} catch (expected: ManifestException) {
    throw UsageError(expected.message)
}
