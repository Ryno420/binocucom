package com.parzival.binocucom.outbox

import com.parzival.binocucom.data.db.OutboxDao
import com.parzival.binocucom.data.db.OutboxEntity
import com.parzival.binocucom.data.db.OutboxState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

sealed interface EnqueueResult {
    data class Queued(val id: String) : EnqueueResult
    data class Invalid(val reason: String) : EnqueueResult
}

/** Capturing a drop only touches the phone: it works with no network and no PC. */
class OutboxRepository(
    private val dao: OutboxDao,
    private val files: DropFiles,
    private val scheduleFlush: () -> Unit,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val drops: Flow<List<OutboxEntity>> = dao.observeAll()

    suspend fun enqueue(
        projectId: String,
        projectName: String,
        text: String,
        tags: Set<String>,
        attachments: List<StagedFile>,
        now: OffsetDateTime = OffsetDateTime.now(),
    ): EnqueueResult {
        val body = text.trim()
        val problem = when {
            body.isEmpty() && attachments.isEmpty() -> "Add some text or a file first."
            body.length > DropRules.MAX_TEXT_CHARS -> "That text is too long to send."
            attachments.size > DropRules.MAX_FILES -> "A drop can hold ${DropRules.MAX_FILES} files at most."
            attachments.sumOf { it.size } > DropRules.MAX_TOTAL_BYTES -> "These files are over 100 MB together."
            else -> null
        }
        if (problem != null) return EnqueueResult.Invalid(problem)

        val id = UUID.randomUUID().toString()
        // Once started, finish: a half-saved drop is worse than a slow screen close.
        withContext(dispatcher + NonCancellable) {
            val stored = files.commit(id, attachments)
            val ordered = DropRules.QUICK_TAGS.filter { it in tags }
            try {
                dao.insert(
                    OutboxEntity(
                        id = id,
                        projectId = projectId,
                        projectName = projectName,
                        created = now.truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                        createdMillis = now.toInstant().toEpochMilli(),
                        type = DropRules.typeFor(ordered),
                        tags = ordered.joinToString(","),
                        text = body,
                        attachments = Json.encodeToString(stored),
                        state = OutboxState.PENDING,
                        error = null,
                        serverFile = null,
                    ),
                )
            } catch (e: Exception) {
                files.uncommit(id, attachments)
                throw e
            }
            // Inside the block: if the screen closed meanwhile, code after it would never run.
            scheduleFlush()
        }
        return EnqueueResult.Queued(id)
    }

    suspend fun retry(id: String) {
        dao.retry(id)
        scheduleFlush()
    }

    suspend fun delete(id: String) = withContext(dispatcher) {
        if (dao.delete(id) > 0) files.deleteDrop(id)
    }

    suspend fun sweep() = withContext(dispatcher) {
        files.sweep(dao.all().filter { it.state != OutboxState.SENT }.map { it.id }.toSet())
    }
}
