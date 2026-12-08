package ch.nokillswit.anubis

import kotlin.system.exitProcess

/**
 * Rewrites the golden measurements (`fixtures/README.md`): `./gradlew :core:updateGoldens` rewrites every golden file,
 * `--args="<check>/<repo> ..."` adds or rewrites those, and the report says which files were unchanged, updated or added. Review the
 * diff before committing it.
 * The work is [Goldens.update]; this is only the command line.
 */
fun main(args: Array<String>) {
    try {
        Goldens.update(Goldens.root, args.toList()).forEach(::println)
    } catch (refused: IllegalArgumentException) {
        System.err.println("updateGoldens: ${refused.message}")
        exitProcess(2)
    }
}
