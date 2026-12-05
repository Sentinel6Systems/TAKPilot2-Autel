package com.autel.sdksample.tak

import com.taklite.flightlog.FlightLogCsv
import com.taklite.flightlog.FlightLogDroneType
import com.taklite.flightlog.FlightLogSession
import com.taklite.flightlog.FlightLogSink
import com.taklite.flightlog.FlightLogSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The flight log values of this airframe: the units, the signs and the motor
 * rule that [FlightLogFeed] applies to the bridge's values.
 */
class FlightLogFeedTest {

    @After
    fun clear() = FlightLogFeed.onProductDisconnected()

    private fun raw(
        lat: Double = 45.2, lon: Double = -100.9,
        mode: String? = "GPS_FLIGHT", modeValue: Int? = 5,
        airborne: Boolean = true,
        batteryPct: Int? = 80,
        bottomRadar: Float? = null,
        frequency: Int? = 2437,
    ) = FlightLogFeed.Raw(
        lat = lat, lon = lon, relAltM = 30.0, mslAltM = 630.0, speedMs = 4.0, headingDeg = 270.0,
        satellites = 17, gpsLevel = 5,
        homeSet = true, homeLat = 45.19, homeLon = -100.89,
        velNorthMmS = 1500, velEastMmS = -2500, velDownMmS = -1000,
        pitchDeg = -3.0, rollDeg = 1.5,
        gimbalPitchDeg = -45.0, gimbalRollDeg = 0.2, gimbalYawDeg = -92.0,
        flyModeName = mode, flyModeValue = modeValue, airborne = airborne,
        photoMark = 1234L, recording = true,
        batteryPct = batteryPct, batteryCurrent = -12500f, batteryRemainMah = 6200f,
        batteryVoltage = 12600f, batteryTempC = 31.5f, batteryCells = intArrayOf(4200, 4199, 4201),
        rcSignalPct = 90, dspPct = 95, downstreamFrequency = frequency,
        bottomRadar = bottomRadar, warnings = listOf("COMPASS INTERFERENCE"),
    )

    @Test
    fun theGpsVelocityIsMillimetresForEachSecondNorthEastDown() {
        val f = FlightLogFeed.frame(raw())
        assertEquals(1.5, f.velocityNorthMs!!, 1e-9)
        assertEquals(-2.5, f.velocityEastMs!!, 1e-9)
        // A climb: down is negative.
        assertEquals(-1.0, f.velocityDownMs!!, 1e-9)
    }

    @Test
    fun theFlyModeGivesTheMotorStateAndTheInAirState() {
        val disarm = FlightLogFeed.frame(raw(mode = "DISARM", modeValue = 0, airborne = false))
        assertEquals(false, disarm.isMotorsOn)
        assertEquals(false, disarm.isFlying)
        // Motors on, on the ground: the record runs, and the aircraft is not in the air.
        val spin = FlightLogFeed.frame(raw(mode = "MOTOR_SPINNING", modeValue = 1, airborne = true))
        assertEquals(true, spin.isMotorsOn)
        assertEquals(false, spin.isFlying)
        val fly = FlightLogFeed.frame(raw())
        assertEquals(true, fly.isMotorsOn)
        assertEquals(true, fly.isFlying)
        assertEquals(5, fly.flyState)
        assertEquals("GPS_FLIGHT", fly.flightMode)
    }

    @Test
    fun withNoFlyModeTheMotorStateIsNotKnownAndTheBridgeFlagDecides() {
        for (mode in listOf(null, "UNKNOWN")) {
            val up = FlightLogFeed.frame(raw(mode = mode, modeValue = null, airborne = true))
            assertNull(up.isMotorsOn)
            assertEquals(true, up.isFlying)
            val down = FlightLogFeed.frame(raw(mode = mode, modeValue = null, airborne = false))
            assertNull(down.isMotorsOn)
            assertEquals(false, down.isFlying)
        }
    }

    @Test
    fun withNoFixThePositionIsEmptyAndNotZero() {
        for ((la, lo) in listOf(Double.NaN to Double.NaN, 0.0 to 0.0, 91.0 to 10.0)) {
            val f = FlightLogFeed.frame(raw(lat = la, lon = lo))
            assertNull(f.latitude)
            assertNull(f.longitude)
            assertNull(f.altitudeMslM)
            // The height above takeoff does not come from the GPS and stays.
            assertEquals(30.0, f.altitudeM!!, 1e-9)
        }
    }

    @Test
    fun theBatteryGoesToSetOneOnly() {
        val f = FlightLogFeed.frame(raw())
        val b = f.battery1!!
        assertEquals(80, b.percent)
        assertEquals(-12500, b.currentMa)
        assertEquals(6200, b.remainingMah)
        assertEquals(12600, b.voltageMv)
        assertEquals(31.5, b.temperatureC!!, 1e-6)
        assertEquals(listOf(4200, 4199, 4201), b.cellsMv)
        assertNull(f.battery2)
        // Before the first battery push there is no battery data, not a battery at 0 %.
        assertNull(FlightLogFeed.frame(raw(batteryPct = null)).battery1)
    }

    @Test
    fun theBottomRadarIsCentimetresAndEmptyWhenItSeesNothing() {
        assertEquals(2.5, FlightLogFeed.frame(raw(bottomRadar = 250f)).sonarAltitudeM!!, 1e-9)
        assertNull(FlightLogFeed.frame(raw(bottomRadar = null)).sonarAltitudeM)
    }

    @Test
    fun theOtherValuesGoToTheirFields() {
        val f = FlightLogFeed.frame(raw())
        assertEquals(270.0, f.yawDeg!!, 1e-9)
        assertEquals(-45.0, f.gimbalPitchDeg!!, 1e-9)
        // The gimbal yaw comes as -180..180 and goes out as 0..360, as the heading does.
        assertEquals(268.0, f.gimbalYawDeg!!, 1e-9)
        // The horizontal speed is from the GPS velocity (1.5 north, -2.5 east), not from the
        // bridge's value, which includes the vertical speed.
        assertEquals(Math.sqrt(1.5 * 1.5 + 2.5 * 2.5), f.speedMs!!, 1e-9)
        assertEquals(95, f.downlinkSignalPct)
        assertEquals(90, f.uplinkSignalPct)
        assertNull(f.radioChannel)
        assertEquals(2437, f.radioFrequencyMhz)
        assertNull(FlightLogFeed.frame(raw(frequency = 0)).radioFrequencyMhz)
        assertEquals(1234L, f.photoMark)
        assertEquals(true, f.isTakingVideo)
        assertEquals(listOf("COMPASS INTERFERENCE"), f.activeWarnings)
        assertEquals(45.19, f.homeLatitude!!, 1e-9)
    }

    @Test
    fun theHeaderHoldsTheFixedValuesOfThisAircraft() {
        val empty = FlightLogFeed.header("2.6.0", null)
        assertEquals("TAKPilot2-Autel_2.6.0", empty.appVersion)
        assertNull(empty.planeSerialNumber)
        assertEquals(FlightLogDroneType.UNKNOWN, empty.droneType)
        assertNull(empty.planeName)
        assertNull(empty.battery2)

        FlightLogFeed.aircraftSerial = "<SERIAL>"
        FlightLogFeed.batterySerial = "<SERIAL>-B"
        FlightLogFeed.dischargeCount = 12
        FlightLogFeed.batteryFullMah = 7100
        val h = FlightLogFeed.header("2.6.0", "EVO_2")
        assertEquals("<SERIAL>", h.planeSerialNumber)
        assertEquals("<SERIAL>-B", h.battery1!!.serialNumber)
        assertEquals(12, h.battery1!!.dischargeCount)
        assertEquals(7100, h.battery1!!.fullCapacityMah)
        // dronetype is 0 for each aircraft: the AirData codes are not known.
        assertEquals(FlightLogDroneType.UNKNOWN, h.droneType)
        // The model waits for the camera; the V3 pair is the EVO II Dual 640T V3.
        assertNull(h.planeName)
        assertEquals("Autel EVO II Dual 640T V3", FlightLogFeed.header("2.6.0", "EVO_2", "XL726").planeName)
        assertEquals("Autel EVO II", FlightLogFeed.header("2.6.0", "EVO_2", "XL709").planeName)
        assertEquals("Autel EVO II Pro", FlightLogFeed.modelName("EVO_II_PRO", null))
        assertNull(FlightLogFeed.modelName(null, "XL726"))

        FlightLogFeed.onProductDisconnected()
        assertNull(FlightLogFeed.header("2.6.0", null).planeSerialNumber)
    }

    /** One flight through the shared session with this airframe's feed: one file. */
    @Test
    fun aGroundRunAndAFlightAreOneFileWithTheSharedHeader() {
        val lines = ArrayList<String>()
        var files = 0
        var closed = 0
        val s = FlightLogSession(object : FlightLogSink {
            override fun open(fileName: String, headerLine: String): Boolean {
                files++; lines.add(headerLine); return true
            }
            override fun write(line: String) { lines.add(line) }
            override fun close() { closed++ }
        })
        fun snap(mode: String?, airborne: Boolean): FlightLogSnapshot =
            FlightLogFeed.snapshot(raw(mode = mode, airborne = airborne), "2.6.0", "EVO_2", "XL726")
        val t = 1_800_000_000_000L
        s.onTick(t, snap("DISARM", false), true)
        assertFalse(s.active)
        s.onTick(t + 500, snap("MOTOR_SPINNING", true), true)
        s.onTick(t + 1_000, snap("GPS_FLIGHT", true), true)
        // The link drops: no fly mode, the aircraft is in the air. The record stays open.
        s.onTick(t + 30_000, snap(null, true), false)
        assertTrue(s.active)
        s.onTick(t + 31_000, snap("LANDING", true), true)
        s.onTick(t + 40_000, snap("DISARM", false), true)
        s.onTick(t + 50_000, snap("DISARM", false), false)
        assertFalse(s.active)
        assertEquals(1, files)
        assertEquals(1, closed)
        assertEquals(FlightLogCsv.HEADER_LINE, lines[0])
        assertEquals(5, lines.size)
        val cols = FlightLogCsv.COLUMNS
        val first = lines[1].trimEnd('\n').split(',')
        assertEquals("TAKPilot2-Autel_2.6.0", first[cols.indexOf("appVersion")])
        assertEquals("0", first[cols.indexOf("dronetype")])
        assertEquals("0", first[cols.indexOf("isflying")])
        assertEquals("1", first[cols.indexOf("isMotorsOn")])
    }
}
