package ch.nokillswit.anubis.cli

import java.nio.file.Path

/** The production environment with its GitHub token file at [tokenFile] and every other place the built-in one (no `ANUBIS_*`). */
internal fun productionWithToken(tokenFile: Path): Environment =
    Environment.production(mapOf(Places.GITHUB_TOKEN_FILE to tokenFile.toString()))
