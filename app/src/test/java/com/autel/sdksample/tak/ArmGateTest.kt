package com.autel.sdksample.tak

import com.autel.sdksample.tak.ArmGate.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins [ArmGate]: only the V3's product and camera pair arms the connect writes.
 */
class ArmGateTest {

    @Test
    fun `the V3 pair arms`() {
        assertEquals(Verdict.ARM, ArmGate.verdict("EVO_2", "XL726"))
        assertEquals(Verdict.ARM, ArmGate.verdict("EVO_2", " XL726 "))
    }

    @Test
    fun `nothing known yet waits`() {
        assertEquals(Verdict.WAIT, ArmGate.verdict(null, null))
        assertEquals(Verdict.WAIT, ArmGate.verdict(null, "XL726"))
        assertEquals(Verdict.WAIT, ArmGate.verdict("EVO_2", null))
        assertEquals(Verdict.WAIT, ArmGate.verdict("EVO_2", ""))
    }

    @Test
    fun `another product holds whatever the camera`() {
        assertEquals(Verdict.HOLD, ArmGate.verdict("UNKNOWN", "XL726"))
        assertEquals(Verdict.HOLD, ArmGate.verdict("EVO_2_ARTOSYN", "XL726"))
        assertEquals(Verdict.HOLD, ArmGate.verdict("EVO", null))
    }

    @Test
    fun `another camera on EVO_2 holds, including the ones that also map to XT709`() {
        for (alias in listOf("XL709", "XL719", "XL725", "XL729", "XK729", "XT709", "xl726")) {
            assertEquals(alias, Verdict.HOLD, ArmGate.verdict("EVO_2", alias))
        }
    }
}
