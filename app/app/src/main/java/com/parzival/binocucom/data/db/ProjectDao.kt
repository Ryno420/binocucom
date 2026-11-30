package com.parzival.binocucom.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY position")
    fun observeAll(): Flow<List<ProjectEntity>>

    @Upsert
    suspend fun upsert(projects: List<ProjectEntity>)

    @Query("DELETE FROM projects WHERE id NOT IN (:keepIds)")
    suspend fun deleteNotIn(keepIds: List<String>)

    @Query("DELETE FROM projects")
    suspend fun deleteAll()

    /** The server is the truth: rows it no longer returns are removed. */
    @Transaction
    suspend fun replaceAll(projects: List<ProjectEntity>) {
        deleteNotIn(projects.map { it.id })
        upsert(projects)
    }
}
