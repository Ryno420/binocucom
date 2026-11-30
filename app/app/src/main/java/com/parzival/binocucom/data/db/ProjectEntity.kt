package com.parzival.binocucom.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val defaultUsage: String?,
    val available: Boolean,
    val hasBuilds: Boolean,
    /** Order the server listed the project in. */
    val position: Int,
)
