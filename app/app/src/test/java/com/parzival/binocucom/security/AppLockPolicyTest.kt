package com.parzival.binocucom.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockPolicyTest {
    private val g = AppLockPolicy.GRACE_MILLIS

    @Test
    fun locksOnFirstOpenOnlyWhenEnabled() {
        assertTrue(AppLockPolicy.shouldLock(enabled = true, everUnlocked = false, backgroundedAt = null, now = 0))
        assertFalse(AppLockPolicy.shouldLock(enabled = false, everUnlocked = false, backgroundedAt = null, now = 0))
    }

    @Test
    fun shortTripsAwayDontRelockButLongOnesDo() {
        assertFalse(AppLockPolicy.shouldLock(true, everUnlocked = true, backgroundedAt = null, now = 10 * g))
        assertFalse(AppLockPolicy.shouldLock(true, everUnlocked = true, backgroundedAt = 1_000, now = 1_000 + g - 1))
        assertTrue(AppLockPolicy.shouldLock(true, everUnlocked = true, backgroundedAt = 1_000, now = 1_000 + g))
        assertFalse(AppLockPolicy.shouldLock(false, everUnlocked = true, backgroundedAt = 1_000, now = 1_000 + 10 * g))
    }
}
