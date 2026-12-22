package com.hermes.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream

/** Allegato del composer: URL/data URL + metadati necessari a upload e rendering. */
data class ChatAttachment(
    val url: String,
    val filename: String = "",
    val mimeType: String = "",
) {
    val isImage: Boolean
        get() = mimeType.startsWith("image/", ignoreCase = true) ||
            url.startsWith("data:image/", ignoreCase = true)
}

data class SharedContent(val text: String?, val attachment: ChatAttachment?)

fun mimeTypeFromDataUrl(url: String): String =
    url.substringAfter("data:", "").substringBefore(';', "application/octet-stream")
        .ifBlank { "application/octet-stream" }

fun mimeTypeFromFilename(filename: String): String {
    val lower = filename.lowercase()
    return when {
        lower.endsWith(".png") -> "image/png"
        lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
        lower.endsWith(".webp") -> "image/webp"
        lower.endsWith(".gif") -> "image/gif"
        lower.endsWith(".pdf") -> "application/pdf"
        lower.endsWith(".txt") -> "text/plain"
        lower.endsWith(".md") -> "text/markdown"
        lower.endsWith(".csv") -> "text/csv"
        lower.endsWith(".json") -> "application/json"
        lower.endsWith(".xml") -> "application/xml"
        lower.endsWith(".html") || lower.endsWith(".htm") -> "text/html"
        lower.endsWith(".zip") -> "application/zip"
        else -> "application/octet-stream"
    }
}

fun chatAttachmentDisplayName(context: Context, uri: Uri): String {
    val name = context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null,
    )?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
    }?.takeIf { it.isNotBlank() }
    return name ?: uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "allegato"
}

/** Legge un file SAF con tetto esplicito: nessun data URL infinito nel Binder. */
fun readChatAttachment(
    context: Context,
    uri: Uri,
    maxBytes: Long = 12L * 1024L * 1024L,
): ChatAttachment? {
    val resolver = context.contentResolver
    var declaredSize = -1L
    val filename = resolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
        null,
        null,
        null,
    )?.use { cursor ->
        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (!cursor.moveToFirst()) return@use null
        val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
        declaredSize = size
        if (nameIndex >= 0) cursor.getString(nameIndex) else null
    }?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.takeIf { it.isNotBlank() }
        ?: "allegato"
    val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() }
        ?: mimeTypeFromFilename(filename)
    if (declaredSize > maxBytes) return null
    return runCatching {
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) return@runCatching null
                out.write(buffer, 0, read)
            }
            if (total <= 0L) return@runCatching null
            out.toByteArray()
        } ?: return@runCatching null
        ChatAttachment(
            url = "data:$mimeType;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP),
            filename = filename,
            mimeType = mimeType,
        )
    }.getOrNull()
}
