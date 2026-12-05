package com.autel.sdksample.tak

import com.taklite.flightlog.FlightLogBattery
import com.taklite.flightlog.FlightLogBatteryInfo
import com.taklite.flightlog.FlightLogDroneType
import com.taklite.flightlog.FlightLogFrame
import com.taklite.flightlog.FlightLogHeader
import com.taklite.flightlog.FlightLogSnapshot

/**
 * Builds the flight log values of this application from the values that `AutelTakBridge` holds.
 * The format and the rules are in `com.taklite.flightlog`.
 *
 * **ALL UNIT AND SIGN CORRECTIONS FOR THE FLIGHT LOG ARE IN THIS FILE.** The bridge gives [Raw]:
 * the values as it holds them. [frame] makes the log values. A value that a test shows wrong
 * is corrected here and nowhere else.
 *
 * **This object subscribes to nothing and makes no SDK call**. The
 * bridge fills [Raw] from the listeners that it owns. The fixed values ([aircraftSerial],
 * [batterySerial], [dischargeCount]) come from the read-only reads that `AircraftSettingsDump`
 * makes one time at each connect.
 *
 * What is measured and what is not:
 *  - MEASURED: the GPS velocity is north / east / down in mm/s. The height above takeoff is
 *    up-positive in the bridge. The gimbal pitch is down-negative in the bridge. The heading
 *    and the gimbal yaw are from true north.
 *  - MEASURED IN FLIGHT on an EVO II V3: the battery current is mA and
 *    negative in discharge; the battery voltage and the cell voltages are mV; the temperature
 *    is deg C; the aircraft pitch is negative in forward flight (nose down); the velocity
 *    columns agree with the flown track (correlation 0.997 east, 0.999 north, -0.98 down
 *    against climb). `LocalCoordinateInfo.getSpeed()` INCLUDES the vertical speed (2.8 m/s in
 *    a straight climb), thus the log's horizontal speed comes from the GPS velocity. The
 *    gimbal yaw is the heading in -180..180; the log writes 0..360 as for `yaw`.
 *  - NOT GIVEN ON THIS FIRMWARE: `SignalInfo.getDownstreamFrequency()` read 0 in each row
 *    (`radioFrequency(MHz)` is empty; `radioChannel` has no source), and the bottom radar face was never in a push
 *    (`sonar_altitude(m)` is empty).
 *  - MEASURED IN A SECOND FLIGHT: the roll is positive with the right side down
 *    (flight to the right). The speed reads 0.1 m/s in a straight climb of 1.9 m/s.
 *  - The gimbal roll reads 0.0 in each row. The pilot controls only the gimbal pitch on this
 *    aircraft; the gimbal holds roll and yaw by itself.
 */
object FlightLogFeed {

    /**
     * The values of the bridge, as it holds them. Null or NaN = not received.
     * The battery values are the integers of the SDK packet (`BatteryInfoInternal`).
     */
    class Raw(
        val lat: Double, val lon: Double,
        /** Metres above takeoff, up-positive (the bridge negates the SDK value at ingest). */
        val relAltM: Double,
        val mslAltM: Double,
        val speedMs: Double,
        val headingDeg: Double,
        val satellites: Int?,
        val gpsLevel: Int?,
        val homeSet: Boolean, val homeLat: Double, val homeLon: Double,
        /** `EvoGpsInfo.getVelocityNorth/East/Down()`: mm/s. */
        val velNorthMmS: Int?, val velEastMmS: Int?, val velDownMmS: Int?,
        /** `AttitudeInfo.getPitch/getRoll()`: degrees, as the SDK gives them. */
        val pitchDeg: Double?, val rollDeg: Double?,
        /** The bridge's gimbal values: pitch down-negative, yaw from true north, roll raw. */
        val gimbalPitchDeg: Double?, val gimbalRollDeg: Double?, val gimbalYawDeg: Double?,
        /** The fly mode of the SDK, null when the aircraft is not linked or sends none. */
        val flyModeName: String?, val flyModeValue: Int?,
        /** The bridge's flying flag (`AirborneRule`). */
        val airborne: Boolean,
        /** `AutelProductHolder.photoDoneMark`: changes one time for each confirmed photo. */
        val photoMark: Long,
        val recording: Boolean,
        /** Null before the first battery push. */
        val batteryPct: Int?,
        val batteryCurrent: Float?, val batteryRemainMah: Float?, val batteryVoltage: Float?,
        val batteryTempC: Float?, val batteryCells: IntArray?,
        /** `RemoteControllerInfo`: the controller signal and the DSP (video link) percent. */
        val rcSignalPct: Int?, val dspPct: Int?,
        /** `SignalInfo.getDownstreamFrequency()`. A frequency, not a channel number. */
        val downstreamFrequency: Int?,
        /** Smallest bottom radar distance when a real value is there, in the radar's unit. */
        val bottomRadar: Float?,
        val warnings: List<String>,
    )

    // ---- The fixed values, read one time at each connect by AircraftSettingsDump ----

    @Volatile var aircraftSerial: String? = null
    @Volatile var batterySerial: String? = null
    @Volatile var dischargeCount: Int? = null
    /** `EvoBatteryInfo.getFullCapacity()` from the battery push, mAh. */
    @Volatile var batteryFullMah: Int? = null
    /** The aircraft went away: the next aircraft and battery give their own values. */
    fun onProductDisconnected() {
        aircraftSerial = null
        batterySerial = null
        dischargeCount = null
        batteryFullMah = null
    }

    private fun finite(v: Double): Double? = if (v.isFinite()) v else null

    private fun validFix(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 &&
            !(lat == 0.0 && lon == 0.0)

    private fun norm360(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

    /**
     * The horizontal speed, m/s: from the GPS north and east velocity. The bridge's own speed
     * value includes the vertical speed, and is used only when the GPS velocity is not there.
     */
    private fun horizontalSpeed(r: Raw): Double? {
        val n = r.velNorthMmS
        val e = r.velEastMmS
        if (n != null && e != null) return Math.sqrt((n.toDouble() * n + e.toDouble() * e)) / 1000.0
        return finite(r.speedMs)
    }

    /** The values for one row. Pure. */
    fun frame(r: Raw): FlightLogFrame {
        val fix = validFix(r.lat, r.lon)
        // The fly mode decides. With no mode (not linked, or a firmware that sends none) the
        // motor state is not known and the bridge's flying flag stands in.
        val motorsOn: Boolean? = r.flyModeName?.takeIf { it != "UNKNOWN" }?.let { it != "DISARM" }
        val flying: Boolean = when (motorsOn) {
            null -> r.airborne
            // In the air: not DISARM and not MOTOR_SPINNING. `AirborneRule` counts
            // MOTOR_SPINNING as flying for its guards; the log does not.
            else -> motorsOn && r.flyModeName != "MOTOR_SPINNING"
        }
        return FlightLogFrame(
            // No fix: empty cells. A position of 0,0 is not a position.
            latitude = if (fix) r.lat else null,
            longitude = if (fix) r.lon else null,
            altitudeM = finite(r.relAltM),
            // The sea-level height reads 0 until the first fix.
            altitudeMslM = if (fix) finite(r.mslAltM) else null,
            sonarAltitudeM = r.bottomRadar?.let { it / 100.0 },
            speedMs = horizontalSpeed(r),
            satellites = r.satellites,
            gpsLevel = r.gpsLevel,
            homeLatitude = if (r.homeSet && validFix(r.homeLat, r.homeLon)) r.homeLat else null,
            homeLongitude = if (r.homeSet && validFix(r.homeLat, r.homeLon)) r.homeLon else null,
            velocityNorthMs = r.velNorthMmS?.let { it / 1000.0 },
            velocityEastMs = r.velEastMmS?.let { it / 1000.0 },
            velocityDownMs = r.velDownMmS?.let { it / 1000.0 },
            pitchDeg = r.pitchDeg,
            rollDeg = r.rollDeg,
            yawDeg = finite(r.headingDeg),
            gimbalPitchDeg = r.gimbalPitchDeg,
            gimbalRollDeg = r.gimbalRollDeg,
            gimbalYawDeg = r.gimbalYawDeg?.let { norm360(it) },
            isFlying = flying,
            isMotorsOn = motorsOn,
            flyState = r.flyModeValue,
            flightMode = r.flyModeName,
            photoMark = r.photoMark,
            isTakingVideo = r.recording,
            battery1 = if (r.batteryPct == null) null else FlightLogBattery(
                percent = r.batteryPct,
                currentMa = r.batteryCurrent?.toInt(),
                remainingMah = r.batteryRemainMah?.toInt(),
                voltageMv = r.batteryVoltage?.toInt(),
                temperatureC = r.batteryTempC?.toDouble(),
                cellsMv = r.batteryCells?.toList(),
            ),
            // The EVO II has one battery: set 2 stays empty.
            battery2 = null,
            // The DSP percent is the video link (down). The controller signal is the up link.
            downlinkSignalPct = r.dspPct,
            uplinkSignalPct = r.rcSignalPct,
            // The SDK gives no channel number. Its frequency has its own column, and only a
            // value that can be a link frequency in MHz goes there (the unit is not measured:
            // the value read 0 in each row of the measured flights).
            radioChannel = null,
            radioFrequencyMhz = r.downstreamFrequency?.takeIf { it in 900..6000 },
            activeWarnings = r.warnings,
        )
    }

    /**
     * The aircraft model in plain words, for the column `planename` of the flight log
     * (design decision). From what the aircraft reports, never a guess:
     *  - `EVO_2` with the camera RAW id `XL726` is the EVO II Dual 640T V3, the pair that
     *    [ArmGate] measured on the tested aircraft. The raw id, not the camera product: the
     *    SDK maps several cameras to one product.
     *  - `EVO_2` with another camera is "Autel EVO II": the SDK names no more than that.
     *  - `EVO_2` before the camera answers: null, so that the exact text goes out later.
     *  - Another product type: its SDK name made readable, with no code change.
     */
    fun modelName(productTypeName: String?, cameraRealType: String?): String? {
        val camera = cameraRealType?.trim()?.takeIf { it.isNotEmpty() }
        return when (productTypeName) {
            null -> null
            ArmGate.V3_PRODUCT -> when (camera) {
                null -> null
                ArmGate.V3_CAMERA_RAW -> "Autel EVO II Dual 640T V3"
                else -> "Autel EVO II"
            }
            else -> com.taklite.flightlog.FlightLogModelName.readable("Autel", productTypeName)
        }
    }

    /**
     * The values that go out one time for each file. [productTypeName] is the
     * `AutelProductType` name of the linked aircraft, null when none is linked;
     * [cameraRealType] the camera's raw id, null before the camera answers.
     */
    fun header(appVersionName: String, productTypeName: String?, cameraRealType: String? = null): FlightLogHeader = FlightLogHeader(
        appVersion = "TAKPilot2-Autel_$appVersionName",
        planeSerialNumber = aircraftSerial?.takeIf { it.isNotBlank() },
        battery1 = FlightLogBatteryInfo(
            serialNumber = batterySerial?.takeIf { it.isNotBlank() },
            fullCapacityMah = batteryFullMah?.takeIf { it > 0 },
            dischargeCount = dischargeCount,
        ),
        battery2 = null,
        // 0 = unknown: the app has no table of AirData's type numbers; the model is plain text in `planename`.
        droneType = FlightLogDroneType.UNKNOWN,
        planeName = modelName(productTypeName, cameraRealType),
    )

    fun snapshot(r: Raw, appVersionName: String, productTypeName: String?, cameraRealType: String? = null): FlightLogSnapshot =
        FlightLogSnapshot(frame(r), header(appVersionName, productTypeName, cameraRealType))
}
