package com.parzival.binocucom.outbox

import com.parzival.binocucom.data.db.OutboxDao
import com.parzival.binocucom.data.db.OutboxEntity
import com.parzival.binocucom.data.db.OutboxState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CaptureTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dao = FakeOutboxDao()
    private val files by lazy { DropFiles(temp.root) }
    private var kicks = 0
    private val repository by lazy { OutboxRepository(dao, files, { kicks++ }) }

    private fun allFiles(): List<File> = temp.root.walk().filter { it.isFile }.toList()

    @Test
    fun uploadNames() {
        assertEquals("Shot 1.png", DropRules.uploadName("Shot 1.PNG", null))
        assertEquals("1000012345.jpg", DropRules.uploadName("1000012345", "image/jpeg"))
        assertEquals("file.pdf", DropRules.uploadName(null, "application/pdf"))
        assertEquals("a_b_c.txt", DropRules.uploadName("a/b\nc.txt", null))
        assertEquals("v1.2 notes.txt", DropRules.uploadName("v1.2 notes", "text/plain"))
        assertNull(DropRules.uploadName("virus.exe", "application/octet-stream"))
        assertNull(DropRules.uploadName("photo.heic", "image/heic"))
        assertNull(DropRules.uploadName("script.sh", "text/plain"))
        assertNull(DropRules.uploadName("noext", null))
        assertEquals(84, DropRules.uploadName("x".repeat(200) + ".png", null)!!.length)
    }

    @Test
    fun typeComesFromQuickTags() {
        assertEquals("note", DropRules.typeFor(emptySet()))
        assertEquals("bug", DropRules.typeFor(setOf("link", "bug")))
        assertEquals("ref", DropRules.typeFor(setOf("ref")))
    }

    @Test
    fun stagingStopsAtTheSizeLimitAndLeavesNothing() {
        assertThrows(FileTooLargeException::class.java) {
            files.stage("12345678901".byteInputStream(), "a.txt", 10)
        }
        assertTrue(allFiles().isEmpty())
        assertEquals(10L, files.stage("1234567890".byteInputStream(), "a.txt", 10).size)
    }

    @Test
    fun capturingNeedsNoNetworkAndSchedulesASend() = runTest {
        val result = repository.enqueue("p", "P", "  note  ", emptySet(), emptyList())
        val row = dao.rows.getValue((result as EnqueueResult.Queued).id)
        assertEquals("note", row.text)
        assertEquals(OutboxState.PENDING, row.state)
        assertEquals(1, kicks)
    }

    @Test
    fun closingTheScreenMidSaveStillQueuesAndSchedules() = runTest {
        lateinit var capture: Job
        val closing = object : OutboxDao by dao {
            override suspend fun insert(drop: OutboxEntity) {
                capture.cancel() // the screen goes away while the row is being written
                dao.insert(drop)
            }
        }
        val repo = OutboxRepository(closing, files, { kicks++ })
        capture = launch { repo.enqueue("p", "P", "note", emptySet(), emptyList()) }
        capture.join()

        assertEquals(1, dao.rows.size)
        assertEquals(1, kicks)
    }

    @Test
    fun invalidDropsAreNotQueued() = runTest {
        val many = List(DropRules.MAX_FILES + 1) { files.stage("x".byteInputStream(), "$it.txt", 10) }
        for (result in listOf(
            repository.enqueue("p", "P", "   ", setOf("bug"), emptyList()),
            repository.enqueue("p", "P", "x".repeat(DropRules.MAX_TEXT_CHARS + 1), emptySet(), emptyList()),
            repository.enqueue("p", "P", "ok", emptySet(), many),
        )) {
            assertTrue(result is EnqueueResult.Invalid)
        }
        assertTrue(dao.rows.isEmpty())
        assertEquals(0, kicks)
    }

    @Test
    fun deleteRemovesRowAndFilesButNotWhileSending() = runTest {
        val staged = files.stage("x".byteInputStream(), "a.txt", 10)
        val id = (repository.enqueue("p", "P", "", emptySet(), listOf(staged)) as EnqueueResult.Queued).id
        dao.claim(id)
        repository.delete(id)
        assertEquals(1, dao.rows.size)
        assertEquals(1, allFiles().size)

        dao.resetSending()
        repository.delete(id)
        assertTrue(dao.rows.isEmpty())
        assertTrue(allFiles().isEmpty())
    }

    @Test
    fun sweepRemovesOnlyOldLeftovers() = runTest {
        val queued = files.stage("q".byteInputStream(), "q.txt", 10)
        val id = (repository.enqueue("p", "P", "", emptySet(), listOf(queued)) as EnqueueResult.Queued).id
        val draft = files.stage("d".byteInputStream(), "d.txt", 10)
        files.commit("orphan", listOf(files.stage("o".byteInputStream(), "o.txt", 10)))

        files.sweep(setOf(id)) // everything is fresh
        assertEquals(3, allFiles().size)

        files.sweep(setOf(id), now = System.currentTimeMillis() + 2 * DropFiles.STAGING_MAX_AGE_MS)
        assertEquals(listOf("0"), allFiles().map { it.name })
        assertTrue(File(temp.root, "outbox/$id/0").isFile)
        assertTrue(!draft.file.exists())
    }
}
