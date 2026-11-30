package com.parzival.binocucom.outbox

import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** A file copied into app storage but not yet part of a queued drop. */
data class StagedFile(val file: File, val name: String, val voice: Boolean = false) {
    val size: Long get() = file.length()
}

/** A queued drop's file: [stored] is its name on this phone, [name] what the PC is told. */
/** [voice] marks a recording made in the app: the PC transcribes those. */
@Serializable
data class StoredAttachment(val stored: String, val name: String, val voice: Boolean = false)

class FileTooLargeException : IOException("File is over the size limit")

/**
 * Private copies of attachments under the app's files directory:
 * `staging/` while composing, `outbox/<drop id>/` once queued. A queued copy is deleted only
 * after the PC confirms the drop (or the user deletes it).
 */
class DropFiles(root: File) {
    private val staging = File(root, "staging")
    private val outbox = File(root, "outbox")

    /** An empty staging path for something that writes the file itself (the voice recorder). */
    fun newStagingFile(): File {
        if (!staging.isDirectory && !staging.mkdirs()) throw IOException("Can't create app storage folder")
        return File(staging, UUID.randomUUID().toString())
    }

    /** Copies [input] into staging, giving up as soon as it exceeds [maxBytes]. */
    fun stage(input: InputStream, name: String, maxBytes: Long, checkCancelled: () -> Unit = {}): StagedFile {
        val target = newStagingFile()
        try {
            target.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    checkCancelled()
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) throw FileTooLargeException()
                    out.write(buffer, 0, read)
                }
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
        return StagedFile(target, name)
    }

    fun discard(files: List<StagedFile>) = files.forEach { it.file.delete() }

    /** Moves staged files into the drop's folder. All or nothing. */
    fun commit(dropId: String, files: List<StagedFile>): List<StoredAttachment> {
        if (files.isEmpty()) return emptyList()
        val dir = File(outbox, dropId)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Can't create app storage folder")
        val moved = mutableListOf<StoredAttachment>()
        files.forEachIndexed { index, staged ->
            if (!staged.file.renameTo(File(dir, index.toString()))) {
                uncommit(dropId, files.take(index))
                throw IOException("Can't move an attachment into the outbox")
            }
            moved += StoredAttachment(index.toString(), staged.name, staged.voice)
        }
        return moved
    }

    /** Undoes [commit], so a drop that couldn't be saved can be tried again. */
    fun uncommit(dropId: String, files: List<StagedFile>) {
        files.forEachIndexed { index, staged -> File(File(outbox, dropId), index.toString()).renameTo(staged.file) }
        File(outbox, dropId).delete()
    }

    fun fileFor(dropId: String, attachment: StoredAttachment): File = File(File(outbox, dropId), attachment.stored)

    fun deleteDrop(dropId: String) {
        File(outbox, dropId).deleteRecursively()
    }

    /**
     * Removes leftovers from crashes: old staging copies, and outbox folders no unsent drop owns.
     * [unsentIds] must be read before calling; the age limit protects drops being queued right now.
     */
    fun sweep(unsentIds: Set<String>, now: Long = System.currentTimeMillis()) {
        staging.listFiles()?.filter { now - it.lastModified() > STAGING_MAX_AGE_MS }?.forEach { it.delete() }
        outbox.listFiles()
            ?.filter { it.name !in unsentIds && now - it.lastModified() > ORPHAN_MIN_AGE_MS }
            ?.forEach { it.deleteRecursively() }
    }

    companion object {
        const val STAGING_MAX_AGE_MS = 24L * 60 * 60 * 1000
        const val ORPHAN_MIN_AGE_MS = 60L * 60 * 1000
    }
}
