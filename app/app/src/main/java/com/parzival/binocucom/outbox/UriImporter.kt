package com.parzival.binocucom.outbox

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

sealed interface ImportResult {
    data class Ok(val file: StagedFile) : ImportResult
    data class Failed(val reason: String) : ImportResult
}

fun interface FileImporter {
    /** Copies the file behind [uri] into app storage, now, while we still have permission to read it. */
    suspend fun import(uri: Uri, maxBytes: Long): ImportResult
}

class UriImporter(private val context: Context, private val files: DropFiles) : FileImporter {
    override suspend fun import(uri: Uri, maxBytes: Long): ImportResult = withContext(Dispatchers.IO) {
        // Only content from other apps. A file:// URI or our own provider could point at private app data.
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.orEmpty().startsWith(context.packageName)) {
            return@withContext ImportResult.Failed("That item can't be attached.")
        }
        try {
            val resolver = context.contentResolver
            val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            val name = DropRules.uploadName(displayName, resolver.getType(uri))
                ?: return@withContext ImportResult.Failed(
                    "The PC doesn't accept that file type: ${displayName ?: resolver.getType(uri) ?: "unknown"}",
                )
            val input = resolver.openInputStream(uri)
                ?: return@withContext ImportResult.Failed("Couldn't open that file.")
            input.use { ImportResult.Ok(files.stage(it, name, maxBytes) { ensureActive() }) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: FileTooLargeException) {
            ImportResult.Failed("Too big: a drop can carry about 100 MB.")
        } catch (_: Exception) { // IOException, SecurityException, or a misbehaving provider
            ImportResult.Failed("Couldn't read that file.")
        }
    }
}
