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
    fun `a function type is no arrow, in an annotation, an alias, a cast, an interface, a class or type arguments`() {
        assertEquals(emptyList(), scan("type F = (a: number) => void"))
        assertEquals(emptyList(), scan("export type G<T> = {", "  run: (x: T) => void", "} | null", "type H = () => void"))
        assertEquals(emptyList(), scan("let cb: (e: Event) => void"))
        assertEquals(emptyList(), scan("const x = y as (a: number) => void", "const z = y satisfies () => void"))
        assertEquals(
            emptyList(),
            scan(
                "interface P {",
                "  onChange: (v: string) => void;",
                "  onBlur?: () => void",
                "  nested: { go: (a: number) => string }",
                "}",
            ),
        )
        assertEquals(emptyList(), scan("class A {", "  handler: (x: number) => void", "  other: string", "}"))
        assertEquals(emptyList(), scan("x = { a: 1 } as Record<string, (x: number) => void>"))
        assertEquals(listOf("function f 1-1 d1"), scan("function f(cb: (x: number) => void, n: number) {}"))
        assertEquals(listOf("arrow g 1-1 d1"), scan("const g = (cb: (x: number) => void) => cb(1)"))
    }

    @Test
    fun `a function type before a real arrow does not become the arrow, which is counted once`() {
        assertEquals(listOf("arrow f 1-3 d1"), scan("const f: (e: Event) => void = (e) => {", "  go(e)", "}"))
        assertEquals(listOf("arrow Comp 1-3 d1"), scan("const Comp: React.FC<Props> = ({ a }) => {", "  return a", "}"))
        assertEquals(listOf("arrow g 1-1 d1"), scan("const g: (a: number) => (b: number) => void = (a) => (b) => go(a, b)"))
        assertEquals(
            listOf("arrow onClick 3-3 d1"),
            scan("const o: { onClick: (e: Event) => void } = {", "  // a", "  onClick: (e) => go(e),", "}"),
        )
        assertEquals(listOf("arrow f 1-1 d1", "arrow g 2-2 d1"), scan("let f: Foo = (a) => 1", "const g = (b) => 2"))
    }

    @Test
    fun `a handler table with a function type spans only its own functions, however long it is`() {
        val rows = (1..400).joinToString("\n") { "  h$it: (x) => x + $it," }
        val found = ScriptFunctionScan.find("const handlers: Record<string, (x: number) => void> = {\n$rows\n}\n")
        assertEquals(400, found.size)
        assertEquals(1, found.maxOf { it.lines })
        val typed = ScriptFunctionScan.find("const handlers: Record<\n  string,\n  (x: number) => void\n> = {\n$rows\n}\n")
        assertEquals(400, typed.size)
        assertEquals(1, typed.maxOf { it.lines })
    }

    @Test
    fun `a typed name keeps its name for the arrow, an object key does too, and a ternary's arrows are both found`() {
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f: Foo = () => 1"))
        assertEquals(listOf("arrow a 1-1 d1", "arrow b 2-2 d1"), scan("x = { a: () => 1,", "  b: () => 2 }"))
        assertEquals(2, ScriptFunctionScan.find("const h = ok ? (a) => 1 : (b) => 2").size)
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = async (x): Promise<void> => go(x)"))
        assertEquals(listOf("arrow 1-1 d1"), scan("xs.map((x): number => x + 1)"))
        assertEquals(listOf("arrow 1-1 d1"), scan("xs.map((x: number): Foo<Bar> => ({ x }))"))
    }

    @Test
    fun `an annotation ends at the next statement even when nothing else ends it`() {
        assertEquals(listOf("arrow 2-2 d1"), scan("let a: Foo", "bar((x) => 1)"))
        assertEquals(listOf("arrow 3-3 d1"), scan("const a: Foo | ", "  Bar", "bar((x) => 1)"))
        assertEquals(listOf("arrow 3-3 d1"), scan("let a: Foo", "if (b) {", "  bar((x) => 1)", "}"))
    }

    @Test
    fun `a type alias goes on across lines and ends at the next declaration`() {
        assertEquals(emptyList(), scan("type A =", "  | ((x: number) => void)", "  | null"))
        assertEquals(listOf("arrow f 3-3 d1"), scan("type A = {", "} | (() => void)", "const f = () => 1"))
        assertEquals(listOf("arrow f 3-3 d1"), scan("type A = () => void", "", "const f = () => 1"))
        assertEquals(listOf("arrow type 1-1 d1"), scan("const type = () => 1"))
        assertEquals(listOf("arrow 1-1 d1"), scan("run(() => x.type)"))
    }

    @Test
    fun `a curried arrow is one function, from its first line to its end`() {
        assertEquals(listOf("arrow f 1-3 d1"), scan("const f = (a) => (b) => {", "  return a + b", "}"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = a => b => c => a + b + c"))
        assertEquals(listOf("arrow f 1-1 d2"), scan("const f = (a) => (b, c) => a && b"))
        assertEquals(listOf("arrow f 1-3 d1"), scan("const f = (a) =>", "  (b) =>", "  go(a, b)"))
        assertEquals(listOf("arrow 1-1 d1", "arrow 1-1 d1"), scan("foo((a) => (b) => 1, (c) => 2)"))
        assertEquals(listOf("arrow 1-1 d1", "arrow f 1-1 d1"), scan("const f = (a) => foo((b) => 1)"))
    }

    @Test
    fun `type arguments are one token, so their commas and arrows end and begin nothing`() {
        assertEquals(listOf("arrow m 1-4 d1"), scan("const m = () => new Map<string, number>([", "  ['a', 1],", "  ['b', 2],", "])"))
        assertEquals(listOf("arrow 1-1 d1"), scan("go<string, number>((a) => a)"))
        assertEquals(listOf("function f 1-1 d1"), scan("function f<T extends (x: number) => void>(cb: T) {}"))
        assertEquals(listOf("method m 2-3 d1"), scan("class A {", "  m<T, U>(x: T) {", "  }", "}"))
        assertEquals(listOf("arrow f 1-4 d1"), scan("const f = () => use<", "  A,", "  B", ">(1)"))
        assertEquals(listOf("function f 1-1 d3"), scan("function f(a, b) { if (a<b && b>(a)) { return a<b } }"))
        assertEquals(listOf("function f 1-1 d2"), scan("function f(n) { for (let i = 0; i<n; i++) go(i) }"))
    }

    @Test
    fun `type arguments over the window, or with an operator in them, are not skipped`() {
        val few = listOf("const f = () => g<") + (1..10).map { "  Type$it," } + ">(1)"
        assertEquals(listOf("arrow f 1-12 d1"), scan(*few.toTypedArray()))
        val many = listOf("const f = () => g<") + (1..60).map { "  Type$it," } + ">(1)"
        assertEquals(listOf("arrow f 1-1 d1"), scan(*many.toTypedArray()))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = () => g<A, B>", "  .x()"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = () => g<A, -1>(1)"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = () => g<A>>(1)"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = () => g<(A>(1)"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = () => g<A)>(1)"))
        assertEquals(listOf("arrow f 1-1 d2"), scan("const f = () => g<A && B>(1)"))
        assertEquals(listOf("arrow f 1-1 d2"), scan("const f = () => g<A || B>(1)"))
        assertEquals(listOf("arrow 1-1 d1"), scan("<a>(x => 1)"))
        assertEquals(listOf("arrow 1-1 d1"), scan("foo()<b>(c => 2)"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = () => g<A | B>(1)"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = () => g<{ a: A }>(1)"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = () => g<A", ""))
    }

    @Test
    fun `a second arrow after more than one token, or in another function, is a function of its own`() {
        assertEquals(listOf("arrow 1-1 d1", "arrow f 1-1 d1"), scan("const f = (a) => a + b => 2"))
        assertEquals(listOf("arrow g 1-1 d1", "function f 1-1 d1"), scan("function f() { const g = (a) => 1 }"))
        assertEquals(listOf("arrow a 1-1 d1", "arrow b 1-1 d1"), scan("const a = (x) => { const b = (y) => 1 }"))
    }

    @Test
    fun `a type ends at the next line that starts with a word, unless the word goes on with the type`() {
        assertEquals(listOf("arrow 2-2 d1"), scan("let a: Foo", "_go((x) => 1)"))
        assertEquals(listOf("arrow 2-2 d1"), scan("let a: Foo[]", "go((x) => 1)"))
        assertEquals(listOf("arrow 2-2 d1"), scan("let a: Array<Foo>", "go((x) => 1)"))
        assertEquals(listOf("arrow 2-2 d1"), scan("var a: Foo", "\$go((x) => 1)"))
        assertEquals(emptyList(), scan("let cb: Foo", "  extends Bar", "    ? (x: number) => void", "    : never"))
        assertEquals(emptyList(), scan("type A =", "  Foo | ((x: number) => void)"))
        assertEquals(listOf("arrow f 3-3 d1"), scan("type _A = () => void", "type \$B = () => void", "const f = () => 1"))
        assertEquals(emptyList(), scan("type"))
        assertEquals(listOf("arrow x 1-1 d1"), scan("type x1 = 1; const x = () => 1"))
    }

    @Test
    fun `a type alias ends at the next line that starts with a word, even when no keyword starts it`() {
        assertEquals(
            listOf("arrow 2-2 d1", "function load 2-2 d1"),
            scan("type Row = { id: number }", "async function load() { return rows.map((r) => r.id) }"),
        )
        assertEquals(listOf("arrow 2-2 d1"), scan("type Row = Foo", "rows.map((r) => r.id)"))
        assertEquals(listOf("arrow 4-4 d1"), scan("type A = {", "  a: B", "}", "foo((x) => 1)"))
        assertEquals(listOf("arrow f 2-2 d1"), scan("export type A = Foo", "export const f = (x) => 1"))
        assertEquals(emptyList(), scan("type A = Foo", "  extends Bar ? (x: number) => void : never"))
    }

    @Test
    fun `a colon in text is no annotation, one after a parameter's name or pattern is`() {
        assertEquals(
            listOf("arrow A 1-5 d1", "arrow 3-3 d1"),
            scan("const A = () => {", "  return (", "    <p>Tags: {tags.map((t) => <b>{t}</b>)}</p>", "  )", "}"),
        )
        assertEquals(listOf("arrow A 1-3 d1", "arrow 2-2 d1"), scan("const A = () => (", "  <p>{label}: {tags.map((t) => 1)}</p>", ")"))
        assertEquals(listOf("arrow A 1-3 d1", "arrow 2-2 d1"), scan("const A = () => (", "  <p>My Tags: {tags.map((t) => 1)}</p>", ")"))
        assertEquals(
            listOf("method constructor 2-2 d1"),
            scan("class A {", "  constructor(private readonly cb: (x: number) => void, public n: number) {}", "}"),
        )
        assertEquals(listOf("function f 1-1 d1"), scan("function f(...args: Array<(x: number) => void>) {}"))
        assertEquals(listOf("arrow g 1-1 d1"), scan("const g = ({ a, b }: { a: () => void; b: number }) => 1"))
        assertEquals(listOf("arrow g 1-1 d1"), scan("const g = (x: number, { cb }: { cb: () => void }) => 1"))
        assertEquals(listOf("arrow g 1-1 d1"), scan("const g = ([a]: [() => void]) => 1"))
        assertEquals(listOf("arrow g 1-3 d1"), scan("const g = (", "  a?: () => void,", ") => 1"))
        assertEquals(listOf("arrow g 1-1 d1"), scan("const g = (a?: () => void) => 1"))
    }

    @Test
    fun `an interface or a class keeps its body when its header has braces, and a dot makes a word a property`() {
        assertEquals(emptyList(), scan("interface A<T extends { x: 1 }> {", "  go: (a: number) => void", "}"))
        assertEquals(emptyList(), scan("class A<T extends { x: 1 }> {", "  go: (a: number) => void", "}"))
        assertEquals(listOf("arrow 1-1 d1", "arrow f 1-1 d1"), scan("const f = (x) => x.as((y) => 1)"))
        assertEquals(listOf("arrow 1-1 d1"), scan("el.class = 1; run((x) => 1)"))
        assertEquals(listOf("arrow 1-1 d1"), scan("el.interface = 1; run((x) => 1)"))
    }

    @Test
    fun `a curried arrow may have async, a return type, or both, and counts once`() {
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = (a) => async (b) => go(a, b)"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = (a) => (b): number => a + b"))
        assertEquals(listOf("arrow f 1-3 d1"), scan("const f = (a) => (b): Promise<void> => {", "  go(a, b)", "}"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = async (a) => async b => go(a, b)"))
        assertEquals(listOf("arrow 1-1 d1", "arrow f 1-1 d2"), scan("const f = (a) => b ? (c) => 1 : 2"))
        assertEquals(listOf("arrow 1-1 d1", "arrow f 1-1 d1"), scan("const f = (a) => async.foo((c) => 1)"))
    }

    @Test
    fun `a line that starts with a star or a plus does not continue an expression, so a generator method is found`() {
        assertEquals(listOf("arrow f 1-1 d1", "method gen 2-2 d1"), scan("const f = (x) => x", "*gen() { yield 1 }"))
        assertEquals(listOf("arrow f 1-1 d1"), scan("const f = (x) => x", "+g(1)"))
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

    @Test(timeout = LINEAR_TIME_MS)
    fun `a large file is scanned in time proportional to its size, however deep it nests`() {
        val flat = (1..100_000).joinToString("\n") { "function f$it(x) {\n  if (x && x > 1) {\n  }\n}" }
        assertEquals(100_000, ScriptFunctionScan.find(flat).size)
        val depth = 100_000
        val nested = (1..depth).joinToString("\n") { "function n$it() {" } + "\n" + "}\n".repeat(depth)
        assertEquals(2 * depth, ScriptFunctionScan.find(nested).maxOf { it.lines })
        val chained = "const c = () => a" + "\n    .b()".repeat(200_000)
        assertEquals(200_001, ScriptFunctionScan.find(chained).single().lines)
        val arrows = "const d = " + "(() => ".repeat(100_000) + "1" + ")".repeat(100_000)
        assertEquals(100_000, ScriptFunctionScan.find(arrows).size)
        val slashes = "x = (/" + "a/".repeat(400_000)
        assertEquals(emptyList(), scan(slashes))
        assertEquals(emptyList(), scan("x = (" + "/[".repeat(400_000)))
        val generics = "const g = a" + "<a".repeat(200_000) + ">(1)"
        assertEquals(0, ScriptFunctionScan.find(generics).size)
        val curried = "const k = " + "a => ".repeat(400_000) + "1"
        assertEquals(1, ScriptFunctionScan.find(curried).size)
        val annotated = "const t: " + "(a: T) => ".repeat(200_000) + "void = (x) => 1"
        assertEquals(1, ScriptFunctionScan.find(annotated).size)
        val colons = "f(" + "a: ".repeat(200_000) + ")"
        assertEquals(emptyList(), scan(colons))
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
