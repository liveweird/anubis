package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.manifest.ManifestException
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.manifest.PackValidator
import ch.nokillswit.anubis.manifest.Targets
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreUrl
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.NullableOption
import com.github.ajalt.clikt.parameters.options.RawOption
import com.github.ajalt.clikt.parameters.options.convert
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path

/** Builds what a command runs with; a refusal (an unreadable token or key file) is an `ERROR`: nothing could be measured. */
internal fun <T> setUp(build: () -> T): T = try {
    build()
} catch (e: IllegalArgumentException) {
    throw CliktError("anubis: ${e.message}", e, statusCode = ExitCode.ERROR)
}

/** A store call whose [StoreException] is an `ERROR` that names the store: one line, never a password (`PostgresStore` keeps it out). */
internal fun <T> fromStore(call: () -> T): T = try {
    call()
} catch (e: StoreException) {
    throw CliktError("anubis: store: ${e.message}", e, statusCode = ExitCode.ERROR)
}

/** The store of the flag, else of the environment's places; a wrong environment is an `ERROR` ([setUp]). */
internal fun Environment.storeAt(url: StoreUrl?): Store = stacks.store(url ?: setUp { stacks.places() }.storeUrl)

/** `--pack`: a pack id with its version, for example `tests.v1`. */
internal fun RawOption.packId(): NullableOption<PackId, PackId> = convert { id ->
    PackId.parse(id) ?: fail("'$id' is not a pack id: a lowercase letter or digit, then up to 63 of a-z 0-9 . _ -")
}

/** `--store-url`: the history store on this machine; only the environment (`ANUBIS_STORE_URL`) may name a compose service. */
internal fun RawOption.storeUrl(): NullableOption<StoreUrl, StoreUrl> = convert { raw ->
    try {
        StoreUrl.parse(raw)
    } catch (e: IllegalArgumentException) {
        fail("${e.message}")
    }
}

/** A number as a person reads it: `27`, `12.5`, never `27.0`. */
internal fun Double.plain(): String = BigDecimal.valueOf(this).stripTrailingZeros().toPlainString()

/** A number that may be missing, as a person reads it: `none` for no value. */
internal fun Double?.plainOrNone(): String = if (this == null) "none" else plain()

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

/** The packs in [dir] (`--packs`): a directory of manifests that [PackValidator] finds valid against [checks]; else a usage error. */
internal fun validPacks(dir: Path, checks: List<Check>): List<Pack> {
    if (!Files.isDirectory(dir)) throw UsageError("--packs $dir is not a directory")
    val packs = PackManifests.fromDirectory(dir.toRealPath())
    val problems = PackValidator.problems(packs, checks)
    if (problems.isNotEmpty()) throw UsageError("the packs in $dir are not valid:\n${problems.joinToString("\n")}")
    return packs.packs
}
