package com.fraczekkrzysztof.kamerad.camera

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

class ConnectionBackoffTest {

    @Test
    fun backsOffInStepsAndThenStaysAtAMinute() {
        val backoff = ConnectionBackoff()
        assertEquals(5.seconds, backoff.next())
        assertEquals(15.seconds, backoff.next())
        assertEquals(30.seconds, backoff.next())
        assertEquals(60.seconds, backoff.next())
        assertEquals(60.seconds, backoff.next())
    }

    @Test
    fun resetStartsAtTheShortestWaitAgain() {
        val backoff = ConnectionBackoff()
        repeat(3) { backoff.next() }
        backoff.reset()
        assertEquals(5.seconds, backoff.next())
    }

    @Test
    fun maxCapsTheWaitWhileSomebodyIsWatching() {
        val backoff = ConnectionBackoff()
        assertEquals(5.seconds, backoff.next(max = 30.seconds))
        assertEquals(15.seconds, backoff.next(max = 30.seconds))
        assertEquals(30.seconds, backoff.next(max = 30.seconds))
        assertEquals(30.seconds, backoff.next(max = 30.seconds))
    }
}
