package com.tacmap.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FixWakeLockTest {
    @Test fun lockStaysUntilTheLastWaitingFixIsDone() {
        var held = false
        var releases = 0
        val lock = FixWakeLock(acquire = { held = true }, release = { held = false; releases++ })

        val first = lock.hold()
        val second = lock.hold()
        assertTrue(held)

        first()
        assertTrue("the second fix is still waiting to be written", held)
        // a handle thats let go twice must not eat the other fix's hold
        first()
        assertTrue(held)

        second()
        assertFalse(held)
        assertEquals(1, releases)
    }

    @Test fun lockIsTakenAgainForALaterFix() {
        var acquires = 0
        var held = false
        val lock = FixWakeLock(acquire = { held = true; acquires++ }, release = { held = false })

        lock.hold()()
        assertFalse(held)
        lock.hold()
        assertTrue(held)
        assertEquals(2, acquires)
    }

    @Test fun aLockThatCannotBeTakenNeverCostsAFix() {
        val lock = FixWakeLock(
            acquire = { throw SecurityException("no WAKE_LOCK") },
            release = { throw RuntimeException("WakeLock under-locked") },
        )
        // neither call may throw, the fix still has to be written
        lock.hold()()
    }
}
