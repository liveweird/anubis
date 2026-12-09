package ch.nokillswit.anubis.checks

/**
 * The functions of a TypeScript or JavaScript file, how many lines each spans and how many decisions it makes (DESIGN.md M2-6b), read
 * from the file's code alone ([ScriptCode.mask]: comments, strings, template text and regular expressions blanked) in one linear pass
 * ([FunctionScanner]). [ScriptComments], which reads the comments of one line, does not fit: this needs the strings and the lines
 * between, so the file is masked once instead.
 *
 * - A function starts at a `function` keyword (not after a `.`), at an `=>` (an arrow; it starts at the line of its parameters'
 *   `(`, or of its one parameter; `(a) => (b) => …` and `(a) => async (b): T => …` are one function, the first), or at a method
 *   `name(…)` (or `name<T>(…)`) with an optional `: type`, then a `{`, where the name is no keyword
 *   (`if`, `for`, `while`, `switch`, `catch`, `with`, `await`…). Its lines run from that first line to its end: the `}` that closes
 *   its block body; for an arrow with an expression body, the line where the brackets are back at the arrow's depth and the line
 *   ends without the next line going on with it (it starts with `.`, `?`, `:`, `&`, `|`, `-`, `/`, `%`, `instanceof`, `in`, `as` or
 *   `satisfies`, or the line ends with an operator), or a `,` or `;` there; a `function` with no body (an overload) ends at
 *   its `;` or its signature's line.
 * - A nested function is a function of its own and its lines are also in its parent's. The length is physical lines.
 * - The decisions are 1 for the function plus one for each `if`, `for`, `while`, `do`, `case`, `catch`, `&&`, `||`, `??` and
 *   ternary `?` (one not followed by `.`, `:`, `)`, `,` or `;`, which are an optional chain, an optional parameter or member),
 *   counted in the function's own body only. Not after a `.` (`promise.catch(…)` is a call).
 *
 * A function TYPE (`cb: (e: Event) => void`, `type F = (a: A) => void`, `x as () => void`, `Record<string, () => void>`) is
 * not an arrow: [ScriptTypes] says where a type is being read, and a `<…>` after a word that has a `>` and then a `(`, or that is in
 * a type, is skipped whole ([TypeArguments]); a `,` or `=>` in it is not seen.
 *
 * Known errors, accepted: a function type whose `=>` is not in what [ScriptTypes] reads as a type (a method's or a function's return
 * type: `foo(): () => void {`; an annotation in an object literal's call argument; type arguments over [TypeArguments.WINDOW]
 * characters) is read as an arrow; a method with a computed name (`[k](…) {`) is not seen; a method whose return type is a
 * function type is missed; `extends Mixin(Base) {` reads as a method named `Mixin`; `a<b>(c)` with no operator between is read as
 * type arguments (its decisions are lost); a line that starts with `*` or `+` ends an expression body before it (a generator method
 * `*foo() {` or a statement `+x` there; a multiplication continued on the next line is cut); an arrow's
 * parameters that are on several lines and are followed by a return type with a `,`, `;`, `{` or `=` start the arrow at the `=>`'s
 * line; a decision in the default value of a method's parameter is the enclosing function's; a `do { } while (…)` counts twice; a
 * `?` that ends a line (a ternary split after it) or starts an optional method (`foo?()`) is read as the other kind; a conditional
 * type's `?` counts; JSX text with `&&` counts; an expression body that is continued by a line that starts with `<`, `>`, `=`, `*` or
 * `+` is ended early; a ternary's `:` ends nothing, so an arrow in a ternary's branch runs to the end of the ternary.
 */
internal class ScriptFunctionScan private constructor(code: String) :
    FunctionScanner(code, code, AFTER_SIGNATURE, AFTER_EXPRESSION, DECISIONS) {
    /** The parenthesis that closed last and may be the parameters of a method or an arrow, and the depth it left. */
    private var after: Bracket? = null
    private var afterDepth = 0

    /** A `:` came after [after]: a return type, in which a `{` can be a type. */
    private var typed = false

    /** The identifier before the last `=` or `:` at each depth, which names an arrow assigned there. */
    private val labels = Labels()

    /** Where a type is being read: an `=>` there is a function type. */
    private val types = ScriptTypes(cur)

    override val inType: Boolean get() = types.inType

    /** The parameters stay a candidate for a method or an arrow through `{`, `:` and `=>`, and in a return type through anything else. */
    override fun before(c: Char) {
        types.tokenStart(c)
        if (after == null) return
        val stays = brackets.size >= afterDepth && when {
            c == '{' || c == ':' || cur.code.startsWith("=>", cur.at) -> true
            else -> typed && c != ';' && c != '='
        }
        if (!stays) after = null
    }

    override fun symbol(c: Char): Int {
        val used = super.symbol(c)
        if (c in CLOSERS) labels.drop(brackets.size)
        when (c) {
            in BRACKETS -> types.bracket(c, brackets.size)
            ';' -> types.equalsOrEnd(c)
            ',' -> types.comma()
        }
        if (c == ')') {
            after = lastClosed?.takeIf { it.open == '(' }
            afterDepth = brackets.size
            typed = false
        }
        return used
    }

    override fun word(word: String) {
        types.word(word)
        if (word == "function" && cur.lastChar != '.') begin("function", "", cur.line) else nameFunction(word, first = true)
    }

    override fun other(c: Char): Int = when {
        cur.code.startsWith("=>", cur.at) -> {
            if (!types.inType) arrow()
            2
        }
        LOGICAL.any { cur.code.startsWith(it, cur.at) } -> {
            decide()
            2
        }
        cur.code.startsWith("?.", cur.at) -> 2
        c == '?' -> {
            if (cur.charAt(cur.at + 1) !in NOT_TERNARY) {
                decide()
                types.question()
            }
            1
        }
        c == '=' || c == ':' -> {
            labelFrom(c)
            1
        }
        else -> 1
    }

    /** What a `=` or `:` that follows an identifier says: the name of an arrow that comes next; a `:` after parameters types them. */
    private fun labelFrom(c: Char) {
        val endsType = c == '=' && types.inType
        val assigns = cur.charAt(cur.at + 1) != '='
        if (c == ':') types.colon() else if (assigns && cur.code[maxOf(cur.at - 1, 0)] !in "=!<>") types.equalsOrEnd(c)
        if (c == ':' && after != null) typed = true
        if (cur.prevWord.isNotEmpty() && assigns && !endsType) labels.set(brackets.size, cur.prevWord)
    }

    private fun arrow() {
        val outer = top
        if (outer != null && outer.curries(brackets.size)) {
            outer.restart()
            after = null
            return
        }
        val parameters = after?.takeIf { afterDepth == brackets.size }
        val first = parameters?.line ?: if (cur.prevWord.isNotEmpty()) cur.prevWordLine else cur.line
        begin("arrow", labels.take(brackets.size), first, Phase.EXPRESSION)
        after = null
    }

    /**
     * A `{` is the body of the function whose parameters have closed, of an arrow whose expression has not begun, or of a method
     * (`name(…)` or `name(…): type` before it); after `:`, `|`, `&`, `<` or `,` it is a type or an object, never a body.
     */
    override fun brace() {
        val f = top
        val literal = cur.lastChar in TYPE_OPENERS
        when {
            literal -> Unit
            f?.hasParametersAt(brackets.size) == true -> enterBlock(f)
            f?.awaitsBody() == true -> enterBlock(f)
            else -> method()
        }
        if (!literal) after = null
        push('{')
    }

    private fun method() {
        val parameters = after ?: return
        if (parameters.name.isNotEmpty() && parameters.name !in NOT_METHODS && afterDepth == brackets.size) {
            enterBlock(begin("method", parameters.name, parameters.line))
        }
    }

    companion object {
        /** The functions of the TypeScript or JavaScript file [text]. */
        fun find(text: String): List<FunctionSpan> = ScriptFunctionScan(ScriptCode.mask(text)).scan()

        private const val CLOSERS = ")]}"
        private const val BRACKETS = "([{)]}"
        private val LOGICAL = listOf("&&", "||", "??")
        private const val NOT_TERNARY = ".:),;"
        private const val TYPE_OPENERS = ":|&<,"
        private val NOT_METHODS = setOf(
            "if", "for", "while", "switch", "catch", "function", "with", "await", "return", "typeof", "new", "delete", "void", "throw",
            "yield",
        )
        private val DECISIONS = setOf("if", "for", "while", "do", "case", "catch")
        private val AFTER_SIGNATURE = Continuation("{:", emptySet())
        private val AFTER_EXPRESSION = Continuation(".?:&|-/%", setOf("instanceof", "in", "as", "satisfies"))
    }
}

/** The names that stand before a `=` or a `:`, one per bracket depth; a closing bracket forgets the depths it leaves. */
private class Labels {
    private val names = ArrayList<String>()

    fun set(depth: Int, name: String) {
        drop(depth)
        while (names.size <= depth) names += ""
        names[depth] = name
    }

    /** The name at [depth], once: an arrow takes it. */
    fun take(depth: Int): String {
        val name = names.getOrNull(depth) ?: ""
        if (depth < names.size) names[depth] = ""
        return name
    }

    /** Forgets every name deeper than [depth]. */
    fun drop(depth: Int) {
        while (names.size > depth + 1) names.removeAt(names.lastIndex)
    }
}
