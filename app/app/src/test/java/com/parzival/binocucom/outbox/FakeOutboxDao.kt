package com.parzival.binocucom.outbox

import com.parzival.binocucom.data.db.OutboxDao
import com.parzival.binocucom.data.db.OutboxEntity
import com.parzival.binocucom.data.db.OutboxState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory stand-in for Room with the same state rules as the SQL queries. */
class FakeOutboxDao : OutboxDao {
    val rows = linkedMapOf<String, OutboxEntity>()
    private val flow = MutableStateFlow<List<OutboxEntity>>(emptyList())

    private fun publish() {
        flow.value = rows.values.sortedByDescending { it.createdMillis }
    }

    private fun update(id: String, change: (OutboxEntity) -> OutboxEntity) {
        rows[id]?.let { rows[id] = change(it) }
        publish()
    }

    override suspend fun insert(drop: OutboxEntity) {
        check(drop.id !in rows)
        rows[drop.id] = drop
        publish()
    }

    override fun observeAll(): Flow<List<OutboxEntity>> = flow

    override suspend fun all() = rows.values.toList()

    override suspend fun pending() =
        rows.values.filter { it.state == OutboxState.PENDING }.sortedBy { it.createdMillis }

    override suspend fun claim(id: String): Int {
        if (rows[id]?.state != OutboxState.PENDING) return 0
        update(id) { it.copy(state = OutboxState.SENDING) }
        return 1
    }

    override suspend fun resetSending() {
        rows.keys.toList().forEach { id ->
            update(id) { if (it.state == OutboxState.SENDING) it.copy(state = OutboxState.PENDING) else it }
        }
    }

    override suspend fun setState(id: String, state: String, error: String?) =
        update(id) { it.copy(state = state, error = error) }

    override suspend fun markSent(id: String, serverFile: String) =
        update(id) { it.copy(state = OutboxState.SENT, error = null, serverFile = serverFile) }

    override suspend fun retry(id: String) = update(id) {
        if (it.state == OutboxState.FAILED) it.copy(state = OutboxState.PENDING, error = null) else it
    }

    override suspend fun delete(id: String): Int {
        val row = rows[id] ?: return 0
        if (row.state == OutboxState.SENDING) return 0
        rows.remove(id)
        publish()
        return 1
    }

    override suspend fun pruneSent(keep: Int) {
        rows.values.filter { it.state == OutboxState.SENT }.sortedByDescending { it.createdMillis }
            .drop(keep).forEach { rows.remove(it.id) }
        publish()
    }
}
