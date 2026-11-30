package com.parzival.binocucom.data

/** A paired server. [url] is already validated by [com.parzival.binocucom.pairing.Pairing]. */
data class Connection(val url: String, val token: String) {
    // Keep the token out of logs and crash reports.
    override fun toString(): String = "Connection(url=$url, token=<hidden>)"
}
