package com.parzival.binocucom.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSigninTest {
    @Test
    fun acceptsTypedAndScannedCodes() {
        assertEquals("ABCD-EFGH", BrowserSignin.parseCode("abcd-efgh"))
        assertEquals("ABCD-EFGH", BrowserSignin.parseCode(" ABCD EFGH "))
        assertEquals("ABCD-EFGH", BrowserSignin.parseCode("ABCDEFGH"))
        assertEquals("ABCD-EFGH", BrowserSignin.parseCode("binocucom-signin:ABCD-EFGH"))
    }

    @Test
    fun recognizesOnlyTheBrowsersQr() {
        assertTrue(BrowserSignin.isBrowserQr("binocucom-signin:ABCD-EFGH"))
        assertTrue(BrowserSignin.isBrowserQr(" BINOCUCOM-SIGNIN:abcd-efgh "))
        // A typed code or the PC's pairing QR is not a browser QR.
        assertFalse(BrowserSignin.isBrowserQr("ABCD-EFGH"))
        assertFalse(BrowserSignin.isBrowserQr("""{"v":1,"url":"https://x.ts.net","token":"abc"}"""))
        assertFalse(BrowserSignin.isBrowserQr("binocucom-signin:nope"))
    }

    @Test
    fun rejectsAnythingElse() {
        for (bad in listOf("", "ABCD-EFG", "ABCD-EFGHJ", "ABCD-EFG0", "ABCD-EFGO", "ABCD-EFG1",
            """{"v":1,"url":"https://x.ts.net","token":"abc"}""")) {
            assertNull(bad, BrowserSignin.parseCode(bad))
        }
    }
}
