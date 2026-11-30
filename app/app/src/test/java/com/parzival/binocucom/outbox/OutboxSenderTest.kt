package com.parzival.binocucom.outbox

import com.parzival.binocucom.data.Connection
import com.parzival.binocucom.data.db.OutboxState
import com.parzival.binocucom.data.net.BinocucomApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.OffsetDateTime

class OutboxSenderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var dao: FakeOutboxDao
    private lateinit var files: DropFiles
    private lateinit var repository: OutboxRepository
    private lateinit var sender: OutboxSender
    private lateinit var connection: Connection
    private var kicks = 0
    private var minute = 0

    /** Queued answers for POST /drops, in order. A 2xx without a body gets a matching receipt. */
    private val answers = ArrayDeque<MockResponse>()
    private val posts = mutableListOf<Pair<RecordedRequest, String>>()
    private var healthUp = true

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/health") {
                    return if (healthUp) MockResponse().setBody("""{"ok":true}""")
                    else MockResponse().setResponseCode(502)
                }
                val body = request.body.readUtf8()
                posts += request to body
                val id = Regex(""""client_drop_id":"([^"]+)"""").find(body)!!.groupValues[1]
                val next = answers.removeFirstOrNull() ?: MockResponse().setResponseCode(201)
                if (next.status.contains(" 20") && next.getBody() == null) {
                    next.setBody("""{"client_drop_id":"$id","file":"$id.md"}""")
                }
                return next
            }
        }
        server.start()
        dao = FakeOutboxDao()
        files = DropFiles(temp.root)
        repository = OutboxRepository(dao, files, { kicks++ })
        sender = OutboxSender(dao, files, BinocucomApi())
        connection = Connection(server.url("/").toString().removeSuffix("/"), "t".repeat(43))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun staged(name: String, content: String = "data") =
        files.stage(content.byteInputStream(), name, 1_000_000)

    private suspend fun queue(
        text: String = "hello",
        tags: Set<String> = emptySet(),
        attachments: List<StagedFile> = emptyList(),
    ): String {
        val at = OffsetDateTime.parse("2026-11-28T20:00:00.123456-05:00").plusMinutes((minute++).toLong())
        val result = repository.enqueue("deadfit", "Dead Fit", text, tags, attachments, at)
        return (result as EnqueueResult.Queued).id
    }

    private fun row(id: String) = dao.rows.getValue(id)

    @Test
    fun sendsMetaAndFilesWithContentLengthThenDeletesThePrivateCopy() = runTest {
        val id = queue("clip on bezel", setOf("ui-unknown", "link", "bug"), listOf(staged("shot.png", "PNGDATA")))
        val copy = files.fileFor(id, Json.decodeFromString<List<StoredAttachment>>(row(id).attachments).single())
        assertTrue(copy.isFile)

        assertEquals(FlushOutcome.Done, sender.flush(connection))

        val (request, body) = posts.single()
        assertEquals("/drops", request.path)
        assertEquals("Bearer ${connection.token}", request.getHeader("Authorization"))
        assertEquals(request.bodySize, request.getHeader("Content-Length")!!.toLong())
        assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val meta = Json.parseToJsonElement(body.lineSequence().first { it.startsWith("{") }).jsonObject
        assertEquals(id, meta["client_drop_id"]!!.jsonPrimitive.content)
        assertEquals("deadfit", meta["project"]!!.jsonPrimitive.content)
        assertEquals("2026-11-28T20:00:00-05:00", meta["created"]!!.jsonPrimitive.content)
        assertEquals("bug", meta["type"]!!.jsonPrimitive.content)
        assertEquals("""["bug","link"]""", meta["tags"].toString())
        assertTrue(body.contains("filename=\"shot.png\""))
        assertTrue(body.contains("PNGDATA"))

        assertEquals(OutboxState.SENT, row(id).state)
        assertEquals("$id.md", row(id).serverFile)
        assertFalse(copy.exists())
    }

    @Test
    fun onlyRecordingsAskForTranscription() = runTest {
        queue(attachments = listOf(staged("shared.m4a")))
        queue(attachments = listOf(staged("voice-note.m4a").copy(voice = true)))
        sender.flush(connection)
        assertFalse(posts[0].second.contains("transcribe"))
        assertTrue(posts[1].second.contains(""""transcribe":true"""))
    }

    @Test
    fun repeatAnswered200IsSent() = runTest {
        val id = queue()
        answers += MockResponse().setResponseCode(200)
        sender.flush(connection)
        assertEquals(OutboxState.SENT, row(id).state)
    }

    @Test
    fun retryReusesTheSameIdAndKeepsTheFile() = runTest {
        val id = queue(attachments = listOf(staged("a.png")))
        answers += MockResponse().setResponseCode(503)
            .setBody("""{"detail":{"code":"drive_not_ready","message":"project isn't available"}}""")

        assertEquals(FlushOutcome.RetryLater, sender.flush(connection))
        assertEquals(OutboxState.PENDING, row(id).state)
        assertEquals("project isn't available", row(id).error)

        assertEquals(FlushOutcome.Done, sender.flush(connection))
        assertEquals(2, posts.size)
        assertTrue(posts.all { it.second.contains(id) })
        assertEquals(OutboxState.SENT, row(id).state)
    }

    @Test
    fun everyRetryableStatusStaysPendingAndOthersStillGo() = runTest {
        for (code in listOf(408, 409, 425, 429, 500, 502, 503, 403, 302)) {
            dao.rows.clear()
            posts.clear()
            val first = queue("first")
            val second = queue("second")
            answers += MockResponse().setResponseCode(code)
            // OkHttp resends once by itself after a 408 (harmless: same drop id), so answer twice.
            if (code == 408) answers += MockResponse().setResponseCode(code)

            assertEquals("code $code", FlushOutcome.RetryLater, sender.flush(connection))
            assertEquals("code $code", OutboxState.PENDING, row(first).state)
            assertEquals("code $code", OutboxState.SENT, row(second).state)
        }
    }

    @Test
    fun permanentStatusesFailWithTheServersMessage() = runTest {
        for (code in listOf(400, 404, 411, 413, 415, 422)) {
            dao.rows.clear()
            val id = queue(attachments = listOf(staged("a.png")))
            answers += MockResponse().setResponseCode(code)
                .setBody("""{"detail":{"code":"x","message":"nope $code"}}""")

            assertEquals(FlushOutcome.Done, sender.flush(connection))
            assertEquals(OutboxState.FAILED, row(id).state)
            assertEquals("nope $code", row(id).error)
            val kept = Json.decodeFromString<List<StoredAttachment>>(row(id).attachments).single()
            assertTrue("a failed drop keeps its file", files.fileFor(id, kept).isFile)
        }
    }

    @Test
    fun manualRetrySendsAFailedDrop() = runTest {
        val id = queue()
        answers += MockResponse().setResponseCode(422).setBody("""{"detail":"plain string"}""")
        sender.flush(connection)
        assertEquals("The PC refused this drop (error 422).", row(id).error)

        val before = kicks
        repository.retry(id)
        assertEquals(before + 1, kicks)
        sender.flush(connection)
        assertEquals(OutboxState.SENT, row(id).state)
    }

    @Test
    fun badTokenPausesEverything() = runTest {
        val first = queue("first")
        val second = queue("second")
        answers += MockResponse().setResponseCode(401)

        assertEquals(FlushOutcome.Paused, sender.flush(connection))
        assertEquals(1, posts.size)
        assertEquals(OutboxState.PENDING, row(first).state)
        assertEquals(OutboxState.PENDING, row(second).state)
    }

    @Test
    fun a200ThatIsNotOurReceiptIsNotTrusted() = runTest {
        val id = queue()
        answers += MockResponse().setBody("<html>hotel wifi login</html>")
        assertEquals(FlushOutcome.RetryLater, sender.flush(connection))
        assertEquals(OutboxState.PENDING, row(id).state)

        answers += MockResponse().setBody("""{"client_drop_id":"someone-else","file":"x.md"}""")
        sender.flush(connection)
        assertEquals(OutboxState.PENDING, row(id).state)
    }

    @Test
    fun deadServerStopsTheRun() = runTest {
        val first = queue("first")
        val second = queue("second")
        healthUp = false
        answers += MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

        assertEquals(FlushOutcome.RetryLater, sender.flush(connection))
        assertEquals(1, posts.size)
        assertEquals(OutboxState.PENDING, row(first).state)
        assertEquals(OutboxState.PENDING, row(second).state)
    }

    @Test
    fun oneBrokenUploadDoesNotBlockTheRest() = runTest {
        val first = queue("first")
        val second = queue("second")
        answers += MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

        assertEquals(FlushOutcome.RetryLater, sender.flush(connection))
        assertEquals(OutboxState.PENDING, row(first).state)
        assertEquals(OutboxState.SENT, row(second).state)
    }

    @Test
    fun rowLeftSendingByACrashIsSentAgain() = runTest {
        val id = queue()
        dao.claim(id)
        sender.flush(connection)
        assertEquals(OutboxState.SENT, row(id).state)
    }

    @Test
    fun missingAttachmentFailsWithoutCallingThePc() = runTest {
        val id = queue(attachments = listOf(staged("a.png")))
        files.deleteDrop(id)
        sender.flush(connection)
        assertEquals(OutboxState.FAILED, row(id).state)
        assertTrue(posts.isEmpty())
    }
}
