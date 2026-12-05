package com.autel.sdksample.tak

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The application's own dropped markers end when the team's copies do. */
class DropMarkerExpiryTest {

    private val hour = 60 * 60 * 1000L
    private val now = 1_893_456_000_000L

    @Test
    fun theLifeIsTheStaleTimeThatGoesOnTheWire() {
        assertEquals(72 * hour, DropMarkerExpiry.LIFETIME_MS)
        assertEquals(now + 72 * hour, DropMarkerExpiry.staleAt(now))
    }

    @Test
    fun aMarkerEndsSeventyTwoHoursAfterItsLastSend() {
        val end = DropMarkerExpiry.staleAt(now)
        assertFalse(DropMarkerExpiry.isExpired(end, now))
        assertFalse(DropMarkerExpiry.isExpired(end, now + 72 * hour - 1))
        assertTrue(DropMarkerExpiry.isExpired(end, now + 72 * hour))
        // A send after 70 hours starts the time again.
        val again = DropMarkerExpiry.staleAt(now + 70 * hour)
        assertFalse(DropMarkerExpiry.isExpired(again, now + 100 * hour))
        assertTrue(DropMarkerExpiry.isExpired(again, now + 142 * hour))
    }

    @Test
    fun aMarkerFromAnOlderBuildStartsItsTimeAtTheFirstLoad() {
        assertEquals(now + 72 * hour, DropMarkerExpiry.onLoad(0L, now))
        // A saved time is kept, also when it is in the past: the marker then goes at once.
        assertEquals(now - hour, DropMarkerExpiry.onLoad(now - hour, now))
        assertTrue(DropMarkerExpiry.isExpired(DropMarkerExpiry.onLoad(now - hour, now), now))
    }
}
