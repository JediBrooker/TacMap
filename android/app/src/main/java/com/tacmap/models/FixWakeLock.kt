package com.tacmap.models

import android.content.Context
import android.os.PowerManager

/**
 * Keeps the CPU up from the moment a GPS fix is queued until the worker has written it.
 *
 * Android holds its own wake lock while it delivers a fix, but only until the callback
 * returns. The durable append runs after that on the recorder's worker, so with the screen
 * off the phone could suspend in the gap and the fix would sit in memory until the next
 * wake up. One lock is shared by every fix thats waiting and dropped when the last is done.
 */
internal class FixWakeLock(
    private val acquire: (Long) -> Unit,
    private val release: () -> Unit,
) {
    private var waiting = 0

    /** Call when a fix is queued. Run the result once the fix has been written or dropped. */
    @Synchronized
    fun hold(): () -> Unit {
        waiting++
        // Never let power management cost a fix: if the lock cant be had we carry on
        // exactly as before. The timeout is the backstop for a release that never comes.
        runCatching { acquire(TIMEOUT_MILLIS) }
        var done = false
        return {
            synchronized(this) {
                if (!done) {
                    done = true
                    if (--waiting == 0) runCatching { release() }
                }
            }
        }
    }

    companion object {
        // an append is a few ms. this only matters if the worker is stuck behind something
        const val TIMEOUT_MILLIS = 10_000L

        fun deviceLock(context: Context): PowerManager.WakeLock {
            val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            return power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tacmap:track-fix").apply {
                // we count the waiting fixes ourselves, so one release always means all done
                setReferenceCounted(false)
            }
        }

        fun over(lock: PowerManager.WakeLock) = FixWakeLock(
            acquire = { timeout -> lock.acquire(timeout) },
            release = { if (lock.isHeld) lock.release() },
        )

        fun forDevice(context: Context) = over(deviceLock(context))
    }
}
