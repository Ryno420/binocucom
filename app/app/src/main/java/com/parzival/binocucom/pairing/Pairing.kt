package com.parzival.binocucom.pairing

import com.parzival.binocucom.data.Connection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Validates pairing input, from the PC's QR code or typed by hand. */
object Pairing {
    sealed interface Result {
        data class Ok(val connection: Connection) : Result
        data class Invalid(val reason: String) : Result
    }

    @Serializable
    private data class Payload(val v: Int, val url: String, val token: String)

    private val json = Json { ignoreUnknownKeys = true }

    // The server makes tokens with secrets.token_urlsafe(32).
    private val tokenPattern = Regex("[A-Za-z0-9_-]{32,128}")

    /** @param allowLocalHttp debug builds only: permits http://127.0.0.1 and http://localhost. */
    fun fromQr(raw: String, allowLocalHttp: Boolean): Result {
        val payload = try {
            json.decodeFromString<Payload>(raw)
        } catch (_: IllegalArgumentException) { // SerializationException is a subclass
            return Result.Invalid("That QR code isn't a Binocucom pairing code.")
        }
        if (payload.v != 1) return Result.Invalid("This pairing code needs a newer version of the app.")
        return fromInput(payload.url, payload.token, allowLocalHttp)
    }

    /** The same payload the PC's QR holds, so a paired phone can pair another one. */
    fun toQr(connection: Connection): String = json.encodeToString(Payload(1, connection.url, connection.token))

    fun fromInput(url: String, token: String, allowLocalHttp: Boolean): Result {
        val cleanUrl = normalizeUrl(url, allowLocalHttp)
            ?: return Result.Invalid("Use the PC's Tailscale address: https://<name>.<tailnet>.ts.net")
        val cleanToken = token.trim()
        if (!tokenPattern.matches(cleanToken)) {
            return Result.Invalid("That token doesn't look right. Copy the whole thing.")
        }
        return Result.Ok(Connection(cleanUrl, cleanToken))
    }

    /** Returns the base URL without a trailing slash, or null if it isn't an allowed server address. */
    fun normalizeUrl(input: String, allowLocalHttp: Boolean): String? {
        val url = input.trim().toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (url.encodedPath != "/" || url.query != null || url.fragment != null) return null
        val tailnet = url.isHttps && url.host.endsWith(".ts.net")
        val local = allowLocalHttp && !url.isHttps && (url.host == "127.0.0.1" || url.host == "localhost")
        if (!tailnet && !local) return null
        return url.toString().removeSuffix("/")
    }
}
