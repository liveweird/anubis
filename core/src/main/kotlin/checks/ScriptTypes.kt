package ch.nokillswit.anubis.checks

/** What a `{` that comes next at a bracket level is the body of, when a word before it said so. */
private enum class Body { NONE, INTERFACE, CLASS }

/** One level of brackets: [type] when everything in it is a type, [colon] when a `:` in it (apart from a ternary's) annotates. */
private class Level(val type: Boolean, val colon: Boolean) {
    /** A type annotation or cast is being read here: from its `:` or `as` up to the `=`, `;` or `,` that ends it. */
    var annotating = false

    /** A `type` alias is being read here: its whole statement is a type. */
    var alias = false

    /** A `const`, `let` or `var` declaration is being read here, so that a `:` annotates the name. */
    var binding = false

    /** The ternary `?` that have not met their `:`. */
    var ternary = 0
    var body = Body.NONE

    val inType: Boolean get() = type || annotating || alias
}

/**
 * Where [ScriptFunctionScan] is in a TypeScript file's types (DESIGN.md M2-6b), because an `=>` there is a function TYPE
 * (`cb: (e: Event) => void`), not an arrow function, and a scanner that began a function at it would end it far from there. No type
 * is parsed: it tracks, per bracket level, whether a type is being read and where it ends.
 *
 * A type is read from
 * - a `:` that annotates: in a parameter list or a class body, after a `const`/`let`/`var`, in a type's own brackets, but not a
 *   ternary's `:`, not an object literal's key and not a return type (a `:` right after a `)`: `(x): T => …` is an arrow);
 * - `as` and `satisfies`;
 * - `type` followed by an identifier, up to a `;` or the next statement's keyword at the start of a line;
 * - the `{` of an `interface`, and every bracket opened inside a type;
 *
 * up to the `=` (not `==`, `=>`), `;` or `,` at its level (a `<…>` in it is skipped as a [TypeArguments], so the `,` in
 * `Record<string, X>` is not seen), the end of its bracket, or a line that starts with a word where the line before it ended a type.
 * Known errors, accepted: a type that continues on a line that starts with a word other than [TYPE_WORDS]; a `?` in a conditional
 * type counts as a ternary; the return type of a method or function is not a type here (a function type there is an arrow); a `:`
 * in a call's arguments that is no ternary's and no label's reads as an annotation.
 */
internal class ScriptTypes(private val cur: Cursor) {
    private val levels = arrayListOf(Level(type = false, colon = false))
    private val level: Level get() = levels.last()

    /** Whether the code at the cursor is a type. */
    val inType: Boolean get() = level.inType

    /** A word at the cursor starts a declaration or a cast. */
    fun word(word: String) {
        when (word) {
            "const", "let", "var" -> level.binding = true
            "interface" -> level.body = Body.INTERFACE
            "class" -> level.body = Body.CLASS
            "as", "satisfies" -> level.annotating = true
            "type" -> if (cur.lastChar != '.' && cur.identifierAfter(cur.at + word.length)) level.alias = true
        }
    }

    /** A token begins at the cursor: a line that starts with a word may end the type before it. */
    fun tokenStart(c: Char) {
        val reading = level.annotating || level.alias
        if (!reading || cur.lastLine >= cur.line || !isWordStart(c)) return
        val word = cur.code.substring(cur.at, cur.wordEnd())
        if (word in STATEMENTS || (!level.alias && endsType(word))) {
            level.annotating = false
            level.alias = false
        }
    }

    /** Whether the line before ended a type and [word], which starts this one, does not go on with it. */
    private fun endsType(word: String) = (isWordPart(cur.lastChar) || cur.lastChar in TYPE_ENDS) && word !in TYPE_WORDS

    /** A bracket [c] was opened (its level is new) or closed (back to [depth] open brackets, the levels it left are gone). */
    fun bracket(c: Char, depth: Int) {
        if (c in OPENERS) {
            levels += newLevel(c)
        } else {
            while (levels.size > depth + 1) levels.removeAt(levels.lastIndex)
        }
    }

    private fun newLevel(c: Char): Level {
        val parent = level
        val child = when {
            parent.inType -> Level(type = true, colon = false)
            c == '{' && parent.body == Body.INTERFACE -> Level(type = true, colon = false)
            c == '{' && parent.body == Body.CLASS -> Level(type = false, colon = true)
            else -> Level(type = false, colon = c == '(')
        }
        if (c == '{') parent.body = Body.NONE
        return child
    }

    /** A `?` that is a ternary's. */
    fun question() {
        level.ternary++
    }

    /** A `:`: a ternary's, a return type's or an annotation's. */
    fun colon() {
        val here = level
        when {
            here.ternary > 0 -> here.ternary--
            cur.lastChar == ')' && !here.type -> Unit
            here.type || here.colon || here.binding -> here.annotating = true
        }
    }

    /** A `=` (not part of `==`, `=>`, `<=`…) ends an annotation and a declaration's name; a `;` ends them and the statement. */
    fun equalsOrEnd(c: Char) {
        val here = level
        here.annotating = false
        here.binding = false
        if (c == ';') {
            here.alias = false
            here.ternary = 0
        }
    }

    /** A `,` ends an annotation (not an alias, which is the whole statement). */
    fun comma() {
        level.annotating = false
    }
}

private const val OPENERS = "([{"
private const val TYPE_ENDS = ">])'\"`"
private val TYPE_WORDS = setOf("extends", "keyof", "typeof", "infer", "is", "in", "as", "readonly", "unique", "asserts", "satisfies")
private val STATEMENTS = setOf(
    "const", "let", "var", "function", "class", "export", "import", "interface", "enum", "type", "declare", "return", "if",
    "for", "while", "switch", "throw", "try", "do",
)
