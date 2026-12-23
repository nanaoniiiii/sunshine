package com.alkaidlab.sunshine.service

import org.junit.Assert.*
import org.junit.Test

class VirtualDisplayOptionsTest {
    private val values = mapOf("SUPPORTS_TOUCH" to 64, "DESTROY_CONTENT_ON_REMOVAL" to 256,
        "TRUSTED" to 1024, "OWN_DISPLAY_GROUP" to 2048, "ALWAYS_UNLOCKED" to 4096,
        "SHOULD_SHOW_SYSTEM_DECORATIONS" to 512, "OWN_FOCUS" to (1 shl 20))
    private fun select(permissions: Set<String>, sdk: Int = 33, missing: Set<String> = emptySet()) =
        VirtualDisplayOptions.select(11, sdk, { name ->
            val key = name.removePrefix("VIRTUAL_DISPLAY_FLAG_")
            if (key in missing) 0 else values[key] ?: 0
        }, { it.removePrefix("android.permission.") in permissions })

    @Test fun capableShellRetainsAllExistingCapabilities() {
        val result = select(setOf("ADD_TRUSTED_DISPLAY", "ADD_ALWAYS_UNLOCKED_DISPLAY", "INTERNAL_SYSTEM_WINDOW"))
        assertEquals(8008 or (1 shl 20), result.flags)
        assertTrue(result.trusted && result.unlocked && result.decorations)
    }
    @Test fun devicesWithoutIndependentFocusFlagStillUseTheExistingTrustFlags() {
        val result = select(setOf("ADD_TRUSTED_DISPLAY"), missing = setOf("OWN_FOCUS"))
        assertEquals(3400, result.flags)
        assertTrue(result.trusted)
    }

    @Test fun unprivilegedFieldsDoNotPreventOrdinaryDisplayCreation() {
        val result = select(emptySet())
        assertEquals(328, result.flags)
        assertFalse(result.trusted || result.unlocked || result.decorations)
    }
    @Test fun systemWindowPermissionAloneDoesNotImplyTrustedDisplayPermission() {
        val result = select(setOf("INTERNAL_SYSTEM_WINDOW"), sdk = 30)
        assertEquals(328, result.flags)
        assertFalse(result.decorations)
    }
    @Test fun unlockingRequiresItsOwnGrantAndTrust() {
        assertEquals(328, select(setOf("ADD_ALWAYS_UNLOCKED_DISPLAY")).flags)
        val trustedOnly = select(setOf("ADD_TRUSTED_DISPLAY"))
        assertTrue(trustedOnly.trusted)
        assertFalse(trustedOnly.unlocked)
        assertEquals(3400 or (1 shl 20), trustedOnly.flags)
    }
    @Test fun decorationsRemainIndependentFromAlwaysUnlocked() {
        val result = select(setOf("ADD_TRUSTED_DISPLAY", "INTERNAL_SYSTEM_WINDOW"))
        assertEquals(3912 or (1 shl 20), result.flags)
        assertTrue(result.decorations)
        assertFalse(result.unlocked)
    }
    @Test fun olderSystemMayDecorateWithoutTheNewTrustFlag() {
        val result = select(setOf("INTERNAL_SYSTEM_WINDOW"), sdk = 29,
            missing = setOf("TRUSTED", "OWN_DISPLAY_GROUP", "ALWAYS_UNLOCKED"))
        assertEquals(840, result.flags)
        assertTrue(result.decorations)
        assertFalse(result.trusted)
    }
    @Test fun unavailableFieldsAreNeverAddedEvenWithGrantedPermissions() {
        val result = select(setOf("ADD_TRUSTED_DISPLAY", "ADD_ALWAYS_UNLOCKED_DISPLAY", "INTERNAL_SYSTEM_WINDOW"),
            missing = setOf("TRUSTED", "ALWAYS_UNLOCKED"))
        assertEquals(328, result.flags)
        assertFalse(result.trusted || result.unlocked || result.decorations)
    }
    @Test fun primaryAppsCannotDiscoverDesktopAsPublicPresentationOrMirror() {
        val result = VirtualDisplayOptions.select(1 or 2 or 16, 33, { 0 }, { false })
        assertEquals(8, result.flags)
        assertEquals(0, result.flags and (1 or 2 or 16))
    }
}
