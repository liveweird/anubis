package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DocAnchors
import ch.nokillswit.anubis.checks.DocLinks
import ch.nokillswit.anubis.checks.DocNames
import ch.nokillswit.anubis.checks.Headings
import ch.nokillswit.anubis.checks.Unfenced
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The anchors of a Markdown document: headings, GitHub's slugs, repeats, attributes, and what a link may write. */
class DocAnchorsTest {
    private fun anchors(text: String) = DocAnchors.of(Unfenced.of(text).lines)

    private fun headings(text: String) = Headings.of(Unfenced.of(text).lines)

    private fun slugOf(heading: String) = DocAnchors.slug(DocAnchors.plain(heading))

    private fun seconds(block: () -> Unit): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1e9
    }

    @Test
    fun `a slug is what GitHub makes of a heading`() {
        val cases = mapOf(
            "Hello, World!" to "hello-world",
            "Usage" to "usage",
            "A & B" to "a--b",
            "C++ and C#" to "c-and-c",
            "Foo-Bar baz" to "foo-bar-baz",
            "snake_case name" to "snake_case-name",
            "Ünïcode Ünder" to "ünïcode-ünder",
            "日本語 見出し" to "日本語-見出し",
            "Café au lait" to "café-au-lait",
            "𝒜 beta" to "𝒜-beta",
            "Ⅷ 2024 plans" to "ⅷ-2024-plans",
            "🚀 Launch" to "-launch",
            "x² y³ ¹ ½ ①" to "x-y---",
            "Roman Ⅷ and ٣" to "roman-ⅷ-and-٣",
            "Selected logo — 22 November 2026" to "selected-logo--22-november-2026",
            "100% (done)" to "100-done",
            "" to "",
        )
        cases.forEach { (heading, slug) -> assertEquals(slug, DocAnchors.slug(heading), heading) }
    }

    @Test
    fun `a heading's text is read without images, link targets, tags and entities`() {
        val cases = mapOf(
            "`code` and [a link](https://x.io/a_b) end" to "code-and-a-link-end",
            "A ![logo](a.png) heading" to "a--heading",
            "[ref link][ref] text" to "ref-link-text",
            "[shortcut] text" to "shortcut-text",
            "<b>Bold</b> and <code>code</code>" to "bold-and-code",
            "Pairs: a < b and c > d" to "pairs-a--b-and-c--d",
            "Fish &amp; chips &#38; more" to "fish--chips--more",
            "Tom & Jerry; again" to "tom--jerry-again",
            "A & B &; C" to "a--b--c",
            "![unclosed image" to "unclosed-image",
            "[open](unclosed paren" to "openunclosed-paren",
            "![alt] no destination" to "-no-destination",
            "[a][unclosed" to "aunclosed",
            "<unclosed tag" to "unclosed-tag",
            "Hi!" to "hi",
            "x ](y) ](z)" to "x--",
            "<a><a><a" to "a",
            "Trailing]" to "trailing",
            "Tom &" to "tom-",
            "&amp x" to "amp-x",
            "x </b>" to "x-",
            "ends with <" to "ends-with-",
            "empty <> tag" to "empty--tag",
        )
        cases.forEach { (heading, slug) -> assertEquals(slug, slugOf(heading), heading) }
    }

    @Test
    fun `ATX and setext headings are found, and a line that only looks like one is not`() {
        val text = listOf(
            "# One", "## Two ##", "### Three #", "#### C#", "##### Five\t", "###### Six", "####### Seven", "#NoSpace", "    # code",
            "   # indented three", "#", "# ", "Setext one", "===", "", "Setext two", "---", "", "- item", "---", "", "Para", "text", "***",
            "", "1. one", "===", "", "> quote", "===", "", "| a | b |", "---", "", "---", "", "Line", "   ---   ", "text", "===x",
            "", "Last", "-", "", "#\tTabbed", "# ###",
        ).joinToString("\n")
        assertEquals(
            listOf(
                "One", "Two", "Three", "C#", "Five", "Six", "indented three", "", "", "Setext one", "Setext two", "Line", "Last",
                "Tabbed", "",
            ),
            headings(text),
        )
    }

    @Test
    fun `a setext underline needs the line right before it, and a paragraph that is no code`() {
        val text = "Gap\n<!-- hidden\ncomment -->\n===\n\n    code\n===\n\n\tcode\n---\n\n2) item\n---\n\n" +
            "12 plain words\n---\n\nFence gap\n```\ncode\n```\n===\n"
        assertEquals(listOf("12 plain words"), headings(text))
    }

    @Test
    fun `a code span is kept as written, whatever it holds`() {
        val cases = mapOf(
            "`Result<T>`" to "resultt",
            "Use `Map<K, V>` here" to "use-mapk-v-here",
            "`a &lt; b`" to "a-lt-b",
            "`[x](y)` end" to "xy-end",
            "`![i](u)` and `a]b`" to "iu-and-ab",
            "`` a`b `` tail" to "ab-tail",
            "` padded ` and `  ` blank" to "padded-and----blank",
            "` unclosed and <b>x</b>" to "-unclosed-and-x",
            "``` two ``` `one`" to "two-one",
            "` lead` and `tail ` x" to "-lead-and-tail--x",
            "`a``b`" to "ab",
        )
        cases.forEach { (heading, slug) -> assertEquals(slug, slugOf(heading), heading) }
    }

    @Test
    fun `a heading inside a block quote or a list item is a heading, with the marker left out`() {
        val text = listOf(
            "> ## Note", ">> ### Deep", ">## Tight", "- ## Bullet", "* ## Star", "+ ## Plus", "1. ## Ordered", "12) ## Paren",
            "> - ## Both", "- > ## Other way", "   > ## Three", "    > ## Four", "-## No gap", "10 ## No dot", "1234567890. ## Ten digits",
            "1.## No space", "- plain item", "> plain quote", ">", "-\t## Tab bullet",
        ).joinToString("\n")
        assertEquals(
            listOf("Note", "Deep", "Tight", "Bullet", "Star", "Plus", "Ordered", "Paren", "Both", "Other way", "Three", "Tab bullet"),
            headings(text),
        )
        val anchors = anchors("> ## Note\n- ## A list heading\n")
        assertTrue(anchors.has("note") && anchors.has("a-list-heading"))
    }

    @Test
    fun `a setext heading of several lines is the whole paragraph, as github-slugger reads its line ends`() {
        val text = "Foo\n  bar \nbaz\n===\n\nSecond\nparagraph\n---\n\nSingle\n===\n\nlost\n```\nx\n```\ncontinued\n---\n"
        assertEquals(listOf("Foo\nbar\nbaz", "Second\nparagraph", "Single", "continued"), headings(text))
        val doc = anchors("Foo\nbar\n===\n")
        assertTrue(doc.has("foobar"), "github-slugger deletes the line end")
        assertTrue(doc.has("foo-bar"), "and a reader who counts it as a space is accepted too")
        assertFalse(doc.has("foo"))
        val twice = anchors("Foo\nbar\n===\n\n# Foobar\n")
        assertTrue(twice.has("foobar") && twice.has("foobar-1"))
    }

    @Test
    fun `a front matter that opens the file is no heading, and one that does not is read`() {
        assertEquals(listOf("Shown"), headings("---\ntitle: x\n# Hidden\n---\n# Shown\n"))
        assertEquals(listOf("Shown"), headings("---\n# Hidden\n...\n# Shown\n"))
        assertEquals(listOf("Open"), headings("---\n# Open\n"), "no closing line, no front matter")
        assertEquals(listOf("H", "S"), headings("```\nx\n```\n---\n# H\n---\n# S\n"), "the file does not start with it")
        assertEquals(listOf("Hidden?", "Not first"), headings("\n---\n# Hidden?\n---\n# Not first\n"))
        assertEquals(emptyList(), Headings.of(emptyList()))
    }

    @Test
    fun `a heading in a fenced block or a comment is no heading`() {
        val text = "# Real\n```\n# Fenced\n```\n<!--\n# Commented\n-->\n~~~\nSetext\n===\n~~~\n"
        assertEquals(listOf("Real"), headings(text))
    }

    @Test
    fun `the first heading keeps its slug, repeats are numbered and a slug that is taken is skipped`() {
        val repeats = anchors("# Usage\n## Usage\n### Usage\n")
        assertTrue(listOf("usage", "usage-1", "usage-2").all { repeats.has(it) })
        assertFalse(repeats.has("usage-3"))
        val literal = anchors("# foo\n# foo-1\n# foo\n# foo\n")
        assertTrue(listOf("foo", "foo-1", "foo-2", "foo-3").all { literal.has(it) })
        assertFalse(literal.has("foo-4"))
        val again = anchors("# a-1\n# a-1\n# a\n# a\n")
        assertTrue(listOf("a-1", "a-1-1", "a", "a-2").all { again.has(it) }, "a-1 is taken, so the second a is a-2")
    }

    @Test
    fun `a link's fragment is matched leniently`() {
        val doc = anchors(
            "# Snake_case and _emphasis_\n## Ünïcode\n## Fish &amp; Chips\n<a id=\"Manual-ID\"></a>\n<a href=\"x\" name='legacy'>x</a>\n",
        )
        assertTrue(doc.has("snake_case-and-emphasis"))
        assertTrue(doc.has("snakecase-and-emphasis"))
        assertTrue(doc.has("SNAKE_CASE-and-_emphasis_"))
        assertTrue(doc.has("%C3%9Cn%C3%AFcode"))
        assertTrue(doc.has("fish--chips"))
        assertTrue(doc.has("manual-id"))
        assertTrue(doc.has("Legacy"))
        assertFalse(doc.has("snake-case"))
        assertFalse(doc.has("missing"))
        assertFalse(doc.has("href"))
    }

    @Test
    fun `the id and name attributes of tags count, wherever they are on a line, and nothing else that looks like them`() {
        val text = "a <span id=one>no quotes</span> <b data-id=\"two\"> <i id=\"three\" name=\"four\"> <i id=\"five> text\n" +
            "<1 id=\"six\"> `<a id=\"seven\">` <a id = \"eight\"> <a\tid=\"nine\"> <<a id=\"ten\">> <id=\"zero\"> <a id=>\n" +
            "<a id=\"unclosed\"\ntail <"
        val doc = anchors(text)
        assertEquals(
            mapOf("three" to true, "four" to true, "nine" to true, "ten" to true, "two" to false, "one" to false, "six" to false),
            listOf("three", "four", "nine", "ten", "two", "one", "six").associateWith { doc.has(it) },
        )
        assertFalse(doc.has("seven"), "a code span is no tag")
        assertFalse(doc.has("eight"))
        assertFalse(doc.has("unclosed"))
        assertFalse(doc.has("zero"), "an attribute needs a space before it")
        assertFalse(doc.has("five"), "the tag ends at its first >, before the quote closes")
    }

    @Test
    fun `a fragment that is not valid percent-encoding is matched as written`() {
        val doc = anchors("# 100% done\n")
        assertTrue(doc.has("100-done"))
        assertFalse(doc.has("100%zz"))
    }

    @Test
    fun `links name their fragment, and only a fragment that can name a heading is read`() {
        fun fragments(text: String) = DocLinks.of(3, text).map { it.target to it.path }
        assertEquals(
            listOf("#top-of" to "", "docs/a%20b.md#x" to "docs/a b.md", "../R.md?plain=1#h" to "../R.md", "/root.md#r" to "/root.md"),
            fragments("[a](#top-of) [b](docs/a%20b.md#x) [c](../R.md?plain=1#h) [d](</root.md#r>)"),
        )
        assertEquals(emptyList(), fragments("[a](#) [b](#top) [c](#TOP) [d](a.md#L12) [e](a.md#L12-L20) [f](a.md#l12C3-L20C5) [g](a.md)"))
        assertEquals(listOf("#list" to "", "#lemon" to "", "#l" to "", "#l1x" to ""), fragments("[a](#list) [b](#lemon) [c](#l) [d](#l1x)"))
        assertEquals(
            emptyList(),
            fragments("[a](https://x.io/a.md#h) [b](mailto:me@x.io#h) [c](//cdn.io/a.md#h) [d](HTTP://x.io#h) [e](a+b.c-d:x#h)"),
        )
        assertEquals(
            listOf("1a:b.md#h" to "1a:b.md", "a/b:c.md#h" to "a/b:c.md", "éa:b.md#h" to "éa:b.md"),
            fragments("[a](1a:b.md#h) [b](a/b:c.md#h) [c](éa:b.md#h)"),
        )
    }

    @Test
    fun `a reference definition names its fragment, a footnote or a half definition does not`() {
        fun fragments(text: String) = DocLinks.of(1, text).map { it.target }
        assertEquals(listOf("a.md#x"), fragments("[ref]: a.md#x"))
        assertEquals(listOf("b.md#y"), fragments("   [ref]: <b.md#y> \"Title\""))
        assertEquals(listOf("c.md#z"), fragments("[ref]: c.md#z 'Title'"))
        assertEquals(listOf("d.md#w"), fragments("[ref]: d.md#w (Title)"))
        assertEquals(emptyList(), fragments("[ref]: e.md#v and words"))
        assertEquals(emptyList(), fragments("[^1]: a.md#x"))
        assertEquals(emptyList(), fragments("    [ref]: a.md#x"))
        assertEquals(emptyList(), fragments("[]: a.md#x"))
        assertEquals(emptyList(), fragments("[ref] a.md#x"))
        assertEquals(emptyList(), fragments("[ref]:"))
        assertEquals(emptyList(), fragments("text [ref]: a.md#x"))
        assertEquals(emptyList(), fragments(""))
    }

    @Test
    fun `a bare file name is one segment with a source-shaped extension and optional line numbers`() {
        val names = listOf(
            "Main.kt", "Main.kt:12", "Main.kt:12-20", "build.gradle.kts", "a-b_c@1+2.test.tsx", "x.Y9", "Foo.Test",
        )
        names.forEach { assertEquals(it.substringBefore(':'), DocNames.of(it), it) }
        val none = listOf(
            "", "Main", ".gitignore", ".env.kt", "src/Main.kt", "Main.kt:", "Main.kt:abc", "Main.kt:12-", "Main.kt:1:2", "Main.",
            "Main. kt", "Main kt", "a...kt", "Main.k-t", "Über.kt", "http://x.io/a.kt", "e.g.", "v1.2.3.", "`Main.kt`", "Main.kt()",
        )
        none.forEach { assertNull(DocNames.of(it), it) }
        assertNull(DocNames.of("a".repeat(5000) + ".kt"))
        assertEquals("kt", DocNames.extension("Main.kt"))
        assertEquals("tsx", DocNames.extension("a.test.tsx"))
    }

    @Test
    fun `a hundred thousand headings, and lines made to be slow, are read in no time`() {
        val repeated = (1..100_000).joinToString("\n") { "## Same" }
        val numbered = (1..100_000).joinToString("\n") { "## Heading $it" }
        val tricky = listOf("](".repeat(30_000), "<".repeat(30_000), "![".repeat(30_000), "&".repeat(30_000), "[".repeat(30_000) + "](")
            .joinToString("\n") { "# $it)" }
        var same: DocAnchors? = null
        val took = seconds {
            same = anchors(repeated)
            assertTrue(anchors(numbered).has("heading-99999"))
            assertEquals(5, headings(tricky).size)
            anchors(tricky)
            anchors(("<a id=\"x\" " + "<".repeat(20_000) + "\n").repeat(500))
        }
        assertTrue(checkNotNull(same).has("same-99999"))
        assertFalse(checkNotNull(same).has("same-100000"))
        assertTrue(took < 30.0, "took $took s")
    }
}
