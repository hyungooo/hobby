package com.hyungooo.blackcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RestartPolicyTest {
    @Test
    fun `restarts immediately, then backs off, then gives up`() {
        val policy = RestartPolicy(maxFailures = 3)
        assertEquals(0L, policy.nextDelay(100))
        assertEquals(1_000L, policy.nextDelay(100))
        assertEquals(2_000L, policy.nextDelay(100))
        assertNull(policy.nextDelay(100))
    }

    @Test
    fun `a stable recording resets the failure count`() {
        val policy = RestartPolicy(maxFailures = 1)
        assertEquals(0L, policy.nextDelay(0))
        assertEquals(0L, policy.nextDelay(60_000))
        assertNull(policy.nextDelay(0))
    }

    @Test
    fun `formats elapsed time past a day`() {
        assertEquals("00:00:00", formatElapsed(-5))
        assertEquals("01:01:01", formatElapsed(3_661_999))
        assertEquals("25:00:00", formatElapsed(90_000_000))
    }
}
