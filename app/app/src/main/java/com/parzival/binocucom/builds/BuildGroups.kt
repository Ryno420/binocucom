package com.parzival.binocucom.builds

import com.parzival.binocucom.data.net.BuildDto
import java.time.Instant
import java.time.OffsetDateTime

/** One project on the Builds tab: [current] is what Install gets, [older] stays folded away. */
data class ProjectBuilds(
    val projectId: String,
    val projectName: String,
    val current: BuildDto,
    val older: List<BuildDto>,
)

/**
 * Groups the PC's list by project. The current build is the highest version number in a file name,
 * so a re-exported side build without one (a demo, say) never takes its place. Equal versions, or no
 * versions at all, go to the newest file. Projects are listed most recently built first.
 */
fun groupBuilds(builds: List<BuildDto>): List<ProjectBuilds> =
    builds.groupBy { it.project }
        .map { (projectId, list) ->
            val ordered = list.sortedWith(currentFirst)
            ProjectBuilds(projectId, ordered.first().projectName, ordered.first(), ordered.drop(1))
        }
        .sortedByDescending { modifiedAt(it.current) }

private val currentFirst = Comparator<BuildDto> { a, b ->
    val byVersion = compareVersions(b.version, a.version)
    if (byVersion != 0) byVersion else modifiedAt(b).compareTo(modifiedAt(a))
}

/** Number by number, so 0.33 is newer than 0.9. A missing version is lower than any version. */
internal fun compareVersions(a: String?, b: String?): Int {
    val left = a?.split('.')?.map { it.toLongOrNull() ?: 0 }.orEmpty()
    val right = b?.split('.')?.map { it.toLongOrNull() ?: 0 }.orEmpty()
    if (left.isEmpty() || right.isEmpty()) return left.size.coerceAtMost(1) - right.size.coerceAtMost(1)
    for (i in 0 until maxOf(left.size, right.size)) {
        val difference = left.getOrElse(i) { 0L }.compareTo(right.getOrElse(i) { 0L })
        if (difference != 0) return difference
    }
    return 0
}

internal fun modifiedAt(build: BuildDto): Instant =
    runCatching { OffsetDateTime.parse(build.modified).toInstant() }.getOrDefault(Instant.EPOCH)
