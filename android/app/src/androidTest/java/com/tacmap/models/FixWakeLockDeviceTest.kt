package com.tacmap.models

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The counting is covered on the JVM. This checks the real PowerManager lock is taken and
 * dropped the way the recorder does it, on whatever Android this runs on.
 */
@RunWith(AndroidJUnit4::class)
class FixWakeLockDeviceTest {
    @Test fun realLockIsHeldWhileAFixIsWaitingAndDroppedAfter() {
        val wake = FixWakeLock.deviceLock(InstrumentationRegistry.getInstrumentation().targetContext)
        val lock = FixWakeLock.over(wake)
        try {
            val first = lock.hold()
            val second = lock.hold()
            assertTrue(wake.isHeld)
            first()
            assertTrue("the second fix is still waiting", wake.isHeld)
            second()
            assertFalse(wake.isHeld)

            // a late duplicate, then a fresh fix after the lock went back
            second()
            assertFalse(wake.isHeld)
            lock.hold()()
            assertFalse(wake.isHeld)
        } finally {
            if (wake.isHeld) wake.release()
        }
    }
}
