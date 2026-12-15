package com.alkaidlab.sunshine.service

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostRecoveryPolicyTest {
    @Test fun engineRecoveryWaitsForThePhoneToCool() {
        assertFalse(HostRecoveryPolicy.waitForCooling(PowerManager.THERMAL_STATUS_NONE))
        assertFalse(HostRecoveryPolicy.waitForCooling(PowerManager.THERMAL_STATUS_MODERATE))
        assertTrue(HostRecoveryPolicy.waitForCooling(PowerManager.THERMAL_STATUS_SEVERE))
        assertTrue(HostRecoveryPolicy.waitForCooling(PowerManager.THERMAL_STATUS_CRITICAL))
        assertTrue(HostRecoveryPolicy.waitForCooling(PowerManager.THERMAL_STATUS_SHUTDOWN))
    }

    @Test fun repeatedEngineFailuresBackOffWithoutGivingUp() {
        assertEquals(listOf(300L, 600L, 1200L, 2400L, 4800L, 9600L, 9600L),
            (0..6).map(HostRecoveryPolicy::engineRetryDelay))
    }

    @org.junit.Test fun savedGrantCapabilityDoesNotRejectModernAndroid() {
        org.junit.Assert.assertFalse(HostRecoveryPolicy.supportsSavedProjectionGrant(28))
        for (sdk in listOf(29, 33, 34, 35, 36, 37)) {
            org.junit.Assert.assertTrue(HostRecoveryPolicy.supportsSavedProjectionGrant(sdk))
        }
    }

    @org.junit.Test fun onlyRecoverMissingHostWhenKeepAliveEnabled() {
        org.junit.Assert.assertTrue(HostRecoveryPolicy.recoverCreatedHost(true, false))
        org.junit.Assert.assertFalse(HostRecoveryPolicy.recoverCreatedHost(true, true))
        org.junit.Assert.assertFalse(HostRecoveryPolicy.recoverCreatedHost(false, false))
    }
}
