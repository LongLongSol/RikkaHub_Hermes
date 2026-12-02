package me.rerere.rikkahub.ui.components.richtext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeBlockPreviewTest {
    @Test
    fun `SVG and HTML auto preview wait for the fence to close or streaming to finish`() {
        assertFalse(shouldAutoPreviewCodeBlock("svg", true, isCodeBlockComplete(fenceClosed = false, streaming = true)))
        assertTrue(shouldAutoPreviewCodeBlock("svg", true, isCodeBlockComplete(fenceClosed = true, streaming = true)))
        assertTrue(shouldAutoPreviewCodeBlock("svg", true, isCodeBlockComplete(fenceClosed = false, streaming = false)))
        assertFalse(
            shouldAutoPreviewCodeBlock("html", true, isCodeBlockComplete(fenceClosed = false, streaming = true))
        )
        assertTrue(shouldAutoPreviewCodeBlock("html", true, isCodeBlockComplete(fenceClosed = true, streaming = true)))
        assertTrue(
            shouldAutoPreviewCodeBlock("html", true, isCodeBlockComplete(fenceClosed = false, streaming = false))
        )
    }

    @Test
    fun `auto preview respects setting and only applies to SVG and HTML`() {
        assertFalse(shouldAutoPreviewCodeBlock("svg", autoPreviewSvg = false, completeCodeBlock = true))
        assertFalse(shouldAutoPreviewCodeBlock("html", autoPreviewSvg = false, completeCodeBlock = true))
        assertFalse(shouldAutoPreviewCodeBlock("kotlin", autoPreviewSvg = true, completeCodeBlock = true))
    }

    @Test
    fun `inline SVG uses transparent background and content-fitted layout without 100vh`() {
        val svg = """<svg viewBox="0 0 640 260"></svg>"""
        val document = buildCodePreviewHtml(svg, "svg", inline = true)

        assertTrue(document.contains("background: transparent;"))
        assertFalse(document.contains("min-height: 100vh"))
        assertTrue(document.contains("AndroidPreviewBridge"))
        assertTrue(document.contains("setInteractiveTouch(true)"))
        assertTrue(document.contains(svg))
    }

    @Test
    fun `fullscreen SVG uses the requested white or theme background`() {
        val svg = """<svg width="10" height="10"></svg>"""

        for (background in listOf("#FFFFFF", "#121212FF")) {
            val document = buildCodePreviewHtml(svg, "svg", background = background, inline = false)
            assertTrue(document.contains("html, body { background: $background; }"))
        }
    }

    @Test
    fun `inline HTML injects viewport and DOM touch negotiation bridge while fullscreen keeps raw HTML`() {
        val html = "<html><body><input type=\"range\"></body></html>"

        val inlineDoc = buildCodePreviewHtml(html, "html", inline = true)
        assertTrue(inlineDoc.contains("""name="viewport""""))
        assertTrue(inlineDoc.contains("AndroidPreviewBridge"))
        assertTrue(inlineDoc.contains("setInteractiveTouch(true)"))
        assertTrue(inlineDoc.contains("touchAction"))
        assertTrue(inlineDoc.contains("-resize"))
        assertTrue(inlineDoc.contains("overflowX"))

        assertEquals(html, buildCodePreviewHtml(html, "html", background = "#121212FF", inline = false))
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
