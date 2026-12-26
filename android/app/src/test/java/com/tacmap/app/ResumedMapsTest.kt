package com.tacmap.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumedMapsTest {
    @Test fun pausingEitherWindowKeepsTheOtherVisibleUntilItPauses() {
        for (firstPauses in listOf(false, true)) {
            val maps = ResumedMaps()
            val first = { true }
            val second = { true }
            maps.onResume(first)
            maps.onResume(second)

            maps.onPause(if (firstPauses) first else second)
            assertTrue(maps.anyShowing())
            maps.onPause(if (firstPauses) second else first)
            assertFalse(maps.anyShowing())
        }
    }

    @Test fun aLockedWindowCannotHideAnotherMapOrCountAsVisibleByItself() {
        val maps = ResumedMaps()
        var unlocked = false
        val first = { true }
        val second = { unlocked }
        maps.onResume(first)
        maps.onResume(second)
        assertTrue(maps.anyShowing())

        maps.onPause(first)
        assertFalse(maps.anyShowing())
        unlocked = true
        assertTrue(maps.anyShowing())
        maps.onPause(second)
        assertFalse(maps.anyShowing())
    }
}
