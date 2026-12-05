package com.taklite.flightlog

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.taklite.flightlog.FlightLogUpload.Gate
import com.taklite.flightlog.FlightLogUpload.TokenStatus
import com.taklite.util.AppLog
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The upload of the flight logs to AirData. This is the object that the application talks to.
 * The rules are in FlightLogUpload.kt.
 *
 * NEVER DURING A FLIGHT. No run starts while a flight log is written or the motors are on, and
 * [onFlightStarted] stops a run in progress. The file of a stopped run stays in the queue.
 *
 * THE QUEUE IS ON DISK. The state of each file is in the preferences of FlightLogFileSink, not
 * in memory. Thus a flight that ended before the controller was turned off goes up at the next
 * start with internet, also weeks later.
 *
 * THE TOKEN AND THE APPLICATION KEY ARE SECRETS. No line that this object sends to AppLog has
 * one of them, and no line has a URL or a request body.
 *
 * THIS OBJECT SUBSCRIBES TO NOTHING and writes nothing to the aircraft. The application gives
 * [init] two functions that read values it already has.
 *
 * All work is on this object's own thread. [listener] is called on the main thread.
 */
object FlightLogUploader {

    private const val TAG = "FlightLogUpload"
    private const val PREFS = "flightlog_upload"
    private const val KEY_TOKEN = "token"
    private const val KEY_AUTO = "auto_enabled"
    private const val KEY_AUTO_SINCE = "auto_since_ms"
    private const val KEY_TOKEN_STATUS = "token_status"
    private const val FAIL_PREFIX = "fail_"
    private const val CONNECT_MS = 8_000
    private const val READ_MS = 30_000

    /** The [requestAuto] reason that starts the wait of 60 seconds. */
    const val REASON_FLIGHT_ENDED = "flight ended"

    private var initialized = false
    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var worker: Handler
    private val main = Handler(Looper.getMainLooper())
    private var appKey = ""
    private var appName = ""
    private var appVersion = ""
    private var hasInternet: () -> Boolean = { false }
    private var motorsOn: () -> Boolean = { false }

    @Volatile private var run: FlightLogUploadRun? = null
    @Volatile private var notBeforeMs = 0L

    /**
     * True when this build has the AirData application key. FALSE = NOTHING IS SENT: no token
     * check and no upload, from the button, the timer, the start or the Home screen. The
     * settings and the list still work with no key (design decision: the screen is shown
     * whole, with the note [FlightLogUpload.NO_KEY_TEXT]), so that they are ready when the key
     * comes. No file gets the state `UPLOADED` with no key.
     */
    @JvmStatic
    @Volatile
    var available = false
        private set

    /** Called on the main thread after each change of a value that the screen shows. One slot. */
    @JvmStatic
    @Volatile
    var listener: (() -> Unit)? = null

    /** The rows for the list on the screen, the newest first. [refreshFiles] reads them again. */
    @JvmStatic
    @Volatile
    var files: List<FlightLogFileInfo> = emptyList()
        private set

    /** The text of the upload status line. */
    @JvmStatic
    @Volatile
    var statusLine = ""
        private set

    /** True while a run is in progress. */
    @JvmStatic
    val busy: Boolean get() = run != null

    /**
     * Call one time at application start, after `FlightLog.init`. An empty [appKey] = no
     * upload and no token check ([available] is false). The settings and the list work.
     */
    @JvmStatic
    fun init(
        context: Context,
        appKey: String,
        appName: String,
        appVersion: String,
        hasInternet: () -> Boolean,
        motorsOn: () -> Boolean,
    ) {
        if (initialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        this.appKey = appKey.trim()
        this.appName = appName
        this.appVersion = appVersion
        this.hasInternet = hasInternet
        this.motorsOn = motorsOn
        val thread = HandlerThread("FlightLogUpload")
        thread.start()
        worker = Handler(thread.looper)
        available = this.appKey.isNotEmpty()
        initialized = true
        refreshFiles()
    }

    // ---- The settings ----

    @JvmStatic
    fun token(): String = if (initialized) prefs.getString(KEY_TOKEN, "").orEmpty() else ""

    @JvmStatic
    fun tokenStatus(): TokenStatus {
        if (!initialized) return TokenStatus.NONE
        val form = FlightLogUpload.formStatus(token())
        if (form != TokenStatus.NOT_CHECKED) return form
        return runCatching { TokenStatus.valueOf(prefs.getString(KEY_TOKEN_STATUS, "").orEmpty()) }
            .getOrDefault(TokenStatus.NOT_CHECKED)
    }

    /**
     * Stores the token and, when its form is correct, checks it with AirData. A token of a
     * wrong form sets the automatic upload to off.
     */
    @JvmStatic
    fun setToken(raw: String) {
        if (!initialized) return
        val token = FlightLogUpload.normalToken(raw)
        if (token == token()) return
        val edit = prefs.edit().putString(KEY_TOKEN, token).remove(KEY_TOKEN_STATUS)
        if (!FlightLogUpload.tokenFormOk(token)) edit.putBoolean(KEY_AUTO, false)
        edit.apply()
        AppLog.i(TAG, "token changed (form ${if (FlightLogUpload.tokenFormOk(token)) "correct" else "not correct"})")
        notifyListener()
        // With no application key there is no check: the token keeps the status "not checked".
        if (available && FlightLogUpload.tokenFormOk(token)) checkToken()
    }

    @JvmStatic
    val autoEnabled: Boolean get() = initialized && prefs.getBoolean(KEY_AUTO, false)

    /**
     * Sets the automatic upload. On: the time is stored, and only flights that start after it
     * go up automatically. False result = refused, because there is no token of the correct
     * form.
     */
    @JvmStatic
    fun setAutoEnabled(on: Boolean): Boolean {
        if (!initialized) return false
        if (on == autoEnabled) return true
        if (on && !FlightLogUpload.tokenFormOk(token())) return false
        val edit = prefs.edit().putBoolean(KEY_AUTO, on)
        if (on) edit.putLong(KEY_AUTO_SINCE, System.currentTimeMillis())
        edit.apply()
        AppLog.i(TAG, "automatic upload ${if (on) "on" else "off"}")
        notifyListener()
        return true
    }

    /** Asks AirData if it accepts the token. The result is in [tokenStatus]. */
    @JvmStatic
    fun checkToken() {
        if (!initialized || !available) return
        val token = token()
        if (!FlightLogUpload.tokenFormOk(token)) return
        if (!hasInternet()) { setTokenStatus(token, TokenStatus.NO_INTERNET); return }
        setTokenStatus(token, TokenStatus.CHECKING)
        worker.post {
            val status = try {
                if (FlightLogUpload.isSuccess(http.get(FlightLogUpload.authUrl(appKey, token)))) TokenStatus.ACCEPTED
                else TokenStatus.REFUSED
            } catch (e: IOException) {
                TokenStatus.NO_INTERNET
            }
            AppLog.i(TAG, "token check: $status")
            setTokenStatus(token, status)
        }
    }

    /** Stores a status, but not when the pilot changed the token in the time of the check. */
    private fun setTokenStatus(forToken: String, status: TokenStatus) {
        if (forToken != token()) return
        prefs.edit().putString(KEY_TOKEN_STATUS, status.name).apply()
        notifyListener()
    }

    // ---- The list ----

    /** Reads the folder again. [listener] is called when [files] has the new rows. */
    @JvmStatic
    fun refreshFiles() {
        if (!initialized) return
        worker.post { loadFiles() }
    }

    /** Takes a file out of the queue ([skip]) or puts it back. An uploaded file does not change. */
    @JvmStatic
    fun setSkipped(name: String, skip: Boolean) {
        if (!initialized) return
        worker.post {
            val now = FlightLogFileSink.states(appContext)[name]
            if (now != FlightLogFileSink.STATE_UPLOADED) {
                FlightLogFileSink.setState(
                    appContext, name,
                    if (skip) FlightLogFileSink.STATE_SKIPPED else FlightLogFileSink.STATE_NEW,
                )
                AppLog.i(TAG, "$name: ${if (skip) "do not upload" else "in the queue again"}")
            }
            loadFiles()
        }
    }

    private fun loadFiles() {
        val all = store.files()
        files = FlightLogUpload.listFiles(all)
        if (run == null) {
            val waiting = FlightLogUpload.runFiles(all, auto = false, autoSinceMs = 0L).size
            // A result or an error stays on the line until the count changes it.
            if (statusLine.isEmpty() || statusLine.endsWith("wait.") || statusLine.endsWith("waits.")) {
                statusLine = FlightLogUpload.waitingText(waiting)
            }
        }
        notifyListener()
    }

    // ---- The runs ----

    /** The button: sends each file that waits, the oldest first. */
    @JvmStatic
    fun uploadNow() {
        if (!initialized) return
        if (!available) {
            // No application key: nothing is sent. The button says why, in the words of the note.
            statusLine = FlightLogUpload.NO_KEY_TEXT
            notifyListener()
            return
        }
        worker.post { startRun(auto = false, reason = "button") }
    }

    /**
     * A trigger of the automatic upload: [REASON_FLIGHT_ENDED], the application start, the Home
     * screen. It does nothing when the switch is off. After a flight the run starts
     * [FlightLogUpload.AFTER_FLIGHT_WAIT_MS] later, not sooner: the pilot has time to start the
     * next flight.
     */
    @JvmStatic
    fun requestAuto(reason: String) {
        if (!initialized || !available) return
        if (reason == REASON_FLIGHT_ENDED) {
            notBeforeMs = System.currentTimeMillis() + FlightLogUpload.AFTER_FLIGHT_WAIT_MS
            worker.post { loadFiles() }
        }
        worker.removeCallbacks(autoRun)
        val wait = (notBeforeMs - System.currentTimeMillis()).coerceAtLeast(0L)
        autoReason = reason
        worker.postDelayed(autoRun, wait)
    }

    /** A flight started: stops the run in progress. Called by FlightLog. */
    @JvmStatic
    fun onFlightStarted() {
        if (!initialized) return
        worker.removeCallbacks(autoRun)
        run?.let {
            AppLog.i(TAG, "a flight started: the upload stops")
            it.cancel()
        }
    }

    @Volatile private var autoReason = ""
    private val autoRun = Runnable { startRun(auto = true, reason = autoReason) }

    /** On the worker thread. One run at a time: the thread itself is the queue. */
    private fun startRun(auto: Boolean, reason: String) {
        val token = token()
        val gate = FlightLogUpload.gate(
            auto = auto,
            available = available,
            autoEnabled = autoEnabled,
            token = token,
            tokenStatus = tokenStatus(),
            internet = runCatching { hasInternet() }.getOrDefault(false),
            flightActive = FlightLog.sessionActive,
            motorsOn = runCatching { motorsOn() }.getOrDefault(true),
            nowMs = System.currentTimeMillis(),
            notBeforeMs = notBeforeMs,
        )
        if (gate != Gate.OK) {
            if (gate != Gate.SWITCH_OFF) AppLog.i(TAG, "no upload ($reason): $gate")
            // The automatic upload is silent when it does not start. The button says why.
            if (!auto) FlightLogUpload.gateText(gate)?.let { statusLine = it; notifyListener() }
            return
        }
        val r = FlightLogUploadRun(
            http, store, appKey, appName, appVersion,
            flightBlocks = { FlightLog.sessionActive || runCatching { motorsOn() }.getOrDefault(true) },
            onUploaded = { name, jobId -> AppLog.i(TAG, "uploaded $name (job ${jobId ?: "not given"})") },
        )
        run = r
        AppLog.i(TAG, "upload run starts ($reason)")
        val result = try {
            r.run(token, auto, prefs.getLong(KEY_AUTO_SINCE, 0L)) { index, total ->
                statusLine = FlightLogUpload.progressText(index, total)
                notifyListener()
            }
        } catch (t: Throwable) {
            FlightLogUploadResult(FlightLogUploadResult.Outcome.FAILED, 0, 0, "The upload failed.")
        } finally {
            run = null
        }
        AppLog.i(TAG, "upload run ends: ${result.outcome}, ${result.uploaded} of ${result.total}" +
            (result.error?.let { " ($it)" } ?: ""))
        when (result.outcome) {
            FlightLogUploadResult.Outcome.TOKEN_REFUSED -> setTokenStatus(token, TokenStatus.REFUSED)
            // A file went up, thus AirData accepts the token.
            else -> if (result.uploaded > 0) setTokenStatus(token, TokenStatus.ACCEPTED)
        }
        // An automatic run with no file leaves the line as it is.
        if (!(auto && result.outcome == FlightLogUploadResult.Outcome.NOTHING)) {
            statusLine = FlightLogUpload.resultText(result)
        }
        loadFiles()
    }

    private fun notifyListener() {
        main.post { runCatching { listener?.invoke() } }
    }

    // ---- The files, as the run sees them ----

    private val store = object : FlightLogUploadStore {
        override fun files(): List<FlightLogFileInfo> {
            val states = FlightLogFileSink.states(appContext)
            val stored = FlightLogFileSink.completeFiles(appContext)
            val names = stored.map { it.name }.toSet()
            // Removes the failure text of each file that is gone.
            val gone = prefs.all.keys.filter { it.startsWith(FAIL_PREFIX) && it.removePrefix(FAIL_PREFIX) !in names }
            if (gone.isNotEmpty()) prefs.edit().apply { gone.forEach { remove(it) } }.apply()
            return stored.map {
                FlightLogFileInfo(
                    name = it.name,
                    sizeBytes = it.size,
                    // A file with no entry was completed by an older build: it waits.
                    state = states[it.name] ?: FlightLogFileSink.STATE_NEW,
                    failure = prefs.getString(FAIL_PREFIX + it.name, null),
                )
            }
        }

        override fun open(name: String): FlightLogUploadSource? {
            val f = FlightLogFileSink.completeFiles(appContext).firstOrNull { it.name == name } ?: return null
            return FlightLogFileSink.openForRead(appContext, f)
        }

        override fun setState(name: String, state: String) = FlightLogFileSink.setState(appContext, name, state)

        override fun setFailure(name: String, reason: String?) {
            val edit = prefs.edit()
            if (reason == null) edit.remove(FAIL_PREFIX + name) else edit.putString(FAIL_PREFIX + name, reason)
            edit.apply()
        }
    }

    // ---- The network: plain HttpsURLConnection, no library ----

    private val http = object : FlightLogHttp {
        @Volatile private var current: HttpURLConnection? = null

        private fun open(url: String): HttpURLConnection {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = CONNECT_MS
            c.readTimeout = READ_MS
            c.setRequestProperty("Accept", "application/json")
            current = c
            return c
        }

        private fun reply(c: HttpURLConnection): FlightLogHttpReply = try {
            val code = c.responseCode
            val body = (if (code >= 400) c.errorStream else c.inputStream)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            FlightLogHttpReply(code, body)
        } finally {
            c.disconnect()
            current = null
        }

        override fun get(url: String): FlightLogHttpReply = reply(open(url))

        override fun postForm(url: String, body: String): FlightLogHttpReply {
            val c = open(url)
            val bytes = body.toByteArray(Charsets.UTF_8)
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.setFixedLengthStreamingMode(bytes.size)
            try {
                c.outputStream.use { it.write(bytes) }
            } catch (e: IOException) {
                c.disconnect(); current = null
                throw e
            }
            return reply(c)
        }

        override fun postFile(
            url: String, boundary: String, head: ByteArray, source: FlightLogUploadSource, tail: ByteArray,
        ): FlightLogHttpReply {
            val c = open(url)
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            // The file is sent as it is read. It is never whole in memory.
            c.setFixedLengthStreamingMode(head.size + source.length + tail.size)
            try {
                c.outputStream.use { out ->
                    out.write(head)
                    source.stream.copyTo(out, 64 * 1024)
                    out.write(tail)
                }
            } catch (e: IOException) {
                c.disconnect(); current = null
                throw e
            }
            return reply(c)
        }

        override fun cancel() {
            runCatching { current?.disconnect() }
        }
    }
}
