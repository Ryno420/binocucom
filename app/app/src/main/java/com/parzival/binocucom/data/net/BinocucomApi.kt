package com.parzival.binocucom.data.net

import com.parzival.binocucom.data.Connection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class BinocucomApi(
    private val client: OkHttpClient = defaultClient(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun health(connection: Connection): ApiResult<HealthDto> =
        get(connection, "/health", HealthDto.serializer())

    suspend fun projects(connection: Connection): ApiResult<ProjectsDto> =
        get(connection, "/projects", ProjectsDto.serializer())

    suspend fun recentDrops(connection: Connection): ApiResult<RecentDropsDto> =
        get(connection, "/drops/recent?limit=20", RecentDropsDto.serializer())

    suspend fun builds(connection: Connection): ApiResult<BuildsDto> =
        get(connection, "/builds", BuildsDto.serializer())

    /** One stored drop read back from the PC (GET /drops/{id}, server 0.9.0 and up). */
    suspend fun dropDetail(connection: Connection, id: String): DropDetailResult = withContext(dispatcher) {
        val url = connection.url.toHttpUrl().newBuilder().addPathSegment("drops").addPathSegment(id).build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer ${connection.token}").build()
        try {
            client.newCall(request).execute().use { response ->
                val text = response.body.string()
                when {
                    response.isSuccessful -> try {
                        DropDetailResult.Found(json.decodeFromString(DropDetailDto.serializer(), text))
                    } catch (_: IllegalArgumentException) {
                        DropDetailResult.Failed(ApiResult.BadResponse.message)
                    }
                    response.code == 401 -> DropDetailResult.Failed(ApiResult.Unauthorized.message)
                    // A 404 without our JSON error means the route isn't there: the server is older.
                    response.code == 404 && errorMessage(text) == null -> DropDetailResult.Failed(
                        "The PC server is too old to send transcripts here. Restart or update it.",
                    )
                    else -> DropDetailResult.Failed(
                        errorMessage(text) ?: "The PC answered with error ${response.code}.",
                    )
                }
            }
        } catch (_: IOException) {
            DropDetailResult.Failed(ApiResult.Unreachable.message)
        }
    }

    /** Streams an APK into [target]. Nothing is left there unless the whole file arrived. */
    suspend fun download(
        connection: Connection,
        build: BuildDto,
        target: File,
        onProgress: (Long) -> Unit = {},
    ): ApiResult<Unit> = withContext(dispatcher) {
        val url = connection.url.toHttpUrl().newBuilder()
            .addPathSegment("builds")
            .addPathSegment(build.project)
            .addPathSegment(build.filename)
            .build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer ${connection.token}").build()
        val part = File(target.path + ".part")
        try {
            // The PC may be pulling the file from Drive as it sends it, so allow long gaps.
            transferClient.newCall(request).execute().use { response ->
                when {
                    response.code == 401 -> ApiResult.Unauthorized
                    !response.isSuccessful -> ApiResult.ServerError(response.code)
                    else -> {
                        var total = 0L
                        response.body.byteStream().use { input ->
                            part.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (total <= build.size) {
                                    ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    output.write(buffer, 0, read)
                                    total += read
                                    onProgress(total)
                                }
                            }
                        }
                        if (total == build.size && part.renameTo(target)) ApiResult.Ok(Unit) else ApiResult.Incomplete
                    }
                }
            }
        } catch (_: IOException) {
            ApiResult.Unreachable
        } finally {
            part.delete()
        }
    }

    // Uploads can be large, and the PC writes them to Drive before it answers.
    private val transferClient: OkHttpClient by lazy {
        client.newBuilder().writeTimeout(60, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()
    }

    suspend fun postDrop(connection: Connection, meta: DropMetaDto, files: List<UploadFile>): SendResult =
        withContext(dispatcher) {
            // Parts built from strings and files have known lengths, so OkHttp sends Content-Length.
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("meta", json.encodeToString(DropMetaDto.serializer(), meta))
                .apply {
                    files.forEach {
                        addFormDataPart("files", it.name, it.file.asRequestBody("application/octet-stream".toMediaType()))
                    }
                }
                .build()
            val request = Request.Builder()
                .url(connection.url + "/drops")
                .header("Authorization", "Bearer ${connection.token}")
                .post(body)
                .build()
            try {
                transferClient.newCall(request).execute().use { response ->
                    when (response.code) {
                        200, 201 -> receipt(response.body.string(), meta.clientDropId)
                        401 -> SendResult.AuthRejected
                        400, 404, 411, 413, 415, 422 -> SendResult.Rejected(
                            errorMessage(response.body.string()) ?: "The PC refused this drop (error ${response.code}).",
                        )
                        // Everything else, listed or not, is retried: waiting never loses a drop.
                        else -> SendResult.TryLater(
                            errorMessage(response.body.string()) ?: "The PC answered with error ${response.code}.",
                        )
                    }
                }
            } catch (_: IOException) {
                SendResult.TryLater(ApiResult.Unreachable.message, noAnswer = true)
            }
        }

    /** Approves the browser showing [code] on Binocucom's web page (POST /web/pair/approve). */
    suspend fun approveBrowser(connection: Connection, code: String): ApproveResult = withContext(dispatcher) {
        val body = json.encodeToString(ApproveRequestDto.serializer(), ApproveRequestDto(code))
            .toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(connection.url + "/web/pair/approve")
            .header("Authorization", "Bearer ${connection.token}")
            .post(body)
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val text = response.body.string()
                when {
                    response.isSuccessful -> try {
                        ApproveResult.Approved(json.decodeFromString(ApproveResponseDto.serializer(), text).browser)
                    } catch (_: IllegalArgumentException) {
                        ApproveResult.Failed(ApiResult.BadResponse.message)
                    }
                    response.code == 401 -> ApproveResult.Failed(ApiResult.Unauthorized.message)
                    response.code == 404 && errorMessage(text) == null ->
                        ApproveResult.Failed("The PC doesn't know browser sign-in yet. Update the server.")
                    else -> ApproveResult.Failed(errorMessage(text) ?: "The PC answered with error ${response.code}.")
                }
            }
        } catch (_: IOException) {
            ApproveResult.Failed(ApiResult.Unreachable.message)
        }
    }

    /** Only a receipt naming this drop counts as stored; any other 200 page does not. */
    private fun receipt(body: String, dropId: String): SendResult {
        val receipt = try {
            json.decodeFromString(DropReceiptDto.serializer(), body)
        } catch (_: IllegalArgumentException) {
            null
        }
        return if (receipt?.clientDropId == dropId) {
            SendResult.Sent(receipt.file)
        } else {
            SendResult.TryLater(ApiResult.BadResponse.message)
        }
    }

    /** `{"detail": {"code": ..., "message": ...}}`, or null for anything else. */
    private fun errorMessage(body: String): String? = try {
        val detail = (json.parseToJsonElement(body) as? JsonObject)?.get("detail") as? JsonObject
        (detail?.get("message") as? JsonPrimitive)?.content
    } catch (_: IllegalArgumentException) {
        null
    }

    private suspend fun <T> get(
        connection: Connection,
        path: String,
        deserializer: DeserializationStrategy<T>,
    ): ApiResult<T> = withContext(dispatcher) {
        val request = Request.Builder()
            .url(connection.url + path)
            .header("Authorization", "Bearer ${connection.token}")
            .build()
        try {
            client.newCall(request).execute().use { response ->
                when {
                    response.code == 401 -> ApiResult.Unauthorized
                    response.code in 300..399 -> ApiResult.BadResponse
                    !response.isSuccessful -> ApiResult.ServerError(response.code)
                    else -> try {
                        ApiResult.Ok(json.decodeFromString(deserializer, response.body.string()))
                    } catch (_: IllegalArgumentException) {
                        ApiResult.BadResponse
                    }
                }
            }
        } catch (_: IOException) {
            ApiResult.Unreachable
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            // The server never redirects; following one could carry requests somewhere else.
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
