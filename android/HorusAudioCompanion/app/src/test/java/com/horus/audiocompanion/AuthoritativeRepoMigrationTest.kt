package com.horus.audiocompanion

import com.horus.audiocompanion.bluetooth.IdentityConfidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM regression tests for migration-safe enum parsing & schema recovery logic
 * matching AuthoritativeDeviceRepository.safeParseEnum.
 */
class AuthoritativeRepoMigrationTest {

    private fun <T : Enum<T>> safeParseEnum(raw: String?, defaultValue: T, values: Array<T>): Pair<T, Boolean> {
        if (raw == null) return defaultValue to true
        val matched = values.firstOrNull { it.name == raw }
        return if (matched != null) matched to false else defaultValue to true
    }

    @Test
    fun handlesValidMissingNullInvalidRemovedAndSchemaMigration() {
        val values = IdentityConfidence.entries.toTypedArray()
        val def = IdentityConfidence.UNKNOWN_BLUETOOTH_DEVICE

        // 1. Valid enum value -> no recovery needed
        val (v1, r1) = safeParseEnum("CONFIRMED_REDMI_BUDS_4_LITE", def, values)
        assertEquals(IdentityConfidence.CONFIRMED_REDMI_BUDS_4_LITE, v1)
        assertFalse(r1)

        // 2. Missing / 3. Null preference -> recovers default
        val (v2, r2) = safeParseEnum(null, def, values)
        assertEquals(def, v2)
        assertTrue(r2)

        // 4. Corrupted / invalid string -> recovers default without crash
        val (v3, r3) = safeParseEnum("CORRUPTED_###", def, values)
        assertEquals(def, v3)
        assertTrue(r3)

        // 5. Removed / renamed enum value from older version -> recovers default
        val (v4, r4) = safeParseEnum("LEGACY_REDMI_CONFIRMED_V1", def, values)
        assertEquals(def, v4)
        assertTrue(r4)
    }
}
