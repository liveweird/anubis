package ch.nokillswit.anubis.checks

/** The three families of suppression the `suppressions` check counts; [measurement] is the name of the count of each. */
internal enum class SuppressionKind(val measurement: String) {
    /** A Kotlin `@Suppress` or `@SuppressWarnings`. */
    KOTLIN("kotlin_suppress"),

    /** An ESLint `eslint-disable`, `eslint-disable-line` or `eslint-disable-next-line` comment. */
    ESLINT("eslint_disable"),

    /** A TypeScript `@ts-expect-error`, `@ts-ignore` or `@ts-nocheck` comment. */
    TS("ts_directive"),
}

/**
 * One suppression in a source file: its 1-based [line], its [kind], the [text] shown for it (one line, [Suppression.shown]) and
 * whether a comment [justified] it, that is, says why it is there.
 */
internal data class Suppression(val line: Int, val kind: SuppressionKind, val text: String, val justified: Boolean) {
    companion object {
        /** The longest text shown for a suppression: it is a finding's message, not the file. */
        const val MAX_TEXT_CHARS = 100

        /** [text] trimmed, cut to [MAX_TEXT_CHARS] and on one line: every whitespace and control character becomes a space. */
        fun shown(text: String): String {
            val cut = text.trim().take(MAX_TEXT_CHARS)
            return buildString(cut.length) { for (c in cut) append(if (c.isWhitespace() || c.isISOControl()) ' ' else c) }
        }
    }
}
