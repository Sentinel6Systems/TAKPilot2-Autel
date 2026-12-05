package com.taklite.flightlog

import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder

/**
 * The rules of the flight log upload to AirData (Flight Upload API), with no Android and no
 * network in them. FlightLogUploader.kt is the object that the application talks to; it gives
 * this file a real [FlightLogHttp] and a real [FlightLogUploadStore]. The unit tests give it
 * fakes.
 *
 * THE TOKEN AND THE APPLICATION KEY ARE SECRETS. No function here puts one of them in a status
 * text or in a failure reason: [scrub] removes them from each text that comes from the server.
 * Do not log a URL or a form body; they hold both.
 *
 * The reply of each call is JSON. `org.json` is not in the JVM unit tests, and only three
 * fields are read, thus [jsonString] reads them with a pattern.
 */
object FlightLogUpload {

    const val API_BASE = "https://api.airdata.com"
    const val DESTINATION_URL = "$API_BASE/get_upload_destination"

    /** The wait after a flight log closed, before the automatic upload can start. */
    const val AFTER_FLIGHT_WAIT_MS = 60_000L

    /**
     * The note of a build with no AirData application key (design decision). The group
     * is shown whole, with this note, and nothing is sent.
     */
    const val NO_KEY_TEXT = "Non-functional - Waiting for AirData App Key"

    /** The number of rows in the list on the screen. */
    const val LIST_MAX = 50

    /** The state of a file that the pilot took out of the queue. See FlightLogFileSink. */
    const val STATE_SKIPPED = FlightLogFileSink.STATE_SKIPPED

    // ---- The token ----

    /** The token as it is stored and sent: no spaces at the ends, upper case. */
    fun normalToken(raw: String?): String = raw.orEmpty().trim().uppercase()

    /** True for 10 letters or digits that start with `HD`. Give it a [normalToken]. */
    fun tokenFormOk(token: String): Boolean = Regex("HD[A-Z0-9]{8}").matches(token)

    /** The state of the token, for the token status line. */
    enum class TokenStatus(val text: String) {
        NONE("No token."),
        BAD_FORM("The token is not 10 characters that start with HD."),
        CHECKING("Checking…"),
        ACCEPTED("AirData accepted the token."),
        REFUSED("AirData refused the token."),
        NO_INTERNET("No internet: the token is not checked."),
        /** A token of the correct form that was not checked yet. The line is empty. */
        NOT_CHECKED(""),
    }

    /** The status of a token before a check: none, wrong form, or not checked. */
    fun formStatus(token: String): TokenStatus = when {
        token.isEmpty() -> TokenStatus.NONE
        !tokenFormOk(token) -> TokenStatus.BAD_FORM
        else -> TokenStatus.NOT_CHECKED
    }

    // ---- The requests ----

    fun authUrl(appKey: String, token: String): String =
        "$API_BASE/flight_upload_auth?appkey=${enc(appKey)}&usertoken=${enc(token)}"

    /** The four fields that go with each of the two calls, in the order of the API reference. */
    fun commonFields(appKey: String, token: String, appName: String, appVersion: String) = listOf(
        "appkey" to appKey,
        "usertoken" to token,
        "appname" to appName,
        "appversion" to appVersion,
    )

    /** An `application/x-www-form-urlencoded` body. */
    fun formBody(fields: List<Pair<String, String>>): String =
        fields.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }

    /** The bytes of a `multipart/form-data` body that go before the bytes of the file. */
    fun multipartHead(boundary: String, fields: List<Pair<String, String>>, fileName: String): ByteArray {
        val sb = StringBuilder()
        for ((name, value) in fields) {
            sb.append("--").append(boundary).append("\r\n")
            sb.append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
            sb.append(value).append("\r\n")
        }
        sb.append("--").append(boundary).append("\r\n")
        sb.append("Content-Disposition: form-data; name=\"file\"; filename=\"").append(fileName).append("\"\r\n")
        sb.append("Content-Type: text/csv\r\n\r\n")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    /** The bytes that go after the bytes of the file. */
    fun multipartTail(boundary: String): ByteArray = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    // ---- The replies ----

    /** The text value of [key] in a flat JSON reply. Null when the key is not there. */
    fun jsonString(body: String, key: String): String? {
        val m = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(body) ?: return null
        return m.groupValues[1].replace("\\/", "/").replace("\\\"", "\"").replace("\\\\", "\\")
    }

    fun isSuccess(reply: FlightLogHttpReply): Boolean =
        reply.code in 200..299 && jsonString(reply.body, "status").equals("success", ignoreCase = true)

    /**
     * True for an upload address that the token can go to: HTTPS on an airdata.com host. The
     * address comes from the network, and the token goes to it.
     */
    fun isAirDataUrl(url: String): Boolean =
        Regex("""https://([a-z0-9-]+\.)*airdata\.com(:443)?(/[^\s]*)?""", RegexOption.IGNORE_CASE).matches(url)

    /**
     * The reason of a call that failed, for the list and the status line: the server's own
     * text when it gave one, else the HTTP code. Never longer than 120 characters.
     */
    fun failureReason(reply: FlightLogHttpReply, secrets: List<String>): String {
        val text = jsonString(reply.body, "reason")
            ?: jsonString(reply.body, "error")
            ?: jsonString(reply.body, "message")
            ?: "AirData answered ${reply.code}"
        return scrub(text, secrets).take(120)
    }

    /**
     * True when a reply says that the token is not accepted. ASSUMPTION, not yet confirmed
     * against the service: the API reference does not give the form of a refusal. HTTP 401 and 403,
     * and a reason that names the token, are read as a refusal.
     */
    fun isTokenRefusal(reply: FlightLogHttpReply): Boolean {
        if (reply.code == 401 || reply.code == 403) return true
        val text = (jsonString(reply.body, "reason") ?: jsonString(reply.body, "error")
            ?: jsonString(reply.body, "message") ?: return false).lowercase()
        return "token" in text
    }

    /** Replaces each secret in [text] with `…`. Upper case and lower case are the same. */
    fun scrub(text: String, secrets: List<String>): String {
        var out = text
        for (s in secrets) if (s.isNotEmpty()) out = out.replace(s, "…", ignoreCase = true)
        return out
    }

    // ---- Which files a run takes ----

    /**
     * The files that one run sends, the oldest first. Only complete files in the state `NEW`.
     * An automatic run ([auto]) takes only the flights that started after [autoSinceMs], the
     * time the pilot set the switch to on. The button takes all.
     */
    fun runFiles(files: List<FlightLogFileInfo>, auto: Boolean, autoSinceMs: Long): List<FlightLogFileInfo> =
        files.filter { f ->
            f.state == FlightLogFileSink.STATE_NEW && FlightLogCsv.isFinalName(f.name) &&
                (!auto || (FlightLogCsv.startMs(f.name) ?: Long.MIN_VALUE) > autoSinceMs)
        }.sortedBy { it.name }

    /** The newest [LIST_MAX] complete files, the newest first: the list on the screen. */
    fun listFiles(files: List<FlightLogFileInfo>): List<FlightLogFileInfo> =
        files.filter { FlightLogCsv.isFinalName(it.name) }.sortedByDescending { it.name }.take(LIST_MAX)

    // ---- When a run can start ----

    /** Why a run does not start. [OK] = it can start. */
    enum class Gate { OK, NOT_IN_BUILD, SWITCH_OFF, NO_TOKEN, TOKEN_REFUSED, NO_INTERNET, FLIGHT, WAIT_AFTER_FLIGHT }

    /**
     * The test before a run. [auto] = the automatic upload; false = the button. The button
     * does not look at the switch, at the wait after a flight, or at an earlier refusal (the
     * pilot asks, thus AirData is asked again).
     */
    fun gate(
        auto: Boolean,
        available: Boolean,
        autoEnabled: Boolean,
        token: String,
        tokenStatus: TokenStatus,
        internet: Boolean,
        flightActive: Boolean,
        motorsOn: Boolean,
        nowMs: Long,
        notBeforeMs: Long,
    ): Gate = when {
        !available -> Gate.NOT_IN_BUILD
        auto && !autoEnabled -> Gate.SWITCH_OFF
        !tokenFormOk(token) -> Gate.NO_TOKEN
        flightActive || motorsOn -> Gate.FLIGHT
        auto && tokenStatus == TokenStatus.REFUSED -> Gate.TOKEN_REFUSED
        auto && nowMs < notBeforeMs -> Gate.WAIT_AFTER_FLIGHT
        !internet -> Gate.NO_INTERNET
        else -> Gate.OK
    }

    // ---- The texts ----

    /** The state of one row of the list. */
    fun stateText(f: FlightLogFileInfo): String = when {
        f.state == FlightLogFileSink.STATE_UPLOADED -> "Uploaded"
        f.state == STATE_SKIPPED -> "Do not upload"
        f.failure != null -> "Failed: ${f.failure}"
        else -> "Waiting"
    }

    /** The size of a file for the list: `850 kB`, `9.2 MB`. */
    fun sizeText(bytes: Long): String =
        if (bytes < 1_000_000) "${(bytes + 500) / 1000} kB"
        else String.format(java.util.Locale.US, "%.1f MB", bytes / 1_000_000.0)

    /** The start time of a row: `yyyy-MM-dd HH:mm:ss UTC`. The name itself when it has no time. */
    fun startText(name: String): String {
        val ms = FlightLogCsv.startMs(name) ?: return name
        return FlightLogCsv.dateTimeUtc(ms).substringBefore('.') + " UTC"
    }

    fun waitingText(count: Int): String = when (count) {
        0 -> "No flight logs wait."
        1 -> "1 flight log waits."
        else -> "$count flight logs wait."
    }

    fun progressText(index: Int, total: Int): String = "Uploading $index of $total…"

    /** The upload status line after a run. */
    fun resultText(r: FlightLogUploadResult): String = when (r.outcome) {
        FlightLogUploadResult.Outcome.NOTHING -> waitingText(0)
        FlightLogUploadResult.Outcome.NO_KEY -> NO_KEY_TEXT
        FlightLogUploadResult.Outcome.DONE ->
            if (r.uploaded == 1) "Uploaded 1 flight log." else "Uploaded ${r.uploaded} flight logs."
        FlightLogUploadResult.Outcome.FLIGHT -> "The upload stopped: a flight started."
        FlightLogUploadResult.Outcome.TOKEN_REFUSED -> TokenStatus.REFUSED.text
        FlightLogUploadResult.Outcome.FAILED -> r.error ?: "The upload failed."
    }

    /** The upload status line when a run did not start. Null = show the count that waits. */
    fun gateText(gate: Gate): String? = when (gate) {
        Gate.NOT_IN_BUILD -> NO_KEY_TEXT
        Gate.NO_INTERNET -> "No internet."
        Gate.FLIGHT -> "No upload while the motors are on."
        else -> null
    }
}

/** One complete flight log file and its place in the queue. */
data class FlightLogFileInfo(
    val name: String,
    val sizeBytes: Long,
    /** `NEW`, `UPLOADED` or `SKIPPED` (FlightLogFileSink). */
    val state: String,
    /** The reason of the last failed upload. The state stays `NEW`. */
    val failure: String? = null,
)

class FlightLogHttpReply(val code: Int, val body: String)

/** The bytes of one file. [length] is the real length of the file, for the request header. */
class FlightLogUploadSource(val stream: InputStream, val length: Long)

/**
 * The network of the upload. Each function blocks, and throws IOException when there is no
 * connection or when [cancel] stopped it.
 */
interface FlightLogHttp {
    fun get(url: String): FlightLogHttpReply
    fun postForm(url: String, body: String): FlightLogHttpReply
    fun postFile(url: String, boundary: String, head: ByteArray, source: FlightLogUploadSource, tail: ByteArray): FlightLogHttpReply

    /** Stops the call in progress, from a second thread. */
    fun cancel()
}

/** The files and their states, as the upload sees them. */
interface FlightLogUploadStore {
    /** All complete files with their state and their last failure. */
    fun files(): List<FlightLogFileInfo>
    fun open(name: String): FlightLogUploadSource?
    fun setState(name: String, state: String)
    /** Keeps the reason of a failed upload for the list. Null removes it. */
    fun setFailure(name: String, reason: String?)
}

class FlightLogUploadResult(val outcome: Outcome, val total: Int, val uploaded: Int, val error: String? = null) {
    enum class Outcome {
        /** No file was in the queue. */
        NOTHING,
        /** The build has no application key: no call was made and no state changed. */
        NO_KEY,
        /** Each file of the run went up. */
        DONE,
        /** A flight started (or was in progress): the run stopped and the file stays `NEW`. */
        FLIGHT,
        TOKEN_REFUSED,
        /** One call failed. The run ended there; the next trigger tries again. */
        FAILED,
    }
}

/**
 * One upload run: the two calls for each file, the oldest file first.
 *
 * NEVER DURING A FLIGHT. [flightBlocks] is asked before each file, and [cancel] stops the call
 * in progress when a flight starts. A file that was stopped stays `NEW` with no failure text.
 *
 * A FAILURE ENDS THE RUN. There is no retry loop: the next trigger tries again.
 */
class FlightLogUploadRun(
    private val http: FlightLogHttp,
    private val store: FlightLogUploadStore,
    private val appKey: String,
    private val appName: String,
    private val appVersion: String,
    /** True while a flight log is written or the motors are on. */
    private val flightBlocks: () -> Boolean,
    /** Gets the `job_id` of each file that went up, for the debug log. */
    private val onUploaded: (name: String, jobId: String?) -> Unit = { _, _ -> },
) {
    @Volatile private var cancelled = false

    /** A flight started. Safe from a second thread. */
    fun cancel() {
        cancelled = true
        http.cancel()
    }

    fun run(
        token: String,
        auto: Boolean,
        autoSinceMs: Long,
        onProgress: (index: Int, total: Int) -> Unit = { _, _ -> },
    ): FlightLogUploadResult {
        // No application key, no call. This is the last guard: FlightLogUploader does not
        // start a run with no key, and a run that starts with no key sends nothing.
        if (appKey.isBlank()) {
            return FlightLogUploadResult(FlightLogUploadResult.Outcome.NO_KEY, 0, 0)
        }
        val queue = FlightLogUpload.runFiles(store.files(), auto, autoSinceMs)
        if (queue.isEmpty()) return FlightLogUploadResult(FlightLogUploadResult.Outcome.NOTHING, 0, 0)
        val secrets = listOf(token, appKey)
        val fields = FlightLogUpload.commonFields(appKey, token, appName, appVersion)
        var uploaded = 0
        fun end(outcome: FlightLogUploadResult.Outcome, error: String? = null) =
            FlightLogUploadResult(outcome, queue.size, uploaded, error)

        for ((i, file) in queue.withIndex()) {
            if (cancelled || flightBlocks()) return end(FlightLogUploadResult.Outcome.FLIGHT)
            onProgress(i + 1, queue.size)
            try {
                // Call 1: the destination. It can be different for each file.
                val dest = http.postForm(
                    FlightLogUpload.DESTINATION_URL,
                    FlightLogUpload.formBody(fields + ("filename" to file.name)),
                )
                val url = FlightLogUpload.jsonString(dest.body, "upload_url")
                if (dest.code !in 200..299 || url == null) {
                    if (FlightLogUpload.isTokenRefusal(dest)) return end(FlightLogUploadResult.Outcome.TOKEN_REFUSED)
                    return fail(file, FlightLogUpload.failureReason(dest, secrets), ::end)
                }
                if (!FlightLogUpload.isAirDataUrl(url)) {
                    return fail(file, "AirData gave an upload address that is not accepted.", ::end)
                }
                if (cancelled || flightBlocks()) return end(FlightLogUploadResult.Outcome.FLIGHT)

                // Call 2: the file.
                val source = store.open(file.name)
                    ?: return fail(file, "The file cannot be read.", ::end)
                val boundary = "TAKPilot2-" + java.lang.Long.toHexString(System.nanoTime())
                val reply = try {
                    http.postFile(
                        url, boundary,
                        FlightLogUpload.multipartHead(boundary, fields, file.name),
                        source,
                        FlightLogUpload.multipartTail(boundary),
                    )
                } finally {
                    runCatching { source.stream.close() }
                }
                if (!FlightLogUpload.isSuccess(reply)) {
                    if (FlightLogUpload.isTokenRefusal(reply)) return end(FlightLogUploadResult.Outcome.TOKEN_REFUSED)
                    return fail(file, FlightLogUpload.failureReason(reply, secrets), ::end)
                }
                store.setState(file.name, FlightLogFileSink.STATE_UPLOADED)
                store.setFailure(file.name, null)
                uploaded++
                onUploaded(file.name, FlightLogUpload.jsonString(reply.body, "job_id"))
            } catch (e: IOException) {
                if (cancelled) return end(FlightLogUploadResult.Outcome.FLIGHT)
                return fail(file, "No connection to AirData.", ::end)
            }
        }
        return end(FlightLogUploadResult.Outcome.DONE)
    }

    private fun fail(
        file: FlightLogFileInfo,
        reason: String,
        end: (FlightLogUploadResult.Outcome, String?) -> FlightLogUploadResult,
    ): FlightLogUploadResult {
        store.setFailure(file.name, reason)
        return end(FlightLogUploadResult.Outcome.FAILED, reason)
    }
}
