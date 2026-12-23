package com.kirora.androidsdk.inapp

import kotlin.random.Random

/**
 * The wait before trying again: from [shortest], doubling after each failure up to [longest], with
 * jitter so many devices don't retry in step. The jitter only adds: a wait is never shorter than
 * its step (format 14.4 asks for at least 5 seconds for Confirm), nor than Kirora asked
 * (`Retry-After`). Nor longer than [longest], unless Kirora asks for longer. As the web SDK's.
 */
internal class Backoff(
    private val shortest: Long,
    private val longest: Long,
    private val random: () -> Double = { Random.nextDouble() }
) {
    private var next = shortest

    /** A failure: the wait before the next try, at least [atLeast]. */
    @Synchronized
    fun failed(atLeast: Long = 0L): Long {
        val jittered = minOf((next * (1 + random() / 2)).toLong(), longest)
        next = minOf(next * 2, longest)
        return maxOf(jittered, atLeast)
    }

    /** A success: the next failure waits [shortest] again. */
    @Synchronized
    fun succeeded() {
        next = shortest
    }

    companion object {
        /** Confirm and reports: at least 5 seconds after a failure, up to 5 minutes (format 14.4). */
        const val RETRY_MS = 5_000L
        const val MAX_RETRY_MS = 5 * 60_000L

        /** The stream: 1 second, doubling up to 5 minutes (in-app-messaging.md, "Limits and lifetime"). */
        const val RECONNECT_MS = 1_000L
    }
}
