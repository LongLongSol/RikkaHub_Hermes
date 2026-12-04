package me.rerere.rikkahub.ui.pages.hermes

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.net.toFile
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.providers.hermes.HermesAttachment
import me.rerere.ai.provider.providers.hermes.HermesRpcException
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.files.saveUploadFromBytes
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

private const val MAX_ATTACHMENT_BYTES = 25 * 1024 * 1024
private val imageExtensions = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

internal suspend fun importHermesAttachment(
    context: Context,
    files: FilesManager,
    uri: Uri,
    image: Boolean,
): UIMessagePart = withContext(Dispatchers.IO) {
    val mime = files.getFileMimeType(uri) ?: "application/octet-stream"
    val fallbackExt = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    val name = files.getFileNameFromUri(uri) ?: listOfNotNull(if (image) "image" else "file", fallbackExt).joinToString(".")
    if (image) validateImageName(name)
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readAttachment(image) }
        ?: throw IOException("无法读取附件 $name")
    val entity = files.saveUploadFromBytes(bytes, name, mime)
    val local = files.getFile(entity).toUri().toString()
    if (image) UIMessagePart.Image(local) else UIMessagePart.Document(local, name, mime)
}

internal fun UIMessagePart.hermesAttachment(): HermesAttachment = when (this) {
    is UIMessagePart.Image -> {
        val file = url.toUri().toFile()
        HermesAttachment(this, file.name, "") {
            withContext(Dispatchers.IO) {
                validateImageName(file.name)
                Base64.encodeToString(file.inputStream().use { it.readAttachment(image = true) }, Base64.NO_WRAP)
            }
        }
    }
    is UIMessagePart.Document -> {
        val file = url.toUri().toFile()
        HermesAttachment(this, fileName, mime) {
            withContext(Dispatchers.IO) {
                Base64.encodeToString(file.inputStream().use { it.readAttachment(image = false) }, Base64.NO_WRAP)
            }
        }
    }
    else -> error("Hermes 支持图片、文件和 PDF 附件")
}

private fun validateImageName(name: String) {
    if (name.substringAfterLast('.', "").lowercase() !in imageExtensions) {
        throw IOException("此图片格式不受支持，请选择 PNG、JPEG、GIF、WebP 或 BMP。")
    }
}

private fun InputStream.readAttachment(image: Boolean): ByteArray {
    val label = if (image) "图片" else "文件"
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val size = read(buffer, 0, minOf(buffer.size, MAX_ATTACHMENT_BYTES + 1 - output.size()))
        if (size < 0) break
        if (size + output.size() > MAX_ATTACHMENT_BYTES) throw IOException("${label}超过 25 MB，请选择更小的附件。")
        output.write(buffer, 0, size)
    }
    if (output.size() == 0) throw IOException("${label}内容为空。")
    return output.toByteArray()
}

internal fun Exception.hermesAttachmentMessage(): String = when ((this as? HermesRpcException)?.code) {
    4015L -> "附件内容或文件名缺失，请重新选择。"
    4016L -> "此图片格式不受支持，请选择 PNG、JPEG、GIF、WebP 或 BMP。"
    4017L -> "图片内容为空或无法解码，请重新选择。"
    4018L -> "图片超过 25 MB，请选择更小的图片。"
    5027L -> "Hermes 无法保存图片，请稍后重试。"
    5028L -> "Hermes 无法保存附件或转换 PDF。请检查文件后重试。"
    else -> message ?: "无法发送附件，请重试。"
}
