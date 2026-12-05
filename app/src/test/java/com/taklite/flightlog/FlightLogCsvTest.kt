package com.taklite.flightlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The flight log format and the rules of [FlightLogSession].
 *
 * The header line is written out in full below. Thus a column change shows as a failure of
 * this test and as a change to this file. The upload service reads the columns by these
 * names: a changed name breaks the import there.
 */
class FlightLogCsvTest {

    /** A sink that keeps the lines in memory. */
    private class ListSink(var openOk: Boolean = true) : FlightLogSink {
        val files = ArrayList<String>()
        val lines = ArrayList<String>()
        var closed = 0
        var isOpen = false
        override fun open(fileName: String, headerLine: String): Boolean {
            if (!openOk) return false
            files.add(fileName); lines.add(headerLine); isOpen = true
            return true
        }
        override fun write(line: String) { lines.add(line) }
        override fun close() { closed++; isOpen = false }

        /** The data rows of the file as cells (no header line). */
        fun rows(): List<List<String>> = lines.drop(1).map { parse(it.trimEnd('\n')) }
    }

    companion object {
        private val COL = FlightLogCsv.COLUMNS

        fun cell(row: List<String>, name: String): String = row[COL.indexOf(name)]

        /** A CSV line to cells, with quoted cells. */
        fun parse(line: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var quoted = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                    c == '"' -> quoted = !quoted
                    c == ',' && !quoted -> { out.add(sb.toString()); sb.setLength(0) }
                    else -> sb.append(c)
                }
                i++
            }
            out.add(sb.toString())
            return out
        }

        // 2030-01-01 18:30:05 UTC
        const val T0 = 1_893_522_605_000L
    }

    private val header = FlightLogHeader(
        appVersion = "TAKPilot2-Test_1.0.0",
        planeSerialNumber = "<SERIAL>",
        battery1 = FlightLogBatteryInfo("<SERIAL>-B1", 7100, 12),
        droneType = FlightLogDroneType.UNKNOWN,
        planeName = "DJI Matrice 4TD",
    )

    private fun frame(
        motors: Boolean? = true,
        flying: Boolean? = true,
        mode: String? = "GPS",
        photoMark: Long? = 0L,
        warnings: List<String> = emptyList(),
        battery2: FlightLogBattery? = null,
    ) = FlightLogFrame(
        latitude = 45.1234567, longitude = -100.7654321,
        altitudeM = 30.04, altitudeMslM = 85.5, sonarAltitudeM = 29.9, speedMs = 4.256,
        satellites = 17, gpsLevel = 5, homeLatitude = 45.12, homeLongitude = -100.76,
        velocityNorthMs = 3.0, velocityEastMs = -3.0, velocityDownMs = -1.5,
        pitchDeg = -4.2, rollDeg = 1.0, yawDeg = 315.0,
        gimbalPitchDeg = -45.0, gimbalRollDeg = 0.0, gimbalYawDeg = 310.0,
        isFlying = flying, isMotorsOn = motors, flyState = 6, flightMode = mode,
        photoMark = photoMark, isTakingVideo = false,
        battery1 = FlightLogBattery(88, -12500, 6200, 12600, 31.5, listOf(4200, 4199, 4201)),
        battery2 = battery2,
        downlinkSignalPct = 95, uplinkSignalPct = 90, radioChannel = "13", radioFrequencyMhz = 5808,
        activeWarnings = warnings,
    )

    private fun snap(f: FlightLogFrame = frame(), h: FlightLogHeader = header) = FlightLogSnapshot(f, h)

    // ---- The header ----

    @Test
    fun theHeaderLineIsTheAgreedColumnList() {
        assertEquals(
            "latitude,longitude,altitude(m),altitude_msl(m),sonar_altitude(m),speed(m/s)," +
                "time(millisecond),datetime(utc),timestamp,satellites,gps_level," +
                "home_latitude,home_longitude,velocityX(m/s),velocityY(m/s),velocityZ(m/s)," +
                "pitch,roll,yaw,gimbalPitch,gimbalRoll,gimbalYaw,isflying,isMotorsOn,flyState," +
                "flightmode,isTakingPhoto,isTakingVideo," +
                "remainPowerPercent1,currentCurrent1,currentElectricity1,currentVoltage1," +
                "battery1Temperature(C),Battery1_Cell1,Battery1_Cell2,Battery1_Cell3," +
                "Battery1_Cell4,Battery1_Cell5,Battery1_Cell6," +
                "remainPowerPercent2,currentCurrent2,currentElectricity2,currentVoltage2," +
                "battery2Temperature(C),Battery2_Cell1,Battery2_Cell2,Battery2_Cell3," +
                "Battery2_Cell4,Battery2_Cell5,Battery2_Cell6," +
                "downlinkSignal,uplinkSignal,radioChannel,radioFrequency(MHz),app_Tip,app_Warning," +
                "appVersion,planename,planeSerialNumber,Battery1SerialNumber,Battery1FullCapacity," +
                "dischargeCount1,Battery2SerialNumber,Battery2FullCapacity,dischargeCount2," +
                "dronetype\n",
            FlightLogCsv.HEADER_LINE,
        )
    }

    @Test
    fun eachRowHasOneCellForEachColumn() {
        val line = FlightLogCsv.formatRow(frame(), 0, T0, false, null, null, FlightLogCsv.onceCells(header))
        assertTrue(line.endsWith("\n"))
        assertEquals(COL.size, parse(line.trimEnd('\n')).size)
        val empty = FlightLogCsv.formatRow(FlightLogFrame(), 0, T0, null, null, null, emptyList())
        assertEquals(COL.size, parse(empty.trimEnd('\n')).size)
    }

    // ---- The row format ----

    @Test
    fun aRowHoldsTheValuesInTheirColumns() {
        val row = parse(FlightLogCsv.formatRow(frame(), 1500, T0, true, null, null, emptyList()).trimEnd('\n'))
        assertEquals("45.1234567", cell(row, "latitude"))
        assertEquals("-100.7654321", cell(row, "longitude"))
        assertEquals("30.0", cell(row, "altitude(m)"))
        assertEquals("85.5", cell(row, "altitude_msl(m)"))
        assertEquals("4.26", cell(row, "speed(m/s)"))
        assertEquals("1500", cell(row, "time(millisecond)"))
        assertEquals("2030-01-01 18:30:05.000", cell(row, "datetime(utc)"))
        assertEquals(T0.toString(), cell(row, "timestamp"))
        assertEquals("17", cell(row, "satellites"))
        assertEquals("315.0", cell(row, "yaw"))
        assertEquals("1", cell(row, "isflying"))
        assertEquals("1", cell(row, "isMotorsOn"))
        assertEquals("6", cell(row, "flyState"))
        assertEquals("GPS", cell(row, "flightmode"))
        assertEquals("1", cell(row, "isTakingPhoto"))
        assertEquals("0", cell(row, "isTakingVideo"))
        assertEquals("13", cell(row, "radioChannel"))
        assertEquals("5808", cell(row, "radioFrequency(MHz)"))
    }

    @Test
    fun theVelocityFrameIsNorthEastDown() {
        // The frame has 3 m/s to the north and 3 m/s to the west.
        val row = parse(FlightLogCsv.formatRow(frame(), 0, T0, null, null, null, emptyList()).trimEnd('\n'))
        // X is the north/south axis and Y is the east/west axis.
        assertEquals("3.00", cell(row, "velocityX(m/s)"))
        assertEquals("-3.00", cell(row, "velocityY(m/s)"))
        // A climb is a negative Z.
        assertEquals("-1.50", cell(row, "velocityZ(m/s)"))
    }

    @Test
    fun aValueThatIsNotKnownIsAnEmptyCellAndNotAZero() {
        val row = parse(FlightLogCsv.formatRow(FlightLogFrame(), 0, T0, null, null, null, emptyList()).trimEnd('\n'))
        for (name in COL) {
            if (name in setOf("time(millisecond)", "datetime(utc)", "timestamp")) continue
            assertEquals(name, "", cell(row, name))
        }
        // A value that rounds to zero has no minus sign.
        val zero = FlightLogFrame(altitudeM = -0.0, velocityDownMs = -0.004, pitchDeg = -0.04, rollDeg = -0.06)
        val rz = parse(FlightLogCsv.formatRow(zero, 0, T0, null, null, null, emptyList()).trimEnd('\n'))
        assertEquals("0.0", cell(rz, "altitude(m)"))
        assertEquals("0.00", cell(rz, "velocityZ(m/s)"))
        assertEquals("0.0", cell(rz, "pitch"))
        assertEquals("-0.1", cell(rz, "roll"))
        val nan = FlightLogFrame(altitudeMslM = Double.NaN, speedMs = Double.POSITIVE_INFINITY)
        val r2 = parse(FlightLogCsv.formatRow(nan, 0, T0, null, null, null, emptyList()).trimEnd('\n'))
        assertEquals("", cell(r2, "altitude_msl(m)"))
        assertEquals("", cell(r2, "speed(m/s)"))
    }

    @Test
    fun textCellsAreEscaped() {
        assertEquals("", FlightLogCsv.escape(null))
        assertEquals("plain text", FlightLogCsv.escape("plain text"))
        assertEquals("\"a, b\"", FlightLogCsv.escape("a, b"))
        assertEquals("\"say \"\"go\"\"\"", FlightLogCsv.escape("say \"go\""))
        assertEquals("one two", FlightLogCsv.escape("one\ntwo"))
        val line = FlightLogCsv.formatRow(frame(), 0, T0, null, "started (expires 18:45), all channels", "A, B", emptyList())
        // The row is one line and the cell count does not change.
        assertEquals(1, line.count { it == '\n' })
        val row = parse(line.trimEnd('\n'))
        assertEquals(COL.size, row.size)
        assertEquals("started (expires 18:45), all channels", cell(row, "app_Tip"))
        assertEquals("A, B", cell(row, "app_Warning"))
    }

    // ---- The batteries ----

    @Test
    fun oneBatteryFillsSetOneAndLeavesSetTwoEmpty() {
        val row = parse(FlightLogCsv.formatRow(frame(), 0, T0, null, null, null, FlightLogCsv.onceCells(header)).trimEnd('\n'))
        assertEquals("88", cell(row, "remainPowerPercent1"))
        assertEquals("-12500", cell(row, "currentCurrent1"))
        assertEquals("6200", cell(row, "currentElectricity1"))
        assertEquals("12600", cell(row, "currentVoltage1"))
        assertEquals("31.5", cell(row, "battery1Temperature(C)"))
        assertEquals("4200", cell(row, "Battery1_Cell1"))
        assertEquals("4201", cell(row, "Battery1_Cell3"))
        // A battery with three cells leaves the other cell columns empty.
        assertEquals("", cell(row, "Battery1_Cell4"))
        for (name in COL.filter { it.contains("2") && it != "Battery1_Cell2" }) {
            assertEquals(name, "", cell(row, name))
        }
        assertEquals("<SERIAL>-B1", cell(row, "Battery1SerialNumber"))
        assertEquals("7100", cell(row, "Battery1FullCapacity"))
        assertEquals("12", cell(row, "dischargeCount1"))
    }

    @Test
    fun twoBatteriesFillBothSets() {
        val b2 = FlightLogBattery(86, -11000, 2500, 25100, 30.0, listOf(4180, 4181, 4182, 4183, 4184, 4185, 9999))
        val h = FlightLogHeader("v", "s", FlightLogBatteryInfo("b1", 5880, 3), FlightLogBatteryInfo("b2", 5880, 4), 0)
        val row = parse(FlightLogCsv.formatRow(frame(battery2 = b2), 0, T0, null, null, null, FlightLogCsv.onceCells(h)).trimEnd('\n'))
        assertEquals("88", cell(row, "remainPowerPercent1"))
        assertEquals("86", cell(row, "remainPowerPercent2"))
        assertEquals("25100", cell(row, "currentVoltage2"))
        assertEquals("4180", cell(row, "Battery2_Cell1"))
        // The log holds six cells; a seventh value is not written.
        assertEquals("4185", cell(row, "Battery2_Cell6"))
        assertEquals("b2", cell(row, "Battery2SerialNumber"))
        assertEquals("4", cell(row, "dischargeCount2"))
        assertEquals("0", cell(row, "dronetype"))
    }

    // ---- The file names ----

    @Test
    fun theFileNameIsTheUtcStartTime() {
        assertEquals("TAKPilot2_2030-01-01_18-30-05.csv", FlightLogCsv.fileName(T0))
    }

    @Test
    fun anOpenFileHasAPartNameAndGetsItsCsvNameBack() {
        val name = FlightLogCsv.fileName(T0)
        val part = FlightLogCsv.partName(name)
        assertEquals("TAKPilot2_2030-01-01_18-30-05.csv.part", part)
        assertTrue(FlightLogCsv.isPartName(part))
        assertFalse(FlightLogCsv.isPartName(name))
        assertEquals(name, FlightLogCsv.finalName(part))
        assertTrue(FlightLogCsv.isFinalName(name))
        assertFalse(FlightLogCsv.isFinalName(part))
        // A file of a different writer is not ours.
        assertFalse(FlightLogCsv.isPartName("app-2030-01-01.log.part"))
    }

    // ---- The session: start and stop ----

    @Test
    fun theRecordStartsWhenTheMotorsStart() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(frame(motors = false, flying = false)), newMotion = true)
        assertFalse(s.active)
        assertTrue(sink.lines.isEmpty())
        // Motors on, on the ground: the ground phase is in the record.
        s.onTick(T0 + 100, snap(frame(motors = true, flying = false)), newMotion = true)
        assertTrue(s.active)
        assertEquals(listOf("TAKPilot2_2030-01-01_18-30-05.csv"), sink.files)
        assertEquals(FlightLogCsv.HEADER_LINE, sink.lines[0])
        assertEquals("0", cell(sink.rows()[0], "isflying"))
        assertEquals("1", cell(sink.rows()[0], "isMotorsOn"))
    }

    @Test
    fun theRecordEndsTenSecondsAfterTheMotorsStop() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(), true)
        val off = snap(frame(motors = false, flying = false))
        s.onTick(T0 + 1_000, off, true)
        s.onTick(T0 + 10_900, off, false)
        assertTrue(s.active)
        assertEquals(0, sink.closed)
        var ended = 0
        s.onEnded = { ended++; assertEquals(1, sink.closed) }
        s.onTick(T0 + 11_000, off, false)
        assertFalse(s.active)
        assertEquals(1, sink.closed)
        // The end callback runs one time, after the file is complete.
        assertEquals(1, ended)
        // The rows in the hold are in the file.
        assertEquals(2, sink.rows().size)
    }

    @Test
    fun aMotorStartInTheHoldKeepsOneFile() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(), true)
        s.onTick(T0 + 1_000, snap(frame(motors = false, flying = false)), true)
        s.onTick(T0 + 9_000, snap(), true)
        s.onTick(T0 + 12_000, snap(frame(motors = false, flying = false)), true)
        s.onTick(T0 + 21_000, snap(frame(motors = false, flying = false)), false)
        assertTrue(s.active)
        assertEquals(1, sink.files.size)
        assertEquals(0, sink.closed)
    }

    @Test
    fun withNoMotorStateInTheAirDecides() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(frame(motors = null, flying = false)), true)
        assertFalse(s.active)
        s.onTick(T0 + 100, snap(frame(motors = null, flying = true)), true)
        assertTrue(s.active)
    }

    @Test
    fun endClosesTheFileAndASecondEndDoesNothing() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.end()
        assertEquals(0, sink.closed)
        s.onTick(T0, snap(), true)
        s.end()
        s.end()
        assertEquals(1, sink.closed)
        assertFalse(s.active)
        // The next motor start makes a new file.
        s.onTick(T0 + 60_000, snap(), true)
        assertEquals(2, sink.files.size)
    }

    @Test
    fun aSessionWithNoRowMakesNoFile() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(), newMotion = false)
        assertTrue(s.active)
        s.end()
        assertTrue(sink.files.isEmpty())
        assertEquals(0, sink.closed)
    }

    @Test
    fun aFileThatCannotBeMadeIsTriedAgainLater() {
        val sink = ListSink(openOk = false)
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(), true)
        sink.openOk = true
        s.onTick(T0 + 1_000, snap(), true)
        assertTrue(sink.files.isEmpty())
        s.onTick(T0 + FlightLogSession.OPEN_RETRY_MS, snap(), true)
        assertEquals(1, sink.files.size)
        assertEquals("0", cell(sink.rows()[0], "time(millisecond)"))
    }

    // ---- The session: rows ----

    @Test
    fun aShortSessionReadsBack() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(), true)
        // The same frame again with no new data: no row.
        s.onTick(T0 + 100, snap(), false)
        s.onTick(T0 + 200, snap(), false)
        assertEquals(1, sink.rows().size)
        s.onTick(T0 + 500, snap(), true)
        assertTrue(s.event(T0 + 600, "broadcast-override started"))
        s.end()

        assertEquals(FlightLogCsv.HEADER_LINE, sink.lines[0])
        val rows = sink.rows()
        assertEquals(3, rows.size)
        rows.forEach { assertEquals(COL.size, it.size) }
        // The first row holds the first-row-only fields. The later rows do not repeat them.
        assertEquals("TAKPilot2-Test_1.0.0", cell(rows[0], "appVersion"))
        assertEquals("<SERIAL>", cell(rows[0], "planeSerialNumber"))
        assertEquals("0", cell(rows[0], "dronetype"))
        assertEquals("DJI Matrice 4TD", cell(rows[0], "planename"))
        for (name in FlightLogCsv.ONCE_COLUMNS) {
            assertEquals(name, "", cell(rows[1], name))
            assertEquals(name, "", cell(rows[2], name))
        }
        // The time counts from the first row.
        assertEquals("0", cell(rows[0], "time(millisecond)"))
        assertEquals("500", cell(rows[1], "time(millisecond)"))
        assertEquals((T0 + 500).toString(), cell(rows[1], "timestamp"))
        // The event has its own row with the last known position.
        assertEquals("broadcast-override started", cell(rows[2], "app_Tip"))
        assertEquals("45.1234567", cell(rows[2], "latitude"))
        assertEquals("600", cell(rows[2], "time(millisecond)"))
    }

    @Test
    fun anEventWithNoFlightIsNotWritten() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        assertFalse(s.event(T0, "broadcast-override started"))
        assertTrue(sink.lines.isEmpty())
    }

    @Test
    fun anEventBeforeTheFirstMotionRowMakesTheFile() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onStarted = { s.event(T0, "broadcast-override active at takeoff") }
        s.onTick(T0, snap(), true)
        val rows = sink.rows()
        assertEquals(2, rows.size)
        assertEquals("broadcast-override active at takeoff", cell(rows[0], "app_Tip"))
        assertEquals("TAKPilot2-Test_1.0.0", cell(rows[0], "appVersion"))
        assertEquals("", cell(rows[1], "app_Tip"))
        assertEquals("", cell(rows[1], "appVersion"))
    }

    @Test
    fun anEventInTheEndCallbackIsStillWritten() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onEnding = { s.event(T0 + 5_000, "broadcast-override still active at landing") }
        s.onTick(T0, snap(), true)
        s.end()
        assertEquals("broadcast-override still active at landing", cell(sink.rows().last(), "app_Tip"))
        assertEquals(1, sink.closed)
    }

    @Test
    fun aFixedValueThatComesLaterGoesOnTheNextRowOneTime() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        val early = FlightLogHeader(appVersion = "v", droneType = 0)
        s.onTick(T0, snap(h = early), true)
        s.onTick(T0 + 500, snap(h = header), true)
        s.onTick(T0 + 1_000, snap(h = header), true)
        val rows = sink.rows()
        assertEquals("v", cell(rows[0], "appVersion"))
        assertEquals("", cell(rows[0], "planeSerialNumber"))
        assertEquals("", cell(rows[1], "appVersion"))
        assertEquals("<SERIAL>", cell(rows[1], "planeSerialNumber"))
        assertEquals("7100", cell(rows[1], "Battery1FullCapacity"))
        assertEquals("", cell(rows[2], "planeSerialNumber"))
    }

    // ---- The session: photo, mode, warning ----

    @Test
    fun aPhotoIsOneOnOneRow() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        // A photo from before the flight is not a photo of this flight.
        s.onTick(T0, snap(frame(photoMark = 7)), true)
        s.onTick(T0 + 500, snap(frame(photoMark = 7)), true)
        // The photo arrives between two rows: the next row reports it.
        s.onTick(T0 + 600, snap(frame(photoMark = 8)), false)
        s.onTick(T0 + 1_000, snap(frame(photoMark = 8)), true)
        s.onTick(T0 + 1_500, snap(frame(photoMark = 8)), true)
        assertEquals(listOf("0", "0", "1", "0"), sink.rows().map { cell(it, "isTakingPhoto") })
    }

    @Test
    fun withNoCameraStateThePhotoCellIsEmpty() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(frame(photoMark = null)), true)
        assertEquals("", cell(sink.rows()[0], "isTakingPhoto"))
    }

    @Test
    fun aModeChangeIsATipOnItsRow() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(frame(mode = "TAKEOFF")), true)
        s.onTick(T0 + 500, snap(frame(mode = "GPS")), true)
        s.onTick(T0 + 1_000, snap(frame(mode = "GPS")), true)
        s.onTick(T0 + 1_500, snap(frame(mode = "GO_HOME")), true)
        // The mode at the start is not a change.
        assertEquals(listOf("", "GPS", "", "GO_HOME"), sink.rows().map { cell(it, "app_Tip") })
        assertEquals("GO_HOME", cell(sink.rows()[3], "flightmode"))
    }

    @Test
    fun anEventRowDoesNotTakeTheModeTip() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(frame(mode = "GPS")), true)
        s.onTick(T0 + 100, snap(frame(mode = "LANDING")), false)
        s.event(T0 + 150, "broadcast-override stopped")
        s.onTick(T0 + 500, snap(frame(mode = "LANDING")), true)
        assertEquals(listOf("", "broadcast-override stopped", "LANDING"), sink.rows().map { cell(it, "app_Tip") })
    }

    @Test
    fun aWarningIsLoggedOnTheRowWhereItStarts() {
        val sink = ListSink()
        val s = FlightLogSession(sink)
        s.onTick(T0, snap(frame(warnings = listOf("GPS WEAK"))), true)
        s.onTick(T0 + 500, snap(frame(warnings = listOf("GPS WEAK"))), true)
        s.onTick(T0 + 1_000, snap(frame(warnings = listOf("GPS WEAK", "BATTERY LOW"))), true)
        s.onTick(T0 + 1_500, snap(frame(warnings = emptyList())), true)
        // The same warning again is a new start.
        s.onTick(T0 + 2_000, snap(frame(warnings = listOf("BATTERY LOW"))), true)
        assertEquals(
            listOf("GPS WEAK", "", "BATTERY LOW", "", "BATTERY LOW"),
            sink.rows().map { cell(it, "app_Warning") },
        )
    }

    // ---- The aircraft model and the drone type ----

    @Test
    fun theDroneTypeIsZeroAndTheModelIsPlainText() {
        assertEquals(0, FlightLogDroneType.UNKNOWN)
        assertNull(FlightLogHeader().droneType)
        assertNull(FlightLogHeader().planeName)
        // planename is beside appVersion. 66 columns.
        assertEquals(FlightLogCsv.COLUMNS.indexOf("appVersion") + 1, FlightLogCsv.COLUMNS.indexOf("planename"))
        assertEquals(66, FlightLogCsv.COLUMNS.size)
        // A blank text is no text.
        assertNull(FlightLogCsv.onceCells(FlightLogHeader(planeName = " "))[1])
    }

    @Test
    fun anSdkNameIsMadeReadable() {
        assertEquals("DJI Matrice 400", FlightLogModelName.readable("DJI", "DJI_MATRICE_400"))
        assertEquals("DJI M350 RTK", FlightLogModelName.readable("DJI", "M350_RTK"))
        assertEquals("DJI Mavic 3 Enterprise series", FlightLogModelName.readable("DJI", "DJI_MAVIC_3_ENTERPRISE_SERIES"))
        assertEquals("DJI Air 2S", FlightLogModelName.readable("DJI", "DJI_AIR_2S"))
        assertEquals("Autel EVO 2", FlightLogModelName.readable("Autel", "EVO_2"))
        assertEquals("DJI Mini 4 Pro", FlightLogModelName.readable("DJI", "DJI_MINI_4_PRO"))
        assertEquals("Autel EVO II Pro", FlightLogModelName.readable("Autel", "EVO_II_PRO"))
        assertNull(FlightLogModelName.readable("DJI", ""))
        assertNull(FlightLogModelName.readable("DJI", null))
        assertNull(FlightLogModelName.readable("DJI", "DJI"))
    }
}
