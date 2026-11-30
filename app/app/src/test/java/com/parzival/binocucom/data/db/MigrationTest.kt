package com.parzival.binocucom.data.db

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Opens a real version 1 database (built from the exported schema) with the current app code. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MigrationTest {

    @Test
    fun version1DataSurvivesAndTheOutboxWorks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-test.db"
        createVersion1(context.getDatabasePath(name))

        val database = AppDatabase.create(context, name)
        try {
            // Opening runs the migration; Room then checks the result against the version 2 schema.
            assertEquals(listOf("alpha"), database.projectDao().observeAll().first().map { it.id })

            val dao = database.outboxDao()
            repeat(3) { dao.insert(drop("d$it", it.toLong())) }
            assertEquals(1, dao.claim("d0"))
            assertEquals(0, dao.claim("d0"))
            assertEquals(0, dao.delete("d0")) // being sent
            dao.resetSending()
            assertEquals(listOf("d0", "d1", "d2"), dao.pending().map { it.id })
            dao.setState("d1", OutboxState.FAILED, "no")
            dao.retry("d1")
            dao.markSent("d0", "a.md")
            dao.markSent("d1", "b.md")
            dao.pruneSent(1)
            assertEquals(listOf("d2", "d1"), dao.observeAll().first().map { it.id })
        } finally {
            database.close()
        }
    }

    private fun createVersion1(file: File) {
        val schema = Json.parseToJsonElement(
            File("schemas/com.parzival.binocucom.data.db.AppDatabase/1.json").readText(),
        ).jsonObject.getValue("database").jsonObject
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            for (entity in schema.getValue("entities").jsonArray) {
                val table = entity.jsonObject.getValue("tableName").jsonPrimitive.content
                val sql = entity.jsonObject.getValue("createSql").jsonPrimitive.content
                db.execSQL(sql.replace("\${TABLE_NAME}", table))
            }
            for (query in schema.getValue("setupQueries").jsonArray) db.execSQL(query.jsonPrimitive.content)
            db.execSQL(
                "INSERT INTO projects (id, name, defaultUsage, available, hasBuilds, position) " +
                    "VALUES ('alpha', 'Alpha', NULL, 1, 0, 0)",
            )
            db.version = 1
        }
    }

    private fun drop(id: String, millis: Long) = OutboxEntity(
        id = id, projectId = "alpha", projectName = "Alpha", created = "2026-11-28T20:00:00-05:00",
        createdMillis = millis, type = "note", tags = "", text = "t", attachments = "[]",
        state = OutboxState.PENDING, error = null, serverFile = null,
    )
}
