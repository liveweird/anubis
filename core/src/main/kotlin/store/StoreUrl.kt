package ch.nokillswit.anubis.store

/**
 * Where the store is: a Postgres on this machine, `jdbc:postgresql://localhost:PORT/DATABASE`, the form every Postgres tool
 * knows. Credentials, options (`?`, `;`) and other hosts are refused, so a store URL can never carry a password into a log line:
 * the user is chosen by the caller (the store's owner `anubis` for [PostgresStore], the SELECT-only `anubis_report` for
 * [PostgresHistory]) and the password is handed over separately, never in the URL. The report app, inside the compose network, reaches the
 * store by its service name: [onComposeNetwork] also admits one single-label host (and nothing else changes); [parse], the one the
 * CLI uses, stays loopback-only.
 */
@JvmInline
value class StoreUrl private constructor(private val address: String) {
    /** The address as pgjdbc (Flyway's connection) takes it, without options. */
    val jdbc: String get() = address

    /** The same address for the R2DBC driver. */
    val r2dbc: String get() = "r2dbc:" + address.removePrefix("jdbc:")

    override fun toString(): String = address

    companion object {
        /** The store `scripts/store.sh` starts: 5441 is outside the family's 5432-5440. */
        val DEFAULT = StoreUrl("jdbc:postgresql://127.0.0.1:5441/anubis")

        private const val MAX_PORT = 65_535
        private val PATTERN =
            Regex("^jdbc:postgresql://(localhost|127\\.0\\.0\\.1):([0-9]{1,5})/([A-Za-z0-9_]{1,63})$", RegexOption.IGNORE_CASE)
        private val COMPOSE_PATTERN = Regex(
            "^jdbc:postgresql://(localhost|127\\.0\\.0\\.1|[a-z][a-z0-9-]{0,62}):([0-9]{1,5})/([A-Za-z0-9_]{1,63})$",
            RegexOption.IGNORE_CASE,
        )

        /** [raw] as a store URL; anything else is refused with an [IllegalArgumentException]. */
        fun parse(raw: String): StoreUrl = parseWith(
            raw,
            PATTERN,
            "the store URL must be jdbc:postgresql://localhost:PORT/DATABASE (or 127.0.0.1), without credentials or options",
        )

        /**
         * [raw] as a store URL for a service on the compose network: as [parse], and the host may also be one single DNS label
         * (`postgres`, `anubis-store`), never a dotted name.
         */
        fun onComposeNetwork(raw: String): StoreUrl = parseWith(
            raw,
            COMPOSE_PATTERN,
            "the store URL must be jdbc:postgresql://HOST:PORT/DATABASE, HOST one name without dots (or localhost, 127.0.0.1), " +
                "without credentials or options",
        )

        private fun parseWith(raw: String, pattern: Regex, refusal: String): StoreUrl {
            val match = requireNotNull(pattern.matchEntire(raw.trim())) { refusal }
            val (host, port, database) = match.destructured
            require(port.toInt() in 1..MAX_PORT) { "the store URL's port must be 1-$MAX_PORT" }
            return StoreUrl("jdbc:postgresql://${host.lowercase()}:${port.toInt()}/$database")
        }
    }
}
