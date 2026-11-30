package com.parzival.binocucom.data

import com.parzival.binocucom.data.db.ProjectDao
import com.parzival.binocucom.data.db.ProjectEntity
import com.parzival.binocucom.data.net.ApiResult
import com.parzival.binocucom.data.net.BinocucomApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** In-memory stand-in for Room. replaceAll() is the real default method on the DAO. */
private class FakeProjectDao : ProjectDao {
    private val rows = MutableStateFlow<Map<String, ProjectEntity>>(emptyMap())

    val current: List<ProjectEntity> get() = rows.value.values.sortedBy { it.position }

    override fun observeAll(): Flow<List<ProjectEntity>> = MutableStateFlow(current)

    override suspend fun upsert(projects: List<ProjectEntity>) {
        rows.value = rows.value + projects.associateBy { it.id }
    }

    override suspend fun deleteNotIn(keepIds: List<String>) {
        rows.value = rows.value.filterKeys { it in keepIds }
    }

    override suspend fun deleteAll() {
        rows.value = emptyMap()
    }
}

class ProjectRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var dao: FakeProjectDao
    private lateinit var repository: ProjectRepository
    private lateinit var connection: Connection

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        dao = FakeProjectDao()
        repository = ProjectRepository(dao, BinocucomApi())
        connection = Connection(server.url("/").toString().removeSuffix("/"), "t".repeat(43))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun projectsResponse(vararg ids: String) = MockResponse().setBody(
        ids.joinToString(",", prefix = """{"projects":[""", postfix = "]}") {
            """{"id":"$it","name":"${it.uppercase()}","default_usage":null,"available":true,"has_builds":false}"""
        },
    )

    @Test
    fun projectsTheServerDropsAreRemoved() = runTest {
        server.enqueue(projectsResponse("alpha", "beta", "gamma"))
        repository.refresh(connection)
        server.enqueue(projectsResponse("gamma", "alpha"))
        repository.refresh(connection)

        assertEquals(listOf("gamma", "alpha"), dao.current.map { it.id })
    }

    @Test
    fun emptyServerListEmptiesTheCache() = runTest {
        server.enqueue(projectsResponse("alpha"))
        repository.refresh(connection)
        server.enqueue(projectsResponse())
        repository.refresh(connection)

        assertEquals(emptyList<ProjectEntity>(), dao.current)
    }

    @Test
    fun failedRefreshKeepsTheCache() = runTest {
        server.enqueue(projectsResponse("alpha"))
        repository.refresh(connection)

        for (response in listOf(
            MockResponse().setResponseCode(401),
            MockResponse().setResponseCode(503),
            MockResponse().setBody("<html>not us</html>"),
        )) {
            server.enqueue(response)
            val result = repository.refresh(connection)
            assertTrue(result is ApiResult.Failure)
        }

        assertEquals(listOf("alpha"), dao.observeAll().first().map { it.id })
    }
}
