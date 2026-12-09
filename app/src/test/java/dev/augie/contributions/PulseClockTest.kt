package dev.augie.contributions

import org.junit.Assert.assertEquals
import org.junit.Test

class PulseClockTest {
    // 16 steps of 66ms: a 1056ms pulse. Sent at t=1000, starting 4 steps in.
    private val clock = PulseClock(sentAt = 1000, from = 4, steps = 16, stepMs = 66)

    @Test
    fun `the first pulse ends after the steps it had left`() {
        assertEquals(1000 + 12 * 66L, clock.nextEnd(now = 1000))
        assertEquals(1000 + 12 * 66L, clock.nextEnd(now = 1000 + 12 * 66L))
    }

    @Test
    fun `later, it waits for the end of the pulse in flight`() {
        val firstEnd = 1000 + 12 * 66L
        assertEquals(firstEnd + 1056, clock.nextEnd(now = firstEnd + 1))
        assertEquals(firstEnd + 1056, clock.nextEnd(now = firstEnd + 1056))
        assertEquals(firstEnd + 2 * 1056, clock.nextEnd(now = firstEnd + 1057))
    }

    @Test
    fun `a loop from the start runs a whole pulse first`() {
        assertEquals(1000 + 16 * 66L, PulseClock(sentAt = 1000, from = 0, steps = 16, stepMs = 66).nextEnd(now = 1000))
    }
}
