package ch.nokillswit.anubis.checks

/** What the substitution of a word gave: its text, or the reason it cannot be known. */
internal sealed interface Expansion {
    /** The word with its build arguments substituted; [emptied] when one of them stood for an empty string. */
    data class Text(val text: String, val emptied: Boolean) : Expansion

    data class Refused(val reason: String) : Expansion
}

/**
 * The build arguments a Dockerfile declares before its first `FROM`, and the substitution of them in a word (`$X`, `${X}`,
 * `${X:-default}`, `${X-default}`), in BuildKit's order: a default is expanded against the arguments declared before it, an
 * argument with no default (or one that is not known) has no value, `:-` takes its default when the argument is unset OR empty and
 * `-` only when it is unset. No default is expanded further: its `$` stays and the reference is an expression.
 *
 * Bounded and linear: a word or a value over [MAX_WORD] characters is refused before anything reads it, a substitution stops once
 * its result passes the bound, and the scanner never looks twice at a character it consumed (no regex).
 */
internal class BuildArgs {
    /** An argument's state: a value (maybe empty), none, or none because its default could not be known. */
    private sealed interface Arg {
        data class Value(val text: String) : Arg

        /** A value that cannot be known; [unset] when the argument is declared with no default, which a fallback stands in for. */
        data class Unknown(val reason: String, val unset: Boolean = false) : Arg
    }

    /** A `$` that starts a variable: its [name], its [default] (`${NAME:-default}`; [colon]: empty counts as unset), where it [end]s. */
    private data class Variable(val name: String, val default: String?, val colon: Boolean, val end: Int)

    private val args = HashMap<String, Arg>()

    /** `NAME=default` gives NAME a default, a bare `NAME` declares one with none (and keeps an earlier default). */
    fun declare(word: String) {
        val name = word.substringBefore('=')
        if (!NAME.matches(name)) return
        if ('=' in word) {
            args[name] = default(name, word.substringAfter('=').trim('"', '\''))
        } else {
            args.putIfAbsent(name, noDefault(name))
        }
    }

    private fun default(name: String, written: String): Arg {
        if (written.length > MAX_WORD) return Arg.Unknown("the build argument $name is over 1 KiB")
        return when (val value = expand(written)) {
            is Expansion.Text -> Arg.Value(value.text)
            is Expansion.Refused -> Arg.Unknown(value.reason)
        }
    }

    /** [word] with its variables substituted; the caller has checked it is no longer than [MAX_WORD]. */
    fun expand(word: String): Expansion {
        val out = StringBuilder()
        var emptied = false
        var refusal: Expansion.Refused? = null
        var at = 0
        val lastClose = word.lastIndexOf('}')
        while (refusal == null && at < word.length) {
            val variable = if (word[at] == '$') variable(word, at, lastClose) else null
            if (variable == null) {
                out.append(word[at++])
                continue
            }
            when (val value = value(variable)) {
                is Expansion.Refused -> refusal = value
                is Expansion.Text -> {
                    if (value.text.isEmpty()) emptied = true
                    out.append(value.text)
                    at = variable.end
                    if (out.length > MAX_WORD) refusal = Expansion.Refused(OVER_BOUND)
                }
            }
        }
        return refusal ?: Expansion.Text(out.toString(), emptied)
    }

    /** What [variable] stands for: its argument's value, its default, or the reason there is neither. */
    private fun value(variable: Variable): Expansion {
        val arg = args[variable.name]
        val set = (arg as? Arg.Value)?.text
        val fallback = variable.default
        return when {
            // A value that cannot be known is no unset one: a fallback would measure an image BuildKit may never use.
            arg is Arg.Unknown && !arg.unset -> Expansion.Refused(arg.reason)
            fallback != null && (set == null || (variable.colon && set.isEmpty())) -> Expansion.Text(fallback, emptied = false)
            set != null -> Expansion.Text(set, emptied = false)
            else -> Expansion.Refused(noDefault(variable.name).reason)
        }
    }

    /** The variable that starts at the `$` at [at], or null when it is no variable (the `$` stays as it is). */
    private fun variable(word: String, at: Int, lastClose: Int): Variable? {
        val braced = word.getOrNull(at + 1) == '{'
        val nameStart = at + if (braced) 2 else 1
        val nameEnd = nameEnd(word, nameStart)
        val name = word.substring(nameStart, nameEnd)
        return when {
            name.isEmpty() -> null
            !braced -> Variable(name, null, colon = false, end = nameEnd)
            word.getOrNull(nameEnd) == '}' -> Variable(name, null, colon = false, end = nameEnd + 1)
            else -> withDefault(word, name, nameEnd, lastClose)
        }
    }

    /** `${NAME:-default}` or `${NAME-default}` whose name ends at [nameEnd]; null when it is neither, or has no closing brace. */
    private fun withDefault(word: String, name: String, nameEnd: Int, lastClose: Int): Variable? {
        val colon = word.startsWith(":-", nameEnd)
        val from = nameEnd + if (colon) 2 else 1
        if (!colon && word.getOrNull(nameEnd) != '-') return null
        // A brace after [from] exists only up to the last one in the word: no search for a brace that is not there.
        val close = if (from <= lastClose) word.indexOf('}', from) else -1
        return if (close < 0) null else Variable(name, word.substring(from, close), colon, close + 1)
    }

    /** The index after the name that starts at [from] (the same index when none does): `[A-Za-z_][A-Za-z0-9_]*`. */
    private fun nameEnd(word: String, from: Int): Int {
        if (from >= word.length || word[from] in '0'..'9' || !isNameChar(word[from])) return from
        var at = from + 1
        while (at < word.length && isNameChar(word[at])) at++
        return at
    }

    private fun isNameChar(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'

    private fun noDefault(name: String) = Arg.Unknown("the build argument $name has no default", unset = true)

    companion object {
        /** The longest word or value read: a reference is a few dozen characters, so 1 KiB is generous. */
        const val MAX_WORD = 1024

        /** The reason a word, a value or a substitution over [MAX_WORD] gives. */
        const val OVER_BOUND = "the reference is over 1 KiB"

        private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    }
}
