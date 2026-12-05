package com.taklite.flightlog

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import com.taklite.client.tak.TakManager
import com.taklite.util.AppLog
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The flight log of TAKPilot2: one CSV for each flight in `Downloads/TAKPilot2/flightLog/`.
 * This is the object that the applications talk to. The format is in FlightLogCsv.kt and the
 * file work is in FlightLogFileSink.kt.
 *
 * THE FLIGHT LOG IS AN AUDIT RECORD. It is always on and has no switch. It is not the debug
 * log: it does not read `AppLog.enabled` and it writes no debug detail into the CSV. The lines
 * that this object sends to AppLog (file started, file complete) follow the AppLog switch as
 * all other lines do.
 *
 * THIS OBJECT SUBSCRIBES TO NOTHING. The SDK listener slots hold one client, and only the
 * bridge classes own them. The bridge keeps the newest values in its caches, calls [onMotion]
 * when a position, velocity or attitude value arrives, and gives [snapshotProvider] a function
 * that reads the caches. This object writes nothing to the aircraft.
 *
 * THE CALLER'S THREAD IS NEVER BLOCKED. [onMotion], [event] and [endSession] set a flag or
 * post to this object's own thread. All file work occurs on that thread.
 *
 * The 100 ms tick runs only while it is necessary: [onMotion] starts it, and it stops
 * [IDLE_STOP_MS] after the last motion data when no flight is in progress.
 */
object FlightLog {

    private const val TAG = "FlightLog"
    private const val TICK_MS = 100L
    private const val IDLE_STOP_MS = 5_000L

    /**
     * Reads the bridge caches and gives the values for one row. Set by the bridge when it
     * starts. Called on this object's thread, thus the caches must be safe to read from a
     * second thread. Null result = the bridge has nothing to give now.
     */
    @JvmStatic
    @Volatile
    var snapshotProvider: (() -> FlightLogSnapshot?)? = null

    /**
     * Called on this object's thread each time a flight record ended (the motors were off for
     * the hold time, or [endSession]). For an application that keeps its bridge for the
     * flight and stops it when the flight is over. Post to your own thread in it.
     */
    @JvmStatic
    @Volatile
    var onSessionEnded: (() -> Unit)? = null

    private var initialized = false
    private lateinit var worker: Handler
    private lateinit var sink: FlightLogFileSink
    private lateinit var session: FlightLogSession

    /**
     * True from the motor start to the end of the flight record. Read-only for other code, and
     * safe to read from each thread. The upload does not start while it is true.
     */
    @JvmStatic
    @Volatile
    var sessionActive = false
        private set

    private val motion = AtomicBoolean(false)
    private val ticking = AtomicBoolean(false)
    @Volatile private var lastMotionMs = 0L

    /**
     * Call one time at application start. Completes a `.part` file that a crash left.
     */
    @JvmStatic
    fun init(context: Context) {
        if (initialized) return
        val thread = HandlerThread("FlightLog")
        thread.start()
        worker = Handler(thread.looper)
        sink = FlightLogFileSink(context)
        session = FlightLogSession(sink).apply {
            // A broadcast that started on the ground is part of this flight's record too.
            onStarted = {
                sessionActive = true
                // A flight stops an upload in progress.
                FlightLogUploader.onFlightStarted()
                val tm = TakManager.getInstance()
                if (tm.isEmergencyBroadcastActive()) {
                    val now = System.currentTimeMillis()
                    event(now, "broadcast-override active at takeoff (expires " +
                        FlightLogCsv.dateTimeUtc(tm.emergencyBroadcastExpiresAtEpochMs()) + " UTC)")
                }
            }
            onEnding = {
                if (TakManager.getInstance().isEmergencyBroadcastActive()) {
                    event(System.currentTimeMillis(), "broadcast-override still active at landing")
                }
            }
            onEnded = {
                sessionActive = false
                // The uploader has its own call. [onSessionEnded] has one slot and it belongs
                // to the application.
                FlightLogUploader.requestAuto(FlightLogUploader.REASON_FLIGHT_ENDED)
                runCatching { onSessionEnded?.invoke() }
            }
        }
        initialized = true
        worker.post {
            sink.recoverParts()
            // A flight that ended before the controller was turned off goes up now.
            FlightLogUploader.requestAuto("start")
        }
    }

    /**
     * New motion data (position, velocity or attitude) is in the bridge caches. Call from the
     * bridge's own listener. Cheap: two writes and, when the tick is stopped, one post.
     */
    @JvmStatic
    fun onMotion() {
        if (!initialized) return
        lastMotionMs = System.currentTimeMillis()
        motion.set(true)
        startTick()
    }

    /**
     * Records one event of the flight (Broadcast Override, Elevated channel) in `app_Tip`,
     * on its own row. With no flight in progress the text goes to AppLog only.
     */
    @JvmStatic
    fun event(text: String) {
        if (!initialized) return
        val now = System.currentTimeMillis()
        worker.post {
            if (session.event(now, text)) AppLog.i(TAG, "event: $text")
            else AppLog.i(TAG, "event with no flight in progress (not in the flight log): $text")
        }
    }

    /** Ends the record of the flight in progress: bridge stop, STOP/QUIT, shutdown. */
    @JvmStatic
    fun endSession(reason: String) {
        if (!initialized) return
        worker.post {
            if (session.active) AppLog.i(TAG, "flight log ends ($reason)")
            session.end()
        }
    }

    private fun startTick() {
        if (ticking.compareAndSet(false, true)) worker.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val newMotion = motion.getAndSet(false)
            // With no flight in progress, only new motion data can start one.
            if (newMotion || session.active) {
                val snapshot = runCatching { snapshotProvider?.invoke() }.getOrNull()
                if (snapshot != null) {
                    runCatching { session.onTick(now, snapshot, newMotion) }
                        .onFailure { AppLog.w(TAG, "flight log tick failed: ${it.message}") }
                }
            }
            sink.flushIfDue(now)
            if (session.active || now - lastMotionMs < IDLE_STOP_MS) {
                worker.postDelayed(this, TICK_MS)
            } else {
                ticking.set(false)
                // Motion data that arrived between the test and the flag change starts it again.
                if (motion.get()) startTick()
            }
        }
    }
}
