package com.parzival.binocucom.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface OutboxDao {
    @Insert
    suspend fun insert(drop: OutboxEntity)

    @Query("SELECT * FROM outbox ORDER BY createdMillis DESC")
    fun observeAll(): Flow<List<OutboxEntity>>

    @Query("SELECT * FROM outbox")
    suspend fun all(): List<OutboxEntity>

    /** Oldest first. */
    @Query("SELECT * FROM outbox WHERE state = 'pending' ORDER BY createdMillis")
    suspend fun pending(): List<OutboxEntity>

    /** @return 1 if this caller now owns the send, 0 if the row is gone or no longer pending. */
    @Query("UPDATE outbox SET state = 'sending' WHERE id = :id AND state = 'pending'")
    suspend fun claim(id: String): Int

    /** A row left in 'sending' means the app died mid-send. Resending is safe (same id). */
    @Query("UPDATE outbox SET state = 'pending' WHERE state = 'sending'")
    suspend fun resetSending()

    @Query("UPDATE outbox SET state = :state, error = :error WHERE id = :id")
    suspend fun setState(id: String, state: String, error: String?)

    @Query("UPDATE outbox SET state = 'sent', error = NULL, serverFile = :serverFile WHERE id = :id")
    suspend fun markSent(id: String, serverFile: String)

    @Query("UPDATE outbox SET state = 'pending', error = NULL WHERE id = :id AND state = 'failed'")
    suspend fun retry(id: String)

    /** A drop being sent right now can't be deleted. @return rows deleted. */
    @Query("DELETE FROM outbox WHERE id = :id AND state != 'sending'")
    suspend fun delete(id: String): Int

    /** Keeps only the newest [keep] sent rows. Unsent rows are never pruned. */
    @Query(
        "DELETE FROM outbox WHERE state = 'sent' AND id NOT IN " +
            "(SELECT id FROM outbox WHERE state = 'sent' ORDER BY createdMillis DESC LIMIT :keep)",
    )
    suspend fun pruneSent(keep: Int)
}
