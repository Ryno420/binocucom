package com.parzival.binocucom.data.net

import com.parzival.binocucom.data.Connection
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GET /drops/{id}, and finding the transcript in what it returns (server/API.md). */
class DropDetailTest {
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

    private fun detail(text: String = "", late: String? = null) = DropDetailDto("a", "done", text, late)

    @Test
    fun asksForThatDropWithTheTokenAndReadsTheAnswer() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"client_drop_id":"abc","project":"deadfit","transcription_status":"done","available":true,
                    |"text":"## Transcript\n\nhello there","late_transcript":null,"attachments":[]}""".trimMargin(),
            ),
        )

        val result = api.dropDetail(connection, "abc") as DropDetailResult.Found

        assertEquals("hello there", result.detail.transcript())
        val request = server.takeRequest()
        assertEquals("/drops/abc", request.path)
        assertEquals("Bearer $token", request.getHeader("Authorization"))
    }

    @Test
    fun anOlderServerIsCalledOutAndOurOwnErrorsAreRepeated() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"detail":"Not Found"}"""))
        val old = api.dropDetail(connection, "abc") as DropDetailResult.Failed
        assertTrue(old.message, old.message.contains("too old"))

        server.enqueue(
            MockResponse().setResponseCode(404)
                .setBody("""{"detail":{"code":"unknown_drop","message":"no such drop"}}"""),
        )
        assertEquals(DropDetailResult.Failed("no such drop"), api.dropDetail(connection, "abc"))

        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(DropDetailResult.Failed(ApiResult.Unauthorized.message), api.dropDetail(connection, "abc"))

        server.enqueue(MockResponse().setBody("<html>a login page</html>"))
        assertEquals(DropDetailResult.Failed(ApiResult.BadResponse.message), api.dropDetail(connection, "abc"))
    }

    @Test
    fun transcriptIsTheLastHeadingInTheDropsOwnText() {
        val typed = "my note\n\n## Transcript\n\nnot this one\n\n## Transcript\n\nfirst part\n\nsecond part"
        assertEquals("first part\n\nsecond part", detail(typed).transcript())
    }

    @Test
    fun lateTranscriptWinsOverTheDropsText() {
        val late = "## Transcript\n\nTesting one two"
        val waiting = "_Transcript not ready yet. It will arrive as `x.transcript.md`._"
        assertEquals("Testing one two", detail(waiting, late).transcript())
    }

    @Test
    fun noHeadingMeansNoTranscript() {
        assertNull(detail("just a note about the ## Transcript heading").transcript())
        assertNull(detail("", "_Transcription failed. Listen to the attached audio._").transcript())
        assertNull(detail().transcript())
    }

    @Test
    fun silenceIsAnEmptyTranscript() {
        // The server strips trailing blank lines, so a silent note ends at the heading.
        assertEquals("", detail("## Transcript").transcript())
        assertEquals("", detail("a note\n\n## Transcript").transcript())
    }
}
