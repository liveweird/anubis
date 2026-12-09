package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.FunctionSpan
import ch.nokillswit.anubis.checks.KotlinFunctionScan
import kotlin.test.Test
import kotlin.test.assertEquals

/** The functions a Kotlin file has, how many lines each spans and how many decisions it makes (`KotlinFunctionScan`). */
class KotlinFunctionScanTest {
    /** One line per function, in the order they start: `kind name first-last dN`. */
    private fun scan(text: String): List<String> =
        KotlinFunctionScan.find(text).sortedWith(compareBy({ it.firstLine }, { it.label })).map(::shown)

    private fun shown(it: FunctionSpan) = "${it.label} ${it.firstLine}-${it.lastLine} d${it.decisions}"

    private fun scan(vararg lines: String): List<String> = scan(lines.joinToString("\n") + "\n")

    @Test
    fun `a function with a block body spans its lines to the closing brace`() {
        assertEquals(listOf("fun a 1-3 d1"), scan("fun a() {", "    println()", "}"))
        assertEquals(listOf("fun a 2-3 d1"), scan("", "fun a() {", "}", "val x = 1"))
    }

    @Test
    fun `an expression body ends where the line ends, and goes on while the next line continues it`() {
        assertEquals(listOf("fun b 1-1 d1"), scan("fun b() = 1"))
        assertEquals(
            listOf("fun c 1-3 d1", "fun d 4-5 d1", "fun e 6-6 d1"),
            scan("fun c() = listOf(1)", "    .map { it }", "    ?.filter { it > 0 }", "fun d(x: Int) =", "    x + 1", "fun e() = 2"),
        )
        assertEquals(listOf("fun a 1-2 d1"), scan("fun a() = 1 +", "    2"))
        assertEquals(listOf("fun a 1-2 d2"), scan("fun a() = x ?:", "    2"))
        assertEquals(listOf("fun a 1-2 d1"), scan("fun a() = foo.", "    bar()"))
        assertEquals(listOf("fun a 1-2 d2"), scan("fun a(x: Boolean) = if (x) 1", "else 2"))
        assertEquals(listOf("fun a 1-2 d2", "fun b 3-3 d1"), scan("fun a(x: Int?) = x", "    ?: 2", "fun b() = 1"))
        assertEquals(listOf("fun a 1-2 d2"), scan("fun a(x: Boolean) = x", "    && x"))
        assertEquals(listOf("fun a 1-2 d1"), scan("fun a() = try { 1 }", "    finally { }"))
        assertEquals(listOf("fun a 1-2 d1"), scan("fun a(x: Any) = x", "    as Int"))
    }

    @Test
    fun `an expression that ends with a double plus or minus is complete`() {
        assertEquals(listOf("fun a 1-1 d1", "fun b 2-2 d1"), scan("fun a() = x++", "fun b() = x--"))
        assertEquals(listOf("fun a 1-2 d1"), scan("fun a() = x -", "    y"))
    }

    @Test
    fun `a function with a when body counts its entries but not else`() {
        assertEquals(
            listOf("fun f 1-5 d3"),
            scan("fun f(x: Int) = when (x) {", "    1 -> \"a\"", "    2, 3 -> \"b\"", "    else -> \"c\"", "}"),
        )
    }

    @Test
    fun `a lambda arrow, a function type and a nested when are not entries of the block they are in`() {
        assertEquals(
            listOf("fun g 1-7 d2"),
            scan(
                "fun g(xs: List<Int>, f: (Int) -> Int) {",
                "    when {",
                "        xs.isEmpty() -> xs.map { x -> f(x) }",
                "        else -> {}",
                "    }",
                "    xs.forEach { x -> println(x) }",
                "}",
            ),
        )
        assertEquals(
            listOf("fun h 1-9 d3"),
            scan(
                "fun h(x: Int, y: Int) {",
                "    when (x) {",
                "        1 -> when (y) {",
                "            2 -> {}",
                "            else -> {}",
                "        }",
                "        else -> {}",
                "    }",
                "}",
            ),
        )
    }

    @Test
    fun `a when whose subject holds a lambda is still the block that follows`() {
        assertEquals(
            listOf("fun w 1-5 d3"),
            scan("fun w(xs: List<Int>) = when (xs.firstOrNull { it > 1 }) {", "    1 -> 1", "    2 -> 2", "    else -> 0", "}"),
        )
    }

    @Test
    fun `a local function is a function of its own and its lines are in its parent's, its decisions are not`() {
        assertEquals(
            listOf("fun outer 1-9 d2", "fun inner 2-6 d3", "fun deeper 3-3 d2"),
            scan(
                "fun outer() {",
                "    fun inner(a: Int) {",
                "        fun deeper(b: Int) = if (b > 0) b else 0",
                "        if (a > 0 && deeper(a) < 5) {",
                "        }",
                "    }",
                "    if (true) {",
                "    }",
                "}",
            ),
        )
    }

    @Test
    fun `members without a body end with their signature`() {
        assertEquals(
            listOf("fun a 2-2 d1", "fun b 3-3 d1", "fun c 5-5 d1"),
            scan("interface I {", "    fun a(): Int", "    fun b(x: Int)", "", "    fun c() = 1", "}"),
        )
        assertEquals(listOf("fun a 1-1 d1"), scan("fun a()", "val x = 3"))
        assertEquals(listOf("fun a 1-2 d1", "fun b 3-3 d1"), scan("abstract fun a(): Int", "    = 3", "fun b()"))
        assertEquals(listOf("fun a 1-3 d1"), scan("fun a()", "{", "}"))
        assertEquals(listOf("fun a 1-2 d1"), scan("fun a()", "    : Int = 1"))
    }

    @Test
    fun `a signature with where clause on the next line still has its body`() {
        assertEquals(listOf("fun f 1-4 d1"), scan("fun <T> f(x: T): Int", "    where T : Number {", "    return 1", "}"))
    }

    @Test
    fun `a fun interface is not a function but its members are`() {
        assertEquals(listOf("fun apply 2-2 d1"), scan("fun interface Op {", "    fun apply(x: Int): Int", "}"))
        assertEquals(listOf("fun interfaceFun 1-1 d1"), scan("fun interfaceFun() = 1"))
    }

    @Test
    fun `an anonymous function and a function with generics or a receiver are named as they read`() {
        assertEquals(listOf("fun 1-1 d1"), scan("val f = fun(x: Int): Int { return x }"))
        assertEquals(listOf("fun second 1-1 d1"), scan("fun <T> List<T>.second(): T = this[1]"))
        assertEquals(listOf("fun max 1-3 d2"), scan("fun <T : Comparable<T>> max(a: T, b: T): T {", "    return if (a > b) a else b", "}"))
        assertEquals(listOf("fun `does a thing` 1-1 d1"), scan("fun `does a thing`() = 1"))
        assertEquals(listOf("fun `{ if` 1-1 d1"), scan("fun `{ if`() = 1"))
    }

    @Test
    fun `what comments, strings, raw strings and character literals hold is not code`() {
        assertEquals(
            listOf("fun h 1-9 d1"),
            scan(
                "fun h() {",
                "    val s = \"} fun x() { if \"",
                "    val r = \"\"\"",
                "        } fun y() { while",
                "    \"\"\"",
                "    // } fun z() { if",
                "    /* fun w() { /* nested */ if } */",
                "    val c = '}'",
                "}",
            ),
        )
    }

    @Test
    fun `the code of a template expression is code`() {
        assertEquals(listOf("fun t 1-1 d3"), scan("fun t(x: Int) = \"a\${if (x > 0) \"p\" else \"n\"}b\${x ?: 1}\""))
        assertEquals(listOf("fun t 1-3 d1"), scan("fun t(x: Int) {", "    println(\"\"\"a\${ listOf(1).map { it } }\"\"\")", "}"))
    }

    @Test
    fun `every kind of decision is counted once, and a call named like one is not`() {
        assertEquals(
            listOf("fun m 1-10 d10"),
            scan(
                "fun m(a: Boolean, b: Boolean): Int {",
                "    if (a && b || a) {}",
                "    for (i in 0..1) {}",
                "    while (b) {}",
                "    do {} while (a)",
                "    try {} catch (e: Exception) {}",
                "    flow.catch { }",
                "    val x = a?.let { 1 } ?: 2",
                "    return x",
                "}",
            ),
        )
    }

    @Test
    fun `a function ends where what holds it ends`() {
        assertEquals(listOf("fun a 2-2 d1", "fun b 3-3 d1"), scan("class A {", "    fun a() = 1", "    fun b() = 2", "}"))
        assertEquals(listOf("fun 1-1 d1"), scan("val x = foo(fun() = 1, 2)"))
        assertEquals(listOf("fun 1-1 d1"), scan("val x = foo(fun() = 1)"))
        assertEquals(listOf("fun a 1-1 d1", "fun b 1-1 d1"), scan("fun a() = 1; fun b() = 2"))
        assertEquals(listOf("fun a 3-3 d1"), scan(")", "}", "fun a() = 1"))
        assertEquals(listOf("fun b 1-1 d1"), scan("fun b"))
    }

    @Test
    fun `an annotation above is not counted and a file that stops inside a function ends it at its last line`() {
        assertEquals(listOf("fun f 2-2 d1"), scan("@Suppress(\"x\")", "fun f() = 1"))
        assertEquals(listOf("fun a 1-2 d2"), scan("fun a() {", "    if (x) {"))
        assertEquals(listOf("fun a 1-1 d1"), scan("fun a() = 1\n\n\n"))
        assertEquals(listOf("fun a 1-1 d1"), scan("fun a() = 1"))
    }

    @Test
    fun `an arrow outside any bracket is no entry, and broken code is read without failing`() {
        assertEquals(listOf("fun f 1-1 d1"), scan("fun f(): () -> Int = { 1 }"))
        assertEquals(listOf("fun a 1-1 d1"), scan("fun a() [ = 1 ]"))
        assertEquals(listOf("fun 1-1 d1"), scan("fun"))
        assertEquals(emptyList(), scan("fun interface"))
    }

    @Test
    fun `an empty file and a file with no function have none`() {
        assertEquals(emptyList(), scan(""))
        assertEquals(emptyList(), scan("package a", "", "val x = 1", "class A { val y = 2 }"))
    }

    @Test
    fun `line endings do not change what is found`() {
        val lf = "fun a() {\n    if (x) {\n    }\n}\nfun b() = 1\n    .plus(1)\n"
        assertEquals(scan(lf), scan(lf.replace("\n", "\r\n")))
        assertEquals(listOf("fun a 1-4 d2", "fun b 5-6 d1"), scan(lf))
    }

    @Test(timeout = LINEAR_TIME_MS)
    fun `a large file is scanned in time proportional to its size, however deep it nests`() {
        val flat = (1..100_000).joinToString("\n") { "fun f$it(x: Int) {\n    if (x > 0 && x < 5) {\n    }\n}" }
        assertEquals(100_000, KotlinFunctionScan.find(flat).size)
        val depth = 100_000
        val nested = (1..depth).joinToString("\n") { "fun n$it() {" } + "\n" + "}\n".repeat(depth)
        val found = KotlinFunctionScan.find(nested)
        assertEquals(depth, found.size)
        assertEquals(2 * depth, found.maxOf { it.lines })
        val chained = "fun c() = a" + "\n    .b()".repeat(200_000)
        assertEquals(200_001, KotlinFunctionScan.find(chained).single().lines)
        val brackets = "fun d() = " + "(".repeat(200_000) + ")".repeat(200_000)
        assertEquals(1, KotlinFunctionScan.find(brackets).single().lines)
        val generics = "fun e() = a" + "<a".repeat(200_000) + ">(1)"
        assertEquals(1, KotlinFunctionScan.find(generics).size)
    }

    @Test(timeout = LINEAR_TIME_MS)
    fun `functions that end together, however many, are looked at once per line`() {
        val inner = 100_000
        val lines = 100_000
        val text = "fun a() = " + "fun() = ".repeat(inner) + "x" + "\n    .b()".repeat(lines)
        val found = KotlinFunctionScan.find(text)
        assertEquals(inner + 1, found.size)
        assertEquals(lines + 1, found.maxOf { it.lines })
    }

    @Test
    fun `an expression function in another's expression ends with it, or goes on with it`() {
        assertEquals(listOf("fun 1-2 d1", "fun a 1-2 d1"), scan("fun a() = fun() = 1", "    .b()"))
        assertEquals(listOf("fun 1-1 d1", "fun a 1-1 d1", "fun b 2-2 d1"), scan("fun a() = fun() = 1", "fun b() = 2"))
        assertEquals(listOf("fun 1-1 d1", "fun a 1-3 d1"), scan("fun a() = foo(fun() = 1,", "    2)", "    .b()"))
    }

    @Test
    fun `type arguments before a parenthesis are one token, so their commas do not end an expression body`() {
        assertEquals(listOf("fun routes 1-4 d1"), scan("fun routes() = mapOf<String, Int>(", "    \"a\" to 1,", "    \"b\" to 2,", ")"))
        assertEquals(listOf("fun f 1-3 d1"), scan("fun f() = foo<A, B<C, D>>(", "    1,", "    2)"))
        assertEquals(listOf("fun f 1-1 d1"), scan("fun f() = foo<(Int) -> Int, Map<String, List<Int>>>(1)"))
        assertEquals(listOf("fun f 1-1 d3"), scan("fun f(a: Int, b: Int) = if (a<b && b>(a)) 1 else 2"))
        assertEquals(listOf("fun f 1-1 d1"), scan("fun f() = x as Map<String, Int>"))
        assertEquals(listOf("fun f 1-1 d1"), scan("fun f() = foo<Int"))
    }

    private companion object {
        /**
         * What a linear scan of these inputs takes is well under a second; the inputs are sized so that a quadratic one takes
         * minutes (the old regular-expression look-ahead took 2 minutes on 400,000 pairs), so a regression fails here instead of
         * hanging the build.
         */
        const val LINEAR_TIME_MS = 10_000L
    }
}
