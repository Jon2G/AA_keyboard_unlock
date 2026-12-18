package com.jon2g.aa_keyboard_unlock.hooks

import com.jon2g.aa_keyboard_unlock.prefs.ModulePrefs

/**
 * Version-agnostic sensor ingress normalizer (Phase 2 / #5).
 *
 * Operates on wire/CarSensorEvent raw numeric IDs:
 * - 2  (SENSOR_SPEED): zero float[0] when keyboard or parked-composite unlock is active
 * - 6  (SENSOR_PARKING_BRAKE): set byte[0] = 1 (engaged) when parked-composite unlock is active
 * - 7  (SENSOR_GEAR): set byte[0] = 101 (GEAR_PARK) when parked-composite unlock is active
 * - 11 (SENSOR_DRIVING_STATUS_DATA): selective bitmask clearing per independent toggle
 *      (0x02 NO_KEYBOARD_INPUT + 0x10 LIMIT_MESSAGE_LEN, 0x08 NO_CONFIG, 0x01 NO_VIDEO)
 * - 10 (SENSOR_LOCATION): intentionally UNTOUCHED here so Maps GPS/navigation receives raw
 *      coordinates and speed; Gearhead parking classification is normalized separately at
 *      GH.BaseSpeedProvider.
 */
object GearheadSensorNormalizer {
    const val SENSOR_TYPE_CAR_SPEED = 2
    const val SENSOR_TYPE_PARKING_BRAKE = 6
    const val SENSOR_TYPE_GEAR = 7
    const val SENSOR_TYPE_LOCATION = 10
    const val SENSOR_TYPE_DRIVING_STATUS = 11

    const val BIT_NO_VIDEO = 0x01
    const val BIT_NO_KEYBOARD_INPUT = 0x02
    const val BIT_NO_VOICE_INPUT = 0x04
    const val BIT_NO_CONFIG = 0x08
    const val BIT_LIMIT_MESSAGE_LEN = 0x10

    const val GEAR_PARK: Byte = 101
    const val PARKING_BRAKE_ENGAGED: Byte = 1

    data class Policy(
        val keyboardEnabled: Boolean,
        val launcherParkedAppsEnabled: Boolean,
        val videoEnabled: Boolean,
    ) {
        val parkedCompositeEnabled: Boolean
            get() = keyboardEnabled && (launcherParkedAppsEnabled || videoEnabled)

        fun drivingStatusClearMask(): Int {
            if (!keyboardEnabled) return 0
            var mask = BIT_NO_KEYBOARD_INPUT or BIT_LIMIT_MESSAGE_LEN
            if (launcherParkedAppsEnabled) mask = mask or BIT_NO_CONFIG
            if (videoEnabled) mask = mask or BIT_NO_VIDEO
            return mask
        }

        companion object {
            fun fromPrefs(): Policy {
                val master = ModulePrefs.isEnabled()
                if (!master) {
                    return Policy(
                        keyboardEnabled = false,
                        launcherParkedAppsEnabled = false,
                        videoEnabled = false,
                    )
                }
                return Policy(
                    keyboardEnabled = true,
                    launcherParkedAppsEnabled = ModulePrefs.isUnlockLauncherParkedAppsEnabled(),
                    videoEnabled = ModulePrefs.isUnlockVideoParkedOnlyEnabled(),
                )
            }
        }
    }

    data class Result(
        val mutated: Boolean,
        val detail: String = "",
    )

    fun normalize(
        rawId: Int,
        floats: FloatArray?,
        bytes: ByteArray?,
        policy: Policy,
    ): Result {
        if (!policy.keyboardEnabled) return Result(mutated = false)

        return when (rawId) {
            SENSOR_TYPE_CAR_SPEED -> {
                if (floats != null && floats.isNotEmpty() && floats[0] != 0f) {
                    val orig = floats[0]
                    floats[0] = 0f
                    Result(mutated = true, detail = "speed $orig -> 0")
                } else {
                    Result(mutated = false)
                }
            }

            SENSOR_TYPE_PARKING_BRAKE -> {
                if (policy.parkedCompositeEnabled && bytes != null && bytes.isNotEmpty() && bytes[0] != PARKING_BRAKE_ENGAGED) {
                    val orig = bytes[0].toInt() and 0xff
                    bytes[0] = PARKING_BRAKE_ENGAGED
                    Result(mutated = true, detail = "parking_brake $orig -> 1")
                } else {
                    Result(mutated = false)
                }
            }

            SENSOR_TYPE_GEAR -> {
                if (policy.parkedCompositeEnabled && bytes != null && bytes.isNotEmpty() && bytes[0] != GEAR_PARK) {
                    val orig = bytes[0].toInt() and 0xff
                    bytes[0] = GEAR_PARK
                    Result(mutated = true, detail = "gear $orig -> 101")
                } else {
                    Result(mutated = false)
                }
            }

            SENSOR_TYPE_DRIVING_STATUS -> {
                if (bytes != null && bytes.isNotEmpty()) {
                    val orig = bytes[0].toInt() and 0xff
                    val clearMask = policy.drivingStatusClearMask()
                    val cleared = orig and clearMask.inv()
                    if (cleared != orig) {
                        bytes[0] = cleared.toByte()
                        val kbdLocked = (orig and BIT_NO_KEYBOARD_INPUT) != 0
                        val cfgLocked = (orig and BIT_NO_CONFIG) != 0
                        val vidLocked = (orig and BIT_NO_VIDEO) != 0
                        Result(
                            mutated = true,
                            detail = "orig=0x${orig.toString(16)} cleared=0x${cleared.toString(16)} " +
                                "kbdBit=$kbdLocked cfgBit=$cfgLocked vidBit=$vidLocked",
                        )
                    } else {
                        Result(mutated = false)
                    }
                } else {
                    Result(mutated = false)
                }
            }

            // Location (rawId=10) intentionally unmodified here to preserve Maps GPS accuracy.
            SENSOR_TYPE_LOCATION -> Result(mutated = false)

            else -> Result(mutated = false)
        }
    }
}
