package com.parzival.binocucom.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/** pending -> sending -> sent, or failed (the server will never accept this drop as it is). */
object OutboxState {
    const val PENDING = "pending"
    const val SENDING = "sending"
    const val SENT = "sent"
    const val FAILED = "failed"
}

@Entity(tableName = "outbox")
data class OutboxEntity(
    /** client_drop_id: made once at capture and reused on every retry. */
    @PrimaryKey val id: String,
    val projectId: String,
    /** Kept so the drop still reads right if the server later removes the project. */
    val projectName: String,
    /** Capture time, ISO 8601 with offset. */
    val created: String,
    val createdMillis: Long,
    val type: String,
    /** Comma-separated; tags can't contain commas. */
    val tags: String,
    val text: String,
    /** JSON list of [com.parzival.binocucom.outbox.StoredAttachment]. */
    val attachments: String,
    val state: String,
    /** Why it's waiting or failed. */
    val error: String?,
    /** The .md filename the PC stored it as. */
    val serverFile: String?,
)
