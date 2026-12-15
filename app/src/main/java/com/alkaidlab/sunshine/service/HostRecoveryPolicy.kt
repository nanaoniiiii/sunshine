package com.alkaidlab.sunshine.service

import android.os.PowerManager

internal object HostRecoveryPolicy {
    // The actual saved grant determines capability, not a version ceiling.
    fun supportsSavedProjectionGrant(sdk: Int): Boolean = sdk >= 29
    fun recoverCreatedHost(keepAlive: Boolean, running: Boolean): Boolean = keepAlive && !running

    fun waitForCooling(thermalStatus: Int): Boolean = thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

    fun engineRetryDelay(failedAttempts: Int): Long = 300L shl failedAttempts.coerceIn(0, 5)
}
