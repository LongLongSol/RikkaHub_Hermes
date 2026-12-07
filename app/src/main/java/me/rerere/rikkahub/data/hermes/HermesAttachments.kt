package me.rerere.rikkahub.data.hermes

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.providers.hermes.HermesAttachment
import me.rerere.ai.provider.providers.hermes.HermesAttachmentQueueException
import me.rerere.ai.provider.providers.hermes.HermesRpcException
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.files.FileUtils
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.files.saveUploadFromBytes
import me.rerere.rikkahub.utils.ImageUtils
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException

private const val MAX_ATTACHMENT_BYTES = 25 * 1024 * 1024
private const val MAX_HEIF_IMAGE_SIZE = 4096
private const val JPEG_QUALITY = 95
private const val UNSUPPORTED_IMAGE_MESSAGE = "此图片格式不受支持，请选择 PNG、JPEG、GIF、WebP、BMP 或 HEIC。"

private val supportedImageExtensions = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
private val heifImageExtensions = setOf("heic", "heif")
private val allImageExtensions = supportedImageExtensions + heifImageExtensions

private val imageMimeToExtension = mapOf(
    "image/png" to "png",
    "image/x-png" to "png",
    "image/jpeg" to "jpg",
    "image/jpg" to "jpg",
    "image/pjpeg" to "jpg",
    "image/gif" to "gif",
    "image/webp" to "webp",
    "image/bmp" to "bmp",
    "image/x-ms-bmp" to "bmp",
    "image/x-bmp" to "bmp",
    "image/heic" to "heic",
    "image/heic-sequence" to "heic",
    "image/heif" to "heif",
    "image/heif-sequence" to "heif",
)

private val imageExtensionToMime = mapOf(
    "png" to "image/png",
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "gif" to "image/gif",
    "webp" to "image/webp",
    "bmp" to "image/bmp",
    "heic" to "image/heic",
    "heif" to "image/heif",
)

private data class ResolvedImageFormat(
    val mime: String,
    val extension: String,
    val needsJpegTranscode: Boolean,
)

suspend fun importHermesAttachment(
    context: Context,
    files: FilesManager,
    uri: Uri,
    image: Boolean,
): UIMessagePart = withContext(Dispatchers.IO) {
    val rawMime = files.getFileMimeType(uri)
    val rawName = files.getFileNameFromUri(uri)
        ?: if (uri.scheme == "file") uri.lastPathSegment?.substringAfterLast('/') else null
    if (image) {
        val format = resolveImageFormat(rawMime, rawName)
        val name = ensureImageFileName(rawName, format)
        val bytes = if (format.needsJpegTranscode) {
            transcodeHeifToJpeg(
                openStream = { context.contentResolver.openInputStream(uri) },
                correctOrientation = { ImageUtils.correctImageOrientation(context, uri, it) },
                missingError = "无法读取附件 $name",
            )
        } else {
            context.contentResolver.openInputStream(uri)?.use { it.readAttachment(image = true) }
                ?: throw IOException("无法读取附件 $name")
        }
        val entity = files.saveUploadFromBytes(bytes, name, format.mime)
        val local = files.getFile(entity).toUri().toString()
        UIMessagePart.Image(local)
    } else {
        val mime = rawMime ?: "application/octet-stream"
        val fallbackExt = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        val name = rawName?.takeIf { it.isNotBlank() }
            ?: listOfNotNull("file", fallbackExt).joinToString(".")
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readAttachment(image = false) }
            ?: throw IOException("无法读取附件 $name")
        val entity = files.saveUploadFromBytes(bytes, name, mime)
        val local = files.getFile(entity).toUri().toString()
        UIMessagePart.Document(local, name, mime)
    }
}

fun UIMessagePart.hermesAttachment(): HermesAttachment = when (this) {
    is UIMessagePart.Image -> {
        val file = url.toUri().toFile()
        val ext = file.name.fileExtensionOrNull()
        val initialMime = ext?.let { imageExtensionToMime[it] }
        val isHeif = ext != null && ext in heifImageExtensions
        val attachmentName = if (isHeif) "${file.name.substringBeforeLast('.')}.jpg" else file.name
        val attachmentMime = if (isHeif) "image/jpeg" else initialMime.orEmpty()
        HermesAttachment(this, attachmentName, attachmentMime) {
            withContext(Dispatchers.IO) {
                if (!file.isFile) throw IOException("无法读取附件 ${file.name}")
                val detectedMime = initialMime ?: FileUtils.guessMimeType(file, file.name)
                val format = resolveImageFormat(detectedMime, file.name)
                val bytes = if (format.needsJpegTranscode) {
                    transcodeHeifToJpeg(
                        openStream = { if (file.isFile) file.inputStream() else null },
                        correctOrientation = { correctFileOrientation(file, it) },
                        missingError = "无法读取附件 ${file.name}",
                    )
                } else {
                    file.readAttachmentBytes(image = true)
                }
                Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
        }
    }
    is UIMessagePart.Document -> {
        val file = url.toUri().toFile()
        HermesAttachment(this, fileName, mime) {
            withContext(Dispatchers.IO) {
                Base64.encodeToString(file.readAttachmentBytes(image = false), Base64.NO_WRAP)
            }
        }
    }
    else -> error("Hermes 支持图片、文件和 PDF 附件")
}

private fun resolveImageFormat(mime: String?, name: String?): ResolvedImageFormat {
    val normalizedMime = mime?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val specificMime = normalizedMime?.takeUnless { it == "application/octet-stream" || it == "image/*" }
    val extFromMime = specificMime?.let { imageMimeToExtension[it] }
    if (extFromMime != null) {
        val isHeif = extFromMime in heifImageExtensions
        return ResolvedImageFormat(
            mime = if (isHeif) "image/jpeg" else imageExtensionToMime.getValue(extFromMime),
            extension = if (isHeif) "jpg" else extFromMime,
            needsJpegTranscode = isHeif,
        )
    }
    if (specificMime != null) {
        throw IOException(UNSUPPORTED_IMAGE_MESSAGE)
    }
    val extFromName = name?.fileExtensionOrNull()
    if (extFromName != null && extFromName in allImageExtensions) {
        val isHeif = extFromName in heifImageExtensions
        return ResolvedImageFormat(
            mime = if (isHeif) "image/jpeg" else imageExtensionToMime.getValue(extFromName),
            extension = if (isHeif) "jpg" else extFromName,
            needsJpegTranscode = isHeif,
        )
    }
    throw IOException(UNSUPPORTED_IMAGE_MESSAGE)
}

private fun ensureImageFileName(rawName: String?, format: ResolvedImageFormat): String {
    val trimmed = rawName?.trim()?.takeIf { it.isNotEmpty() } ?: return "image.${format.extension}"
    val ext = trimmed.fileExtensionOrNull()
    if (ext == format.extension || (format.extension == "jpg" && ext == "jpeg")) {
        return trimmed
    }
    if (ext != null && ext in allImageExtensions) {
        return "${trimmed.substringBeforeLast('.')}.${format.extension}"
    }
    val base = trimmed.trimEnd('.')
    return if (base.isEmpty()) "image.${format.extension}" else "$base.${format.extension}"
}

private fun String.fileExtensionOrNull(): String? {
    val dot = lastIndexOf('.')
    if (dot <= 0 || dot == lastIndex) return null
    return substring(dot + 1).lowercase().takeIf { it.isNotBlank() }
}

private fun transcodeHeifToJpeg(
    openStream: () -> InputStream?,
    correctOrientation: (Bitmap) -> Bitmap,
    missingError: String,
): ByteArray {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val decoded = try {
        val first = openStream() ?: throw IOException(missingError)
        first.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sampleSize = 1
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_HEIF_IMAGE_SIZE) {
                sampleSize *= 2
            }
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val second = openStream() ?: throw IOException(missingError)
        second.use { BitmapFactory.decodeStream(it, null, options) }
    } catch (e: IOException) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw IOException("HEIC/HEIF 图片过大，无法转换为 JPEG，请选择更小的图片。", e)
    } catch (e: Exception) {
        throw IOException(heifDecodeErrorMessage(), e)
    } ?: throw IOException(heifDecodeErrorMessage())

    val bitmap = correctOrientation(decoded)
    val bytes = try {
        ByteArrayOutputStream().use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                throw IOException("HEIC/HEIF 图片转换为 JPEG 失败，请重试。")
            }
            out.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
    if (bytes.isEmpty()) throw IOException("图片内容为空。")
    if (bytes.size > MAX_ATTACHMENT_BYTES) {
        throw IOException("图片超过 25 MB，请选择更小的附件。")
    }
    return bytes
}

private fun heifDecodeErrorMessage(): String =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        "当前系统版本不支持解码 HEIC/HEIF 图片，请转换为 JPEG 或 PNG 后重试。"
    } else {
        "无法解码 HEIC/HEIF 图片，请转换为 JPEG 或 PNG 后重试。"
    }

private fun correctFileOrientation(file: File, bitmap: Bitmap): Bitmap = runCatching {
    val orientation = file.inputStream().use { ExifInterface(it) }
        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        else -> return bitmap
    }
    val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (rotated != bitmap) bitmap.recycle()
    rotated
}.getOrDefault(bitmap)

private fun File.readAttachmentBytes(image: Boolean): ByteArray {
    if (!isFile) throw IOException("无法读取附件 $name")
    val label = if (image) "图片" else "文件"
    val length = length()
    if (length > MAX_ATTACHMENT_BYTES) throw IOException("${label}超过 25 MB，请选择更小的附件。")
    if (length == 0L) throw IOException("${label}内容为空。")
    return inputStream().use { input ->
        val size = length.toInt()
        val bytes = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(bytes, offset, size - offset)
            if (read < 0) break
            offset += read
        }
        if (offset == 0) throw IOException("${label}内容为空。")
        val extra = input.read()
        if (extra != -1) {
            if (offset >= MAX_ATTACHMENT_BYTES) throw IOException("${label}超过 25 MB，请选择更小的附件。")
            val output = ByteArrayOutputStream(minOf(MAX_ATTACHMENT_BYTES, offset + 64 * 1024))
            output.write(bytes, 0, offset)
            output.write(extra)
            return@use input.readAttachmentInto(output, label)
        }
        if (offset == size) bytes else bytes.copyOf(offset)
    }
}

private fun InputStream.readAttachment(image: Boolean): ByteArray {
    val label = if (image) "图片" else "文件"
    return readAttachmentInto(ByteArrayOutputStream(), label)
}

private fun InputStream.readAttachmentInto(output: ByteArrayOutputStream, label: String): ByteArray {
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

fun Exception.hermesAttachmentMessage(hasImage: Boolean = true): String {
    if (this is HermesAttachmentQueueException) return message.orEmpty()
    val rpcCode = (this as? HermesRpcException)?.code
    if (rpcCode != null) {
        return when (rpcCode) {
            4015L -> "附件内容或文件名缺失，请重新选择。"
            4016L -> "此图片格式不受支持，请选择 PNG、JPEG、GIF、WebP 或 BMP。"
            4017L -> "图片内容为空或无法解码，请重新选择。"
            4018L -> "图片超过 25 MB，请选择更小的图片。"
            5027L -> "Hermes 无法保存图片，请稍后重试。"
            5028L -> "Hermes 无法保存附件或转换 PDF。请检查文件后重试。"
            else -> message?.takeIf { it.isNotBlank() } ?: if (hasImage) "图片上传失败，可重试" else "文件上传失败，可重试"
        }
    }
    val rawMessage = message?.trim().orEmpty()
    val lower = rawMessage.lowercase()
    if (hasCause<SocketTimeoutException>() ||
        "timeout" in lower ||
        "timed out" in lower ||
        "超时" in rawMessage ||
        "未收到发送确认" in rawMessage
    ) {
        if (rawMessage.startsWith("图片上传超时") || rawMessage.startsWith("文件上传超时") || rawMessage.startsWith("附件上传超时")) {
            return rawMessage
        }
        return if (hasImage) "图片上传超时，可重试" else "文件上传超时，可重试"
    }
    if (hasCause<EOFException>() ||
        hasCause<ConnectException>() ||
        "连接已断开" in rawMessage ||
        "连接被关闭" in rawMessage ||
        rawMessage.startsWith("发送失败：")
    ) {
        return if (hasImage) "图片上传中断，连接已断开，可重试" else "文件上传中断，连接已断开，可重试"
    }
    if (rawMessage.isNotEmpty() && rawMessage != "发送失败") {
        return rawMessage
    }
    return if (hasImage) "图片上传失败，可重试" else "无法发送附件，请重试。"
}

private inline fun <reified T : Throwable> Throwable.hasCause(): Boolean {
    var cursor: Throwable? = this
    var depth = 0
    while (cursor != null && depth < 10) {
        if (cursor is T) return true
        cursor = cursor.cause
        depth++
    }
    return false
}
