package me.rerere.rikkahub.ui.components.ai

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import me.rerere.ai.ui.UIMessagePart
import kotlin.math.roundToInt

private const val IMAGE_ANNOTATIONS = "image_annotations"

@Serializable
internal data class ImageAnnotation(val x: Float, val y: Float, val text: String) {
    init {
        require(x in 0f..1f && y in 0f..1f && text.isNotBlank())
    }
}

internal fun UIMessagePart.Image.imageAnnotations(): List<ImageAnnotation> {
    val stored = metadata?.get(IMAGE_ANNOTATIONS) ?: return emptyList()
    return runCatching { Json.decodeFromJsonElement<List<ImageAnnotation>>(stored) }
        .getOrDefault(emptyList())
}

internal fun UIMessagePart.Image.hasImageAnnotationsMetadata(): Boolean =
    metadata?.containsKey(IMAGE_ANNOTATIONS) == true

internal fun UIMessagePart.Image.hasImageAnnotationsChanged(annotations: List<ImageAnnotation>): Boolean {
    val stored = imageAnnotations()
    if (annotations != stored) return true
    return annotations.isEmpty() && hasImageAnnotationsMetadata()
}

internal fun UIMessagePart.Image.withImageAnnotations(annotations: List<ImageAnnotation>): UIMessagePart.Image {
    val fields = metadata.orEmpty() - IMAGE_ANNOTATIONS
    val updated = if (annotations.isEmpty()) fields else fields + (
        IMAGE_ANNOTATIONS to Json.encodeToJsonElement(annotations)
    )
    return copy(metadata = updated.takeIf { it.isNotEmpty() }?.let(::JsonObject))
}

internal fun List<UIMessagePart>.appendImageAnnotations(): List<UIMessagePart> {
    val images = filterIsInstance<UIMessagePart.Image>()
    val sections = images.mapIndexedNotNull { index, image ->
        val annotations = image.imageAnnotations()
        if (annotations.isEmpty()) return@mapIndexedNotNull null
        buildString {
            if (images.size > 1) appendLine("图${index + 1}")
            annotations.forEachIndexed { pin, annotation ->
                if (pin > 0) appendLine()
                val x = (annotation.x * 100).roundToInt()
                val y = (annotation.y * 100).roundToInt()
                append("${pin + 1}. ($x%, $y%) ${annotation.text}")
            }
        }
    }
    if (sections.isEmpty()) return this

    val block = sections.joinToString(separator = "\n\n", prefix = "[图片批注]\n")
    val textIndex = indexOfLast { it is UIMessagePart.Text }
    if (textIndex < 0) return this + UIMessagePart.Text(block)

    fun appendBlock(text: String) = if (text.isBlank()) block else text + "\n\n" + block
    val part = this[textIndex] as UIMessagePart.Text
    return toMutableList().apply {
        this[textIndex] = part.copy(
            text = appendBlock(part.text),
            originalUserText = part.originalUserText?.let(::appendBlock),
        )
    }
}
