package com.nova.iptv.data

import android.os.SystemClock
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps automatic refreshes away from the moments when they would be felt: right after the app
 * opens, and while a video plays (same connection, same processor). Manual refreshes ignore it.
 */
object RefreshGate {
    private const val STARTUP_QUIET_MS = 90_000L
    private const val POLL_MS = 5_000L

    private val players = AtomicInteger(0)

    @Volatile
    private var openedAt: Long? = null

    val isPlaying: Boolean get() = players.get() > 0

    fun appOpened() {
        openedAt = SystemClock.elapsedRealtime()
    }

    fun playerStarted() {
        players.incrementAndGet()
    }

    fun playerStopped() {
        players.updateAndGet { (it - 1).coerceAtLeast(0) }
    }

    suspend fun awaitIdle() {
        while (isPlaying || startingUp()) delay(POLL_MS)
    }

    private fun startingUp() = openedAt?.let { SystemClock.elapsedRealtime() - it < STARTUP_QUIET_MS } ?: false
}
