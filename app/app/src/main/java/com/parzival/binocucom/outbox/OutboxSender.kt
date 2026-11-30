package com.parzival.binocucom.outbox

import com.parzival.binocucom.data.Connection
import com.parzival.binocucom.data.db.OutboxDao
import com.parzival.binocucom.data.db.OutboxEntity
import com.parzival.binocucom.data.db.OutboxState
import com.parzival.binocucom.data.net.ApiResult
import com.parzival.binocucom.data.net.BinocucomApi
import com.parzival.binocucom.data.net.DropMetaDto
import com.parzival.binocucom.data.net.SendResult
import com.parzival.binocucom.data.net.UploadFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

enum class FlushOutcome {
    /** Nothing left that waiting would help. */
    Done,

    /** Something should be tried again later. */
    RetryLater,

    /** The token was rejected; nothing more is sent until the phone is paired again. */
    Paused,
}

/** Sends pending drops, oldest first, following the status table in server/API.md. */
class OutboxSender(
    private val dao: OutboxDao,
    private val files: DropFiles,
    private val api: BinocucomApi,
) {
    private val mutex = Mutex()

    suspend fun flush(connection: Connection): FlushOutcome = mutex.withLock {
        dao.resetSending()
        val tried = mutableSetOf<String>()
        var retryLater = false
        while (true) {
            // Re-read each round so drops captured during a slow upload go out in this run too.
            val drop = dao.pending().firstOrNull { it.id !in tried } ?: break
            tried += drop.id
            if (dao.claim(drop.id) == 0) continue

            when (val result = send(connection, drop)) {
                is SendResult.Sent -> {
                    dao.markSent(drop.id, result.file)
                    files.deleteDrop(drop.id)
                }
                SendResult.AuthRejected -> {
                    dao.setState(drop.id, OutboxState.PENDING, ApiResult.Unauthorized.message)
                    return@withLock FlushOutcome.Paused
                }
                is SendResult.Rejected -> dao.setState(drop.id, OutboxState.FAILED, result.message)
                is SendResult.TryLater -> {
                    dao.setState(drop.id, OutboxState.PENDING, result.message)
                    retryLater = true
                    // No answer at all: if the PC is really gone, don't time out on every drop in turn.
                    // If it still answers, only this upload had trouble, so carry on with the rest.
                    if (result.noAnswer && api.health(connection) !is ApiResult.Ok) break
                }
            }
        }
        dao.pruneSent(KEEP_SENT)
        if (retryLater) FlushOutcome.RetryLater else FlushOutcome.Done
    }

    private suspend fun send(connection: Connection, drop: OutboxEntity): SendResult = try {
        val attachments = Json.decodeFromString<List<StoredAttachment>>(drop.attachments)
        val uploads = attachments.map { UploadFile(files.fileFor(drop.id, it), it.name) }
        if (uploads.any { !it.file.isFile }) {
            SendResult.Rejected("An attached file is missing from this phone.")
        } else {
            val meta = DropMetaDto(
                clientDropId = drop.id,
                project = drop.projectId,
                created = drop.created,
                type = drop.type,
                tags = drop.tags.split(',').filter { it.isNotEmpty() },
                text = drop.text,
                transcribe = attachments.any { it.voice },
            )
            api.postDrop(connection, meta, uploads)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A bug or a corrupt row: park it where the user can see it instead of looping.
        SendResult.Rejected("Couldn't prepare this drop (${e.javaClass.simpleName}).")
    }

    private companion object {
        const val KEEP_SENT = 20
    }
}
