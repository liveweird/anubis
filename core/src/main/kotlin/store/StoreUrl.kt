package ch.nokillswit.anubis.store

/**
 * Where the store is: a Postgres on this machine, `jdbc:postgresql://localhost:PORT/DATABASE`, the form every Postgres tool
 * knows. Credentials, options (`?`, `;`) and other hosts are refused, so a store URL can never carry a password into a log line:
 * the user is always `anubis` and the password comes from a 0600 file.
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

        /** [raw] as a store URL; anything else is refused with an [IllegalArgumentException]. */
        fun parse(raw: String): StoreUrl {
            val match = requireNotNull(PATTERN.matchEntire(raw.trim())) {
                "the store URL must be jdbc:postgresql://localhost:PORT/DATABASE (or 127.0.0.1), without credentials or options"
            }
            val (host, port, database) = match.destructured
            require(port.toInt() in 1..MAX_PORT) { "the store URL's port must be 1-$MAX_PORT" }
            return StoreUrl("jdbc:postgresql://${host.lowercase()}:${port.toInt()}/$database")
        }
    }
}
