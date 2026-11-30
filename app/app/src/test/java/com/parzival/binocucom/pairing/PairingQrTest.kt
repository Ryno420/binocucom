package com.parzival.binocucom.pairing

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.parzival.binocucom.data.Connection
import org.junit.Assert.assertEquals
import org.junit.Test

class PairingQrTest {
    private val connection = Connection("https://parzival.example.ts.net", "A".repeat(43))

    @Test
    fun toQrRoundTripsThroughFromQr() {
        val result = Pairing.fromQr(Pairing.toQr(connection), allowLocalHttp = false)
        assertEquals(Pairing.Result.Ok(connection), result)
    }

    @Test
    fun drawnQrDecodesBackToThePayload() {
        val payload = Pairing.toQr(connection)
        val m = PairingQr.matrix(payload, 400)
        val pixels = IntArray(m.width * m.height) { i ->
            if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(m.width, m.height, pixels)))
        assertEquals(payload, QRCodeReader().decode(bitmap).text)
    }
}
