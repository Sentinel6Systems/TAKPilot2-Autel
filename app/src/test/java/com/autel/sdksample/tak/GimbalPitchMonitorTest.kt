package com.autel.sdksample.tak

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the erratic-pitch detector. Synthetic 10 Hz streams with a stepped clock —
 * the same feed rate as the bridge's gimbal listener. The oscillation stream reproduces
 * a runaway's signature: full-range triangle wave at a moderate rate. The "normal" streams
 * reproduce what healthy recorded samples show: fast sweeps that end in holds.
 */
class GimbalPitchMonitorTest {

    private val stepMs = 100L   // 10 Hz

    /** Feed a stream defined by (durationMs, degreesPerSecond) segments. Returns the
     *  monitor's verdict after the last sample. */
    private fun run(
        monitor: GimbalPitchMonitor,
        startDeg: Double,
        segments: List<Pair<Long, Double>>,
        startMs: Long = 0L,
    ): Boolean {
        var t = startMs
        var pitch = startDeg
        var verdict = false
        for ((durationMs, ratePerS) in segments) {
            var elapsed = 0L
            while (elapsed < durationMs) {
                t += stepMs
                elapsed += stepMs
                pitch += ratePerS * stepMs / 1000.0
                verdict = monitor.onSample(pitch, t)
            }
        }
        return verdict
    }

    /** A full-range oscillation, recorded samples (time offset
     *  seconds, pitch degrees). Legs of 20–55° with a reversal each 3–6 s. */
    private val incidentTrace = listOf(
        0.0 to 13.0, 3.0 to -9.9, 6.0 to 28.7, 9.0 to 10.4, 13.0 to -12.9,
        16.0 to -8.2, 19.0 to -23.7, 22.0 to 28.7, 25.0 to 28.7, 28.0 to 18.2,
        31.0 to -4.2, 34.0 to -26.1, 37.0 to 28.8,
    )

    /** Feed a (timeS, pitch) trace with linear interpolation at 10 Hz. */
    private fun replay(monitor: GimbalPitchMonitor, trace: List<Pair<Double, Double>>): Boolean {
        var verdict = false
        for (i in 1 until trace.size) {
            val (t0s, p0) = trace[i - 1]
            val (t1s, p1) = trace[i]
            var t = (t0s * 1000).toLong()
            val end = (t1s * 1000).toLong()
            while (t < end) {
                t += stepMs
                val f = (t - t0s * 1000) / (t1s * 1000 - t0s * 1000)
                verdict = monitor.onSample(p0 + (p1 - p0) * f, t)
            }
        }
        return verdict
    }

    @Test
    fun oscillationReplayTrips() {
        // The recorded full-range oscillation must trip inside the 45 s window.
        assertTrue(replay(GimbalPitchMonitor(), incidentTrace))
    }

    /**
     * A recorded scan with holds (sampled every ~2 s) must stay silent. This is the
     * negative case the thresholds were tuned against; without it, "never false-fires"
     * is only an assertion.
     */
    @Test
    fun recordedScanWithHoldsNeverTrips() {
        val m = GimbalPitchMonitor()
        // Legs and holds: sweep, hold, sweep deeper, hold, ease back, hold.
        val trace = listOf(
            0.0 to -33.1, 12.0 to -14.8, 20.0 to -12.4, 25.0 to -19.1, 62.0 to -19.1,
            66.0 to -19.4, 74.0 to -37.5, 80.0 to -34.6, 86.0 to -34.6, 90.0 to -66.9,
            120.0 to -66.9, 128.0 to -65.8, 140.0 to -44.2, 150.0 to -48.9, 175.0 to -48.9,
            185.0 to -52.9, 195.0 to -65.4, 240.0 to -65.4, 250.0 to -57.1, 262.0 to -46.9,
            285.0 to -44.5, 300.0 to -37.0, 340.0 to -37.0, 350.0 to -31.9, 360.0 to -19.5,
            375.0 to -17.9, 385.0 to -16.2,
        )
        assertFalse(replay(m, trace))
    }

    @Test
    fun singleDeliberateSweepDoesNotTrip() {
        val m = GimbalPitchMonitor()
        // The rate-alone trap: 10°/s is FASTER than the oscillation, but one sweep and a
        // hold has one reversal at most.
        val verdict = run(m, 0.0, listOf(
            9_000L to -10.0,   // 0 -> -90, fast deliberate sweep
            30_000L to 0.0,    // hold
        ))
        assertFalse(verdict)
    }

    /**
     * A false-warning case: one slow tilt to -90 deg (31 s, Precision mode) and
     * back up to +10 deg (15 s), with a small step the other way now and then, as a real
     * gimbal sensor gives. An earlier rule counted each small step as a reversal
     * and gave GIMBAL PITCH ERRATIC over a gimbal that did what the pilot commanded.
     */
    @Test
    fun aSlowTiltDownAndBackWithSensorWobbleDoesNotTrip() {
        val m = GimbalPitchMonitor()
        var verdict = false
        var t = 0L
        for (i in 0 until 310) {
            t += stepMs
            val wobble = if (i % 7 == 0) 0.4 else 0.0
            verdict = m.onSample(-90.0 * i / 310 + wobble, t) || verdict
        }
        for (i in 0 until 150) {
            t += stepMs
            val wobble = if (i % 7 == 0) -0.4 else 0.0
            verdict = m.onSample(-90.0 + 100.0 * i / 150 + wobble, t) || verdict
        }
        assertFalse("a slow tilt with wobble is not erratic: ${m.stats()}", verdict)
    }

    /** A pause in the middle of a tilt, with wobble while the wheel is still, is not a reversal. */
    @Test
    fun aTiltWithPausesDoesNotTrip() {
        val m = GimbalPitchMonitor()
        var verdict = false
        var t = 0L
        var pitch = 0.0
        repeat(4) {
            for (i in 0 until 50) { t += stepMs; pitch -= 0.45; verdict = m.onSample(pitch, t) || verdict }
            for (i in 0 until 30) { t += stepMs; verdict = m.onSample(pitch + if (i % 2 == 0) 0.3 else -0.3, t) || verdict }
        }
        assertFalse(verdict)
    }

    @Test
    fun threeReversalScanDoesNotTrip() {
        val m = GimbalPitchMonitor()
        // Aggressive scan: down, up, down, then hold. Three reversals stays under four.
        val verdict = run(m, 0.0, listOf(
            6_000L to -10.0,   // 0 -> -60
            6_000L to 10.0,    // -60 -> 0
            6_000L to -10.0,   // 0 -> -60
            20_000L to 0.0,    // hold
        ))
        assertFalse(verdict)
    }

    @Test
    fun hoverJitterDoesNotTrip() {
        val m = GimbalPitchMonitor()
        // ±1° stabilisation noise for 60 s: sub-minSwingDeg legs never qualify.
        var verdict = false
        var t = 0L
        for (i in 0 until 600) {
            t += stepMs
            val pitch = -30.0 + if (i % 2 == 0) 1.0 else -1.0
            verdict = m.onSample(pitch, t)
        }
        assertFalse(verdict)
    }

    @Test
    fun clearsAfterMotionStops() {
        val m = GimbalPitchMonitor()
        assertTrue(replay(m, incidentTrace))
        // Motion stops. After the window drains past the relatch hold, the verdict clears.
        val verdict = run(m, 28.8, listOf(70_000L to 0.0), startMs = 37_000L)
        assertFalse(verdict)
    }

    @Test
    fun resetDropsHistory() {
        val m = GimbalPitchMonitor()
        assertTrue(replay(m, incidentTrace))
        m.reset()
        assertFalse(m.erratic)
        // One quiet sample after reset stays quiet — no stale window.
        assertFalse(m.onSample(-30.0, 100_000L))
    }
}
