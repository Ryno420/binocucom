package com.parzival.binocucom.data.net

import com.parzival.binocucom.data.Connection
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class BinocucomApiTest {
    private lateinit var server: MockWebServer
    private lateinit var connection: Connection
    private val api = BinocucomApi()
    private val token = "abcDEF123_-".repeat(4)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        connection = Connection(server.url("/").toString().removeSuffix("/"), token)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun healthSendsBearerTokenAndParsesDetails() = runTest {
        server.enqueue(
            MockResponse().setBody("""{"ok":true,"version":"0.1.0","whisper":"not_installed","projects":{"a":true}}"""),
        )

        val result = api.health(connection)

        assertEquals(ApiResult.Ok(HealthDto(true, "0.1.0", "not_installed")), result)
        val request = server.takeRequest()
        assertEquals("/health", request.path)
        assertEquals("Bearer $token", request.getHeader("Authorization"))
    }

    @Test
    fun projectsParsesServerShape() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"projects":[{"id":"deadfit","name":"Dead Fit: Coffin Maker","default_usage":"reference-only","available":false,"has_builds":true}]}""",
            ),
        )

        val result = api.projects(connection) as ApiResult.Ok

        assertEquals(
            ProjectDto("deadfit", "Dead Fit: Coffin Maker", "reference-only", available = false, hasBuilds = true),
            result.value.projects.single(),
        )
        assertEquals("/projects", server.takeRequest().path)
    }

    @Test
    fun errorsMapToFailures() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(ApiResult.Unauthorized, api.health(connection))

        server.enqueue(MockResponse().setResponseCode(500))
        assertEquals(ApiResult.ServerError(500), api.health(connection))

        server.enqueue(MockResponse().setBody("not json"))
        assertEquals(ApiResult.BadResponse, api.health(connection))

        server.enqueue(MockResponse().setBody("""{"unexpected":1}"""))
        assertEquals(ApiResult.BadResponse, api.projects(connection))
    }

    @Test
    fun redirectsAreNotFollowed() = runTest {
        val other = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", other.url("/health")))
            assertEquals(ApiResult.BadResponse, api.health(connection))
            assertNull(other.takeRequest(200, java.util.concurrent.TimeUnit.MILLISECONDS))
        } finally {
            other.shutdown()
        }
    }

    @Test
    fun unreachableServer() = runTest {
        server.shutdown()
        assertEquals(ApiResult.Unreachable, api.health(connection))
    }

    @Test
    fun connectionToStringHidesTheToken() {
        assertFalse(connection.toString().contains(token))
    }
}
