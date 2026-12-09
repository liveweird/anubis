package ch.nokillswit.anubis.checks

/**
 * One function a scanner found: its [kind] (`fun`, `function`, `method`, `arrow`), its [name] (empty when it has none), the lines it
 * spans and its [decisions] (the cyclomatic count: 1 and one for each branch of its own body, never of a function nested in it).
 */
internal class FunctionSpan(val kind: String, val name: String, val firstLine: Int, val lastLine: Int, val decisions: Int) {
    val lines: Int get() = lastLine - firstLine + 1

    val label: String get() = if (name.isEmpty()) kind else "$kind $name"
}

/** Where a function is: reading its signature, inside a body in braces, or inside an expression body. */
internal enum class Phase { SIGNATURE, BLOCK, EXPRESSION }

/**
 * What the expression body of an arrow has held so far at its own bracket depth, to tell the parameters of a curried arrow
 * (`(a) => async (b): T => …`): nothing yet, `async`, the parameters (a name or a bracket), their return type, or something else.
 */
internal enum class Shape {
    START,
    ASYNC,
    PARAMS,
    RETURN,
    DEAD,
    ;

    /** The shape after a token: [word] when it is a word, else the symbol [c]. */
    fun next(word: String?, c: Char): Shape = when (this) {
        START -> if (word == "async") ASYNC else if (word != null || c == '(') PARAMS else DEAD
        ASYNC -> if (word != null || c == '(') PARAMS else DEAD
        PARAMS -> if (c == ':') RETURN else DEAD
        RETURN -> RETURN
        DEAD -> DEAD
    }
}

/** A function that has begun and not yet ended, at bracket [depth] of the file. */
internal class OpenFunction(
    val kind: String,
    var name: String,
    val firstLine: Int,
    val depth: Int,
    var phase: Phase,
) {
    var decisions = 1

    /** The first bracket after the keyword has opened: the name is whatever was read before it. */
    var named = false
    var sawParams = false

    /** In a block body: the depth inside its braces. */
    var bodyDepth = 0

    /** In an expression body: something other than blanks has come after the `=` or `=>`. */
    var started = false

    /** In an expression body: what the tokens after the `=` or `=>` at its own bracket depth (a bracket is one) make. */
    private var shape = Shape.START

    /** The `=>` of a curried arrow that came next has restarted the expression: that token itself is not counted in it. */
    private var restarted = false

    /** Counts a token of the expression, a [word] or the symbol [c], one at the function's own depth when [atDepth]. */
    fun count(atDepth: Boolean, word: String?, c: Char) {
        if (restarted) {
            restarted = false
            return
        }
        started = true
        if (atDepth) shape = shape.next(word, c)
    }

    /** The expression starts over, with the body of the arrow that follows (`(a) => (b) => …`: one function). */
    fun restart() {
        started = false
        shape = Shape.START
        restarted = true
    }

    /** A line ended where the function could end: it does, unless the next token goes on with it. */
    var pending = false

    /** Whether it is reading its signature, at [depth], before its first bracket: the words there are its name. */
    fun isNamingAt(depth: Int): Boolean = phase == Phase.SIGNATURE && this.depth == depth && !named

    /** Whether its parameters have closed and it is at [depth]: a `{` starts its body, an `=` its expression. */
    fun hasParametersAt(depth: Int): Boolean = phase == Phase.SIGNATURE && sawParams && this.depth == depth

    /** Whether it is an arrow at [depth] whose expression body so far is only parameters: the arrow that is next is its body. */
    fun curries(depth: Int): Boolean =
        kind == "arrow" && phase == Phase.EXPRESSION && this.depth == depth && (shape == Shape.PARAMS || shape == Shape.RETURN)

    /** Whether its expression body has not begun (so nothing, no bracket, has come since its `=>`): a `{` is its block body. */
    fun awaitsBody(): Boolean = phase == Phase.EXPRESSION && !started

    /** Whether the bracket about to close, when [size] are open, is the one that holds its parameters. */
    fun readsParametersAt(size: Int): Boolean = phase == Phase.SIGNATURE && depth + 1 == size

    /** Whether the closing brace that leaves [size] brackets open is its own. */
    fun closesWith(size: Int): Boolean = phase == Phase.BLOCK && bodyDepth == size + 1
}

/** A bracket that is open: the [open] character, whether it is a `when` block's brace, the word before it and its [line]. */
internal class Bracket(val open: Char, val isWhen: Boolean, val name: String, val line: Int)

/** What a line may start with, as a character or a word, when the function it follows goes on. */
internal class Continuation(val chars: String, val words: Set<String>)

internal fun isWordPart(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '$'

/** Whether an identifier or a keyword can start with [c]. */
internal fun isWordStart(c: Char): Boolean = c.isLetter() || c == '_' || c == '$'

/** Where the scan of a file is: the offset, its line, the last token and the word before it. */
internal class Cursor(val code: String) {
    var at = 0
    var line = 1
    var lastAt = -1
    var lastLine = 1
    var prevWord = ""
    var prevWordLine = 1

    /** The last character of the last token, or a line break before the first one. */
    val lastChar: Char get() = if (lastAt < 0) '\n' else code[lastAt]

    fun wordEnd(): Int {
        var end = at + 1
        while (end < code.length && isWordPart(code[end])) end++
        return end
    }

    /** Whether the word [word] starts at [from] after blanks, and is a whole word. */
    fun wordAfter(from: Int, word: String): Boolean {
        var i = from
        while (i < code.length && code[i].isWhitespace()) i++
        return code.startsWith(word, i) && (i + word.length >= code.length || !isWordPart(code[i + word.length]))
    }

    /** The character at [i], or a blank past the end of the text. */
    fun charAt(i: Int): Char = if (i < code.length) code[i] else ' '

    /** Whether an identifier starts after the blanks that follow [from]. */
    fun identifierAfter(from: Int): Boolean {
        var i = from
        while (i < code.length && code[i].isWhitespace()) i++
        return i < code.length && isWordStart(code[i])
    }

    /**
     * Skips the type arguments `<…>` that start at the cursor when the last token is a word that ends at once before it ([TypeArguments]
     * says where they end; [anywhere] when they are known to be in a type): the cursor moves past them, and the line with it.
     */
    fun skipTypeArguments(anywhere: Boolean): Boolean {
        val end = if (at > 0 && lastAt == at - 1 && isWordPart(code[lastAt])) TypeArguments.end(code, at, anywhere) else -1
        if (end >= 0) {
            for (i in at until end) if (code[i] == '\n') line++
            at = end
        }
        return end >= 0
    }

    /**
     * Whether the line that just ended stops at an operator, so that the expression goes on (`++` and `--` end one). Asked only of
     * an expression that has begun, so there are at least two tokens behind it.
     */
    fun endsWithOperator(): Boolean {
        val c = lastChar
        return c in OPERATOR_ENDS && !(c in "+-" && code[lastAt - 1] == c)
    }

    private companion object {
        const val OPERATOR_ENDS = "+-*/%=&|,:."
    }
}

/** Where a function may end at a line break: the lines that end it and the next token that does not (a [Continuation]). */
internal class PendingEnds(
    private val open: List<OpenFunction>,
    private val brackets: List<Bracket>,
    private val cur: Cursor,
    private val afterSignature: Continuation,
    private val afterExpression: Continuation,
) {
    /**
     * A line ended: the innermost function, when it is at this depth and could end here, is marked, and the next token tells whether
     * it does. The ones around it are looked at only when it has ended ([resolve]), so a line costs one function, not all of them.
     */
    fun mark() {
        open.lastOrNull()?.let { it.pending = it.depth == brackets.size && canEndHere(it) }
    }

    /** A signature ends once its parameters have closed; an expression once it has begun and the line does not end on an operator. */
    private fun canEndHere(f: OpenFunction): Boolean =
        if (f.phase == Phase.SIGNATURE) f.sawParams else f.started && !cur.endsWithOperator()

    /** A token begins: a function marked at the last line break is ended by [end] unless this token goes on with it. */
    fun resolve(end: () -> Unit) {
        var f = open.lastOrNull()
        while (f != null && f.pending) {
            if (goesOn(f)) {
                f.pending = false
                return
            }
            end()
            f = open.lastOrNull()
            f?.pending = f.depth == brackets.size && canEndHere(f)
        }
    }

    private fun goesOn(f: OpenFunction): Boolean {
        val next = if (f.phase == Phase.SIGNATURE) afterSignature else afterExpression
        return cur.code[cur.at] in next.chars || next.words.any { cur.wordAfter(cur.at, it) }
    }
}

/** The phases in which a `;` ends a function, and in which a `,` does. */
internal val BODIES = setOf(Phase.SIGNATURE, Phase.EXPRESSION)
internal val EXPRESSIONS = setOf(Phase.EXPRESSION)

/**
 * The functions that are open and the brackets that are open, and how they end: a block body at its closing brace, any other body
 * at a `;`, a `,` (an expression), the closing bracket of what holds it, or the end of a line that the next token does not go on
 * from ([PendingEnds]). One stack for the whole file, so nested functions cost nothing extra.
 */
internal abstract class FunctionStack(protected val cur: Cursor, afterSignature: Continuation, afterExpression: Continuation) {
    protected val brackets = ArrayList<Bracket>()
    private val open = ArrayList<OpenFunction>()
    private val pending = PendingEnds(open, brackets, cur, afterSignature, afterExpression)
    protected val found = ArrayList<FunctionSpan>()

    /** The bracket that closed last, or null when there was none to close. */
    protected var lastClosed: Bracket? = null
        private set

    protected val top: OpenFunction? get() = open.lastOrNull()

    protected fun begin(kind: String, name: String, line: Int, phase: Phase = Phase.SIGNATURE): OpenFunction =
        OpenFunction(kind, name, line, brackets.size, phase).also { open += it }

    /** Ends the innermost function at the last line with a token. */
    private fun endTop() {
        val f = open.removeAt(open.lastIndex)
        found += FunctionSpan(f.kind, f.name, f.firstLine, maxOf(cur.lastLine, f.firstLine), f.decisions)
    }

    /** Ends every function still open. */
    protected fun endAll() {
        while (open.isNotEmpty()) endTop()
    }

    /** The function's body starts with the brace about to be pushed. */
    protected fun enterBlock(f: OpenFunction) {
        f.phase = Phase.BLOCK
        f.bodyDepth = brackets.size + 1
    }

    protected fun decide() {
        open.lastOrNull()?.let { it.decisions++ }
    }

    /** Pushes the bracket [open], and tells a function reading its signature that its first bracket, after its name, is here. */
    protected fun push(open: Char, isWhen: Boolean = false) {
        this.open.lastOrNull()?.let { if (it.phase == Phase.SIGNATURE && it.depth == brackets.size) it.named = true }
        brackets += Bracket(open, isWhen, cur.prevWord, cur.line)
    }

    /** Ends the functions, innermost first, that are in one of [phases] and began at this depth: what holds them ends or lists them. */
    protected fun endAt(phases: Set<Phase>) {
        while (open.isNotEmpty() && open.last().let { it.phase in phases && it.depth >= brackets.size }) endTop()
    }

    /**
     * Pops the bracket that closes. First, a function in an expression or a signature that began at this depth ends: this closer
     * would leave what holds it. The first bracket that closes at a signature's depth ends its parameters, and a block body's own
     * closing brace ends the function at the brace's line.
     */
    protected fun closeBracket() {
        endAt(BODIES)
        val f = open.lastOrNull()
        if (f != null && f.readsParametersAt(brackets.size)) f.sawParams = true
        lastClosed = if (brackets.isEmpty()) null else brackets.removeAt(brackets.lastIndex)
        if (lastClosed != null && f != null && f.closesWith(brackets.size)) {
            cur.lastLine = cur.line
            endTop()
        }
    }

    /** A line ended. */
    protected fun markPending() = pending.mark()

    /** A token begins. */
    protected fun resolvePending() = pending.resolve { endTop() }
}

/**
 * Finds the functions of a file from its code alone (the text with comments and strings blanked, character for character): one
 * pass, front to back, over tokens (a word, or one symbol), keeping the open brackets and the open functions on stacks. A language
 * says what a function is ([word], [brace], [other]); the rest, how long it is and where it ends, is [FunctionStack]'s.
 *
 * Every token consumes at least one character and nothing is read twice but the blanks after a keyword, so the scan is linear in
 * the file whatever the nesting.
 */
internal abstract class FunctionScanner(
    code: String,
    private val original: String,
    afterSignature: Continuation,
    afterExpression: Continuation,
    private val decisionWords: Set<String>,
) : FunctionStack(Cursor(code), afterSignature, afterExpression) {
    /** The functions of the file, in the order they end. */
    fun scan(): List<FunctionSpan> {
        while (cur.at < cur.code.length) {
            val c = cur.code[cur.at]
            when {
                c == '\n' -> newline()
                c.isWhitespace() -> cur.at++
                else -> token(c)
            }
        }
        endAll()
        return found
    }

    private fun newline() {
        cur.line++
        cur.at++
        markPending()
    }

    private fun token(c: Char) {
        resolvePending()
        before(c)
        val frame = top
        val inExpression = frame?.phase == Phase.EXPRESSION
        val atDepth = frame != null && brackets.size == frame.depth
        var seen: String? = null
        if (isWordStart(c)) {
            val word = cur.code.substring(cur.at, cur.wordEnd())
            seen = word
            if (word in decisionWords && cur.lastChar != '.') decide() else word(word)
            cur.at += word.length
            cur.prevWord = word
            cur.prevWordLine = cur.line
        } else if (c != '<' || !cur.skipTypeArguments(inType)) {
            cur.at += symbol(c)
            cur.prevWord = ""
        }
        cur.lastAt = cur.at - 1
        cur.lastLine = cur.line
        if (inExpression) frame.count(atDepth, seen, c)
    }

    /** The brackets, `;` and `,`, then whatever the language reads of the other symbols; returns how many characters it consumed. */
    protected open fun symbol(c: Char): Int {
        when (c) {
            '(', '[' -> push(c)
            ')', ']', '}' -> closeBracket()
            '{' -> brace()
            ';' -> endAt(BODIES)
            ',' -> endAt(EXPRESSIONS)
            else -> return other(c)
        }
        return 1
    }

    /**
     * The word at the cursor, which is no decision word, is the name of the function being read when it comes before its first
     * bracket: the last such word, or, when [first], the first one only (the words after it are type arguments).
     */
    protected fun nameFunction(word: String, first: Boolean = false) {
        val f = top
        if (f != null && f.isNamingAt(brackets.size)) {
            f.name = original.substring(cur.at, cur.at + word.length)
            f.named = first
        }
    }

    /** Called with the token about to be read, once the functions that ended before it have ended. */
    protected open fun before(c: Char) = Unit

    /** Whether the code at the cursor is known to be a type, where a `<…>` after a word is type arguments whatever follows it. */
    protected open val inType: Boolean get() = false

    protected abstract fun word(word: String)

    /** A `{` is about to be pushed: the language says whether it starts a body, and pushes it. */
    protected abstract fun brace()

    /** A symbol that is no bracket, `;` or `,`: returns the characters it consumed (at least one). */
    protected abstract fun other(c: Char): Int
}
