package com.parzival.binocucom.data.net

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class HealthDto(
    val ok: Boolean,
    // Present only when the request carried a valid token.
    val version: String? = null,
    val whisper: String? = null,
)

@Serializable
data class ProjectsDto(val projects: List<ProjectDto>)

@Serializable
data class ProjectDto(
    val id: String,
    val name: String,
    @SerialName("default_usage") val defaultUsage: String? = null,
    val available: Boolean,
    @SerialName("has_builds") val hasBuilds: Boolean,
)

/** The `meta` part of POST /drops. */
@Serializable
data class DropMetaDto(
    @SerialName("client_drop_id") val clientDropId: String,
    val project: String,
    val created: String,
    val type: String,
    val tags: List<String>,
    val text: String,
    val transcribe: Boolean = false,
)

@Serializable
data class DropReceiptDto(
    @SerialName("client_drop_id") val clientDropId: String,
    val file: String,
)

class UploadFile(val file: java.io.File, val name: String)

@Serializable
data class RecentDropsDto(val drops: List<RecentDropDto>)

@Serializable
data class RecentDropDto(
    @SerialName("client_drop_id") val clientDropId: String,
    /** null for drops without voice; else pending, done or failed. */
    @SerialName("transcription_status") val transcriptionStatus: String? = null,
)

/** The parts of GET /drops/{id} the phone doesn't already have: what the PC heard in a voice note. */
@Serializable
data class DropDetailDto(
    @SerialName("client_drop_id") val clientDropId: String,
    @SerialName("transcription_status") val transcriptionStatus: String? = null,
    /** The body of the drop's .md on the PC. */
    val text: String = "",
    /** The body of the .transcript.md, when the words arrived after the .md was written. */
    @SerialName("late_transcript") val lateTranscript: String? = null,
) {
    /**
     * The words under the "## Transcript" heading, from the late file if there is one, else from the end
     * of the drop's own text. Empty if the PC heard no speech; null if there's no transcript.
     */
    fun transcript(): String? = listOfNotNull(lateTranscript, text).firstNotNullOfOrNull { body ->
        // The heading is a line of its own after a blank line, or the very first line.
        val padded = "\n\n" + body.replace("\r\n", "\n") + "\n"
        val at = padded.lastIndexOf(TRANSCRIPT_HEADING)
        if (at < 0) null else padded.substring(at + TRANSCRIPT_HEADING.length).trim()
    }
}

private const val TRANSCRIPT_HEADING = "\n\n## Transcript\n"

sealed interface DropDetailResult {
    data class Found(val detail: DropDetailDto) : DropDetailResult
    data class Failed(val message: String) : DropDetailResult
}

@Serializable
data class BuildsDto(val builds: List<BuildDto>)

@Serializable
data class BuildDto(
    val project: String,
    @SerialName("project_name") val projectName: String,
    val filename: String,
    val version: String? = null,
    val size: Long,
    /** ISO 8601. */
    val modified: String,
    val sha256: String? = null,
)

@Serializable
data class ApproveRequestDto(val code: String)

@Serializable
data class ApproveResponseDto(val approved: Boolean, val browser: String)

sealed interface ApproveResult {
    /** @param browser a rough label like "Chrome on Linux", from the browser's own User-Agent. */
    data class Approved(val browser: String) : ApproveResult
    data class Failed(val message: String) : ApproveResult
}

/** What the outbox should do with a drop, decided by the status code (server/API.md). */
sealed interface SendResult {
    data class Sent(val file: String) : SendResult
    data object AuthRejected : SendResult
    data class Rejected(val message: String) : SendResult
    /** @param noAnswer true when nothing came back at all (offline, timeout). */
    data class TryLater(val message: String, val noAnswer: Boolean = false) : SendResult
}

sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>
    sealed interface Failure : ApiResult<Nothing> {
        val message: String
    }

    data object Unauthorized : Failure {
        override val message = "The PC rejected the token. Pair again."
    }

    data object Unreachable : Failure {
        override val message = "Can't reach the PC. Check that Tailscale is on."
    }

    data class ServerError(val code: Int) : Failure {
        override val message = "The PC answered with error $code."
    }

    data object BadResponse : Failure {
        override val message = "That address didn't answer like a Binocucom server."
    }

    data object Incomplete : Failure {
        override val message = "The download didn't match the listed size. Refresh and try again."
    }
}
