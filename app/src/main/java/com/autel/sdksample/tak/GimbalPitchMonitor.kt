package com.autel.sdksample.tak

/**
 * Detects erratic gimbal pitch motion from the samples the bridge feeds it.
 *
 * **This class is fed. It does not subscribe.** The bridge's gimbal angle listener calls
 * [onSample] with each pitch value it already receives (the
 * pattern of `FlightWarnings.onStatus`). No SDK imports, no Android imports — the caller passes the
 * clock, so the JVM tests can step time.
 *
 * **The discriminator is amplitude PLUS reversal count, not rate.** A runaway gimbal
 * sweeps the full pitch range at a moderate rate with continuous reversals. Normal flying
 * shows deliberate dial sweeps that can be FASTER than that, but each sweep ends in a
 * hold, so a window never collects both large accumulated travel AND many direction
 * reversals. Erratic motion collects both.
 *
 * Thresholds are MEASURED, not guessed. The detector was replayed over recorded pitch
 * samples — a scan with holds as the negative case, a full-range oscillation as the
 * positive:
 * - **45 s window, 100° travel, 4 reversals of ≥15°:** never fires across the whole
 *   scan sample, and fires well inside the oscillation.
 * - A 25 s window also never false-fired, but it reached the threshold far too late
 *   for the warning to be useful. Four reversals simply cannot land inside 25 s at a
 *   reversal period of several seconds. This is why the window is wide: it is not
 *   sensitivity, it is the time four reversals need.
 * - Dropping to 3 reversals would fire sooner and still looked clean on this sample,
 *   but a down-up-down search scan is 3 reversals, so the margin against a real pilot
 *   sweep is gone. Four is kept deliberately.
 * - [minSwingDeg] = 15° is far above stabilisation jitter (sub-degree) and framing
 *   corrections, and below the oscillation's smallest qualifying legs — hover noise
 *   cannot count.
 * - A reversal counts only when the motion after it also goes [minSwingDeg] the other
 *   way. See the note in [onSample]: the first rule counted a sub-degree
 *   wobble after 15° of travel, and a slow tilt in Precision mode gave a false warning.
 */
class GimbalPitchMonitor(
    private val windowMs: Long = 45_000L,
    private val minTravelDeg: Double = 100.0,
    private val minReversals: Int = 4,
    private val minSwingDeg: Double = 15.0,
    private val relatchHoldMs: Long = 10_000L,
) {
    private class Sample(val timeMs: Long, val pitchDeg: Double)

    private val samples = ArrayDeque<Sample>()
    private var trippedAtMs = 0L
    private var lastStats = "no samples"

    /** True while the current window looks erratic (with hysteresis, see [onSample]). */
    var erratic: Boolean = false
        private set

    /**
     * Feed one pitch sample (degrees, app sign convention) and get the current judgement.
     * Call from ONE thread — the bridge's gimbal callback.
     */
    // @Synchronized: reset() runs on the TakAutoConnect worker when the
    // bridge is swapped, while onSample runs on the main thread from the still-armed gimbal
    // listener. An unlocked ArrayDeque cleared mid-iteration can throw and crash the app.
    @Synchronized
    fun onSample(pitchDeg: Double, nowMs: Long): Boolean {
        samples.addLast(Sample(nowMs, pitchDeg))
        while (samples.isNotEmpty() && samples.first().timeMs < nowMs - windowMs) {
            samples.removeFirst()
        }

        // Walk the window as legs between turning points. A turning point is real only
        // when the motion AFTER it goes at least minSwingDeg the other way. Thus a small
        // wobble, or a pause on the wheel, in the middle of one slow tilt is not a reversal.
        //
        // ⚠ THE EARLIER RULE COUNTED ONE: after 15° of travel, ANY step the other
        // way (also 0.1°) closed the leg and counted a reversal. A slow tilt to -90° and back
        // (31 s down in Precision, measured in flight) with normal sensor wobble then
        // reached 4 "reversals" and 100° of travel, and the banner said GIMBAL PITCH ERRATIC
        // over a gimbal that moved as the pilot commanded. It did not show before because
        // the rule was tuned on fast sweeps, which have few samples to wobble in.
        var travel = 0.0
        var reversals = 0
        var pivot = samples.first().pitchDeg     // where the current leg started
        var extreme = pivot                      // the farthest point of the current leg
        var legDir = 0                           // -1 down, +1 up, 0 not yet known
        for (s in samples) {
            val x = s.pitchDeg
            if (legDir == 0) {
                // No leg yet: one starts when the motion reaches minSwingDeg from the start.
                if (kotlin.math.abs(x - pivot) >= minSwingDeg) {
                    legDir = if (x > pivot) 1 else -1
                    extreme = x
                }
            } else if ((x - extreme) * legDir > 0) {
                extreme = x                      // the leg goes on
            } else if (kotlin.math.abs(x - extreme) >= minSwingDeg) {
                // The motion went minSwingDeg back from the extreme: that was a turning point.
                travel += kotlin.math.abs(extreme - pivot)
                reversals++
                pivot = extreme
                extreme = x
                legDir = -legDir
            }
        }
        // The open leg. It is at least minSwingDeg long, or there is no leg.
        if (legDir != 0) travel += kotlin.math.abs(extreme - pivot)
        lastStats = "travel=%.0f° reversals=%d window=%ds".format(
            travel, reversals, windowMs / 1000)

        val trips = travel >= minTravelDeg && reversals >= minReversals
        if (trips) {
            if (!erratic) trippedAtMs = nowMs
            erratic = true
        } else if (erratic) {
            // Hysteresis: hold the verdict for relatchHoldMs, then clear only when the
            // window has really drained (half the trip threshold). This stops the flag
            // strobing at the boundary while the banner's own hold rides out.
            val heldLongEnough = nowMs - trippedAtMs >= relatchHoldMs
            if (heldLongEnough && travel < minTravelDeg / 2) erratic = false
        }
        return erratic
    }

    /** One-line summary of the current window, for the transition log. */
    fun stats(): String = lastStats

    /** Product cycle — drop all history so a stale verdict cannot greet the next connect. */
    @Synchronized
    fun reset() {
        samples.clear()
        erratic = false
        trippedAtMs = 0L
        lastStats = "no samples"
    }
}
