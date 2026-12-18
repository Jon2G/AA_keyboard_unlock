package com.jon2g.aa_keyboard_unlock.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GearheadSensorNormalizerTest {

    @Test
    fun masterOffPerformsZeroMutations() {
        val policy = GearheadSensorNormalizer.Policy(
            keyboardEnabled = false,
            launcherParkedAppsEnabled = true,
            videoEnabled = true,
        )
        val speed = floatArrayOf(12.5f)
        val brake = byteArrayOf(0)
        val gear = byteArrayOf(100)
        val status = byteArrayOf(0x1f)

        assertFalse(GearheadSensorNormalizer.normalize(2, speed, null, policy).mutated)
        assertFalse(GearheadSensorNormalizer.normalize(6, null, brake, policy).mutated)
        assertFalse(GearheadSensorNormalizer.normalize(7, null, gear, policy).mutated)
        assertFalse(GearheadSensorNormalizer.normalize(11, null, status, policy).mutated)

        assertEquals(12.5f, speed[0], 0.001f)
        assertEquals(0, brake[0].toInt())
        assertEquals(100, gear[0].toInt())
        assertEquals(0x1f, status[0].toInt())
    }

    @Test
    fun keyboardOnlyPreservesConfigVideoGearAndBrake() {
        val policy = GearheadSensorNormalizer.Policy(
            keyboardEnabled = true,
            launcherParkedAppsEnabled = false,
            videoEnabled = false,
        )
        val speed = floatArrayOf(10.0f)
        val brake = byteArrayOf(0)
        val gear = byteArrayOf(100)
        val status = byteArrayOf(0x1f) // NO_VIDEO(1)|NO_KBD(2)|NO_VOICE(4)|NO_CONFIG(8)|LIMIT_MSG(16)

        assertTrue(GearheadSensorNormalizer.normalize(2, speed, null, policy).mutated)
        assertEquals(0.0f, speed[0], 0.001f)

        assertFalse(GearheadSensorNormalizer.normalize(6, null, brake, policy).mutated)
        assertEquals(0, brake[0].toInt())

        assertFalse(GearheadSensorNormalizer.normalize(7, null, gear, policy).mutated)
        assertEquals(100, gear[0].toInt())

        assertTrue(GearheadSensorNormalizer.normalize(11, null, status, policy).mutated)
        // Only NO_KBD(0x02) and LIMIT_MSG(0x10) cleared -> 0x01 | 0x04 | 0x08 = 0x0d
        assertEquals(0x0d, status[0].toInt() and 0xff)
    }

    @Test
    fun launcherParkedAppsClearsNoConfigAndNormalizesGearAndBrakeButKeepsNoVideo() {
        val policy = GearheadSensorNormalizer.Policy(
            keyboardEnabled = true,
            launcherParkedAppsEnabled = true,
            videoEnabled = false,
        )
        val brake = byteArrayOf(0)
        val gear = byteArrayOf(100)
        val status = byteArrayOf(0x1f)

        assertTrue(GearheadSensorNormalizer.normalize(6, null, brake, policy).mutated)
        assertEquals(1, brake[0].toInt())

        assertTrue(GearheadSensorNormalizer.normalize(7, null, gear, policy).mutated)
        assertEquals(101, gear[0].toInt())

        assertTrue(GearheadSensorNormalizer.normalize(11, null, status, policy).mutated)
        // Cleared 0x02 | 0x10 | 0x08 -> remaining 0x01 (NO_VIDEO) | 0x04 (NO_VOICE) = 0x05
        assertEquals(0x05, status[0].toInt() and 0xff)
    }

    @Test
    fun videoOnlyClearsNoVideoAndNormalizesCompositeButKeepsNoConfig() {
        val policy = GearheadSensorNormalizer.Policy(
            keyboardEnabled = true,
            launcherParkedAppsEnabled = false,
            videoEnabled = true,
        )
        val status = byteArrayOf(0x1f)

        assertTrue(GearheadSensorNormalizer.normalize(11, null, status, policy).mutated)
        // Cleared 0x02 | 0x10 | 0x01 -> remaining 0x04 (NO_VOICE) | 0x08 (NO_CONFIG) = 0x0c
        assertEquals(0x0c, status[0].toInt() and 0xff)
    }

    @Test
    fun allOnClearsAllTargetBitsAndLeavesLocationUntouched() {
        val policy = GearheadSensorNormalizer.Policy(
            keyboardEnabled = true,
            launcherParkedAppsEnabled = true,
            videoEnabled = true,
        )
        val status = byteArrayOf(0x1f)
        val locFloats = floatArrayOf(37.42f, -122.08f, 5f, 10f, 15.0f, 90f)
        val locBytes = byteArrayOf(0x3f)

        assertTrue(GearheadSensorNormalizer.normalize(11, null, status, policy).mutated)
        // Remaining only NO_VOICE (0x04)
        assertEquals(0x04, status[0].toInt() and 0xff)

        // Location rawId=10 must never be mutated at sensor ingress
        assertFalse(GearheadSensorNormalizer.normalize(10, locFloats, locBytes, policy).mutated)
        assertEquals(15.0f, locFloats[4], 0.001f)
        assertEquals(0x3f, locBytes[0].toInt())
    }

    @Test
    fun nullAndEmptyArraysDegradeGracefullyWithoutThrowing() {
        val policy = GearheadSensorNormalizer.Policy(true, true, true)
        for (rawId in listOf(2, 6, 7, 10, 11, 99)) {
            assertFalse(GearheadSensorNormalizer.normalize(rawId, null, null, policy).mutated)
            assertFalse(
                GearheadSensorNormalizer.normalize(rawId, floatArrayOf(), byteArrayOf(), policy).mutated,
            )
        }
    }
}
