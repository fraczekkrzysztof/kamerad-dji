package com.fraczekkrzysztof.kamerad.camera

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Waits between failed connection attempts. Each failure moves one step further:
 * 5 s, 15 s, 30 s, then 60 s for every further failure.
 *
 * [max] caps the wait. While somebody is watching the camera, the caller caps it at 30 s so a
 * camera switched on with its own button is picked up quickly; without a consumer the full 60 s
 * is used, because nobody is waiting.
 */
internal class ConnectionBackoff(
    private val steps: List<Duration> = listOf(5.seconds, 15.seconds, 30.seconds, 60.seconds),
) {
    private var failures = 0

    /** The wait after the next failed attempt. */
    fun next(max: Duration = steps.last()): Duration {
        val wait = steps[minOf(failures, steps.lastIndex)]
        failures++
        return minOf(wait, max)
    }

    /** A session worked or the user asked for the camera: start over with the short wait. */
    fun reset() {
        failures = 0
    }
}
