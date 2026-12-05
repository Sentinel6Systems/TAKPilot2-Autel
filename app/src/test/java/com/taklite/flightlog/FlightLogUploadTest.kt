package com.taklite.flightlog

import com.taklite.flightlog.FlightLogUpload.Gate
import com.taklite.flightlog.FlightLogUpload.TokenStatus
import com.taklite.flightlog.FlightLogUploadResult.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * The rules of the flight log upload to AirData.
 *
 * No test here calls the network: [FakeHttp] answers. The token and the key in this file are
 * not real.
 */
class FlightLogUploadTest {

    private val key = "TESTKEY1"
    private val token = "HD12345678"
    private val t0 = 1_800_000_000_000L
    private fun name(offsetS: Long) = FlightLogCsv.fileName(t0 + offsetS * 1000)

    private class FakeStore(vararg files: FlightLogFileInfo) : FlightLogUploadStore {
        val list = files.toMutableList()
        val opened = ArrayList<String>()
        override fun files(): List<FlightLogFileInfo> = list.toList()
        override fun open(name: String): FlightLogUploadSource? {
            opened.add(name)
            val bytes = "csv of $name".toByteArray()
            return FlightLogUploadSource(ByteArrayInputStream(bytes), bytes.size.toLong())
        }
        override fun setState(name: String, state: String) = change(name) { it.copy(state = state) }
        override fun setFailure(name: String, reason: String?) = change(name) { it.copy(failure = reason) }
        private fun change(name: String, f: (FlightLogFileInfo) -> FlightLogFileInfo) {
            val i = list.indexOfFirst { it.name == name }
            if (i >= 0) list[i] = f(list[i])
        }
        fun state(name: String) = list.first { it.name == name }.state
        fun failure(name: String) = list.first { it.name == name }.failure
    }

    private open class FakeHttp : FlightLogHttp {
        val calls = ArrayList<String>()
        val bodies = ArrayList<String>()
        var cancels = 0
        var destination = FlightLogHttpReply(200, """{"upload_url":"https:\/\/api-us-ext.airdata.com\/flight_upload"}""")
        var upload: (Int) -> FlightLogHttpReply = { FlightLogHttpReply(200, """{"status":"success","job_id":"job_1"}""") }
        var uploads = 0
        override fun get(url: String): FlightLogHttpReply { calls.add("GET $url"); return FlightLogHttpReply(200, "{}") }
        override fun postForm(url: String, body: String): FlightLogHttpReply {
            calls.add("FORM $url"); bodies.add(body)
            return destination
        }
        override fun postFile(
            url: String, boundary: String, head: ByteArray, source: FlightLogUploadSource, tail: ByteArray,
        ): FlightLogHttpReply {
            calls.add("FILE $url")
            bodies.add(String(head) + String(source.stream.readBytes()) + String(tail))
            return upload(uploads++)
        }
        override fun cancel() { cancels++ }
    }

    private fun new(n: String, failure: String? = null) = FlightLogFileInfo(n, 1000, FlightLogFileSink.STATE_NEW, failure)

    private fun runOf(http: FlightLogHttp, store: FlightLogUploadStore, blocks: () -> Boolean = { false }) =
        FlightLogUploadRun(http, store, key, "TAKPilot2-Test", "1.0.0", blocks)

    // ---- The token ----

    @Test
    fun `the token form is 10 letters or digits that start with HD and case does not matter`() {
        assertEquals("HD12AB56CD", FlightLogUpload.normalToken("  hd12ab56cd "))
        assertTrue(FlightLogUpload.tokenFormOk("HD12AB56CD"))
        assertFalse(FlightLogUpload.tokenFormOk("HD1234567"))
        assertFalse(FlightLogUpload.tokenFormOk("HD123456789"))
        assertFalse(FlightLogUpload.tokenFormOk("AB12345678"))
        assertFalse(FlightLogUpload.tokenFormOk("HD1234-678"))
        assertEquals(TokenStatus.NONE, FlightLogUpload.formStatus(""))
        assertEquals(TokenStatus.BAD_FORM, FlightLogUpload.formStatus("HD12"))
        assertEquals(TokenStatus.NOT_CHECKED, FlightLogUpload.formStatus(token))
    }

    @Test
    fun `the token status texts`() {
        assertEquals("No token.", TokenStatus.NONE.text)
        assertEquals("The token is not 10 characters that start with HD.", TokenStatus.BAD_FORM.text)
        assertEquals("Checking…", TokenStatus.CHECKING.text)
        assertEquals("AirData accepted the token.", TokenStatus.ACCEPTED.text)
        assertEquals("AirData refused the token.", TokenStatus.REFUSED.text)
        assertEquals("No internet: the token is not checked.", TokenStatus.NO_INTERNET.text)
    }

    // ---- The request bytes ----

    @Test
    fun `the form body has the five fields of the API reference`() {
        val body = FlightLogUpload.formBody(
            FlightLogUpload.commonFields(key, token, "TAKPilot2-Test", "1.0.0") +("filename" to "TAKPilot2_2027-01-15_08-00-00.csv"),
        )
        assertEquals(
            "appkey=TESTKEY1&usertoken=HD12345678&appname=TAKPilot2-Test&appversion=1.0.0" +
                "&filename=TAKPilot2_2027-01-15_08-00-00.csv",
            body,
        )
        assertEquals("a+b=%26%3D", FlightLogUpload.formBody(listOf("a b" to "&=")))
        assertEquals(
            "https://api.airdata.com/flight_upload_auth?appkey=TESTKEY1&usertoken=HD12345678",
            FlightLogUpload.authUrl(key, token),
        )
    }

    @Test
    fun `the multipart body has each field and then the file`() {
        val head = String(FlightLogUpload.multipartHead("B", listOf("appkey" to key, "usertoken" to token), "f.csv"))
        assertEquals(
            "--B\r\nContent-Disposition: form-data; name=\"appkey\"\r\n\r\nTESTKEY1\r\n" +
                "--B\r\nContent-Disposition: form-data; name=\"usertoken\"\r\n\r\nHD12345678\r\n" +
                "--B\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f.csv\"\r\n" +
                "Content-Type: text/csv\r\n\r\n",
            head,
        )
        assertEquals("\r\n--B--\r\n", String(FlightLogUpload.multipartTail("B")))
    }

    // ---- The replies ----

    @Test
    fun `the reply fields are read from the JSON`() {
        val body = """{ "status" : "success", "upload_url":"https:\/\/api.airdata.com\/flight_upload","job_id":"job_2" }"""
        assertEquals("https://api.airdata.com/flight_upload", FlightLogUpload.jsonString(body, "upload_url"))
        assertEquals("job_2", FlightLogUpload.jsonString(body, "job_id"))
        assertNull(FlightLogUpload.jsonString(body, "reason"))
        assertTrue(FlightLogUpload.isSuccess(FlightLogHttpReply(200, body)))
        assertTrue(FlightLogUpload.isSuccess(FlightLogHttpReply(200, """{"status":"Success"}""")))
        assertFalse(FlightLogUpload.isSuccess(FlightLogHttpReply(500, body)))
        assertFalse(FlightLogUpload.isSuccess(FlightLogHttpReply(200, """{"status":"error","reason":"x"}""")))
        assertFalse(FlightLogUpload.isSuccess(FlightLogHttpReply(200, "<html>")))
    }

    @Test
    fun `the token goes only to an https address of airdata`() {
        assertTrue(FlightLogUpload.isAirDataUrl("https://api.airdata.com/flight_upload"))
        assertTrue(FlightLogUpload.isAirDataUrl("https://api-us-ext.airdata.com/flight_upload"))
        assertFalse(FlightLogUpload.isAirDataUrl("http://api.airdata.com/flight_upload"))
        assertFalse(FlightLogUpload.isAirDataUrl("https://airdata.com.example.org/flight_upload"))
        assertFalse(FlightLogUpload.isAirDataUrl("https://notairdata.com/flight_upload"))
        assertFalse(FlightLogUpload.isAirDataUrl("https://example.org/?x=.airdata.com"))
    }

    @Test
    fun `a failure reason never shows the token or the key`() {
        val reply = FlightLogHttpReply(200, """{"status":"error","reason":"usertoken hd12345678 with appkey TESTKEY1 is not valid"}""")
        val reason = FlightLogUpload.failureReason(reply, listOf(token, key))
        assertFalse(reason.contains("12345678", ignoreCase = true))
        assertFalse(reason.contains(key))
        assertEquals("AirData answered 502", FlightLogUpload.failureReason(FlightLogHttpReply(502, "<html>"), listOf(token, key)))
        assertTrue(FlightLogUpload.isTokenRefusal(reply))
        assertTrue(FlightLogUpload.isTokenRefusal(FlightLogHttpReply(401, "")))
        assertFalse(FlightLogUpload.isTokenRefusal(FlightLogHttpReply(500, """{"reason":"server busy"}""")))
    }

    // ---- Which files a run takes ----

    @Test
    fun `the start time of a flight comes from the file name`() {
        assertEquals(t0, FlightLogCsv.startMs(FlightLogCsv.fileName(t0)))
        assertEquals(t0, FlightLogCsv.startMs(FlightLogCsv.partName(FlightLogCsv.fileName(t0))))
        assertNull(FlightLogCsv.startMs("notes.csv"))
        assertNull(FlightLogCsv.startMs("TAKPilot2_copy.csv"))
    }

    @Test
    fun `the button takes all waiting files and the automatic upload only flights after the switch time`() {
        val files = listOf(
            new(name(300)),
            new(name(100)),
            FlightLogFileInfo(name(200), 1, FlightLogFileSink.STATE_UPLOADED),
            FlightLogFileInfo(name(400), 1, FlightLogFileSink.STATE_SKIPPED),
            new(FlightLogCsv.partName(name(500))),
        )
        assertEquals(listOf(name(100), name(300)), FlightLogUpload.runFiles(files, auto = false, autoSinceMs = 0).map { it.name })
        val since = t0 + 150_000
        assertEquals(listOf(name(300)), FlightLogUpload.runFiles(files, auto = true, autoSinceMs = since).map { it.name })
        // A flight that started at the switch time itself is not after it.
        assertEquals(emptyList<String>(), FlightLogUpload.runFiles(listOf(new(name(150))), true, since).map { it.name })
    }

    @Test
    fun `the list is the newest 50 complete files with the newest first`() {
        val files = (1..60L).map { new(name(it)) } + new(FlightLogCsv.partName(name(99)))
        val list = FlightLogUpload.listFiles(files)
        assertEquals(50, list.size)
        assertEquals(name(60), list.first().name)
        assertEquals(name(11), list.last().name)
    }

    // ---- The run ----

    @Test
    fun `a run asks the destination for each file and sends the oldest first`() {
        val store = FakeStore(new(name(20)), new(name(10)))
        val http = FakeHttp()
        val progress = ArrayList<String>()
        val r = runOf(http, store).run(token, auto = false, autoSinceMs = 0) { i, n -> progress.add("$i/$n") }
        assertEquals(Outcome.DONE, r.outcome)
        assertEquals(2, r.uploaded)
        assertEquals(
            listOf(
                "FORM https://api.airdata.com/get_upload_destination",
                "FILE https://api-us-ext.airdata.com/flight_upload",
                "FORM https://api.airdata.com/get_upload_destination",
                "FILE https://api-us-ext.airdata.com/flight_upload",
            ),
            http.calls,
        )
        assertTrue(http.bodies[0].endsWith("&filename=${name(10)}"))
        assertTrue(http.bodies[1].contains("filename=\"${name(10)}\""))
        assertTrue(http.bodies[1].contains("csv of ${name(10)}"))
        assertTrue(http.bodies[2].endsWith("&filename=${name(20)}"))
        assertEquals(listOf("1/2", "2/2"), progress)
        assertEquals(FlightLogFileSink.STATE_UPLOADED, store.state(name(10)))
        assertEquals(FlightLogFileSink.STATE_UPLOADED, store.state(name(20)))
        assertEquals("Uploaded 2 flight logs.", FlightLogUpload.resultText(r))
    }

    @Test
    fun `a skipped file and an uploaded file are not sent`() {
        val store = FakeStore(
            FlightLogFileInfo(name(10), 1, FlightLogFileSink.STATE_SKIPPED),
            FlightLogFileInfo(name(20), 1, FlightLogFileSink.STATE_UPLOADED),
        )
        val http = FakeHttp()
        val r = runOf(http, store).run(token, false, 0)
        assertEquals(Outcome.NOTHING, r.outcome)
        assertTrue(http.calls.isEmpty())
        assertEquals(FlightLogFileSink.STATE_SKIPPED, store.state(name(10)))
    }

    @Test
    fun `a failure ends the run and the file stays in the queue with its reason`() {
        val store = FakeStore(new(name(10)), new(name(20)), new(name(30)))
        val http = FakeHttp().apply {
            upload = { n ->
                if (n == 1) FlightLogHttpReply(200, """{"status":"error","reason":"file not accepted"}""")
                else FlightLogHttpReply(200, """{"status":"success","job_id":"j"}""")
            }
        }
        val r = runOf(http, store).run(token, false, 0)
        assertEquals(Outcome.FAILED, r.outcome)
        assertEquals(1, r.uploaded)
        assertEquals(3, r.total)
        assertEquals("file not accepted", r.error)
        assertEquals(FlightLogFileSink.STATE_UPLOADED, store.state(name(10)))
        assertEquals(FlightLogFileSink.STATE_NEW, store.state(name(20)))
        assertEquals("file not accepted", store.failure(name(20)))
        assertEquals("Failed: file not accepted", FlightLogUpload.stateText(store.list[1]))
        // No retry and no third file.
        assertEquals(4, http.calls.size)
        assertEquals(FlightLogFileSink.STATE_NEW, store.state(name(30)))
        assertNull(store.failure(name(30)))
    }

    @Test
    fun `a later success removes the failure reason`() {
        val store = FakeStore(new(name(10), failure = "No connection to AirData."))
        runOf(FakeHttp(), store).run(token, false, 0)
        assertEquals(FlightLogFileSink.STATE_UPLOADED, store.state(name(10)))
        assertNull(store.failure(name(10)))
    }

    @Test
    fun `no connection is a failure of that file`() {
        val store = FakeStore(new(name(10)))
        val http = object : FakeHttp() {
            override fun postForm(url: String, body: String): FlightLogHttpReply = throw IOException("no route")
        }
        val r = runOf(http, store).run(token, false, 0)
        assertEquals(Outcome.FAILED, r.outcome)
        assertEquals("No connection to AirData.", store.failure(name(10)))
        assertEquals(FlightLogFileSink.STATE_NEW, store.state(name(10)))
    }

    @Test
    fun `a refused token stops the run and is not a failure of the file`() {
        val store = FakeStore(new(name(10)), new(name(20)))
        val http = FakeHttp().apply { destination = FlightLogHttpReply(403, """{"status":"error","reason":"Invalid user token"}""") }
        val r = runOf(http, store).run(token, false, 0)
        assertEquals(Outcome.TOKEN_REFUSED, r.outcome)
        assertEquals(1, http.calls.size)
        assertNull(store.failure(name(10)))
        assertEquals("AirData refused the token.", FlightLogUpload.resultText(r))
    }

    @Test
    fun `the file does not go to an address that is not airdata`() {
        val store = FakeStore(new(name(10)))
        val http = FakeHttp().apply { destination = FlightLogHttpReply(200, """{"upload_url":"https://example.org/up"}""") }
        val r = runOf(http, store).run(token, false, 0)
        assertEquals(Outcome.FAILED, r.outcome)
        assertEquals(listOf("FORM https://api.airdata.com/get_upload_destination"), http.calls)
        assertTrue(store.opened.isEmpty())
    }

    @Test
    fun `no run while a flight is active`() {
        val store = FakeStore(new(name(10)))
        val http = FakeHttp()
        val r = runOf(http, store, blocks = { true }).run(token, false, 0)
        assertEquals(Outcome.FLIGHT, r.outcome)
        assertTrue(http.calls.isEmpty())
        assertEquals(FlightLogFileSink.STATE_NEW, store.state(name(10)))
    }

    @Test
    fun `a flight that starts between two files stops the run`() {
        val store = FakeStore(new(name(10)), new(name(20)))
        val http = FakeHttp()
        var flying = false
        http.upload = { flying = true; FlightLogHttpReply(200, """{"status":"success"}""") }
        val r = runOf(http, store, blocks = { flying }).run(token, false, 0)
        assertEquals(Outcome.FLIGHT, r.outcome)
        assertEquals(1, r.uploaded)
        assertEquals(2, http.calls.size)
        assertEquals(FlightLogFileSink.STATE_NEW, store.state(name(20)))
    }

    @Test
    fun `a flight start cancels the upload in progress and the file stays waiting with no failure`() {
        val store = FakeStore(new(name(10)))
        lateinit var run: FlightLogUploadRun
        val http = object : FakeHttp() {
            override fun postFile(
                url: String, boundary: String, head: ByteArray, source: FlightLogUploadSource, tail: ByteArray,
            ): FlightLogHttpReply {
                // The flight starts in the middle of the file: the connection is cut.
                run.cancel()
                throw IOException("socket closed")
            }
        }
        run = runOf(http, store)
        val r = run.run(token, false, 0)
        assertEquals(Outcome.FLIGHT, r.outcome)
        assertEquals(1, http.cancels)
        assertEquals(FlightLogFileSink.STATE_NEW, store.state(name(10)))
        assertNull(store.failure(name(10)))
        assertEquals("Waiting", FlightLogUpload.stateText(store.list[0]))
    }

    // ---- No application key ----

    @Test
    fun `with no application key a run sends nothing and changes no state`() {
        val store = FakeStore(new(name(10)), new(name(20)))
        val http = FakeHttp()
        val r = FlightLogUploadRun(http, store, "", "TAKPilot2-Test", "1.0.0", { false }).run(token, false, 0)
        assertEquals(Outcome.NO_KEY, r.outcome)
        assertEquals(0, r.uploaded)
        assertTrue("no network call with no key", http.calls.isEmpty())
        assertTrue(store.opened.isEmpty())
        assertEquals(FlightLogFileSink.STATE_NEW, store.state(name(10)))
        assertEquals(FlightLogFileSink.STATE_NEW, store.state(name(20)))
        assertNull(store.failure(name(10)))
        assertEquals("Non-functional - Waiting for AirData App Key", FlightLogUpload.resultText(r))
        // A key of spaces is no key.
        assertEquals(Outcome.NO_KEY, FlightLogUploadRun(http, store, "  ", "a", "1", { false }).run(token, true, 0).outcome)
        assertTrue(http.calls.isEmpty())
    }

    @Test
    fun `with no application key no trigger starts a run and the button says why`() {
        // The button, the timer, the start and the Home screen all go through this test.
        assertEquals(Gate.NOT_IN_BUILD, gate(auto = false, available = false))
        assertEquals(Gate.NOT_IN_BUILD, gate(auto = true, available = false))
        // No key is the first reason, before the switch, the token, a flight or the internet.
        assertEquals(Gate.NOT_IN_BUILD, gate(auto = true, available = false, autoEnabled = false, tok = "", internet = false, motors = true))
        assertEquals("Non-functional - Waiting for AirData App Key", FlightLogUpload.NO_KEY_TEXT)
        assertEquals(FlightLogUpload.NO_KEY_TEXT, FlightLogUpload.gateText(Gate.NOT_IN_BUILD))
    }

    // ---- When a run can start ----

    private fun gate(
        auto: Boolean, available: Boolean = true, autoEnabled: Boolean = true, tok: String = token,
        status: TokenStatus = TokenStatus.ACCEPTED, internet: Boolean = true, flight: Boolean = false,
        motors: Boolean = false, now: Long = 100_000, notBefore: Long = 0,
    ) = FlightLogUpload.gate(auto, available, autoEnabled, tok, status, internet, flight, motors, now, notBefore)

    @Test
    fun `the automatic upload starts only with the switch on a token internet and no flight`() {
        assertEquals(Gate.OK, gate(auto = true))
        assertEquals(Gate.NOT_IN_BUILD, gate(auto = true, available = false))
        assertEquals(Gate.SWITCH_OFF, gate(auto = true, autoEnabled = false))
        assertEquals(Gate.NO_TOKEN, gate(auto = true, tok = "HD12"))
        assertEquals(Gate.TOKEN_REFUSED, gate(auto = true, status = TokenStatus.REFUSED))
        assertEquals(Gate.NO_INTERNET, gate(auto = true, internet = false))
        assertEquals(Gate.FLIGHT, gate(auto = true, flight = true))
        assertEquals(Gate.FLIGHT, gate(auto = true, motors = true))
    }

    @Test
    fun `the automatic upload does not start sooner than 60 seconds after a flight log closed`() {
        val closed = 100_000L
        val notBefore = closed + FlightLogUpload.AFTER_FLIGHT_WAIT_MS
        assertEquals(60_000L, FlightLogUpload.AFTER_FLIGHT_WAIT_MS)
        assertEquals(Gate.WAIT_AFTER_FLIGHT, gate(auto = true, now = closed + 59_999, notBefore = notBefore))
        assertEquals(Gate.OK, gate(auto = true, now = closed + 60_000, notBefore = notBefore))
    }

    @Test
    fun `the button works with the switch off and in the 60 seconds but never in a flight`() {
        assertEquals(Gate.OK, gate(auto = false, autoEnabled = false, now = 0, notBefore = 60_000))
        assertEquals(Gate.OK, gate(auto = false, status = TokenStatus.REFUSED))
        assertEquals(Gate.FLIGHT, gate(auto = false, motors = true))
        assertEquals(Gate.FLIGHT, gate(auto = false, flight = true))
        assertEquals(Gate.NO_INTERNET, gate(auto = false, internet = false))
        assertEquals(Gate.NO_TOKEN, gate(auto = false, tok = ""))
        assertEquals("No internet.", FlightLogUpload.gateText(Gate.NO_INTERNET))
    }

    // ---- The texts ----

    @Test
    fun `the row and status texts`() {
        assertEquals("Waiting", FlightLogUpload.stateText(new("a")))
        assertEquals("Uploaded", FlightLogUpload.stateText(FlightLogFileInfo("a", 1, FlightLogFileSink.STATE_UPLOADED)))
        assertEquals("Do not upload", FlightLogUpload.stateText(FlightLogFileInfo("a", 1, FlightLogFileSink.STATE_SKIPPED, "old")))
        assertEquals("3 flight logs wait.", FlightLogUpload.waitingText(3))
        assertEquals("1 flight log waits.", FlightLogUpload.waitingText(1))
        assertEquals("Uploading 2 of 3…", FlightLogUpload.progressText(2, 3))
        assertEquals("850 kB", FlightLogUpload.sizeText(850_200))
        assertEquals("9.2 MB", FlightLogUpload.sizeText(9_210_000))
        assertEquals("2027-01-15 08:00:00 UTC", FlightLogUpload.startText(FlightLogCsv.fileName(t0)))
    }
}
