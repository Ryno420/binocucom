package com.parzival.binocucom.builds

import com.parzival.binocucom.data.net.BuildDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildGroupsTest {
    private fun build(project: String, file: String, version: String?, modified: String) =
        BuildDto(project, project.uppercase(), file, version, 1, "2026-11-${modified}+00:00")

    @Test
    fun oneEntryPerProjectWithTheCurrentBuildOnTop() {
        val groups = groupBuilds(
            listOf(
                build("parzp", "ParzP-0.32.apk", "0.32", "28T15:00:00"),
                build("parzp", "ParzP-0.33.apk", "0.33", "28T19:00:00"),
                build("deadfit", "DeadFit_v9.55.apk", "9.55", "26T22:00:00"),
                build("parzp", "ParzP-0.9.apk", "0.9", "01T10:00:00"),
            ),
        )

        assertEquals(listOf("parzp", "deadfit"), groups.map { it.projectId })
        assertEquals("ParzP-0.33.apk", groups[0].current.filename)
        assertEquals(listOf("ParzP-0.32.apk", "ParzP-0.9.apk"), groups[0].older.map { it.filename })
        assertEquals("DEADFIT", groups[1].projectName)
        assertTrue(groups[1].older.isEmpty())
    }

    @Test
    fun aNewerFileWithoutAVersionDoesNotReplaceTheCurrentBuild() {
        val group = groupBuilds(
            listOf(
                build("deadfit", "DeadFit_itch_demo.apk", null, "28T23:00:00"),
                build("deadfit", "DeadFit_v9.55_debug.apk", "9.55", "26T22:00:00"),
            ),
        ).single()

        assertEquals("DeadFit_v9.55_debug.apk", group.current.filename)
    }

    @Test
    fun sameOrMissingVersionsFallBackToTheNewestFile() {
        val rebuilt = groupBuilds(
            listOf(
                build("a", "A-1.0-first.apk", "1.0", "01T10:00:00"),
                build("a", "A-1.0-again.apk", "1.0", "02T10:00:00"),
            ),
        ).single()
        assertEquals("A-1.0-again.apk", rebuilt.current.filename)

        val unversioned = groupBuilds(
            listOf(
                build("b", "old.apk", null, "01T10:00:00"),
                build("b", "new.apk", null, "02T10:00:00"),
            ),
        ).single()
        assertEquals("new.apk", unversioned.current.filename)
    }

    @Test
    fun versionsCompareByNumber() {
        assertTrue(compareVersions("0.33", "0.9") > 0)
        assertTrue(compareVersions("9.55", "10.0") < 0)
        assertTrue(compareVersions("1.2.1", "1.2") > 0)
        assertEquals(0, compareVersions("1.2", "1.2.0"))
        assertTrue(compareVersions("0.0", null) > 0)
        assertEquals(0, compareVersions(null, null))
    }

    @Test
    fun emptyListGivesNoProjects() {
        assertTrue(groupBuilds(emptyList()).isEmpty())
    }
}
