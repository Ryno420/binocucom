package com.parzival.binocucom.outbox

/** Limits that mirror server/API.md, checked before a drop is queued. */
object DropRules {
    const val MAX_FILES = 10
    /** The server caps the whole request at 100 MB; this leaves room for the text and form overhead. */
    const val MAX_TOTAL_BYTES = 99L * 1024 * 1024
    const val MAX_TEXT_CHARS = 100_000
    val QUICK_TAGS = listOf("bug", "idea", "ref", "link")

    private val extensions = setOf("png", "jpg", "jpeg", "webp", "gif", "m4a", "mp4", "pdf", "txt", "zip")

    private val byMimeType = mapOf(
        "image/png" to "png",
        "image/jpeg" to "jpg",
        "image/webp" to "webp",
        "image/gif" to "gif",
        "audio/mp4" to "m4a",
        "audio/m4a" to "m4a",
        "audio/x-m4a" to "m4a",
        "video/mp4" to "mp4",
        "application/pdf" to "pdf",
        "text/plain" to "txt",
        "application/zip" to "zip",
    )

    /**
     * The name to upload a file under: the original, made safe, ending in an allowed extension.
     * Null if the PC won't accept this kind of file.
     */
    fun uploadName(displayName: String?, mimeType: String?): String? {
        val clean = displayName.orEmpty()
            .map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }
            .joinToString("")
            .trim()
        val dot = clean.lastIndexOf('.')
        val ext = if (dot >= 0) clean.substring(dot + 1).lowercase() else ""
        val (stem, finalExt) = if (ext in extensions) {
            clean.substring(0, dot) to ext
        } else {
            // A name with a different extension is a different kind of file, unless it has none at all.
            val fromMime = byMimeType[mimeType?.lowercase()] ?: return null
            if (ext.isNotEmpty() && ext.length <= 5 && ext.all { it.isLetterOrDigit() } && ext.any { it.isLetter() }) {
                return null
            }
            clean to fromMime
        }
        return "${stem.take(80).ifBlank { "file" }}.$finalExt"
    }

    /** The server's "type": the first quick tag that's selected, else a plain note. */
    fun typeFor(tags: Collection<String>): String = QUICK_TAGS.firstOrNull { it in tags } ?: "note"
}
