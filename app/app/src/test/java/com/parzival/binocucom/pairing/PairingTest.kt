package com.parzival.binocucom.pairing

import com.parzival.binocucom.data.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {
    private val token = "A1b2_C3d4-".repeat(4) + "xyz"
    private val url = "https://your-pc.your-tailnet.ts.net"

    private fun qr(url: String = this.url, token: String = this.token, v: Int = 1) =
        """{"v":$v,"url":"$url","token":"$token"}"""

    @Test
    fun acceptsTheServersQrPayload() {
        assertEquals(
            Pairing.Result.Ok(Connection(url, token)),
            Pairing.fromQr(qr(), allowLocalHttp = false),
        )
    }

    @Test
    fun rejectsOtherQrCodes() {
        for (raw in listOf("", "https://example.com", "{}", "[1,2]", """{"v":1}""", qr(v = 2))) {
            assertTrue(raw, Pairing.fromQr(raw, allowLocalHttp = false) is Pairing.Result.Invalid)
        }
    }

    @Test
    fun trimsAndNormalizesTypedInput() {
        assertEquals(
            Pairing.Result.Ok(Connection(url, token)),
            Pairing.fromInput("  $url/  ", " $token\n", allowLocalHttp = false),
        )
    }

    @Test
    fun onlyTailscaleHttpsInReleaseBuilds() {
        for (bad in listOf(
            "http://your-pc.your-tailnet.ts.net",
            "https://192.0.2.10",
            "http://100.64.0.10:4545",
            "https://example.com",
            "https://evil.ts.net.example.com",
            "https://user:pw@your-pc.your-tailnet.ts.net",
            "$url/some/path",
            "$url?x=1",
            "http://127.0.0.1:4546",
            "your-pc.your-tailnet.ts.net",
        )) {
            assertNull(bad, Pairing.normalizeUrl(bad, allowLocalHttp = false))
        }
    }

    @Test
    fun debugBuildsMayAlsoUseLoopbackHttpOnly() {
        assertEquals("http://127.0.0.1:4546", Pairing.normalizeUrl("http://127.0.0.1:4546", allowLocalHttp = true))
        assertNull(Pairing.normalizeUrl("http://192.0.2.10:4545", allowLocalHttp = true))
        assertNull(Pairing.normalizeUrl("http://10.0.2.2:4545", allowLocalHttp = true))
    }

    @Test
    fun rejectsBadTokens() {
        for (bad in listOf("", "short", "has space ".repeat(5), "bad\u0000char".repeat(5), "a".repeat(129))) {
            assertTrue(Pairing.fromInput(url, bad, allowLocalHttp = false) is Pairing.Result.Invalid)
        }
    }
}
