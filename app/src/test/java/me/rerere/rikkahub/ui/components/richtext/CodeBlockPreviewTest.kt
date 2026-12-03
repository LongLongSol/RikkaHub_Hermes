package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.ui.unit.dp
import me.rerere.bettertext.markdown.MarkdownBlock
import me.rerere.bettertext.markdown.MarkdownStreamParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeBlockPreviewTest {
    @Test
    fun `preview grows with its content up to a window-wide cap`() {
        assertEquals(300.dp, previewHeightPolicy(300.dp, 600.dp, expanded = false))
        assertEquals(420.dp, previewHeightPolicy(420.dp, 600.dp, expanded = false))
        assertEquals(420.dp, previewHeightPolicy(1_200.dp, 600.dp, expanded = false))
        assertEquals(420.dp, previewHeightPolicy(1_800.dp, 600.dp, expanded = false))
    }

    @Test
    fun `expanding shows the whole document and collapsing returns to the cap`() {
        assertEquals(420.dp, previewHeightPolicy(1_801.dp, 600.dp, expanded = false))
        assertEquals(1_801.dp, previewHeightPolicy(1_801.dp, 600.dp, expanded = true))
        assertTrue(isPreviewCapped(1_801.dp, 600.dp, expanded = false))
        assertFalse(isPreviewCapped(1_801.dp, 600.dp, expanded = true))
        assertFalse(isPreviewCapped(300.dp, 600.dp, expanded = false))
    }

    @Test
    fun `unmeasured preview uses its initial height or the floor`() {
        assertEquals(120.dp, previewHeightPolicy(null, 600.dp, expanded = false))
        assertEquals(120.dp, previewHeightPolicy(null, 600.dp, expanded = false, initialHeightDp = 24.dp))
        assertEquals(320.dp, previewHeightPolicy(null, 600.dp, expanded = false, initialHeightDp = 320.dp))
        assertEquals(120.dp, previewHeightPolicy(null, 600.dp, expanded = false, initialHeightDp = 1_801.dp))
    }

    @Test
    fun `measured and collapsed heights stay above the floor`() {
        assertEquals(120.dp, previewHeightPolicy(24.dp, 600.dp, expanded = false))
        assertEquals(120.dp, previewHeightPolicy(24.dp, 600.dp, expanded = true))
        assertEquals(120.dp, previewHeightPolicy(400.dp, 80.dp, expanded = false))
    }

    @Test
    fun `preview keeps natural height while the window height is unavailable`() {
        assertEquals(400.dp, previewHeightPolicy(400.dp, 0.dp, expanded = false))
    }

    @Test
    fun `a closed fence or an ended stream completes the code block`() {
        assertFalse(isCodeBlockComplete(fenceClosed = false, streaming = true))
        assertTrue(isCodeBlockComplete(fenceClosed = true, streaming = true))
        assertTrue(isCodeBlockComplete(fenceClosed = false, streaming = false))
    }

    @Test
    fun `progressive SVG waits for an opening tag and a complete graphic`() {
        for (code in listOf("<svg", """<svg width="10"""", "<svg></svg>", "<svg/>", "<svg><g/>", "<svg><rect")) {
            assertNull(code, extractProgressiveSvg(code))
        }
    }

    @Test
    fun `progressive SVG closes open groups after their last complete graphic`() {
        val prefix = """<svg><g id="outer"><g><rect width="10"/>"""
        assertEquals(
            "$prefix</g></g></svg>",
            extractProgressiveSvg(prefix + """<rect x="1"""),
        )
        assertEquals(
            "<svg><path/></svg>",
            extractProgressiveSvg("<svg><path/><g><rect"),
        )
    }

    @Test
    fun `progressive SVG includes atomic elements only after their closing tags`() {
        val rect = "<svg><rect/>"
        val defs = "<defs><linearGradient id='paint'><stop offset='0'/></linearGradient>"
        val text = "<text><![CDATA[a < b]]><tspan>label</tspan>"

        assertNull(extractProgressiveSvg("<svg>$defs"))
        assertNull(extractProgressiveSvg("<svg>$text"))
        assertNull(extractProgressiveSvg("<svg>$defs<rect/></defs></svg>"))
        assertEquals("$rect</svg>", extractProgressiveSvg(rect + defs))
        assertEquals("<svg>$defs</defs><rect/></svg>", extractProgressiveSvg("<svg>$defs</defs><rect/>"))
        assertEquals("$rect</svg>", extractProgressiveSvg(rect + text))
        assertEquals("$rect$text</text></svg>", extractProgressiveSvg("$rect$text</text><path"))
        assertEquals("$rect</svg>", extractProgressiveSvg("$rect<style>.cls { fill: red; }"))
    }

    @Test
    fun `progressive SVG skips comments and respects quoted tag delimiters`() {
        val root = """<svg aria-label="a > b">"""
        val comment = "<!-- <path/> -->"
        assertNull(extractProgressiveSvg(root + comment))
        assertEquals(
            "$root$comment<circle/></svg>",
            extractProgressiveSvg("<!-- <svg> -->$root$comment<circle/><!-- <rect/>"),
        )
    }

    @Test
    fun `progressive SVG preserves a complete document`() {
        val svg = """
            <svg viewBox="0 0 120 60" xmlns="http://www.w3.org/2000/svg">
              <defs><linearGradient id="paint"/></defs>
              <g><rect width="120" height="60"/><text>Label</text></g>
              <!-- footer -->
            </svg>
        """.trimIndent()
        assertEquals(svg, extractProgressiveSvg(svg))
    }

    @Test
    fun `progressive HTML waits for visible static content`() {
        for (code in listOf(
            """<div class="opt""",
            "<div>still writing",
            "<html><head><title>Quiz</title><style>body { color: red; }</style></head>",
            "<div> \n <div></div></div>",
            "<!-- <button>Start</button> -->",
            "<body><div><canvas></canvas></div><script>drawMap()</script>",
            "<div><svg><rect /></div>",
        )) {
            assertNull(code, extractProgressiveHtml(code))
        }
    }

    @Test
    fun `progressive HTML keeps completed quiz blocks and styles before a partial tag`() {
        val heading = """<div class="card" data-label="a > b"><h2>Quiz</h2><p>What is 2 + 2?</p>"""
        val buttons = "<button>A. 3</button><button>B. 4</button>"
        val markup = """<!doctype html><HTML><HEAD><STYLE media="all">.card { padding: 1em; }</STYLE></HEAD>""" +
            """<BODY class="quiz">$heading$buttons<style>button { display: block; }</style><button class="opt"""

        assertEquals(
            ProgressiveHtmlSnapshot(
                styles = ".card { padding: 1em; }\nbutton { display: block; }",
                bodyHtml = "$heading$buttons</div>",
                hasScript = false,
            ),
            extractProgressiveHtml(markup),
        )
    }

    @Test
    fun `progressive HTML excludes executable scripts and stops at unfinished raw text or comments`() {
        val heading = "<h2>Quiz</h2>"
        val option = "<button>Answer</button>"
        assertEquals(
            ProgressiveHtmlSnapshot("", "$heading$option", true),
            extractProgressiveHtml("""$heading<SCRIPT type="module">const html = "<div>";</SCRIPT>$option<script"""),
        )
        assertEquals(
            ProgressiveHtmlSnapshot("", heading, true),
            extractProgressiveHtml("$heading<script>const html = '$option'"),
        )
        assertEquals(
            ProgressiveHtmlSnapshot("", heading, false),
            extractProgressiveHtml("$heading<style>.card { color: red; "),
        )
        assertEquals(
            ProgressiveHtmlSnapshot("", heading, false),
            extractProgressiveHtml("$heading<!-- $option"),
        )
    }

    @Test
    fun `progressive HTML publishes completed lines and void tags while leaving unfinished text out`() {
        assertEquals(
            ProgressiveHtmlSnapshot("", "<h2>Quiz</h2>", false),
            extractProgressiveHtml("<h2>Quiz</h2><p>\nStill adding the question"),
        )
        assertEquals(
            ProgressiveHtmlSnapshot("", "<section><p>First line\n</p></section>", false),
            extractProgressiveHtml("<section><p>First line\nSecond line"),
        )
        assertEquals(
            ProgressiveHtmlSnapshot("", """<div><img src="picture.png"><br/><input><custom-widget/></div>""", false),
            extractProgressiveHtml("""<div><img src="picture.png"><br/><input><custom-widget/><button"""),
        )
    }

    @Test
    fun `progressive HTML keeps nested inline SVG atomic`() {
        val heading = "<h2>Chart</h2>"
        val svg = "<svg><svg><rect/></svg><title>Chart</title><circle/>"
        assertEquals(
            ProgressiveHtmlSnapshot("", "<div>$heading</div>", false),
            extractProgressiveHtml("<div>$heading$svg"),
        )
        assertEquals(
            ProgressiveHtmlSnapshot("", "<div>$heading$svg</svg></div>", false),
            extractProgressiveHtml("<div>$heading$svg</svg><p"),
        )
    }

    @Test
    fun `HTML completion flushes final text and respects document boundaries`() {
        assertEquals(
            ProgressiveHtmlSnapshot("", "<p>Body</p>", false),
            extractProgressiveHtml("<html><head><title>Title</title></head><p>Body</p></html><p>Ignored</p>"),
        )
        val withoutEndTag = "<html><body><p>Last line"
        assertNull(extractProgressiveHtml(withoutEndTag))
        assertEquals(
            ProgressiveHtmlSnapshot("", "<p>Last line</p>", false),
            completeProgressiveHtml(withoutEndTag),
        )
        val canvas = "<body><canvas></canvas><script>drawMap()</script></body>"
        assertNull(extractProgressiveHtml(canvas))
        assertTrue(completeProgressiveHtml(canvas).hasScript)
    }

    @Test
    fun `compact borders change preview layout for SVG HTML and Mermaid`() {
        for (language in listOf("svg", "html", "mermaid")) {
            assertEquals(
                CodeBlockPresentation.InlinePreview,
                codeBlockPresentation(
                    language,
                    completeCodeBlock = true,
                    autoPreviewSvg = true,
                    autoPreviewHtmlSvg = true,
                    compactPreviewBorder = true
                ),
            )
            assertEquals(
                CodeBlockPresentation.CardPreview,
                codeBlockPresentation(
                    language,
                    completeCodeBlock = true,
                    autoPreviewSvg = true,
                    autoPreviewHtmlSvg = true,
                    compactPreviewBorder = false
                ),
            )
        }
    }

    @Test
    fun `streaming preview fences select progressive SVG or HTML and keep Mermaid hidden`() {
        for ((language, expected) in mapOf(
            "svg" to CodeBlockPresentation.ProgressiveSvg,
            "html" to CodeBlockPresentation.ProgressiveHtml,
            "mermaid" to CodeBlockPresentation.StreamingPlaceholder,
        )) {
            val parser = MarkdownStreamParser()
            val text = "```$language\npreview content"
            val openBlock = parser.parse(text, true).blocks.single() as MarkdownBlock.CodeBlock
            assertFalse(openBlock.closed)

            for (compact in listOf(true, false)) {
                assertEquals(
                    expected,
                    codeBlockPresentation(
                        language,
                        completeCodeBlock = isCodeBlockComplete(fenceClosed = openBlock.closed, streaming = true),
                        autoPreviewSvg = language == "svg",
                        autoPreviewHtmlSvg = language == "html",
                        compactPreviewBorder = compact,
                    ),
                )
            }

            val closedBlock = parser.parse("$text\n```", true).blocks.single() as MarkdownBlock.CodeBlock
            assertTrue(closedBlock.closed)
        }
    }

    @Test
    fun `streaming code stays in source mode when preview is disabled or unavailable`() {
        for (language in listOf("kotlin", "svg", "html")) {
            assertEquals(
                CodeBlockPresentation.StreamingSource,
                codeBlockPresentation(
                    language,
                    completeCodeBlock = false,
                    autoPreviewSvg = language != "svg",
                    autoPreviewHtmlSvg = language != "html",
                    compactPreviewBorder = true,
                ),
            )
        }
        for (language in listOf("svg", "html")) {
            assertEquals(
                CodeBlockPresentation.StreamingSource,
                codeBlockPresentation(language, false, true, true, compactPreviewBorder = true, manualPreviewMode = false),
            )
            assertEquals(
                CodeBlockPresentation.Source,
                codeBlockPresentation(language, true, true, true, compactPreviewBorder = true, manualPreviewMode = false),
            )
        }
        assertEquals(
            CodeBlockPresentation.StreamingPlaceholder,
            codeBlockPresentation("mermaid", false, false, false, compactPreviewBorder = true),
        )
    }

    @Test
    fun `manual preview and Mermaid work with SVG and HTML auto preview disabled`() {
        assertEquals(
            CodeBlockPresentation.CardPreview,
            codeBlockPresentation(
                "svg",
                completeCodeBlock = true,
                autoPreviewSvg = false,
                autoPreviewHtmlSvg = false,
                compactPreviewBorder = false,
                manualPreviewMode = true,
            ),
        )
        assertEquals(
            CodeBlockPresentation.InlinePreview,
            codeBlockPresentation(
                "mermaid",
                completeCodeBlock = true,
                autoPreviewSvg = false,
                autoPreviewHtmlSvg = false,
                compactPreviewBorder = true
            ),
        )
    }

    @Test
    fun `streaming SVG shell uses transparent content-fitted layout and a DOM update bridge`() {
        val document = buildStreamingSvgShellHtml()

        assertTrue(document.contains("background: transparent;"))
        assertFalse(document.contains("min-height: 100vh"))
        assertTrue(document.contains("AndroidPreviewBridge"))
        assertTrue(document.contains("setInteractiveTouch(true)"))
        assertTrue(document.contains("window.__updateSvg"))
        assertTrue(document.contains("ResizeObserver"))
        assertTrue(document.contains("requestAnimationFrame(measure)"))
        assertTrue(document.contains("rikkaSvgFadeIn 180ms"))
    }

    @Test
    fun `streaming HTML shell reconciles DOM and coalesces height reports`() {
        val document = buildStreamingHtmlShellHtml()

        assertTrue(document.contains("""name="viewport""""))
        assertTrue(document.contains("background: transparent;"))
        assertTrue(document.contains("setInteractiveTouch(true)"))
        assertTrue(document.contains("window.__updateHtml"))
        assertTrue(document.contains("rikka-streaming-styles"))
        assertTrue(document.contains("rikkaHtmlFadeIn 180ms ease-out"))
        assertTrue(document.contains("ResizeObserver(scheduleMeasure)"))
        assertTrue(document.contains("requestAnimationFrame"))
        assertTrue(document.contains("Math.abs(height - lastHeight) >= 2"))
    }

    @Test
    fun `fullscreen SVG uses the requested white or theme background`() {
        val svg = """<svg width="10" height="10"></svg>"""

        for (background in listOf("#FFFFFF", "#121212FF")) {
            val document = buildFullscreenCodePreviewHtml(svg, "svg", background)
            assertTrue(document.contains("html, body { background: $background; }"))
        }
    }

    @Test
    fun `inline HTML injects viewport and DOM touch negotiation bridge while fullscreen keeps raw HTML`() {
        val html = "<html><body><input type=\"range\"></body></html>"

        val inlineDoc = injectInlineHtmlBridge(html)
        assertTrue(inlineDoc.contains("""name="viewport""""))
        assertTrue(inlineDoc.contains("AndroidPreviewBridge"))
        assertTrue(inlineDoc.contains("setInteractiveTouch(true)"))
        assertTrue(inlineDoc.contains("touchAction"))
        assertTrue(inlineDoc.contains("-resize"))
        assertTrue(inlineDoc.contains("overflowX"))

        assertEquals(html, buildFullscreenCodePreviewHtml(html, "html", background = "#121212FF"))
    }

    @Test
    fun `SVG aspect ratio estimation parses viewBox and width height attributes`() {
        val fromViewBox =
            estimateSvgAspectRatio("""<svg viewBox="0 0 640 260" xmlns="http://www.w3.org/2000/svg"></svg>""")
        assertNotNull(fromViewBox)
        assertEquals(640f / 260f, fromViewBox!!, 0.001f)

        val fromSize = estimateSvgAspectRatio("""<svg width="400" height="200"></svg>""")
        assertNotNull(fromSize)
        assertEquals(2.0f, fromSize!!, 0.001f)
    }
}
