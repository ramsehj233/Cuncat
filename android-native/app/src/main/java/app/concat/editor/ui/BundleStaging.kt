// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.File

/** Summary of a staged `.cuncat` portable archive ready to save via SAF or share. */
data class ExportedBundleState(
    val file: File,
    val fileName: String,
    val filesCount: Int,
    val bytes: Long,
    val missing: List<String> = emptyList(),
)

private const val BUNDLE_STAGE_TAG = "cuncat-bundle"
private const val URI_CACHE_SUBPATH = "media/.bundle_uri_cache"
private val CONTENT_URI_REGEX = Regex("content://[^\"\\\\\\s]+")

/**
 * Deterministic 64-bit FNV-1a lowercase hex digest matching Rust `concat_host::bundle::fnv1a_hex`
 * bit-for-bit so Rust can resolve pre-staged Android `content://` URIs cleanly.
 */
internal fun fnv1a64Hex(text: String): String {
    var hash = 0xcbf29ce484222325UL
    val prime = 0x00000100000001b3UL
    for (byte in text.toByteArray(Charsets.UTF_8)) {
        hash = hash xor byte.toUByte().toULong()
        hash *= prime
    }
    return hash.toString(16).padStart(16, '0')
}

/**
 * Scans `project.concat` (and `concat.json` fallback) inside [projectDir] for any Android
 * `content://` URIs and streams them via [Context.getContentResolver] using a fixed 64 KiB buffer
 * into `<projectDir>/media/.bundle_uri_cache/<fnv1a64Hex>.<ext>` before Rust packages the ZIP.
 *
 * Returns the cache directory if created so the caller can delete it cleanly in `finally`.
 */
internal fun stageContentUrisForBundle(context: Context, projectDir: File): File? {
    val uris = LinkedHashSet<String>()
    for (name in listOf("project.concat", "project.concat.prev", "concat.json")) {
        val file = File(projectDir, name)
        if (!file.isFile) continue
        try {
            val text = file.readText(Charsets.UTF_8)
            for (match in CONTENT_URI_REGEX.findAll(text)) {
                uris.add(match.value)
            }
        } catch (error: Exception) {
            Log.w(BUNDLE_STAGE_TAG, "Could not scan ${file.name} for content:// URIs", error)
        }
    }
    if (uris.isEmpty()) return null

    val cacheDir = File(projectDir, URI_CACHE_SUBPATH).apply { mkdirs() }
    val resolver = context.contentResolver
    val buf = ByteArray(64 * 1024)

    for (rawUri in uris) {
        try {
            val uri = Uri.parse(rawUri)
            var displayName = ""
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) displayName = c.getString(0) ?: ""
            }
            val ext = displayName
                .substringAfterLast('.', "")
                .lowercase()
                .takeIf { it.matches(Regex("[a-z0-9]{1,8}")) }
                ?: mimeToExt(resolver.getType(uri))
                ?: "bin"
            val dest = File(cacheDir, "${fnv1a64Hex(rawUri)}.$ext")
            val input = resolver.openInputStream(uri)
            if (input == null) {
                Log.w(BUNDLE_STAGE_TAG, "ContentResolver returned null stream for $rawUri")
                continue
            }
            input.use { stream ->
                dest.outputStream().use { out ->
                    while (true) {
                        val read = stream.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                    }
                    out.flush()
                }
            }
        } catch (error: Exception) {
            Log.w(BUNDLE_STAGE_TAG, "Failed staging content:// URI $rawUri for bundle", error)
        }
    }
    return cacheDir
}

private fun mimeToExt(mime: String?): String? = when (mime?.lowercase()) {
    "video/mp4" -> "mp4"
    "video/quicktime" -> "mov"
    "video/webm" -> "webm"
    "video/x-matroska" -> "mkv"
    "audio/mpeg" -> "mp3"
    "audio/mp4", "audio/aac" -> "m4a"
    "audio/wav", "audio/x-wav" -> "wav"
    "audio/ogg" -> "ogg"
    "image/jpeg" -> "jpg"
    "image/png" -> "png"
    "image/webp" -> "webp"
    else -> null
}
