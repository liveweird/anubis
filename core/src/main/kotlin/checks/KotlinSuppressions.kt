package ch.nokillswit.anubis.checks

/**
 * The suppressions of a Kotlin file: every `@Suppress` and `@SuppressWarnings` in code (a mention in a comment, a string, a raw
 * string or a backtick name is none), one per annotation however many rules it names. It is justified when a comment says why:
 * on the annotation's line, or alone on the line directly above or below it.
 *
 * Known errors, accepted: `@[Inject Suppress("x")]` is missed (only the first name of a bracket list is read), and a comment on
 * a later line of an annotation that spans several lines is not seen.
 */
internal object KotlinSuppressions {
    fun find(text: String): List<Suppression> {
        val lexing = KotlinLexer(text).lex()
        return lexing.annotations.map {
            Suppression(it.line, SuppressionKind.KOTLIN, Suppression.shown(it.text), explained(lexing, it.line))
        }
    }

    private fun explained(lexing: KotlinLexing, line: Int): Boolean =
        lexing.hasComment(line) || commentOnly(lexing, line - 1) || commentOnly(lexing, line + 1)

    private fun commentOnly(lexing: KotlinLexing, line: Int): Boolean = lexing.hasComment(line) && !lexing.hasCode(line)
}
