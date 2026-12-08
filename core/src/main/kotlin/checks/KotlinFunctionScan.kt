package ch.nokillswit.anubis.checks

/**
 * The functions of a Kotlin file, how many lines each spans and how many decisions it makes (DESIGN.md M2-6b), read from the file's
 * code alone ([KotlinLexing.code]: comments, strings, character literals and the `${` of templates blanked, backtick names kept as
 * one word) in one linear pass ([FunctionScanner]).
 *
 * - A function starts at a `fun` keyword (not `fun interface`, which declares an interface) and spans its lines from the `fun`'s
 *   line to its end: the line of the `}` that closes its block body; for an expression body (`= …`) the line where the expression
 *   ends, which is where the brackets of the file are back at the `fun`'s depth and the line ends without the next line going on
 *   with it (it starts with `.`, `?.`, `?:`, `&&`, `||`, `else`, `catch`, `finally` or `as`, or the line ends with an operator); a
 *   function with neither (an abstract or interface member) ends with its signature. Annotations, modifiers and comments above the
 *   `fun` are not counted.
 * - A local function is a function of its own and its lines are also in its parent's, as detekt's `LongMethod` counts them. A
 *   lambda is not a function. The length is physical lines, blank and comment lines among them, which is stricter than detekt's.
 * - The decisions are 1 for the function plus one for each `if`, `for`, `while`, `do`, `catch`, `&&`, `||`, `?:` and each entry of
 *   a `when` (an `->` directly inside the braces of a `when`, not `else ->`), counted in the function's own body only: a nested
 *   function's go to it. Not after a `.` (`flow.catch { }` is a call).
 *
 * Known errors, accepted: a `do { } while (…)` counts twice; a function type as the receiver of a function
 * (`fun ((Int) -> Int).twice()`) ends its parameters at the receiver's `)`, so a line break before its `{` ends it early; type
 * arguments are skipped whole only when a `(` follows them at once (`mapOf<String, Int>(…)`, [TypeArguments]), so a `,` in other
 * ones (`fun f() = x as Map<String, Int>` and more on the next line) ends an expression body, and `a<b>(c)` is read as type
 * arguments; a `when` entry whose
 * condition holds a `->` outside brackets (a function type after `is`) counts twice; a backtick name is read as one word, so
 * one with a `{` or a keyword in it is fine, but its text in a finding is the file's.
 */
internal class KotlinFunctionScan private constructor(code: String, original: String) :
    FunctionScanner(code, original, AFTER_SIGNATURE, AFTER_EXPRESSION, DECISIONS) {
    private var pendingWhen = -1

    override fun word(word: String) {
        when (word) {
            "fun" -> if (!cur.wordAfter(cur.at + word.length, "interface")) begin("fun", "", cur.line)
            "when" -> pendingWhen = brackets.size
            else -> nameFunction(word)
        }
    }

    override fun other(c: Char): Int = when {
        DECIDING.any { cur.code.startsWith(it, cur.at) } -> {
            decide()
            PAIR
        }
        cur.code.startsWith("->", cur.at) -> {
            if (cur.prevWord != "else" && brackets.lastOrNull()?.isWhen == true) decide()
            PAIR
        }
        c == '=' -> {
            top?.let { if (it.hasParametersAt(brackets.size)) it.phase = Phase.EXPRESSION }
            1
        }
        else -> 1
    }

    /** A `{` starts the body of the function whose parameters have closed; one after a `when` and its subject is that block's. */
    override fun brace() {
        top?.let { if (it.hasParametersAt(brackets.size)) enterBlock(it) }
        val isWhen = pendingWhen == brackets.size
        if (isWhen) pendingWhen = -1
        push('{', isWhen)
    }

    companion object {
        /** The functions of the Kotlin file [text]. */
        fun find(text: String): List<FunctionSpan> = KotlinFunctionScan(KotlinLexer(text).lex().code(), text).scan()

        private const val PAIR = 2
        private val DECIDING = listOf("&&", "||", "?:")
        private val DECISIONS = setOf("if", "for", "while", "do", "catch")
        private val AFTER_SIGNATURE = Continuation("{=:", setOf("where"))
        private val AFTER_EXPRESSION = Continuation(".?&|", setOf("else", "catch", "finally", "as"))
    }
}
