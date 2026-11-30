package com.parzival.binocucom.outbox

import com.parzival.binocucom.data.Connection
import com.parzival.binocucom.data.db.OutboxState
import com.parzival.binocucom.data.net.ApiResult
import com.parzival.binocucom.data.net.BinocucomApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Sends drops from the real app code to a real Binocucom server. Skipped unless these are set:
 * BINOCUCOM_IT_URL, BINOCUCOM_IT_TOKEN, BINOCUCOM_IT_ROOT (the folder of a project with id "it").
 * Only ever point it at a throwaway server and folder.
 */
class ServerContractTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun appAndServerAgree() = runBlocking {
        val url = System.getenv("BINOCUCOM_IT_URL")
        val token = System.getenv("BINOCUCOM_IT_TOKEN")
        val root = System.getenv("BINOCUCOM_IT_ROOT")
        assumeTrue("no test server configured", url != null && token != null && root != null)

        val dao = FakeOutboxDao()
        val files = DropFiles(temp.root)
        val repository = OutboxRepository(dao, files, {})
        val sender = OutboxSender(dao, files, BinocucomApi())
        val connection = Connection(url!!, token!!)

        suspend fun queue(project: String, text: String, attachments: List<StagedFile>) =
            (repository.enqueue(project, "IT", text, setOf("bug"), attachments) as EnqueueResult.Queued).id

        val bytes = ByteArray(2_000_000) { (it % 251).toByte() }
        val photo = files.stage(bytes.inputStream(), "Pantalla café 😀.png", 10_000_000)
        val note = files.stage("plain".byteInputStream(), "notes \"quoted\".txt", 100)
        val good = queue("it", "Unicode note: café 😀\nsecond line", listOf(photo, note))
        val unknown = queue("nope", "goes nowhere", emptyList())

        // Wrong token first: everything waits.
        assertEquals(FlushOutcome.Paused, sender.flush(connection.copy(token = "x".repeat(43))))
        assertEquals(OutboxState.PENDING, dao.rows.getValue(good).state)

        assertEquals(FlushOutcome.Done, sender.flush(connection))
        assertEquals(OutboxState.SENT, dao.rows.getValue(good).state)
        assertEquals(OutboxState.FAILED, dao.rows.getValue(unknown).state)
        assertEquals("no project 'nope'", dao.rows.getValue(unknown).error)

        val inbox = File(root!!, "inbox")
        val md = File(inbox, dao.rows.getValue(good).serverFile!!)
        val markdown = md.readText()
        check(markdown.endsWith("Unicode note: café 😀\nsecond line\n")) { markdown }
        check("Pantalla café 😀.png" in markdown) { markdown }
        val stored = File(inbox, md.name.removeSuffix(".md") + ".png")
        check(stored.readBytes().contentEquals(bytes))

        // A voice note: with no speech engine on the test server it publishes right away, pending.
        val recording = files.stage("fake audio".byteInputStream(), "voice-note.m4a", 100).copy(voice = true)
        val spoken = queue("it", "", listOf(recording))
        assertEquals(FlushOutcome.Done, sender.flush(connection))
        val voiceMd = File(inbox, dao.rows.getValue(spoken).serverFile!!)
        val deadline = System.currentTimeMillis() + 15_000
        while (!voiceMd.exists() && System.currentTimeMillis() < deadline) Thread.sleep(200)
        check("transcription_status: pending" in voiceMd.readText())

        val api = BinocucomApi()
        val recent = (api.recentDrops(connection) as ApiResult.Ok).value.drops
        assertEquals("pending", recent.single { it.clientDropId == spoken }.transcriptionStatus)
        assertEquals(null, recent.single { it.clientDropId == good }.transcriptionStatus)

        // Builds: the test folder holds one old APK with an awkward name.
        val build = (api.builds(connection) as ApiResult.Ok).value.builds.single()
        assertEquals("1.2", build.version)
        val target = File(temp.root, "download.apk")
        assertEquals(ApiResult.Ok(Unit), api.download(connection, build, target))
        check(target.readBytes().contentEquals(File(root, "builds/${build.filename}").readBytes()))

        // The same drop again (a lost reply) is accepted and writes nothing new.
        val count = inbox.listFiles()!!.size
        dao.setState(good, OutboxState.PENDING, null)
        val copy = files.stage(bytes.inputStream(), "again.png", 10_000_000)
        val copy2 = files.stage("plain".byteInputStream(), "again.txt", 100)
        files.commit(good, listOf(copy, copy2))
        assertEquals(FlushOutcome.Done, sender.flush(connection))
        assertEquals(OutboxState.SENT, dao.rows.getValue(good).state)
        assertEquals(count, inbox.listFiles()!!.size)
    }
}
