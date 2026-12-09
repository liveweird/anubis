package ch.nokillswit.anubis.cli

import java.nio.file.Path

/**
 * The production environment with its GitHub token file at [tokenFile]. The store, Toadie, the Toadie key and the workspace are the guard's
 * (the Test task's `ANUBIS_*` places: an address nothing listens on, paths that do not exist), never the built-in ones: a test that goes
 * wrong must not reach the user's real stacks or files.
 */
internal fun productionWithToken(tokenFile: Path): Environment {
    val guarded = listOf(Places.STORE_URL, Places.TOADIE_URL, Places.TOADIE_KEY_FILE, Places.WORKSPACE)
        .associateWith { requireNotNull(System.getenv(it)) { "the Test task sets $it" } }
    return Environment.production(guarded + mapOf(Places.GITHUB_TOKEN_FILE to tokenFile.toString()))
}
