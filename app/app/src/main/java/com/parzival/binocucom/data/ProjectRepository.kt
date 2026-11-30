package com.parzival.binocucom.data

import com.parzival.binocucom.data.db.ProjectDao
import com.parzival.binocucom.data.db.ProjectEntity
import com.parzival.binocucom.data.net.ApiResult
import com.parzival.binocucom.data.net.BinocucomApi
import com.parzival.binocucom.data.net.ProjectDto
import kotlinx.coroutines.flow.Flow

class ProjectRepository(
    private val dao: ProjectDao,
    private val api: BinocucomApi,
) {
    val projects: Flow<List<ProjectEntity>> = dao.observeAll()

    /** Replaces the cached list with the server's. A failed call leaves the cache alone. */
    suspend fun refresh(connection: Connection): ApiResult<Unit> =
        when (val result = api.projects(connection)) {
            is ApiResult.Ok -> {
                dao.replaceAll(result.value.projects.mapIndexed { index, dto -> dto.toEntity(index) })
                ApiResult.Ok(Unit)
            }
            is ApiResult.Failure -> result
        }

    suspend fun clear() = dao.deleteAll()

    private fun ProjectDto.toEntity(position: Int) = ProjectEntity(
        id = id,
        name = name,
        defaultUsage = defaultUsage,
        available = available,
        hasBuilds = hasBuilds,
        position = position,
    )
}
