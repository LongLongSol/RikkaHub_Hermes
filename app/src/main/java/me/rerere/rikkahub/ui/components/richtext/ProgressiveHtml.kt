package me.rerere.rikkahub.ui.components.richtext

internal data class ProgressiveHtmlSnapshot(
    val styles: String,
    val bodyHtml: String,
    val hasScript: Boolean,
)

private val htmlVoidElements = setOf(
    "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr",
)
private val visibleHtmlElements = setOf(
    "audio", "button", "embed", "hr", "img", "input", "meter", "progress", "select", "table", "textarea", "video",
)
private val htmlRawTextElements = setOf("textarea", "title", "xmp", "iframe", "noembed", "noscript")

private class OpenHtmlElement(
    val name: String,
    val parent: OpenHtmlElement?,
    val previousWithSameName: OpenHtmlElement?,
)

internal fun extractProgressiveHtml(rawCode: String): ProgressiveHtmlSnapshot? =
    parseProgressiveHtml(rawCode, complete = false)

internal fun completeProgressiveHtml(rawCode: String): ProgressiveHtmlSnapshot =
    checkNotNull(parseProgressiveHtml(rawCode, complete = true))

private fun parseProgressiveHtml(rawCode: String, complete: Boolean): ProgressiveHtmlSnapshot? {
    val styles = StringBuilder()
    val body = StringBuilder()
    val openByName = HashMap<String, OpenHtmlElement>()
    var open: OpenHtmlElement? = null
    var safeOpen: OpenHtmlElement? = null
    var safeEnd = 0
    var hasVisibleContent = false
    var hasTextOnLine = false
    var inBody = true // A fragment can start directly with content.
    var explicitBody = false
    var bodyEnded = false
    var svgDepth = 0

    fun markSafe() {
        if (svgDepth == 0 && (hasVisibleContent || complete)) {
            safeOpen = open
            safeEnd = body.length
            hasTextOnLine = false
        }
    }

    fun resetBody() {
        body.setLength(0)
        openByName.clear()
        open = null
        safeOpen = null
        safeEnd = 0
        hasVisibleContent = false
        hasTextOnLine = false
    }

    var index = 0
    while (index < rawCode.length) {
        val char = rawCode[index]
        if (char != '<') {
            if (inBody) {
                body.append(char)
                if (svgDepth == 0) {
                    if (!char.isWhitespace()) {
                        hasVisibleContent = true
                        hasTextOnLine = true
                    } else if (char == '\n' && hasTextOnLine) {
                        markSafe()
                    }
                }
            }
            index++
            continue
        }

        val start = index
        if (rawCode.startsWith("<!--", start)) {
            val end = rawCode.indexOf("-->", start + 4)
            if (end == -1) break
            index = end + 3
            continue
        }
        if (svgDepth > 0 && rawCode.startsWith("<![CDATA[", start)) {
            val end = rawCode.indexOf("]]>", start + 9)
            if (end == -1) break
            index = end + 3
            body.append(rawCode, start, index)
            continue
        }
        val next = rawCode.getOrNull(start + 1) ?: break
        if (next == '!' || next == '?') {
            val end = findMarkupTagEnd(rawCode, start + 2)
            if (end == -1) break
            index = end + 1
            continue
        }

        val closing = next == '/'
        val nameStart = start + if (closing) 2 else 1
        val first = rawCode.getOrNull(nameStart) ?: break
        if (first !in 'a'..'z' && first !in 'A'..'Z') {
            if (inBody) {
                body.append('<')
                if (svgDepth == 0) {
                    hasVisibleContent = true
                    hasTextOnLine = true
                }
            }
            index++
            continue
        }
        var nameEnd = nameStart + 1
        while (nameEnd < rawCode.length && !rawCode[nameEnd].isHtmlTagDelimiter()) nameEnd++
        val name = rawCode.substring(nameStart, nameEnd).lowercase()
        val tagEnd = findMarkupTagEnd(rawCode, nameEnd)
        if (tagEnd == -1) break
        index = tagEnd + 1
        val selfClosing = rawCode[tagEnd - 1] == '/'

        val isScriptOrStyle = name == "script" || name == "style"
        if (!closing && (isScriptOrStyle || (svgDepth == 0 && name in htmlRawTextElements))) {
            if (svgDepth > 0 && selfClosing) continue
            val closeStart = findHtmlRawTextClose(rawCode, index, name)
            if (closeStart == -1) break
            val closeEnd = findMarkupTagEnd(rawCode, closeStart + name.length + 2)
            if (closeEnd == -1) break
            if (name == "style") {
                if (styles.isNotEmpty()) styles.append('\n')
                styles.append(rawCode, index, closeStart)
            }
            index = closeEnd + 1
            if (inBody && !isScriptOrStyle && name != "title") {
                body.append(rawCode, start, index)
                if (name in visibleHtmlElements || name == "xmp") hasVisibleContent = true
                markSafe()
            }
            continue
        }

        if (svgDepth > 0) {
            body.append(rawCode, start, index)
            if (name == "svg") {
                if (closing) {
                    svgDepth--
                    if (svgDepth == 0) {
                        hasVisibleContent = true
                        markSafe()
                    }
                } else if (!selfClosing) {
                    svgDepth++
                }
            }
            continue
        }

        when {
            closing && (name == "body" || name == "html") -> {
                if (inBody) markSafe()
                inBody = false
                bodyEnded = true
            }
            !closing && !explicitBody && !bodyEnded && (name == "html" || name == "head" || name == "body") -> {
                resetBody()
                explicitBody = name == "body"
                inBody = explicitBody
            }
            closing && name == "head" && !explicitBody && !bodyEnded -> {
                resetBody()
                inBody = true
            }
            !inBody -> Unit
            else -> {
                body.append(rawCode, start, index)
                when {
                    name == "svg" && !closing -> {
                        if (selfClosing) {
                            hasVisibleContent = true
                            markSafe()
                        } else {
                            svgDepth = 1
                        }
                    }
                    closing -> {
                        val matching = openByName[name]
                        if (matching != null) {
                            // Each opening tag can be popped at most once, even with omitted end tags.
                            while (open !== matching.parent) {
                                val element = checkNotNull(open)
                                val previous = element.previousWithSameName
                                if (previous == null) {
                                    openByName.remove(element.name)
                                } else {
                                    openByName[element.name] = previous
                                }
                                open = element.parent
                            }
                        }
                        markSafe()
                    }
                    else -> {
                        if (name in visibleHtmlElements) hasVisibleContent = true
                        if (selfClosing || name in htmlVoidElements) {
                            markSafe()
                        } else {
                            val element = OpenHtmlElement(name, open, openByName[name])
                            open = element
                            openByName[name] = element
                        }
                    }
                }
            }
        }
    }

    if (complete && inBody) markSafe()
    if (!complete && safeEnd == 0) return null
    body.setLength(safeEnd)
    var element = safeOpen
    while (element != null) {
        body.append("</").append(element.name).append('>')
        element = element.parent
    }
    return ProgressiveHtmlSnapshot(styles.toString(), body.toString(), rawCode.contains("<script", ignoreCase = true))
}

private fun Char.isHtmlTagDelimiter(): Boolean = isWhitespace() || this == '/' || this == '>' || this == '<'

private fun findHtmlRawTextClose(code: String, start: Int, name: String): Int {
    val closingTag = "</$name"
    var index = code.indexOf('<', start)
    while (index != -1) {
        if (code.regionMatches(index, closingTag, 0, closingTag.length, ignoreCase = true) &&
            code.getOrNull(index + closingTag.length)?.isHtmlTagDelimiter() == true
        ) {
            return index
        }
        index = code.indexOf('<', index + 1)
    }
    return -1
}

internal fun findMarkupTagEnd(code: String, start: Int): Int {
    var quote: Char? = null
    for (index in start until code.length) {
        val char = code[index]
        if (quote != null) {
            if (char == quote) quote = null
        } else {
            when (char) {
                '\'', '"' -> quote = char
                '>' -> return index
                '<' -> return -1
            }
        }
    }
    return -1
}
