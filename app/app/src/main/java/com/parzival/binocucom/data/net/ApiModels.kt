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
