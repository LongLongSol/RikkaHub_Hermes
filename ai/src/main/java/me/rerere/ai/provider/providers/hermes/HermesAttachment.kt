package me.rerere.ai.provider.providers.hermes

import me.rerere.ai.ui.UIMessagePart

class HermesAttachment(
    val part: UIMessagePart,
    val name: String,
    val mime: String,
    val readBase64: suspend () -> String,
) {
    val isImage get() = part is UIMessagePart.Image
}

internal fun String.referenceValue(): String {
    val value = trim()
    val quote = value.firstOrNull()
    return if (value.length >= 2 && quote in listOf('`', '"', '\'') && value.last() == quote) {
        value.substring(1, value.lastIndex)
    } else {
        value
    }
}
