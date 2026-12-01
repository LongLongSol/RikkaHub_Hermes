package me.rerere.rikkahub.ui.components.richtext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeBlockPreviewTest {
    @Test
    fun `SVG auto preview waits for the fence to close or streaming to finish`() {
        assertFalse(shouldAutoPreviewCodeBlock("svg", true, isCodeBlockComplete(fenceClosed = false, streaming = true)))
        assertTrue(shouldAutoPreviewCodeBlock("svg", true, isCodeBlockComplete(fenceClosed = true, streaming = true)))
        assertTrue(shouldAutoPreviewCodeBlock("svg", true, isCodeBlockComplete(fenceClosed = false, streaming = false)))
    }

    @Test
    fun `auto preview is opt-in and only applies to SVG`() {
        assertFalse(shouldAutoPreviewCodeBlock("svg", autoPreviewSvg = false, completeCodeBlock = true))
        assertFalse(shouldAutoPreviewCodeBlock("html", autoPreviewSvg = true, completeCodeBlock = true))
        assertFalse(shouldAutoPreviewCodeBlock("kotlin", autoPreviewSvg = true, completeCodeBlock = true))
    }

    @Test
    fun `inline SVG uses a transparent document background by default`() {
        val svg = """<svg viewBox="0 0 10 10"></svg>"""
        val document = buildCodePreviewHtml(svg, "svg")

        assertTrue(document.contains("html, body { background: transparent; }"))
        assertTrue(document.contains(svg))
    }

    @Test
    fun `fullscreen SVG uses the requested white or theme background`() {
        val svg = """<svg width="10" height="10"></svg>"""

        for (background in listOf("#FFFFFF", "#121212FF")) {
            val document = buildCodePreviewHtml(svg, "svg", background = background)
            assertTrue(document.contains("html, body { background: $background; }"))
        }
    }

    @Test
    fun `HTML preview keeps the original document`() {
        val html = "<html><body>Hello</body></html>"

        assertEquals(html, buildCodePreviewHtml(html, "html", background = "#121212FF"))
    }
}
