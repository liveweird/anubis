package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.ScriptFunctionScan
import kotlin.test.Test
import kotlin.test.assertEquals

/** The functions a TypeScript or JavaScript file has, how many lines each spans and how many decisions it makes. */
class ScriptFunctionScanTest {
    /** One line per function, in the order they start: `kind name first-last dN`. */
    private fun scan(text: String): List<String> =
        ScriptFunctionScan.find(text).sortedWith(compareBy({ it.firstLine }, { it.label }))
            .map { "${it.label} ${it.firstLine}-${it.lastLine} d${it.decisions}" }

    private fun scan(vararg lines: String): List<String> = scan(lines.joinToString("\n") + "\n")

    @Test
    fun `a function declaration spans its lines to the closing brace`() {
        assertEquals(listOf("function a 1-4 d2"), scan("function a(x) {", "  if (x) { return 1 }", "  return 2", "}"))
        assertEquals(listOf("function 1-1 d1"), scan("export default async function () {}"))
        assertEquals(listOf("function g 1-1 d1"), scan("function* g() {}"))
        assertEquals(listOf("function f 1-3 d1"), scan("function f(): { a: number } {", "  return { a: 1 }", "}"))
        assertEquals(listOf("function f 1-3 d1"), scan("function f(a): Promise<void>", "{", "}"))
    }

    @Test
    fun `an overload has no body and ends with its semicolon or its signature`() {
        assertEquals(listOf("function f 1-1 d1", "function f 2-3 d1"), scan("function f(a: string): void;", "function f(a: any) {", "}"))
        assertEquals(listOf("function f 1-1 d1", "function g 2-2 d1"), scan("function f(a: string): void", "function g() {}"))
        assertEquals(listOf("function f 1-2 d1"), scan("function f(a: string)", ": void {}"))
    }

    @Test
    fun `an arrow with a block body spans to the closing brace and takes the name of what it is assigned to`() {
        assertEquals(listOf("arrow f 1-3 d1"), scan("const f = (a, b) => {", "  return a + b", "}"))
        assertEquals(listOf("arrow onClick 2-2 d1"), scan("const o = {", "  onClick: () => {},", "}"))
        assertEquals(listOf("arrow 1-1 d1"), scan("export default () => {}"))
        assertEquals(listOf("arrow g 1-1 d1"), scan("g = async x => { await x }"))
    }

    @Test
    fun `an arrow starts at its parameters, which may span lines and have a return type`() {
        assertEquals(
            listOf("arrow f 1-6 d1"),
            scan("const f = async (", "  a: string,", "  b: number,", "): Promise<void> => {", "  await 1", "}"),
        )
        assertEquals(listOf("arrow f 2-3 d1"), scan("const f =", "  x =>", "  x + 1"))
    }

    @Test
    fun `an arrow with an expression body ends where the line ends, and goes on while the next line continues it`() {
        assertEquals(
            listOf("arrow f 1-4 d2", "arrow g 5-5 d1"),
            scan("const f = (a) =>", "  a", "    ? 1", "    : 2", "const g = x => x * 2"),
        )
        assertEquals(
            listOf("arrow f 1-3 d1", "arrow 2-2 d1"),
            scan("const f = (xs) => xs", "  .map((x) => x + 1)", "  .filter(Boolean)", "const g = 1"),
        )
        assertEquals(listOf("arrow f 1-2 d1"), scan("const f = (a) => a +", "  1"))
        assertEquals(listOf("arrow f 1-2 d1"), scan("const f = (a) => a", "  instanceof Date"))
        assertEquals(listOf("arrow f 1-1 d1", "arrow g 2-2 d1"), scan("const f = (a) => a++", "const g = (a) => a--"))
    }

    @Test
    fun `an arrow in an argument ends at the comma or the bracket that closes the argument list`() {
        assertEquals(listOf("arrow 1-1 d1"), scan("foo((a) => a, 2)"))
        assertEquals(listOf("arrow 1-1 d1"), scan("xs.map(x => x + 1)"))
        assertEquals(listOf("arrow 1-1 d1"), scan("run(() => 1);"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = x => x; const g = 1"))
    }

    @Test
    fun `methods are functions and calls, control statements and type members are not`() {
        assertEquals(
            listOf("method constructor 2-4 d1", "method load 5-7 d2", "method name 8-8 d1"),
            scan(
                "class A {",
                "  constructor(x) {",
                "    this.x = x",
                "  }",
                "  async load(id: string): Promise<void> {",
                "    if (id) { await go(id) }",
                "  }",
                "  static get name() { return 'a' }",
                "}",
            ),
        )
        assertEquals(
            emptyList(),
            scan(
                "for (const a of xs) { f(a) }",
                "for await (const a of xs) { f(a) }",
                "while (x) { f() }",
                "switch (x) { case 1: break }",
                "try { f() } catch (e) { g(e) } finally { h() }",
                "with (o) { f() }",
                "interface I { m(a: number): void; n(): { a: number } }",
                "f(x)",
                "if (y) {",
                "}",
                "const z = c ? f(a) : g",
                "foo({ x: 1 })",
            ),
        )
    }

    @Test
    fun `a method of an object, and one with a type for its result, are found`() {
        assertEquals(
            listOf("method a 2-2 d1", "function 3-3 d1", "arrow c 4-4 d1"),
            scan("const o = {", "  a() { return 1 },", "  b: function () { return 2 },", "  c: () => 3,", "}"),
        )
        assertEquals(listOf("method m 1-3 d1"), scan("m(x): { a: number } {", "  return { a: x }", "}"))
        assertEquals(listOf("method m 1-1 d1"), scan("m(x): Promise<{ a: number }> { return go() }"))
    }

    @Test
    fun `a brace in the type arguments or the result type before the body is not the body`() {
        assertEquals(listOf("function f 1-2 d1"), scan("function f<T extends { a: number }>(x: T) {", "}"))
        assertEquals(listOf("function f 1-2 d1"), scan("function f(): [{ a: number }] {", "}"))
        assertEquals(emptyList(), scan("a = foo(x): bar = 3"))
        assertEquals(emptyList(), scan("x = [1)"))
    }

    @Test
    fun `an arrow starts at its one parameter, or at itself when it has none`() {
        assertEquals(listOf("arrow 1-1 d1"), scan("f(a): (b => c)"))
        assertEquals(listOf("arrow x 1-1 d1"), scan("x = y[0] => 1"))
    }

    @Test
    fun `names may have a dollar sign, an underscore and digits, and a file may stop in the middle of a token`() {
        assertEquals(listOf("function \$a_1 1-1 d1"), scan("function \$a_1() { const _b = 1 }"))
        assertEquals(listOf("function f 1-1 d2"), scan("function f() { return a ?"))
        assertEquals(listOf("function f 1-1 d2"), scan("function f() { if (a === b) {} }"))
        assertEquals(emptyList(), scan("x ="))
    }

    @Test
    fun `a function keyword after a dot is a property, not a function`() {
        assertEquals(emptyList(), scan("x.function(1)"))
        assertEquals(listOf("function f 1-1 d1"), scan("function f() { return x.function }"))
    }

    @Test
    fun `what comments, strings, templates and regular expressions hold is not code`() {
        assertEquals(
            listOf("function a 1-8 d2"),
            scan(
                "function a(x) {",
                "  const s = '} function b() { if'",
                "  const t = `}\${ x ? `{\${y}}` : '' } if (`",
                "  const r = /[}{]\\/ function/g",
                "  // function c() {",
                "  /* function d() { */",
                "  return r",
                "}",
            ),
        )
    }

    @Test
    fun `every kind of decision is counted once, and an optional chain, an optional parameter and a call named like one are not`() {
        assertEquals(
            listOf("function m 1-13 d12", "arrow 11-11 d1"),
            scan(
                "function m(a?: number, b?, c?) {",
                "  if (a && b || a) {}",
                "  for (const x of []) {}",
                "  while (a) {}",
                "  do {} while (a)",
                "  switch (a) { case 1: break; default: break }",
                "  try {} catch (e) {}",
                "  const z = a ?? b",
                "  const y = a ? 1 : 2",
                "  const w = a?.b?.[0]",
                "  promise.catch(() => 1)",
                "  return a?.(y)",
                "}",
            ),
        )
    }

    @Test
    fun `the decisions of a nested arrow are its own`() {
        assertEquals(
            listOf("function outer 1-6 d2", "arrow 2-4 d3"),
            scan("function outer(xs) {", "  xs.forEach((x) => {", "    if (x && x > 1) {}", "  })", "  if (xs) {}", "}"),
        )
    }

    @Test
    fun `JSX is code, and its braces hold functions and decisions`() {
        assertEquals(
            listOf("arrow 1-1 d1", "arrow A 1-1 d2"),
            scan("const A = () => <div onClick={() => go()}>{ok && <b/>}</div>"),
        )
        assertEquals(listOf("arrow A 1-5 d2"), scan("const A = () => (", "  <div>", "    {ok && <b />}", "  </div>", ")"))
    }

    @Test
    fun `a type with an arrow is read as a function, a known error`() {
        assertEquals(listOf("arrow F 1-1 d1"), scan("type F = (a: number) => void"))
    }

    @Test
    fun `a division, a regular expression after return and a template with a brace are read right`() {
        assertEquals(
            listOf("function a 1-3 d2"),
            scan("function a(t) {", "  return /}/.test(t) ? t / 2 / 3 : \"}\"", "}"),
        )
    }

    @Test
    fun `an empty file, a file with no function, line endings and a file that stops inside a function`() {
        assertEquals(emptyList(), scan(""))
        assertEquals(emptyList(), scan("const x = 1", "export { x }"))
        val lf = "function a() {\n  if (x) {\n  }\n}\nconst b = () => 1\n  .toString()\n"
        assertEquals(scan(lf), scan(lf.replace("\n", "\r\n")))
        assertEquals(listOf("function a 1-4 d2", "arrow b 5-6 d1"), scan(lf))
        assertEquals(listOf("function a 1-2 d2"), scan("function a() {", "  if (x) {"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = () => 1"))
    }

    @Test
    fun `stray closing brackets and a candidate that never gets its body are harmless`() {
        assertEquals(listOf("arrow f 3-3 d1"), scan(")", "}", "const f = () => 1"))
        assertEquals(emptyList(), scan("foo(x))", "{", "}"))
        assertEquals(emptyList(), scan("a = foo(x): bar;", "{ }"))
        assertEquals(emptyList(), scan("a = foo(x)", "= 3", "{ }"))
        assertEquals(emptyList(), scan("x = (c ? foo(a) : b) {"))
    }

    @Test
    fun `a large file is scanned in time proportional to its size, however deep it nests`() {
        val flat = (1..20_000).joinToString("\n") { "function f$it(x) {\n  if (x && x > 1) {\n  }\n}" }
        assertEquals(20_000, ScriptFunctionScan.find(flat).size)
        val depth = 5_000
        val nested = (1..depth).joinToString("\n") { "function n$it() {" } + "\n" + "}\n".repeat(depth)
        assertEquals(2 * depth, ScriptFunctionScan.find(nested).maxOf { it.lines })
        val chained = "const c = () => a" + "\n    .b()".repeat(50_000)
        assertEquals(50_001, ScriptFunctionScan.find(chained).single().lines)
        val arrows = "const d = " + "(() => ".repeat(10_000) + "1" + ")".repeat(10_000)
        assertEquals(10_000, ScriptFunctionScan.find(arrows).size)
        val slashes = "x = (/" + "a/".repeat(100_000)
        assertEquals(emptyList(), scan(slashes))
    }
}
