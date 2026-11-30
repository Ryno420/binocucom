package com.parzival.binocucom.pairing

/**
 * Codes a browser shows on Binocucom's web page (server/API.md, "Web"): 8 letters/digits like ABCD-EFGH,
 * or the same code in its QR as `binocucom-signin:ABCD-EFGH`. Same rules as the server's normalize_code.
 */
object BrowserSignin {
    private const val QR_PREFIX = "binocucom-signin:"
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    private const val LENGTH = 8

    /** True for the QR a browser shows (so the PC-pairing scanner can hand it over). */
    fun isBrowserQr(raw: String): Boolean =
        raw.trim().startsWith(QR_PREFIX, ignoreCase = true) && parseCode(raw) != null

    /** "ABCD-EFGH", or null if [raw] isn't a sign-in code. */
    fun parseCode(raw: String): String? {
        var text = raw.trim()
        if (text.startsWith(QR_PREFIX, ignoreCase = true)) text = text.substring(QR_PREFIX.length)
        val code = text.uppercase().filter { it != ' ' && it != '-' }
        if (code.length != LENGTH || code.any { it !in ALPHABET }) return null
        return code.substring(0, 4) + "-" + code.substring(4)
    }
}
