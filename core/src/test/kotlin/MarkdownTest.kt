package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DocImport
import ch.nokillswit.anubis.checks.DocLink
import ch.nokillswit.anubis.checks.DocSpan
import ch.nokillswit.anubis.checks.Inline
import ch.nokillswit.anubis.checks.Markdown
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the Markdown scanner reads out of a document: spans, links and imports, outside fenced blocks. */
class MarkdownTest {
    private fun spans(text: String): List<DocSpan> = Markdown.references(text).spans

    private fun links(text: String): List<DocLink> = Markdown.references(text).links

    private fun paths(text: String): List<String> = links(text).map { it.path }

    private fun imports(text: String): List<String> = Markdown.imports(text).map { it.target }

    @Test
    fun `a fenced block of either kind is skipped, and an unclosed one runs to the end`() {
        val text = """
            `a/one.kt` and [x](a/one.md)
            ```kotlin
            `a/two.kt` and [x](a/two.md)
            ```
            ~~~
            `a/three.kt`
            ~~~
               ```
            `a/four.kt`
               ```
            `a/five.kt`
            ```
            `a/six.kt`
        """.trimIndent()
        assertEquals(listOf("a/one.kt" to 1, "a/five.kt" to 11), spans(text).map { it.text to it.line })
        assertEquals(listOf("a/one.md"), paths(text))
    }

    @Test
    fun `a fence is closed only by its own kind, four spaces of indent make no fence, and CRLF line ends read like LF`() {
        val text = "```\r\n~~~\r\n`a/in.kt`\r\n```\r\n`a/out.kt`\r\n    ```\r\n`a/still.kt`\r\n"
        assertEquals(listOf("a/out.kt" to 5, "a/still.kt" to 7), spans(text).map { it.text to it.line })
        assertEquals(listOf("a/b.kt"), spans("`a/b.kt`\r").map { it.text })
    }

    @Test
    fun `a code span is a path of the repo when it has a directory, and says whether it names a file`() {
        val text = "`src/main/Foo.kt` `src/main` `src/` `./docs/x.md` `.claude/docs/y.md` `src/.gitignore` `a/b/` `src/…`"
        val found = spans(text).associate { it.text to it.claimsFile }
        assertEquals(
            mapOf(
                "src/main/Foo.kt" to true, "src/main" to false, "src/" to false, "./docs/x.md" to true, ".claude/docs/y.md" to true,
                "src/.gitignore" to false, "a/b/" to false, "src/…" to false,
            ),
            found,
        )
        assertEquals(listOf("docs", "x.md"), spans("`./docs/x.md`").single().segments)
        assertEquals(listOf("src"), spans("`src/`").single().segments)
    }

    @Test
    fun `what is no path is no span`() {
        val text = "`Foo.kt` `foo` `https://example.com/a/b.md` `a b/c.kt` `src//x.kt` `git commit -m x/y` `` `a/b.kt;` `/abs/x.kt`"
        assertEquals(emptyList(), spans(text))
        assertEquals(emptyList(), spans("`x`"))
    }

    @Test
    fun `a span may be wrapped in spaces, in several backticks, and several may share a line`() {
        val spans = spans("see `` a/b.kt `` and ` c/d.kt ` then `e/f.kt:3`")
        assertEquals(listOf("a/b.kt", "c/d.kt", "e/f.kt:3"), spans.map { it.text })
        assertEquals(listOf(null, null, 3), spans.map { it.lastLine })
    }

    @Test
    fun `a line number is the last line a span points at, and ten digits are no line number`() {
        val text = "`a/b.kt:12` `a/b.kt:12-20` `a/b.kt:1-999999999` `a/b.kt:1234567890` `a/b.kt:` `a/b.kt:x`"
        assertEquals(
            listOf("a/b.kt:12" to 12, "a/b.kt:12-20" to 20, "a/b.kt:1-999999999" to 999_999_999),
            spans(text).map { it.text to it.lastLine },
        )
    }

    @Test
    fun `an elision stands for dots or an ellipsis, and a span that starts with one is no reference`() {
        val spans = spans("`core/.../X.kt` `core/…/X.kt` `.../X.kt` `…/X.kt` `a/.../b/.../c.kt` `a/...`")
        assertEquals(
            listOf(listOf("core", "…", "X.kt"), listOf("core", "…", "X.kt"), listOf("a", "…", "b", "…", "c.kt"), listOf("a", "…")),
            spans.map { it.segments },
        )
    }

    @Test
    fun `links are inline, images, with a title, in angle brackets, nested in brackets, or reference definitions`() {
        val text = """
            [a](docs/a.md) ![b](img/b.png "title") [c](<docs/c.md> 'single') [d [e] f](docs/d.md)
            [g]: docs/g.md
               [h]: <docs/h.md> "Title"
            [^1]: not/a/link.md
            [i]( docs/i.md )
        """.trimIndent()
        assertEquals(listOf("docs/a.md", "img/b.png", "docs/c.md", "docs/d.md", "docs/g.md", "docs/h.md", "docs/i.md"), paths(text))
        assertEquals(listOf(1, 1, 1, 1, 2, 3, 5), links(text).map { it.line })
    }

    @Test
    fun `a link in a code span is no link, and a code span in a link text is still a span`() {
        val text = "`[x](docs/in-span.md)` and [`docs/in-text.md`](docs/target.md)"
        assertEquals(listOf("docs/target.md"), paths(text))
        assertEquals(listOf("docs/in-text.md"), spans(text).map { it.text }.filter { it == "docs/in-text.md" })
    }

    @Test
    fun `schemes, anchors, protocol-relative links and links with no path are not read`() {
        val text = "[a](https://example.com/x.md) [b](mailto:me@example.com) [c](#top) [d](//cdn.example.com/x.js) [e](?q=1) [f](#)"
        assertEquals(emptyList(), links(text))
    }

    @Test
    fun `a fragment and a query are cut, and a percent-escape is decoded as UTF-8`() {
        val text = "[a](docs/a.md#part) [b](docs/b.md?x=1#y) [c](my%20doc.md) [d](caf%C3%A9.md) [e](100%.md) [f](a+b.md) [g](%FF.md)"
        assertEquals(listOf("docs/a.md", "docs/b.md", "my doc.md", "café.md", "100%.md", "a+b.md", "�.md"), paths(text))
        assertEquals("docs/a.md#part", links(text).first().target)
    }

    /** The seconds [block] took, as a generous bound for "linear, not quadratic" (the quadratic scan took 25 s on 100,000). */
    private fun seconds(block: () -> Unit): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1e9
    }

    @Test
    fun `a line over the bound is skipped and counted, one at the bound is read`() {
        assertEquals(64 * 1024, Markdown.MAX_LINE_CHARS)
        val atBound = "[a](docs/a.md) " + "x".repeat(Markdown.MAX_LINE_CHARS - 15)
        assertEquals(Markdown.MAX_LINE_CHARS, atBound.length)
        assertEquals(listOf("docs/a.md"), paths(atBound))
        assertEquals(0, Markdown.references(atBound).skippedLines)
        val over = "$atBound!"
        assertEquals(emptyList(), paths(over))
        assertEquals(2, Markdown.references("$over\nfine `a/b.kt`\n$over\n").skippedLines)
        assertEquals(listOf("a/b.kt"), spans("$over\nfine `a/b.kt`\n$over\n").map { it.text })
    }

    @Test
    fun `a line in a fence or a comment is not counted as skipped`() {
        val over = "x".repeat(Markdown.MAX_LINE_CHARS + 1)
        assertEquals(0, Markdown.references("```\n$over\n```\n<!--\n$over\n-->\n").skippedLines)
        assertEquals(1, Markdown.references("<!-- c -->$over\n").skippedLines)
        assertEquals(1, Markdown.references("$over<!-- c -->\n").skippedLines)
    }

    @Test
    fun `a pathological line is skipped in no time and does not overflow the stack`() {
        val lines = listOf(
            "[".repeat(1_000_000), "[a]".repeat(1_000_000), "a" + "`".repeat(1_000_000), "[a](".repeat(250_000), "<!--".repeat(250_000),
        )
        val took = seconds { lines.forEach { assertEquals(1, Markdown.references(it).skippedLines) } }
        assertTrue(took < 30.0, "took $took s")
        val importLine = "@" + "a".repeat(1_000_000)
        assertEquals(emptyList(), Markdown.imports(importLine))
    }

    @Test
    fun `a pathological line at the bound is read in a fraction of a second`() {
        val bound = Markdown.MAX_LINE_CHARS
        val lines = listOf(
            "[".repeat(bound), "[a]".repeat(bound / 3), "a" + "`".repeat(bound - 1), "[a](".repeat(bound / 4), "](a(b)".repeat(bound / 6),
            "[a](\"".repeat(bound / 5), "`a ``b ```c ````d ".repeat(bound / 18), "`<!--".repeat(bound / 5), "a<!--".repeat(bound / 5),
            "[`".repeat(bound / 2), "[a](" + "(b)".repeat(bound / 3), "`" + "a/".repeat(bound / 4) + "b.kt`", "[a](" + "x".repeat(bound),
        )
        val took = seconds { lines.forEach { assertEquals(0, Markdown.references(it.take(bound)).skippedLines) } }
        assertTrue(took < 30.0, "took $took s")
        assertEquals(emptyList(), links("[" + "[a]".repeat(1000) + "(docs/x.md"))
    }

    @Test
    fun `a fence is closed by the same character, at least as long, with no info string`() {
        val text = """
            ````
            ```
            `a/in1.kt`
            ```kotlin
            ````kotlin
            ~~~~
            `a/in2.kt`
            ````${"  "}
            `a/out1.kt`
            ~~~~
            ~~~
            `a/in3.kt`
            ~~~~~
            `a/out2.kt`
        """.trimIndent()
        assertEquals(listOf("a/out1.kt" to 9, "a/out2.kt" to 14), spans(text).map { it.text to it.line })
    }

    @Test
    fun `a closing fence indented more than three spaces past its opener is content`() {
        val text = "```\n`a/in1.kt`\n    ```\n`a/in2.kt`\n   ```\n`a/out.kt`\n"
        assertEquals(listOf("a/out.kt" to 6), spans(text).map { it.text to it.line })
    }

    @Test
    fun `where a list item's content starts depends on the gap after its marker, and a tab is four columns`() {
        val text = "1.      text\n      ```\n`a/in1.kt`\n      ```\n`a/out1.kt`\n-\n     ```\n`a/in2.kt`\n     ```\n" +
            "-\titem\n\t\t```\n`a/in3.kt`\n\t\t```\n`a/out2.kt`\n"
        assertEquals(listOf("a/out1.kt" to 5, "a/out2.kt" to 14), spans(text).map { it.text to it.line })
    }

    @Test
    fun `a backtick fence with a backtick in its info string is no fence, a tilde fence may have one`() {
        val text = "```x``` `a/one.kt`\n~~~ a`b\n`a/in.kt`\n~~~\n`a/two.kt`\n``` js\n`a/in2.kt`\n```\n`a/three.kt`\n"
        assertEquals(listOf("a/one.kt" to 1, "a/two.kt" to 5, "a/three.kt" to 9), spans(text).map { it.text to it.line })
    }

    @Test
    fun `a fence under a list item may be indented as far as the item's content, and nowhere else past three spaces`() {
        val text = """
            - item
              - nested
                  ```sh
                  `a/in1.kt`
                  ```
            `a/out1.kt`

                ```
            `a/out2.kt`
            1. numbered
               - x
                     ```
            `a/out3.kt`
        """.trimIndent()
        assertEquals(listOf("a/out1.kt" to 6, "a/out2.kt" to 9, "a/out3.kt" to 13), spans(text).map { it.text to it.line })
    }

    @Test
    fun `an HTML comment hides what is in it, on one line or several, and a code span cannot open one`() {
        val text = """
            `a/one.kt` <!-- `a/gone1.kt` --> `a/two.kt` <!-- x --> `a/three.kt`
            <!--
            `a/gone2.kt` [x](gone2.md)
            ```
            --> `a/four.kt`
            text <!-- unclosed and not at the start `a/five.kt`
            `a/six.kt` and `<!--` and `a/seven.kt`
              <!-- starts the line
            `a/gone3.kt`
        """.trimIndent()
        assertEquals(
            listOf("a/one.kt", "a/two.kt", "a/three.kt", "a/four.kt", "a/five.kt", "a/six.kt", "a/seven.kt"),
            spans(text).map { it.text },
        )
        assertEquals(listOf("a/in.kt", "a/out.kt"), spans("`a/in.kt` <!-- x <!-- y --> `a/out.kt`").map { it.text })
        assertEquals(emptyList(), paths(text))
        assertEquals(emptyList(), imports("<!--\n@gone.md\n-->\n<!-- @gone.md -->"))
    }

    @Test
    fun `a reference definition may have a title in quotes or parentheses and nothing else`() {
        val text = """
            [a]: docs/a.md
            [b]: docs/b.md "Title"
            [c]: docs/c.md 'Title'
            [d]: docs/d.md (Title)
            [e]: <docs/e.md> (Title)
            [WARN]: not found
            [f]: docs/f.md "unclosed
            [g]: docs/g.md "Title" trailing
        """.trimIndent()
        assertEquals(listOf("docs/a.md", "docs/b.md", "docs/c.md", "docs/d.md", "docs/e.md"), paths(text))
    }

    @Test
    fun `a link target may hold one level of balanced parentheses`() {
        val text = "[a](docs/a(1).md) [b](docs/b(1)(2).md \"t\") [c](docs/c(1).md#x) [d](docs/d(1(2)).md) [e](docs/e.md)"
        assertEquals(listOf("docs/a(1).md", "docs/b(1)(2).md", "docs/c(1).md", "docs/e.md"), paths(text))
    }

    @Test
    fun `an absolute link without an extension is an app route and not read`() {
        val text = "[a](/health) [b](/swagger-ui/) [c](/docs/guide.md) [d](/) [e](/a.b/c) [f](docs/relative) [g](/v1.0/x.md)"
        assertEquals(listOf("/docs/guide.md", "docs/relative", "/v1.0/x.md"), paths(text))
    }

    @Test
    fun `an import is an at-sign and a path at the start of a line`() {
        val text = """
            @.claude/docs/testing.md
            @README.md and more words
            @~/.claude/CLAUDE.md
            @../up/x.md
            @Suppress("unused")
            @Suppress
            @ spaced.md
              @indented.md
            see @inline.md
            @a,b.md
            ```
            @fenced.md
            ```
            @last/one
        """.trimIndent()
        assertEquals(listOf(".claude/docs/testing.md", "README.md", "~/.claude/CLAUDE.md", "../up/x.md", "last/one"), imports(text))
        assertEquals(DocImport(1, ".claude/docs/testing.md"), Markdown.imports(text).first())
        assertEquals(listOf(1, 2, 3, 4, 14), Markdown.imports(text).map { it.line })
    }

    @Test
    fun `an import with no slash needs a document extension, and loses one trailing punctuation mark`() {
        val text = """
            @name.surname
            @param.x
            @Override
            @notes.txt
            @NOTES.MD
            @page.mdx
            @README.md.
            @README.md,
            @README.md;
            @README.md:
            @README.md..
            @docs/dir.
            @x.
            @.
            @script.sh
        """.trimIndent()
        val readme = List(4) { "README.md" }
        assertEquals(listOf("notes.txt", "NOTES.MD", "page.mdx") + readme + "docs/dir", imports(text))
    }

    @Test
    fun `a code span is closed by the next run of backticks of the same length, and an unclosed run is text`() {
        val text = "``a/one.kt`` ` a/two.kt ` ```a/gone.kt`` `a/three.kt` `a/four.kt"
        assertEquals(listOf("a/one.kt", "a/two.kt", "a/three.kt"), spans(text).map { it.text })
        assertEquals(listOf("a/b.kt", "c/d.kt"), spans("```a/b.kt``` and `` x `` then `c/d.kt`").map { it.text })
        assertEquals(emptyList(), spans("`a/b.kt"))
        assertEquals(emptyList(), spans("```a/b.kt``"))
    }

    @Test
    fun `a link text may nest brackets, and the target may hold balanced parentheses and a title`() {
        val text = "[a [b] c](docs/a.md) [d](docs/d.md 'title') [e](docs/e.md \"unclosed) [f](<docs/f.md>) [g](docs/g.md \"t\" extra) " +
            "[h] (docs/h.md) [i]](docs/i.md) ]](docs/j.md) [k](  ) [l]()"
        assertEquals(listOf("docs/a.md", "docs/d.md", "docs/f.md"), paths(text))
        assertEquals(emptyList(), paths("[e](docs/e.md \"unclosed)"))
    }

    @Test
    fun `a link target over the bound is no link, one at it is`() {
        val atBound = "x".repeat(Inline.MAX_TARGET_CHARS - 3) + ".md"
        assertEquals(listOf(atBound), paths("[a]($atBound)"))
        assertEquals(emptyList(), paths("[a](x$atBound)"))
    }

    @Test
    fun `a fence may open right after a list marker, and is closed at the item's content column`() {
        val text = "- ```sh\n  `a/in1.kt`\n  ```\n`a/out1.kt`\n1. ~~~\n   `a/in2.kt`\n   ~~~\n`a/out2.kt`\n-   ```\n`a/in3.kt`\n    ```\n" +
            "`a/out3.kt`\n- text ```not a fence``` `a/out4.kt`\n-      ```\n`a/out5.kt`\n"
        assertEquals(
            listOf("a/out1.kt" to 4, "a/out2.kt" to 8, "a/out3.kt" to 12, "a/out4.kt" to 13, "a/out5.kt" to 15),
            spans(text).map { it.text to it.line },
        )
    }

    @Test
    fun `a fence in a block quote opens and closes behind the quote marks`() {
        val text = "> ```\n> `a/in1.kt`\n> ```\n`a/out1.kt`\n>> ~~~\n>> `a/in2.kt`\n>>~~~\n`a/out2.kt`\n" +
            "> - ```\n>   `a/in3.kt`\n>   ```\n" +
            "`a/out3.kt`\n"
        assertEquals(listOf("a/out1.kt" to 4, "a/out2.kt" to 8, "a/out3.kt" to 12), spans(text).map { it.text to it.line })
        assertEquals(listOf("a/q.kt"), spans("> `a/q.kt`").map { it.text })
    }

    @Test
    fun `an info string may hold any character, a line separator among them`() {
        val text = "```js\u2028x\n`a/in1.kt`\n```\n`a/out1.kt`\n~~~\u0085\n`a/in2.kt`\n~~~\n```a\rb\n`a/in3.kt`\n```\n`a/out2.kt`\n"
        assertEquals(listOf("a/out1.kt" to 4, "a/out2.kt" to 11), spans(text).map { it.text to it.line })
    }

    @Test
    fun `a span with more than the most elisions is no reference`() {
        val four = "`a/…/b/…/c/…/d/…/e.kt`"
        val five = "`a/…/b/…/c/…/d/…/e/…/f.kt`"
        assertEquals(1, spans(four).size)
        assertEquals(Markdown.MAX_ELISIONS, 4)
        assertEquals(emptyList(), spans(five))
        assertEquals(emptyList(), spans("`a/" + "…/".repeat(40) + "b.kt`"))
    }

    /** Runs [block] on a thread with [kib] KiB of stack (the smallest a CI runner may give a thread), and rethrows what it threw. */
    private fun <T> onSmallStack(kib: Int = 64, block: () -> T): T {
        var result: Result<T>? = null
        val thread = Thread(null, { result = runCatching(block) }, "small-stack", kib * 1024L)
        thread.start()
        thread.join()
        return checkNotNull(result).getOrThrow()
    }

    @Test
    fun `the worst inputs of every pattern are read on a small stack, none recurses once per repetition`() {
        val longestSpan = "a/".repeat(2043) + "b.kt"
        val longestTarget = "a/".repeat(Inline.MAX_TARGET_CHARS / 2 - 3) + "b.md"
        val escapes = "%41".repeat(Inline.MAX_TARGET_CHARS / 3)
        val bound = Markdown.MAX_LINE_CHARS
        val lines = listOf(
            "`$longestSpan`", "`$longestSpan:12-34`", "`${"…/".repeat(Markdown.MAX_PATH_CHARS / 2 - 1)}b.kt`", "[x]($longestTarget)",
            "[x]($escapes)", "[x](${"a/".repeat(bound / 4)})", "`${"a/".repeat(bound / 4)}b.kt`", "[a]: $longestTarget",
            "[a]: ${"x".repeat(bound - 20)}",
            "@$longestTarget", "@${"a/".repeat(bound / 4)}", "[a](" + "(b)".repeat(bound / 3), "x".repeat(bound), "-".repeat(bound),
            "> ".repeat(bound / 2), "  - ".repeat(bound / 4) + "```", "```" + "a".repeat(bound - 3), "<!--".repeat(bound / 4),
            "`".repeat(bound),
        )
        onSmallStack {
            lines.forEach { line ->
                Markdown.references(line)
                Markdown.imports(line)
                Markdown.references("$line\n$line\n")
            }
        }
        val span = onSmallStack { spans("`$longestSpan:12-34`").single() }
        assertEquals(2044, span.segments.size)
        assertEquals(34, span.lastLine)
        assertEquals(listOf(longestTarget), onSmallStack { paths("[x]($longestTarget)") })
        assertEquals(listOf("A".repeat(Inline.MAX_TARGET_CHARS / 3)), onSmallStack { paths("[x]($escapes)") })
    }

    @Test
    fun `every character a path segment may hold, and every one an escape may hold, is told from the rest`() {
        val spans = spans("`a_b/C@d+e-f.0` `x/9.md` `a/b!` `a/b c` `a/é.md` `a/b:x` `a/b:1-` `a/b:-2`")
        assertEquals(listOf("a_b/C@d+e-f.0", "x/9.md"), spans.map { it.text })
        val text = "[a](x%c3%a9.md) [b](x%zz.md) [c](x%4) [d](x%G1.md) [e](x%1G.md) [f](x%Ff) [g](x%)"
        assertEquals(listOf("xé.md", "x%zz.md", "x%4", "x%G1.md", "x%1G.md", "x\uFFFD", "x%"), paths(text))
    }
}
