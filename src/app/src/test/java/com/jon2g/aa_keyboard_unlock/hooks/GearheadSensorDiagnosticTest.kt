package com.jon2g.aa_keyboard_unlock.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GearheadSensorDiagnosticTest {

    @Before
    fun setUp() {
        GearheadSensorDiagnostic.resetForTest()
    }

    @Test
    fun locationPayloadStrictlyRedactsCoordinates() {
        // Simulated CarSensorEvent type 10: lat/lon bytes + speed at float index 4
        val bytes = byteArrayOf(0x1f, 0x12, 0x34, 0x56, 0x78, 0x11, 0x22, 0x33, 0x44)
        val floats = floatArrayOf(37.4220f, -122.0841f, 5.0f, 12.0f, 14.5f, 90.0f)

        val formatted = GearheadSensorDiagnostic.formatPayload(10, floats, bytes)

        assertEquals("locPresent=true hasSpeed=true speedNonZero=true", formatted)
        assertFalse(formatted.contains("37.42"))
        assertFalse(formatted.contains("122.08"))
        assertFalse(formatted.contains("14.5"))
    }

    @Test
    fun locationPayloadZeroSpeedReportsFalse() {
        val bytes = byteArrayOf(0x13) // lat + lon + speed
        val floats = floatArrayOf(37.4220f, -122.0841f, 0f, 0f, 0.0f)

        val formatted = GearheadSensorDiagnostic.formatPayload(10, floats, bytes)

        assertEquals("locPresent=true hasSpeed=true speedNonZero=false", formatted)
    }

    @Test
    fun gearAndDrivingStatusFormatRawHexAndFloats() {
        assertEquals(
            "b=[0x64] f=[]",
            GearheadSensorDiagnostic.formatPayload(7, floatArrayOf(), byteArrayOf(100)),
        )
        assertEquals(
            "b=[0x1f] f=[]",
            GearheadSensorDiagnostic.formatPayload(11, floatArrayOf(), byteArrayOf(0x1f)),
        )
        assertEquals(
            "b=[] f=[10.00]",
            GearheadSensorDiagnostic.formatPayload(2, floatArrayOf(10.0f), byteArrayOf()),
        )
    }

    @Test
    fun rateLimitSuppressesUnchangedValuesUntilHeartbeatOrChange() {
        val first = GearheadSensorDiagnostic.checkEmit("cb:ndi.d:2", "pre=10", 1_000L, 5_000L)
        assertTrue(first.emit)
        assertEquals(0, first.suppressed)

        val dup1 = GearheadSensorDiagnostic.checkEmit("cb:ndi.d:2", "pre=10", 2_000L, 5_000L)
        assertFalse(dup1.emit)

        val dup2 = GearheadSensorDiagnostic.checkEmit("cb:ndi.d:2", "pre=10", 3_000L, 5_000L)
        assertFalse(dup2.emit)

        val heartbeat = GearheadSensorDiagnostic.checkEmit("cb:ndi.d:2", "pre=10", 6_500L, 5_000L)
        assertTrue(heartbeat.emit)
        assertEquals(2, heartbeat.suppressed)

        val changed = GearheadSensorDiagnostic.checkEmit("cb:ndi.d:2", "pre=0", 7_000L, 5_000L)
        assertTrue(changed.emit)
        assertEquals(0, changed.suppressed)
    }
}
