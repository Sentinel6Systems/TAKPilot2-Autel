package com.taklite.flightlog

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/*
 * The flight log format of TAKPilot2. One CSV for each flight, in a form that AirData UAV
 * can read.
 *
 * This file is pure Kotlin. It has no Android import and no SDK import, thus a unit test can
 * run all of it. The Android file work is in FlightLogFileSink. The application talks to the
 * FlightLog object.
 *
 * UNITS. Metric. The unit is in the column name where AirData's own name has one. For the
 * other columns:
 *   pitch, roll, yaw, gimbalPitch, gimbalRoll, gimbalYaw   degrees
 *   remainPowerPercentN                                     percent
 *   currentCurrentN                                         mA, negative while the battery discharges
 *   currentElectricityN                                     mAh that remain
 *   currentVoltageN, BatteryN_CellM                         mV
 *   BatteryNFullCapacity                                    mAh
 *   downlinkSignal, uplinkSignal                            percent
 *
 * VELOCITY FRAME. X = north, Y = east, Z = down. X follows north and Y follows east along
 * the position track. It is also the frame that the aircraft SDK gives. A climb gives a
 * negative Z. The frame is set here, in [FlightLogCsv.formatRow], and nowhere else: two
 * lines change it.
 *
 * An empty cell means "no value". A zero is a measured zero.
 */

/** One battery's values for a row. A field that the aircraft does not give stays null. */
class FlightLogBattery(
    val percent: Int? = null,
    /** mA. Negative while the battery discharges. */
    val currentMa: Int? = null,
    /** The mAh that remain, not the full capacity. */
    val remainingMah: Int? = null,
    val voltageMv: Int? = null,
    val temperatureC: Double? = null,
    /** mV for each cell. The log holds the first [FlightLogCsv.CELLS] cells. */
    val cellsMv: List<Int>? = null,
)

/**
 * The values for one row. All fields are nullable: null gives an empty cell. The application's
 * adapter (FlightLogFeed) builds this from the bridge caches and does all unit and sign
 * corrections there.
 */
class FlightLogFrame(
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** Height above the takeoff point, metres, up is positive. */
    val altitudeM: Double? = null,
    /** Height above mean sea level, metres. */
    val altitudeMslM: Double? = null,
    /** Height above the ground from the downward sensor, metres. */
    val sonarAltitudeM: Double? = null,
    /** Horizontal speed, m/s. */
    val speedMs: Double? = null,
    val satellites: Int? = null,
    val gpsLevel: Int? = null,
    val homeLatitude: Double? = null,
    val homeLongitude: Double? = null,
    val velocityNorthMs: Double? = null,
    val velocityEastMs: Double? = null,
    /** Down is positive: a climb is negative. */
    val velocityDownMs: Double? = null,
    val pitchDeg: Double? = null,
    val rollDeg: Double? = null,
    /** The heading, degrees from true north. */
    val yawDeg: Double? = null,
    val gimbalPitchDeg: Double? = null,
    val gimbalRollDeg: Double? = null,
    val gimbalYawDeg: Double? = null,
    /** True only in the air. */
    val isFlying: Boolean? = null,
    val isMotorsOn: Boolean? = null,
    /** The SDK's number for the flight mode. */
    val flyState: Int? = null,
    /** The SDK's name for the flight mode. */
    val flightMode: String? = null,
    /**
     * A value that changes one time for each confirmed photo (a counter or the time of the
     * photo). The session writes isTakingPhoto = 1 on one row for each change. Null = the
     * camera state is not known.
     */
    val photoMark: Long? = null,
    val isTakingVideo: Boolean? = null,
    val battery1: FlightLogBattery? = null,
    val battery2: FlightLogBattery? = null,
    val downlinkSignalPct: Int? = null,
    val uplinkSignalPct: Int? = null,
    val radioChannel: String? = null,
    /** The frequency of the radio link, MHz. Null when the aircraft does not give it. */
    val radioFrequencyMhz: Int? = null,
    /** The labels of the warnings that are active now. The session logs each when it starts. */
    val activeWarnings: List<String> = emptyList(),
)

/** The fixed data of one battery. Written one time for each file. */
class FlightLogBatteryInfo(
    val serialNumber: String? = null,
    val fullCapacityMah: Int? = null,
    val dischargeCount: Int? = null,
)

/**
 * The values that do not change in a flight. Each is written one time, on the first row that
 * has it. Usually that is the first row of the file. A value that the aircraft gives later
 * (a serial number that comes after the motors start) goes on the next row.
 */
class FlightLogHeader(
    /** `<app name>_<version>`. */
    val appVersion: String? = null,
    val planeSerialNumber: String? = null,
    val battery1: FlightLogBatteryInfo? = null,
    val battery2: FlightLogBatteryInfo? = null,
    /** Always [FlightLogDroneType.UNKNOWN] (0) for now. See [FlightLogDroneType]. */
    val droneType: Int? = null,
    /**
     * The aircraft model in plain words, for the column `planename` (design decision):
     * "DJI Matrice 4TD". The application controls this text;
     * AirData reads the model from it. Null while the aircraft has not said what it is, so
     * that the text goes out on a later row when it is known. The application makes it from
     * what its SDK reports, never from a guess ([FlightLogModelName]).
     */
    val planeName: String? = null,
)

/** What the snapshot provider gives to the logger: the row values and the fixed values. */
class FlightLogSnapshot(
    val frame: FlightLogFrame,
    val header: FlightLogHeader,
)

/**
 * The `dronetype` column. ALWAYS 0 ("unknown") FOR NOW (design decision).
 *
 * `dronetype` is the aircraft type as an integer, and this application has no list of
 * AirData's numbers for it. A number from a table of the application's own would mean
 * nothing to AirData. Thus the model goes in `planename` as plain text that the application
 * controls (see [FlightLogHeader.planeName]), and `dronetype` is 0 until AirData's own
 * codes are known.
 */
object FlightLogDroneType {
    const val UNKNOWN = 0
}

/**
 * Helps the application make the plain-text aircraft model for `planename`. The table of
 * known models is in the application (its SDK's names); this is the general part.
 */
object FlightLogModelName {
    /**
     * An SDK enum name made readable, for a model with no row in the application's table:
     * `DJI_MATRICE_400` with [maker] "DJI" gives "DJI Matrice 400"; `M350_RTK` gives
     * "DJI M350 RTK". A word with a digit, a word of two letters, or a known short form
     * ([ACRONYMS]) stays in capitals (`M30`, `2S`, `II`, `RTK`); `SERIES` becomes "series";
     * other words get one capital (`PRO` is "Pro"). A leading maker word in the name is not
     * written two times. Null for an empty name.
     */
    fun readable(maker: String, sdkName: String?): String? {
        val words = sdkName?.trim()?.split('_', ' ')?.filter { it.isNotEmpty() }.orEmpty()
            .dropWhile { it.equals(maker, ignoreCase = true) }
        if (words.isEmpty()) return null
        return (listOf(maker) + words.map { w ->
            when {
                w.equals("SERIES", ignoreCase = true) -> "series"
                w.any { it.isDigit() } || w.length <= 2 || w.uppercase() in ACRONYMS -> w.uppercase()
                else -> w.lowercase().replaceFirstChar { it.uppercase() }
            }
        }).joinToString(" ")
    }

    /** Short forms that stay in capitals. */
    private val ACRONYMS = setOf("RTK", "EVO", "FPV", "RTF")
}


/** The column list, the row format and the file names. */
object FlightLogCsv {

    /** The number of cell-voltage columns for each battery. */
    const val CELLS = 6

    /** The number of battery column sets. */
    const val BATTERIES = 2

    private fun batteryRowColumns(n: Int): List<String> =
        listOf(
            "remainPowerPercent$n", "currentCurrent$n", "currentElectricity$n",
            "currentVoltage$n", "battery${n}Temperature(C)",
        ) + (1..CELLS).map { "Battery${n}_Cell$it" }

    private fun batteryOnceColumns(n: Int): List<String> =
        listOf("Battery${n}SerialNumber", "Battery${n}FullCapacity", "dischargeCount$n")

    /** The columns that have a value on each row. */
    val ROW_COLUMNS: List<String> =
        listOf(
            "latitude", "longitude", "altitude(m)", "altitude_msl(m)", "sonar_altitude(m)",
            "speed(m/s)", "time(millisecond)", "datetime(utc)", "timestamp", "satellites",
            "gps_level", "home_latitude", "home_longitude", "velocityX(m/s)", "velocityY(m/s)",
            "velocityZ(m/s)", "pitch", "roll", "yaw", "gimbalPitch", "gimbalRoll", "gimbalYaw",
            "isflying", "isMotorsOn", "flyState", "flightmode", "isTakingPhoto", "isTakingVideo",
        ) + (1..BATTERIES).flatMap { batteryRowColumns(it) } +
            listOf("downlinkSignal", "uplinkSignal", "radioChannel", "radioFrequency(MHz)",
                "app_Tip", "app_Warning")

    /** The columns that have a value one time for each file. See [FlightLogHeader]. */
    val ONCE_COLUMNS: List<String> =
        // `planename` beside `appVersion` (design decision).
        listOf("appVersion", "planename", "planeSerialNumber") +
            (1..BATTERIES).flatMap { batteryOnceColumns(it) } + listOf("dronetype")

    val COLUMNS: List<String> = ROW_COLUMNS + ONCE_COLUMNS

    /** The first line of each file, with its line end. */
    val HEADER_LINE: String = COLUMNS.joinToString(",") + "\n"

    private const val PART_SUFFIX = ".part"
    private const val NAME_PREFIX = "TAKPilot2_"

    private fun utcFormat(pattern: String) = SimpleDateFormat(pattern, Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    /**
     * The name of the file for a flight that started at [startMs]: the UTC start time. The name
     * has no folder part. It is also the `filename` that the AirData Flight Upload API gets.
     */
    fun fileName(startMs: Long): String =
        NAME_PREFIX + utcFormat("yyyy-MM-dd_HH-mm-ss").format(Date(startMs)) + ".csv"

    /** The name of a file while its flight is in progress. An uploader must not take it. */
    fun partName(fileName: String): String = fileName + PART_SUFFIX

    /** True for the name of a file that is open, or that a crash left open. */
    fun isPartName(name: String): Boolean =
        name.startsWith(NAME_PREFIX) && name.endsWith(".csv$PART_SUFFIX")

    /** The complete-file name for a part name. */
    fun finalName(partName: String): String = partName.removeSuffix(PART_SUFFIX)

    /** True for the name of a complete flight log. */
    fun isFinalName(name: String): Boolean = name.startsWith(NAME_PREFIX) && name.endsWith(".csv")

    /**
     * The start time of the flight in a file name (complete or part), in Unix milliseconds.
     * Null when the name is not a flight log name.
     */
    fun startMs(name: String): Long? {
        if (!name.startsWith(NAME_PREFIX)) return null
        val stamp = name.removePrefix(NAME_PREFIX).substringBefore(".csv")
        if (!Regex("""\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}""").matches(stamp)) return null
        return runCatching { utcFormat("yyyy-MM-dd_HH-mm-ss").parse(stamp)?.time }.getOrNull()
    }

    /** `datetime(utc)` of a row, with milliseconds: the form that AirData reads. */
    fun dateTimeUtc(timeMs: Long): String = utcFormat("yyyy-MM-dd HH:mm:ss.SSS").format(Date(timeMs))

    /**
     * One text cell. A comma or a quote puts the cell in quotes. A line end becomes a space,
     * so that each row is one line and a cut-off file is still a valid CSV.
     */
    fun escape(text: String?): String {
        if (text == null) return ""
        val oneLine = text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
        return if (oneLine.indexOf(',') >= 0 || oneLine.indexOf('"') >= 0) {
            "\"" + oneLine.replace("\"", "\"\"") + "\""
        } else oneLine
    }

    private fun num(v: Double?, decimals: Int): String {
        if (v == null || !v.isFinite()) return ""
        val s = String.format(Locale.US, "%.${decimals}f", v)
        // A small negative value rounds to "-0.0" (seen on the ground): write zero.
        return if (s.startsWith("-") && s.all { it == '-' || it == '0' || it == '.' }) s.substring(1) else s
    }

    private fun int(v: Int?): String = v?.toString() ?: ""

    private fun flag(v: Boolean?): String = when (v) { true -> "1"; false -> "0"; null -> "" }

    private fun StringBuilder.cell(text: String): StringBuilder = append(text).append(',')

    private fun StringBuilder.battery(b: FlightLogBattery?) {
        cell(int(b?.percent))
        cell(int(b?.currentMa))
        cell(int(b?.remainingMah))
        cell(int(b?.voltageMv))
        cell(num(b?.temperatureC, 1))
        for (i in 0 until CELLS) cell(int(b?.cellsMv?.getOrNull(i)))
    }

    /** The cells of [ONCE_COLUMNS] for [h], in column order. Null = no value. */
    fun onceCells(h: FlightLogHeader): List<String?> = listOf(
        h.appVersion, h.planeName?.takeIf { it.isNotBlank() }, h.planeSerialNumber,
        h.battery1?.serialNumber, h.battery1?.fullCapacityMah?.toString(),
        h.battery1?.dischargeCount?.toString(),
        h.battery2?.serialNumber, h.battery2?.fullCapacityMah?.toString(),
        h.battery2?.dischargeCount?.toString(),
        h.droneType?.toString(),
    )

    /**
     * One row, with its line end.
     *
     * @param sinceFirstRowMs `time(millisecond)`: the time from the first row of the file.
     * @param timestampMs Unix time of the row in ms.
     * @param photo true on the one row that reports a confirmed photo. Null = not known.
     * @param once the cells of [ONCE_COLUMNS] for this row; null or empty text = empty cell.
     */
    fun formatRow(
        f: FlightLogFrame,
        sinceFirstRowMs: Long,
        timestampMs: Long,
        photo: Boolean?,
        tip: String?,
        warning: String?,
        once: List<String?>,
    ): String = buildString(512) {
        cell(num(f.latitude, 7))
        cell(num(f.longitude, 7))
        cell(num(f.altitudeM, 1))
        cell(num(f.altitudeMslM, 1))
        cell(num(f.sonarAltitudeM, 1))
        cell(num(f.speedMs, 2))
        cell(sinceFirstRowMs.toString())
        cell(dateTimeUtc(timestampMs))
        cell(timestampMs.toString())
        cell(int(f.satellites))
        cell(int(f.gpsLevel))
        cell(num(f.homeLatitude, 7))
        cell(num(f.homeLongitude, 7))
        // The velocity frame of the file: X = north, Y = east, Z = down.
        cell(num(f.velocityNorthMs, 2))
        cell(num(f.velocityEastMs, 2))
        cell(num(f.velocityDownMs, 2))
        cell(num(f.pitchDeg, 1))
        cell(num(f.rollDeg, 1))
        cell(num(f.yawDeg, 1))
        cell(num(f.gimbalPitchDeg, 1))
        cell(num(f.gimbalRollDeg, 1))
        cell(num(f.gimbalYawDeg, 1))
        cell(flag(f.isFlying))
        cell(flag(f.isMotorsOn))
        cell(int(f.flyState))
        cell(escape(f.flightMode))
        cell(flag(photo))
        cell(flag(f.isTakingVideo))
        battery(f.battery1)
        battery(f.battery2)
        cell(int(f.downlinkSignalPct))
        cell(int(f.uplinkSignalPct))
        cell(escape(f.radioChannel))
        cell(int(f.radioFrequencyMhz))
        cell(escape(tip))
        cell(escape(warning))
        for (i in ONCE_COLUMNS.indices) {
            append(escape(once.getOrNull(i)))
            append(if (i == ONCE_COLUMNS.lastIndex) '\n' else ',')
        }
    }
}

/** Where a session writes. FlightLogFileSink is the real one; a test gives a list. */
interface FlightLogSink {
    /** Makes the file for a new flight and writes [headerLine]. False = no file was made. */
    fun open(fileName: String, headerLine: String): Boolean

    fun write(line: String)

    /** Completes the file. After this call the file has its final name. */
    fun close()
}

/**
 * The rules of one flight record. Pure: the caller gives the time, thus a test can run it.
 * Not thread-safe: call all functions from one thread (FlightLog uses its own thread).
 *
 * SESSION RULE. The record starts when the motors start. It ends [LANDED_HOLD_MS] after the
 * motors stop, or when the caller calls [end]. The hold keeps a touch-and-go in one file.
 *
 * ROW RULE. [onTick] writes a row only when new motion data arrived since the last row. No row
 * repeats old data. An event ([event]) always gets its own row.
 *
 * The file is made on the first row. A session with no row leaves no file.
 */
class FlightLogSession(private val sink: FlightLogSink) {

    companion object {
        /** The time the motors must stay off before the flight is over. */
        const val LANDED_HOLD_MS = 10_000L

        /** The wait before a second try to make the file, after a failure. */
        const val OPEN_RETRY_MS = 5_000L
    }

    /** True from the motor start to the end of the record. */
    var active = false
        private set

    /** Called one time when a record starts, before its first row. */
    var onStarted: (() -> Unit)? = null

    /** Called one time when a record is about to end. An [event] in it is still written. */
    var onEnding: (() -> Unit)? = null

    /** Called one time after a record ended and its file is complete. */
    var onEnded: (() -> Unit)? = null

    private var fileOpen = false
    private var nextOpenTryMs = 0L
    private var firstRowMs = 0L
    private var motorsOffSinceMs = 0L
    private var lastFrame: FlightLogFrame? = null
    private var lastHeader: FlightLogHeader? = null
    private val onceWritten = BooleanArray(FlightLogCsv.ONCE_COLUMNS.size)

    private var lastPhotoMark: Long? = null
    private var photoPending = false
    private var lastMode: String? = null
    private val tipsPending = ArrayList<String>()
    private var warningsBefore: Set<String> = emptySet()
    private val warningsPending = LinkedHashSet<String>()

    /** The motors run. With no motor state, "in the air" decides. */
    private fun running(f: FlightLogFrame): Boolean = f.isMotorsOn ?: (f.isFlying == true)

    /**
     * One 100 ms tick. [newMotion] is true when a position, velocity or attitude value arrived
     * since the last tick. Call this also with [newMotion] false while [active] is true: the
     * end rule and the photo, mode and warning changes need each snapshot.
     */
    fun onTick(nowMs: Long, snapshot: FlightLogSnapshot, newMotion: Boolean) {
        val f = snapshot.frame
        if (!active) {
            if (!running(f)) return
            start(snapshot)
        }
        lastFrame = f
        lastHeader = snapshot.header
        observe(f)
        if (newMotion) writeRow(nowMs, f, snapshot.header, eventTip = null)

        if (running(f)) {
            motorsOffSinceMs = 0L
        } else {
            if (motorsOffSinceMs == 0L) motorsOffSinceMs = nowMs
            if (nowMs - motorsOffSinceMs >= LANDED_HOLD_MS) end()
        }
    }

    /**
     * Writes [text] in `app_Tip` on its own row, with the last known values. Returns false,
     * and writes nothing, when no record is in progress.
     */
    fun event(nowMs: Long, text: String): Boolean {
        if (!active) return false
        writeRow(nowMs, lastFrame ?: FlightLogFrame(), lastHeader ?: FlightLogHeader(), eventTip = text)
        return true
    }

    /** Ends the record now. A no-op when none is in progress. */
    fun end() {
        if (!active) return
        onEnding?.invoke()
        if (fileOpen) sink.close()
        active = false
        fileOpen = false
        onEnded?.invoke()
    }

    private fun start(snapshot: FlightLogSnapshot) {
        val f = snapshot.frame
        active = true
        fileOpen = false
        nextOpenTryMs = 0L
        firstRowMs = 0L
        motorsOffSinceMs = 0L
        lastFrame = f
        lastHeader = snapshot.header
        onceWritten.fill(false)
        // The values at the start are not changes: no photo pulse and no mode tip for them.
        lastPhotoMark = f.photoMark
        photoPending = false
        lastMode = f.flightMode
        tipsPending.clear()
        // A warning that is active at the start is logged on the first row.
        warningsBefore = emptySet()
        warningsPending.clear()
        onStarted?.invoke()
    }

    /** Collects the changes that the next row reports one time. */
    private fun observe(f: FlightLogFrame) {
        val mark = f.photoMark
        if (mark != null) {
            if (lastPhotoMark != null && mark != lastPhotoMark) photoPending = true
            lastPhotoMark = mark
        }
        val mode = f.flightMode
        if (mode != null && mode != lastMode) {
            if (lastMode != null) tipsPending.add(mode)
            lastMode = mode
        }
        val now = f.activeWarnings.toSet()
        for (w in f.activeWarnings) if (w !in warningsBefore) warningsPending.add(w)
        warningsBefore = now
    }

    private fun writeRow(nowMs: Long, f: FlightLogFrame, h: FlightLogHeader, eventTip: String?) {
        if (!fileOpen) {
            if (nowMs < nextOpenTryMs) return
            if (!sink.open(FlightLogCsv.fileName(nowMs), FlightLogCsv.HEADER_LINE)) {
                nextOpenTryMs = nowMs + OPEN_RETRY_MS
                return
            }
            fileOpen = true
            firstRowMs = nowMs
        }
        // Each fixed value goes out one time, on the first row that has it.
        val once = FlightLogCsv.onceCells(h).mapIndexed { i, v ->
            if (onceWritten[i] || v.isNullOrEmpty()) null else { onceWritten[i] = true; v }
        }
        // An event row holds the event text only. A mode change waits for the next motion row.
        val tip = eventTip ?: tipsPending.takeIf { it.isNotEmpty() }?.joinToString("; ")
        if (eventTip == null) tipsPending.clear()
        val warning = warningsPending.takeIf { it.isNotEmpty() }?.joinToString("; ")
        warningsPending.clear()
        val photo: Boolean? = if (f.photoMark == null && !photoPending) null else photoPending
        photoPending = false
        sink.write(FlightLogCsv.formatRow(f, nowMs - firstRowMs, nowMs, photo, tip, warning, once))
    }
}
