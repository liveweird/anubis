package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DocImport
import ch.nokillswit.anubis.checks.DocLink
import ch.nokillswit.anubis.checks.DocSpan
import ch.nokillswit.anubis.checks.Markdown
import kotlin.test.Test
import kotlin.test.assertEquals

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

    @Test
    fun `a very long line neither overflows the stack nor takes long`() {
        val long = "[" + "x ".repeat(200_000) + "](docs/long.md)"
        assertEquals(listOf("docs/long.md"), paths(long))
        assertEquals(emptyList(), links("[" + "[a]".repeat(1000) + "(docs/x.md"))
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
}
